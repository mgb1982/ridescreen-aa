# Group rides: server protocol (phase 1)

Contract between the Worker (`telemetry/src/grp/`, routes under `/v2/grp`) and the two apps (Android, iPhone).
Riders in a group see each other's position. Free for everyone; the server has no notion of purchase.
`/v1/live` ("share my ride live" links) is a different feature and is untouched.

One HTTP request both sends the rider's position and returns everybody's. There is no WebSocket in phase 1, so it
behaves the same with a locked iPhone (background location + a plain request).

## Basics

- Base URL: the telemetry Worker (the same host as `/v1/ping`). All endpoints are `POST`, JSON in, JSON out, UTF-8.
- Request header `X-RS-Proto: <n>` (see Versioning). Authenticated calls: `Authorization: Bearer <token>`.
- Units: `lat`/`lon` degrees (WGS84, 5 decimals kept = about 1 m), `spd` km/h (integer, 0..400), `hdg` degrees
  clockwise from north (integer 0..359, or `null` if unknown), all timestamps milliseconds since the Unix epoch.
- Every response body has `"proto": 1`; every response has header `X-RS-Proto: 1`. Responses are never cached.
- CORS: `access-control-allow-origin: *`; `OPTIONS` answers 204 (allowed headers: `authorization, content-type, x-rs-proto`).
- Request bodies are at most 2048 bytes (else `413 too_large`). Unknown JSON fields are ignored, in both directions:
  **apps must ignore unknown response fields too.**

## Endpoints

### `POST /v2/grp`  body `{display}`
Creates a group; the caller is its first member and its creator.
`200 {code, riderId, token, expiresAt, creator, limits}` (`creator` = `riderId`)
- `code`: shown as `XXXX-XXXX` (8 characters). `token`: secret of this rider in this group, **keep it only in the app**
  (it is shown once). `expiresAt`: the group's hard end (creation + 12 h).
- `limits`: `{riders:12, maxHours:12, codeLength:8, nameChars:12, posMinGapMs:3000, stoppedAfterMs:60000, lostAfterMs:45000}`.
- Errors: `429 rate_limited` (too many groups from this client), `429 busy` (global cap per hour; retry later).

