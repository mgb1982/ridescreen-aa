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
`200 {code, riderId, token, expiresAt, limits}`
- `code`: shown as `XXXX-XXXX` (8 characters). `token`: secret of this rider in this group, **keep it only in the app**
  (it is shown once). `expiresAt`: the group's hard end (creation + 12 h).
- `limits`: `{riders:12, maxHours:12, codeLength:8, nameChars:12, posMinGapMs:3000, stoppedAfterMs:60000, lostAfterMs:45000}`.
- Errors: `429 rate_limited` (too many groups from this client), `429 busy` (global cap per hour; retry later).

### `POST /v2/grp/<code>/join`  body `{display}`
`200 {riderId, token, expiresAt}`. `404 unknown_group` (unknown, ended or expired: the same answer),
`409 full` (12 riders), `400 bad_code`, `429 too_many_attempts {retryMs}` (many wrong codes from this client).
The code is accepted in any case, with or without the dash, with surrounding spaces (`abcd efgh`).
The code only lets you join; reading positions always needs a member token.

### `POST /v2/grp/<code>/pos`  `Authorization: Bearer <token>`  body `{lat, lon, spd, hdg, ts}`
All body fields are optional. **A body without `lat`/`lon` (e.g. `{}`) is allowed: "I have no fix, just give me the others".**
`200 {members:[{id, n, lat, lon, spd, hdg, ts, st}], you, expiresAt, serverTs}` plus `"throttled": true` when applicable.
- `members` includes the caller (`you` is the caller's `id`). `n` is the display name. `lat, lon, spd, hdg, ts` are `null`
  for a rider with no position yet. `ts` is the timestamp the rider's device gave to the fix.
- `st` (state, computed by the server from when the server last *received* a position from that rider):
  - `moving`: a position arrived in the last 45 s and the rider has not been at about 0 km/h (< 2) for over 60 s;
  - `stopped`: speed about 0 for over 60 s (rider still reporting);
  - `lost`: no fresh position for 45 s (also: no position yet, or the server restarted and the rider has not posted since);
  - `left`: the rider left less than 60 s ago (position fields `null`); after that the entry disappears.
- `throttled`: at most one position is stored per rider every 3 s; a faster post is **not an error**, the position is
  ignored and the answer still carries the members.
- `serverTs`: the server's clock; clients can estimate their clock skew with it.
- `ts` must be within 2 minutes of server time, else `400 bad_ts {serverTs}`. Positions out of range or not numbers: `400 bad_pos`.
- A member's token is never returned.
- Errors: `401 bad_token` (missing, malformed, or not a member of this group), `404 unknown_group` (the group no longer exists),
  `410 ended` (ended by its creator or expired; it is deleted shortly after). **404 and 410 both mean "the group is over":
  stop posting and tell the rider.**

### `POST /v2/grp/<code>/leave`  Bearer
Removes the rider's entry at once. `200 {ok:true}`. If it was the creator, the oldest remaining rider becomes the creator.
When the last member leaves, the group is deleted after 10 minutes (a join in that time cancels it).

### `POST /v2/grp/<code>/end`  Bearer, creator only
`200 {ok:true}`; `403 not_creator`. Other members get `410 ended` on their next post, and everything is deleted 2 minutes later.

## Lifetime and privacy

A group lives at most 12 hours. Members (name, SHA-256 of the token) are stored until the group ends; positions are
kept only in the server's memory (no track history). An alarm deletes everything at expiry, 2 minutes after `end`, or
10 minutes after the last member left. No IP is stored, nothing is logged per rider.
**Consequence of memory-only positions:** if Cloudflare evicts the group's object from memory (idle or restart), members
remain but positions show `lost`/`null` until each rider's next post (10 to 30 s).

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
`upgrade_required` 426 (+`min`,`max`), `rate_limited` 429, `too_many_attempts` 429 (+`retryMs`), `busy` 429, `server` 500,
`unavailable` 503 (server not configured for groups).
Unknown error codes must be treated as generic failures by the apps.

## Display name

At most 12 visible characters (grapheme clusters), trimmed; control, bidi and zero-width characters and the markup characters
`< > & " ' ` and backslash are removed; empty becomes `Rider`. Emoji are fine. The server derives nothing from it. Apps should apply the same rule locally.

## Timing rules for the apps

- Post every **10 s while moving**, every **30 s when stopped** (the server marks `lost` after 45 s, so 30 s is the maximum).
- Poll with a no-fix post (`{}`) at the same cadence when the phone has no GPS fix, so the rider still sees the others.
- **No coverage:** back off (10 s, 20 s, 40 s, ... up to 60 s) after network errors; reset when a post succeeds.
- **Never queue old positions.** Send only the latest fix; drop the rest. A `ts` more than 2 minutes old is rejected anyway.
- Do not retry a post faster than 3 s. On `429` wait `retryMs` (or 60 s). On `404`/`410` stop and leave the group UI.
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
memory). `join` = 1 + 2 DO requests (limiter + group); `create` = 1 + 2 DO requests + 1 D1 write; a failed join costs 1 more.
`leave`/`end`/alarms write a handful of rows. The telemetry pings and live links share the same Worker quota.

Per rider and hour: 360 posts moving (every 10 s) or 120 stopped (every 30 s).
- Requests: 100,000 / 360 = about **277 rider-hours of riding per day** (in the best case where nothing else uses the quota);
  e.g. 4 riders for 2 h = 2,880 posts, so about **34 such rides a day** by requests.
- Duration (worst case, if the object never idles because a post arrives every 10 s): 0.125 GB x 3,600 s = 450 GB-s per group-hour,
  so 13,000 / 450 = about **29 group-hours a day**, i.e. about **14 two-hour rides a day**, whatever the number of riders.
  This is the tighter bound for big groups. The idle time after which an object leaves memory is not stated on the pricing page
  (**unconfirmed**); measure it in the dashboard during the first test.
- Rows written: ~15 per ride; irrelevant.
When a limit is hit the posts fail until 00:00 UTC; apps back off and show "no connection". The Workers Paid plan lifts the
request cap (no daily limit) and includes much more duration.

Abuse counters: the per-client limiter is a Durable Object that keeps its counters in memory and is named by a salted daily
hash (no IP stored). The Workers Rate Limiting binding was **not** used because the docs page
(https://developers.cloudflare.com/workers/runtime-apis/bindings/rate-limit/) does not state whether it exists on the Free plan.