### `POST /v2/grp/<code>/join`  body `{display}`
`200 {riderId, token, expiresAt, creator}` (`creator`: id of the group's current creator). `404 unknown_group` (unknown, ended or expired: the same answer),
`409 full` (12 riders at the moment, or 60 joins in the life of this group: join/leave loops are cut off),
`400 bad_code`, `429 too_many_attempts {retryMs}` (many wrong codes or wrong tokens from this client, see Errors).
The code is accepted in any case, with or without the dash, with surrounding spaces (`abcd efgh`), **ASCII only**
(anything else is `400 bad_code`). The alphabet has 31 symbols: `A-Z` without `I`, `L`, `O`, and `2-9`.
The code only lets you join; reading positions always needs a member token.

### `POST /v2/grp/<code>/pos`  `Authorization: Bearer <token>`  body `{lat, lon, spd, hdg, ts}`
All body fields are optional. **A body without `lat`/`lon` (e.g. `{}`) is allowed: "I have no fix, just give me the others".**
`200 {members:[{id, n, lat, lon, spd, hdg, ts, st}], you, creator, expiresAt, serverTs}` plus `"throttled": true` when applicable.
- `creator` (string): the `id` of the group's current creator, the only rider who may call `end`. It can change when the creator leaves or
  a rider rejoins an empty group; when `creator` equals your own id (`you`), show "end for everyone". Read it from every answer.
- `members` includes the caller (`you` is the caller's `id`). `n` is the display name. `lat, lon, spd, hdg, ts` are `null`
  for a rider with no position yet. `ts` is the timestamp the rider's device gave to the fix.
- `st` (state, computed by the server from when the server last *received* a position from that rider):
  - `moving`: a position arrived in the last 45 s and the rider has not been at about 0 km/h (< 2) for over 60 s;
  - `stopped`: the rider's reported speed has been below 2 km/h since more than 60 s ago, counted from the first such post, and
    its latest position post is under 45 s old. The count survives a gap in position posts (no coverage, no-fix posts `{}`) only if
    the new position is within about 55 m of the previous one; otherwise it restarts at the new post. A first post with speed 0 starts
    the count, so `stopped` appears at the first post that arrives more than 60 s after it (with a 30 s cadence: the third post);
  - `lost`: no fresh position for 45 s (also: no position yet, or the server restarted and the rider has not posted since).
    A `lost` rider that has posted before still carries its **last known** `lat, lon, spd, hdg, ts` (show it greyed out,
    with the age from `ts`); one that never posted, or whose memory was lost, has them `null`;
  - `left`: the rider left less than 60 s ago (position fields `null`); after that the entry disappears.
- `throttled`: at most one position is stored per rider every 3 s; a faster post is **not an error**, the position is
  ignored and the answer still carries the members.
- `serverTs`: the server's clock; clients can estimate their clock skew with it.
- `lat`, `lon`: numbers, |lat| <= 90, |lon| <= 180; both or none. `spd`: number, rounded and clamped to 0..400. `hdg`: number,
  any value (taken modulo 360), `null`/absent = unknown. `ts`: number (ms), optional, default = server time; it must be within
  2 minutes of server time, else `400 bad_ts {serverTs}`. Not numbers (strings, objects, NaN, huge) or out of range: `400 bad_pos {serverTs}`.
  A `null` field counts as absent. Names of fields not listed here are ignored.
- A member's token is never returned.
- Errors: `401 bad_token` (missing, malformed, not a member of this group, or the rider left: forget the token and leave the
  group UI), `404 unknown_group` (the group no longer exists), `410 ended` (ended by its creator or expired; it is deleted
  shortly after; only a valid member token sees it, anybody else gets 401). **404 and 410 both mean "the group is over":
  stop posting and tell the rider.** `429 too_many_attempts {retryMs}`: this client has had many 401/404 answers lately
  (also on `leave` and `end`); it replaces those failures only, a valid post is never answered with 429 for that reason.

### `POST /v2/grp/<code>/leave`  Bearer
Removes the rider's entry at once. `200 {ok:true}`. If it was the creator, the oldest remaining rider becomes the creator.
When the last member leaves, the group is deleted after 10 minutes; a join in that time cancels it and the rider who joins
becomes the creator. Every `pos` answer carries the current `creator`; clients show "end for everyone" only when it equals their own id. Errors: `401 bad_token`, `404 unknown_group`.

### `POST /v2/grp/<code>/end`  Bearer, creator only
`200 {ok:true}`; `403 not_creator`, `401 bad_token`, `404 unknown_group`. Other members get `410 ended` on their next post, and
everything is deleted 2 minutes later. Calling `end` again is harmless (`200`).

## Lifetime and privacy

A group lives at most 12 hours. Members (name, SHA-256 of the token) are stored until the group ends; positions are
kept only in the server's memory (no track history). An alarm deletes everything at expiry, 2 minutes after `end`, or
10 minutes after the last member left. No IP is stored, nothing is logged per rider.
**Consequence of memory-only positions:** the server keeps the group's object in memory for at least 60 s after each request;
if there is no request for longer, or Cloudflare restarts it (deploys, about once or twice a day), members remain but positions show
`lost`/`null` until each rider's next post (10 to 30 s). The platform itself (Cloudflare) may keep its own request logs
(URL, which contains the code, and connection data) for a few days; this server writes no log of positions, names, codes, tokens or IPs.

## Versioning

`X-RS-Proto` is an integer. The server speaks protocol 1 now (`min` 1, `max` 1). Rules:
- header missing: treated as the current protocol; header higher than `max` or lower than `min`:
  `426 {error:"upgrade_required", min, max, proto}`: the app shows "update RideScreen" (or, if the server is newer, the
  app is old). Not a number: `400 bad_proto`.
- Within a protocol number the server may add response fields and accept new request fields; it never removes or changes
  the meaning of existing ones. Anything incompatible gets a new number and a new `min`.

## Errors

Always a small JSON `{error:"<code>", proto:1, ...}`. Stable codes:
`bad_proto` 400, `bad_json` 400, `bad_code` 400, `bad_pos` 400, `bad_ts` 400 (+`serverTs`), `bad_token` 401,
`not_creator` 403, `not_found` 404, `unknown_group` 404, `method` 405, `full` 409, `ended` 410, `too_large` 413,
(`exists` 409 is internal and never reaches an app: the server draws another code),
`upgrade_required` 426 (+`min`,`max`), `rate_limited` 429, `too_many_attempts` 429 (+`retryMs`), `busy` 429, `server` 500,
`unavailable` 503 (server not configured for groups).
Unknown error codes must be treated as generic failures by the apps.

## Worked example

```
POST /v2/grp                      X-RS-Proto: 1
{"display":"Manel"}
-> 200 {"code":"K7QM-3WXD","riderId":"HT4N2R","token":"Zr0m...32 chars...","expiresAt":1796000000000,"creator":"HT4N2R",
        "limits":{"riders":12,"maxHours":12,"codeLength":8,"nameChars":12,"posMinGapMs":3000,"stoppedAfterMs":60000,"lostAfterMs":45000},"proto":1}

POST /v2/grp/k7qm3wxd/join        {"display":"Berta"}
-> 200 {"riderId":"P9CE5A","token":"Qk1x...32 chars...","expiresAt":1796000000000,"creator":"HT4N2R","proto":1}

POST /v2/grp/K7QM-3WXD/pos        Authorization: Bearer <Manel's token>
{"lat":41.38879,"lon":2.15899,"spd":62,"hdg":90,"ts":1795960000000}
-> 200 {"members":[
          {"id":"HT4N2R","n":"Manel","lat":41.38879,"lon":2.15899,"spd":62,"hdg":90,"ts":1795960000000,"st":"moving"},
          {"id":"P9CE5A","n":"Berta","lat":null,"lon":null,"spd":null,"hdg":null,"ts":null,"st":"lost"}],
        "you":"HT4N2R","creator":"HT4N2R","expiresAt":1796000000000,"serverTs":1795960000412,"proto":1}

POST /v2/grp/K7QM-3WXD/pos        Bearer <Berta's token>      {}      (no GPS fix yet: just the others)
-> 200 {"members":[ ...same list, Berta without position... ],"you":"P9CE5A",...}

POST /v2/grp/K7QM-3WXD/leave      Bearer <Berta's token>      -> 200 {"ok":true,"proto":1}
POST /v2/grp/K7QM-3WXD/end        Bearer <Berta's token>      -> 403 {"error":"not_creator","proto":1}
POST /v2/grp/K7QM-3WXD/end        Bearer <Manel's token>      -> 200 {"ok":true,"proto":1}
POST /v2/grp/K7QM-3WXD/pos        Bearer <Manel's token>      -> 410 {"error":"ended","proto":1}
```

## Nickname and photo (proposal, not deployed)

Optional, and invisible to an app that does not know it (unknown fields are ignored). A server that has it says so in
every `/pos` answer with `"caps":["me","av"]`; **an app calls the two routes below only after seeing that**, because on a
server without them they answer `404`, and 404s count against the caller as failed attempts.

- Every member in `members` carries `av`: `null`, or the 8-character revision of that rider's photo.

### `POST /v2/grp/<code>/me`  Bearer  body `{display?, av?}`
The caller changes **its own** nickname and/or photo for this ride (there is no way to change another rider's).
`200 {id, n, av}` with the cleaned name and the photo's revision (or `null`).
- `display`: same rule as on create/join. Absent = unchanged.
- `av`: base64 (standard alphabet, padded) of a **JPEG**, at most 8000 characters (about 6 KB: a 96 px square at
  quality ~70). `""` removes the photo. Absent = unchanged. Anything else: `400 bad_av`. Only the JPEG signature is
  checked; the server never decodes or draws the picture.
- The body of this route may be up to 8512 bytes; every other route keeps 2048.
- At most one change every 5 s per rider: `429 slow_down {retryMs}`.
- `401 bad_token`, `404 unknown_group`, `410 ended` as for `/pos`.

### `POST /v2/grp/<code>/av`  Bearer  body `{id}`
`200 {id, rev, av}`: that member's photo (base64) and its revision, or `rev: null, av: null` when it has none, left, or
the id is unknown (never 404 for that). Fetch it once per `(id, rev)` and keep it for the life of the group.

Privacy: the photo is stored with the member (it survives the object's eviction), is given only to members holding a
valid token, and is deleted when the rider leaves and with everything else when the group is wiped. The apps must send
only what the rider chose and say so in the consent text; a photo is personal data.

Cost: one photo = 1 storage write on change and 1 Worker + 1 Durable Object request per member that fetches it (once).

## Display name

At most 12 visible characters (grapheme clusters), trimmed; control, bidi, zero-width, soft-hyphen and tag characters and the markup characters
`< > & " ' ` and backslash are removed (a single character cluster keeps at most 12 code points); empty becomes `Rider`. Emoji are fine. The server derives nothing from it. Apps should apply the same rule locally.

## Timing rules for the apps

- Post every **10 s while moving**, every **30 s when stopped** (the server marks `lost` after 45 s, so 30 s is the maximum).
- Poll with a no-fix post (`{}`) at the same cadence when the phone has no GPS fix, so the rider still sees the others.
- **No coverage:** back off (10 s, 20 s, 40 s, ... up to 60 s) after network errors; reset when a post succeeds.
- **Never queue old positions.** Send only the latest fix; drop the rest. A `ts` more than 2 minutes old is rejected anyway.
- Do not retry a post faster than 3 s. On `429` wait `retryMs` (or 60 s). On `404`/`410` stop and leave the group UI.
- Clock skew: every answer has `serverTs`. Compute `skew = serverTs - deviceNow` and send `ts = deviceFixTime + skew`
  (or omit `ts`: the server then uses its own clock). After `400 bad_ts` re-sync from the `serverTs` in that answer, then retry once.
- What to do per answer: `200` show members. `400 bad_pos`/`bad_json`: bug in the app, drop that fix, do not loop.
  `401`: this device is no longer a member, forget the token. `404`/`410`: group over. `409 full` (join): tell the rider.
  `413`: bug. `426`: show "update RideScreen". `429`: wait. `5xx`, `503 unavailable`, network errors: back off as above, keep the token.
  Anything unknown: treat as a generic failure and back off.
- Call `leave` when the rider leaves or the ride ends (best effort; the server forgets everybody at the latest after 12 h).
- Hold the token in memory/secure storage only for the life of the group; forget it on `leave`, `end`, `404`/`410`.

## Free-plan arithmetic (Cloudflare Workers Free, tests)

Facts (checked on the docs, see links): Durable Objects are available on the Free plan **only with the SQLite storage backend**
(`new_sqlite_classes` migration: that is what `wrangler.toml` declares). Free daily limits (reset 00:00 UTC): Workers
**100,000 requests/day**; Durable Objects **100,000 requests/day**, **13,000 GB-s duration/day** (billed on 128 MB of wall-clock
time while the object is active or idle-but-not-hibernatable), 5 M SQLite rows read, **100,000 rows written/day**, 5 GB stored.
Exceeding a limit makes further operations of that type fail.
- https://developers.cloudflare.com/durable-objects/platform/pricing/
- https://developers.cloudflare.com/workers/platform/limits/ (Workers Free: 100,000 requests/day, 10 ms CPU, 50 subrequests)

Cost of each operation: a position post = **1 Worker request + 1 Durable Object request** and no SQL writes (positions are in
memory). `join` = 1 + 2 DO requests (limiter + group); `create` = 1 + 2 DO requests + 1 D1 write; a failed join, or a 401/404
on pos/leave/end, costs 1 more (limiter). Alarms count as DO requests and each `setAlarm` as one row written.
`leave`/`end`/alarms write a handful of rows. The telemetry pings and live links share the same Worker quota.

Per rider and hour: 360 posts moving (every 10 s) or 120 stopped (every 30 s).
- Requests: 100,000 / 360 = about **277 rider-hours of riding per day** (in the best case where nothing else uses the quota);
  e.g. 4 riders for 2 h = 2,880 posts, so about **34 such rides a day** by requests.
- Duration (worst case, if the object never idles because a post arrives every 10 s): 0.125 GB x 3,600 s = 450 GB-s per group-hour,
  so 13,000 / 450 = about **29 group-hours a day**, i.e. about **14 two-hour rides a day**, whatever the number of riders.
  This is the tighter bound for big groups. The object is kept out of hibernation for 60 s after each request (a timer, so positions survive between posts),
  so while a group posts it is billed continuously; the lifecycle page says hibernation needs 10 s of idle without pending timers and
  eviction 70-140 s (https://developers.cloudflare.com/durable-objects/concepts/durable-object-lifecycle/). Measure in the dashboard.
- Rows written: ~15 per ride; irrelevant.
When a limit is hit the posts fail until 00:00 UTC; apps back off and show "no connection". The Workers Paid plan lifts the
request cap (no daily limit) and includes much more duration.

Abuse counters: the per-client limiter is a Durable Object that keeps its counters in memory and is named by a salted daily
hash (no IP stored). The Workers Rate Limiting binding was **not** used because the docs page
(https://developers.cloudflare.com/workers/runtime-apis/bindings/rate-limit/) does not state whether it exists on the Free plan.
