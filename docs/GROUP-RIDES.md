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
`200 {members:[{id, n, av, lat, lon, spd, hdg, ts, st}], you, creator, expiresAt, serverTs, caps}` plus `"throttled": true` when applicable.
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
`not_creator` 403, `bad_av` 400, `slow_down` 429 (+`retryMs`), `profile_limit` 429, `not_found` 404, `unknown_group` 404, `method` 405, `full` 409, `ended` 410, `too_large` 413,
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

## Nickname and photo (capability `me` / `av`)

Optional and additive: a server that has it announces it in **every `/pos` answer** with `"caps":["me","av"]`, and every
member then carries `av`. **An app calls `/me` and `/av` only after it has seen `"me"` / `"av"` in `caps`** (on a server without
them these routes answer `404`, which counts against the caller as a failed attempt). Apps that do not know it ignore `caps` and
`av` and keep working; the protocol number stays `1` (nothing existing changes), the capability list is the version switch.

- `members[].av`: `null` (no photo) or the photo's **revision**, 8 lowercase hex characters (start of the SHA-256 of the base64
  text). A `left` entry has `av: null`. The image itself is **never** in a `/pos` answer.
- A rider changes **only its own** profile (the rider is the one of the token; there is no field to name another).
- The new nickname is visible to everybody in `n` at their next `/pos` (up to 10 s later).

### `POST /v2/grp/<code>/me`  Bearer  body `{display?, av?}`
`200 {id, n, av}`: the caller's cleaned name and the revision of its photo (`null` = none), after the change.
- `display` (string): same cleaning as on create/join (12 visible characters; empty becomes `Rider`). Absent or not a string = unchanged.
- `av` (string): standard base64 **with padding** of a JPEG, at most **8000 characters** (6000 bytes). `""` removes the photo.
  Absent = unchanged. `null`, a number, an object, wrong alphabet (URL-safe `-_`), line breaks, wrong padding, anything that is not
  FF D8 FF ... FF D9 once decoded: `400 bad_av` (nothing is changed).
  **The server checks only that frame, not that the bytes are a valid image.** Every client must treat the bytes it receives from
  other riders as untrusted: decode defensively (size and dimension limits, no animated or exotic formats, catch decoder failures).
- Recommended picture: **96 x 96, centre-cropped square JPEG**; the Android client tries quality 75, 60, 45, 30 until the base64 fits in 8000 characters.
- Body limit on this route: 8512 bytes (all other routes: 2048; larger gives `413 too_large`).
- A request that changes nothing (empty body, same name, same photo, removing no photo) answers `200` and writes nothing.
- Limits: one change per rider every **5 s**, else `429 slow_down {retryMs}` (wait, then retry once with the latest values);
  at most **100 changes per group** in its life, then `429 profile_limit` (no `retryMs`: keep what you have, stop sending changes).
- `401 bad_token`, `404 unknown_group`, `410 ended`, `429 too_many_attempts`: as for `/pos` (client action: same as there).
- `400 bad_json`, `413 too_large`, `426 upgrade_required`, `5xx`: as everywhere (see Errors).

### `POST /v2/grp/<code>/av`  Bearer  body `{id}`
`200 {id, rev, av}`: the photo (base64, as sent) and its revision for the member `id`; `rev: null, av: null` when that member has no
photo, has left, or the id is unknown: always `200` and the same shape (so it cannot be used to probe ids). Errors as for `/me`.

### What the client does
1. See `caps` in a `/pos` answer. Show the profile screen only then.
2. On each `/pos`, compare every member's `av` with the cache `(id -> rev, picture)`. Different (or new): call `/av` for that id **once**
   per revision; until it arrives (and when `av` is null or the fetch failed) show the initial of `n` on a plain circle. Never block
   the map on it. If a fetch fails, retry with the next `/pos` (not faster than every 10 s), at most 3 times per revision.
3. Keep pictures in memory for the life of the group; forget them on leave, end, `404`, `410`.
4. After `/me` succeeds, put the new photo in your own cache under the returned `av` revision.
5. Cost to keep in mind: 12 riders changing photos at once means up to 132 `/av` calls; apps do not poll `/av`.

Privacy: the photo is stored with the member (survives the object's eviction), given only to members with a valid token of that
group, deleted when the rider leaves, when the creator ends the group (two minutes later) and at expiry, and never logged.
A photo is personal data: the apps must say so before sending it (consent text proposed in PRIVACY.md).

Worked example:
```
POST /v2/grp/K7QM-3WXD/pos        Bearer <A>   {}
-> 200 {"members":[{"id":"HT4N2R","n":"Manel","av":null,...},{"id":"P9CE5A","n":"Berta","av":null,...}],"you":"HT4N2R","caps":["me","av"],...}
POST /v2/grp/K7QM-3WXD/me         Bearer <B>   {"display":"Bea","av":"/9j/4AAQSkZJRg...(8000 characters at most)...Z/9k="}
-> 200 {"id":"P9CE5A","n":"Bea","av":"3fa9c01b","proto":1}
POST /v2/grp/K7QM-3WXD/pos        Bearer <A>   {}
-> 200 {"members":[...,{"id":"P9CE5A","n":"Bea","av":"3fa9c01b",...}],...}      (cache miss for 3fa9c01b)
POST /v2/grp/K7QM-3WXD/av         Bearer <A>   {"id":"P9CE5A"}
-> 200 {"id":"P9CE5A","rev":"3fa9c01b","av":"/9j/4AAQSkZJRg...","proto":1}
POST /v2/grp/K7QM-3WXD/me         Bearer <B>   {"display":"Bea 2"}      (3 s later)
-> 429 {"error":"slow_down","retryMs":2000,"proto":1}
POST /v2/grp/K7QM-3WXD/me         Bearer <B>   {"av":""}               -> 200 {"id":"P9CE5A","n":"Bea","av":null,"proto":1}
```

## Shared route (proposal, not deployed)

**Status: proposal for review by the Android and iPhone developers. Nothing below exists on the server yet.** The decisions
marked "rule" were taken by the owner and the app developers; the rest are server-side details I propose, with the reason.
Like the photo, it is additive: the protocol number stays `1`.

### Rules (decided)
1. The creator's app draws a route; **every app follows it exactly as drawn and never recalculates it**.
2. **Only the creator** of the group sets, replaces or removes it (`403 not_creator` for anyone else). "Creator" is the one in
   `/pos` → `creator`, with the same hand-over as today (leave, rejoin of an empty group). **The route stays when the creator
   leaves**; the new creator may replace or remove it.
3. The line travels as a **Google encoded polyline, precision 1e5**, in a JSON string, made by the creator's app after Douglas-Peucker
   simplification with a **20 m** tolerance. Receivers draw exactly that line.
4. **Stops travel already computed** and receivers use them as they arrive (no re-projection, no re-capping, no new ids). Sorted by
   `along` (ties in the creator's file order), at most **200**; the server rejects more.
5. Announced like the photo: `"rt"` in `caps`, and a top-level `rt` in every `/pos` answer (`null` or the 8-hex revision). An app calls the
   route endpoints only after it has seen `"rt"` in `caps`, and fetches the route **once per revision**.

### Data model (the stored and transmitted route)
```
{ "name": string|null, "len": int, "line": string, "stops": [ {id, n, lat, lon, along, off}, ... ] }
```
- `name`: optional route name, cleaned like the display name, at most 40 visible characters; empty or absent = `null`.
- `len` (**addition I propose, see open question 1**): length in whole metres of the **full-resolution** track the `along` values refer to
  (haversine, radius 6,371,000 m), 1 to 3,000,000. It lets receivers scale `along` onto the simplified line and lets the server check `along`.
- `line`: the encoded polyline, 2 to 6,000 points, at most 40,000 characters.
- Stop `id`: string, 8 lowercase hex characters, with an optional suffix `-2`..`-999` only for a true hash collision. `n`: name, at most
  40 visible characters and 120 UTF-8 bytes (graphemes are dropped from the end to fit), cleaned with the display-name rule (the apps
  clean **before** computing the id, so name and id agree; the cleaning is idempotent). May be empty. `lat`, `lon`: degrees, 5 decimals.
  `along`: whole metres along the full-resolution track, 0 to `len`. `off`: whole metres from the track, 0 to 2,000 (the apps send only
  stops with `off` of 500 or less, see below).
- **Stop id**: FNV-1a 32-bit (offset basis `0x811C9DC5`, prime `0x01000193`) over the UTF-8 of
  `<cleaned name>|<lat with exactly 5 decimals>|<lon with exactly 5 decimals>`; the cleaned name is trimmed with every run of Unicode white
  space collapsed to one space (empty if none); decimal point, rounded to nearest, never `-0.00000` (write `0.00000`); printed as 8 lowercase hex
  digits. A second stop with the same hash gets `-2`, a third `-3`. **The server checks only the shape** (`^[0-9a-f]{8}(-[2-9]|-[1-9][0-9]{1,2})?$`)
  and uniqueness, never the hash.

### Endpoints (all `POST`, Bearer, JSON, same errors and limiter rules as `/pos`)
| route | who | body | answer |
|---|---|---|---|
| `/v2/grp/<code>/route` | creator | the route (data model above) | `200 {rt, points, stops}` |
| `/v2/grp/<code>/route-clear` | creator | `{}` | `200 {rt: null}` |
| `/v2/grp/<code>/route-get` | any member | `{}` | `200 {rt, name, len, line, stops}`; no route: `200` with `rt: null, name: null, len: null, line: null, stops: []` |

(Path names are single segments so the existing router works unchanged.) The set route is the whole route every time: the server keeps one
route per group and never merges.

Status codes and the client action:
- `200` done. After `route`, put the route in your own cache under the returned `rt`.
- `400 bad_route {why, index?}`: nothing changed; a bug in the app. `why` is one of `line` (not decodable, not canonical, fewer than 2 or more than 6,000
  points, a point out of range, more than 40,000 characters), `len`, `stops` (not a list, more than 200, bad item), `id` (shape or duplicate),
  `along` (decreasing, or above `len`), `off`, `lat`/`lon`, `name`; `index` is the stop number when it applies. Show a generic error, do not loop.
- `401 bad_token`, `404 unknown_group`, `410 ended`, `429 too_many_attempts`: exactly as for `/pos`. `403 not_creator`: refresh `creator` from `/pos`, hide the editor.
- `413 too_large`: the body is over **96 KiB** (98,304 bytes): the app must simplify harder or send fewer stops.
- `429 slow_down {retryMs}`: one change (set or clear) per group every **30 s**; wait and send the latest version once.
  `429 route_limit`: at most **20 changes per group** in its life (set and clear both count); keep the route you have.
- Same route again (same revision) changes nothing, writes nothing and does not use the 30 s slot; it answers `200` with the same `rt`.
- `route-clear` with no route: `200 {rt:null}`, writes nothing.
- `route-get` never answers 404 for "no route". `426`, `5xx`, network errors: as everywhere.

### Validation (server)
Decode the polyline strictly (characters 63 to 126, complete values, even count), require 2 to 6,000 points inside lat ±90 / lon ±180, and that
re-encoding gives the same string (canonical). Compute the length `L` of the decoded line (haversine) and require `len` between `0.95 x L` and
`1.5 x L + 1,000 m` (Douglas-Peucker only shortens; this only catches absurd values). Stops: a list of at most 200 objects; each field of the right
type; lat/lon in range and rounded to 5 decimals; `along` and `off` integers in range; `along` non-decreasing in list order; ids well-formed and unique.
**Only the fields named above are read and stored**; anything else in the body is dropped. The body must be valid JSON of at most 96 KiB, read in
chunks before parsing, as on every route; the larger cap applies to `route` only. Names are cleaned, never rejected.

### Revision
`rt` = the first 8 hex characters of the SHA-256 of the **stored route JSON**: compact `JSON.stringify` of
`{name, len, line, stops}` in this key order and, in each stop, `{id, n, lat, lon, along, off}` in this key order (numbers printed as JavaScript
prints them, so `2.166`, not `2.16600`). The creator's app can compute the same value to recognise its own change.

### Storage, deletion, cost
- One key `r` in the group's Durable Object storage holds the stored route JSON (at most about 87 KB, see below); `meta` carries the current revision,
  the time of the last change and the change counter. The value limit for SQLite-backed objects is 8 MB for key and value together
  (https://developers.cloudflare.com/durable-objects/platform/limits/, checked earlier for photos), so the size is not a constraint.
- **Rows written per change: 2** (`r` and `meta`; a clear is a delete of `r` plus `meta`). At most 20 changes: 40 rows per group, against the 100,000 per day of the free plan
  (https://developers.cloudflare.com/durable-objects/platform/pricing/).
- Deleted with everything else when the group is wiped (creator ends it + 2 minutes, last member leaves + 10 minutes, 12 hours at most: `deleteAll`),
  and by `route-clear`. It is **not** deleted when a rider leaves, so it survives a hand-over. It survives eviction (stored, like members and photos).
- `/pos` carries only `rt` (about 15 bytes in the whole answer); the route is never in a `/pos` answer, so that answer keeps its size.
- Requests per revision with 12 riders: 1 set (1 Worker + 1 Durable Object request) + 11 fetches (11 + 11) = **12 + 12**; at the ceiling of 20 revisions, 240 + 240
  for the whole ride. A fetch answer is at most about 87 KB. Nothing is polled; apps fetch only when `rt` changes.
- CPU: parsing at most 96 KiB of JSON, decoding at most 40,000 characters, 6,000 haversine terms, one SHA-256 of at most about 87 KB: estimated at 1 to 3 ms,
  below the 10 ms of the free plan, **not measured**: measure on the first test deployment (Worker CPU time p99 on `route`).
- Nothing about the route is logged by the server code (names, coordinates, lines). Cloudflare's own request logs hold only the URL (the group code), not the body.

### Size arithmetic (why 96 KiB, 6,000 points, 200 stops)
- Polyline: each coordinate delta is `ceil(bits(zigzag(delta)) / 5)` characters. After a 20 m simplification, points are 20 m to about 500 m apart: a delta of at most
  about 450 units of 1e-5 degree, zigzag 900, 10 bits, **2 characters per value, 4 per point**: 6,000 points = **24,000 characters** typical. At 3 km spacing (zigzag 5,400,
  13 bits) it is 3 characters per value, 6 per point = **36,000**; so the cap on `line` is **40,000 characters** (the first point is absolute, up to 14 characters). The
  character `\` (code 92) is escaped in JSON (`\\`): about 1 in 64 characters, so about 1.6 % more.
- Stops: per stop, keys and punctuation about 70 bytes + id up to 12 + name (typical 20, at most 120 bytes) + lat 9 + lon 10 + along 7 + off 4. **Typical about 125 bytes, worst
  about 232**: 200 stops = about **25 KB** typical, **46.4 KB** worst.
- Whole body: typical about 24 KB + 25 KB = **49 KB**; legitimate worst about 40,000 + 46,400 + 500 = **87 KB**. A cap of 64 KiB would already be tight for a typical full
  route (the stops are bigger than the 80 bytes first estimated), so the cap is **96 KiB = 98,304 bytes**. An attacker's worst body (40,000 backslashes) is refused by the cap.

### Privacy
A route can reveal where somebody lives or works if it starts or ends there. It is sent only by the creator, only members of the group with a valid token can read
it (`route-get` answers anyone else `401`/`404`, counted by the failed-attempt limiter), it is stored only while the group lives and is deleted with it, and it is never logged.
Apps should offer the creator to trim the start and end before sharing. Consent text to add before a route is shared (Spanish source, for the owner):
"La ruta y las paradas que compartas las ven los demás miembros del grupo y se borran cuando termina la salida."
`PRIVACY.md` (Group rides section) would need one bullet saying the same: what is sent (line and stops, no more), who sees it, how long it is kept.

### Compatibility
Old apps ignore `caps` entries they do not know and the `rt` field; nothing they send or read changes; the creator rule, limits, `/pos` fields, the photo capability and
the protocol number (`1`) are untouched. A server without the capability does not list `"rt"`; an app that does not find it hides the feature.

### Informative: how the apps build the stop list from a file (not done by the server)
1. Decide which points are stops: every `wpt`; the named `rtept` unless there are more than 50 named ones.
2. Drop identical name strings (keep the first).
3. Project each on the full-resolution track: local plane per stop (111,320 m per degree of latitude, longitude scaled by the cosine of the stop's latitude); cumulative
   distances with haversine, radius 6,371,000 m; choose the first segment within 30 m of the global minimum distance, then advance while the next segment is strictly closer.
4. Round `along` and `off` to whole metres with `floor(x + 0.5)`; drop stops whose `off` is over 2,000 m; a stop is **on route** when `off` is 500 m or less.
5. If more than 200: keep the 200 with the smallest `off` (ties: smaller `along`, then file order); then sort by `along` (ties: file order); then compute ids.

Both apps are checked against the two common fixtures kept by the developers, `comun-01.gpx` and `comun-02.gpx`, and their reference outputs (not reproduced here).

### Informative: what the apps can then compute without the server
Project each rider's position on the line (local plane) and scale to the full track with `len / L`: **distance ahead or behind along the route** between riders; the **next
common stop** (the first stop with `along` greater than the rearmost rider's) and each rider's distance to it; **regroup at a stop** (all riders within a few hundred metres
or past it). The server computes none of this.

### Worked example
```
POST /v2/grp/K7QM-3WXD/route      Bearer <creator>
{"name":"Costa y Carmel","len":3476,"line":"}vr{FutdLaNag@oZ{h@gm@kp@wj@gw@",
 "stops":[{"id":"b78e7d0d","n":"Bar Can Pep","lat":41.3913,"lon":2.166,"along":643,"off":25},
          {"id":"53904b0e","n":"Mirador del Carmel","lat":41.3998,"lon":2.1764,"along":1930,"off":12},
          {"id":"d801ebc6","n":"Gasolinera Nord","lat":41.4095,"lon":2.1885,"along":3407,"off":9}]}
-> 200 {"rt":"a60a1d5c","points":5,"stops":3,"proto":1}

POST /v2/grp/K7QM-3WXD/pos        Bearer <another member>   {}
-> 200 {"members":[...],"you":"P9CE5A","creator":"HT4N2R","caps":["me","av","rt"],"rt":"a60a1d5c",...}
POST /v2/grp/K7QM-3WXD/route-get  Bearer <another member>   {}
-> 200 {"rt":"a60a1d5c","name":"Costa y Carmel","len":3476,"line":"}vr{FutdLaNag@oZ{h@gm@kp@wj@gw@","stops":[...as sent...],"proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <not the creator>  {...}   -> 403 {"error":"not_creator","proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <creator> (12 s later)     -> 429 {"error":"slow_down","retryMs":18000,"proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <creator> (stops out of order) -> 400 {"error":"bad_route","why":"along","index":2,"proto":1}
POST /v2/grp/K7QM-3WXD/route-clear Bearer <creator> {}              -> 200 {"rt":null,"proto":1}
```
The line decodes to the five points (41.38879, 2.15899), (41.39120, 2.16540), (41.39560, 2.17210), (41.40300, 2.18000), (41.41000, 2.18900).

### Open questions (with my recommendation)
1. **`len` in the body.** Not in the owner's field list. Without it the server can only check `along` against a tolerance and receivers cannot scale `along` onto the simplified line.
   Recommendation: keep `len` (one integer).
2. **Stop name limit 40 visible characters and 120 bytes** (display names keep 12). Recommendation: 40, so "Mirador del Carmel" fits; confirm with real GPX names.
3. **Route by fetch, not inside `/pos`.** Recommendation: fetch (keeps `/pos` small); the cost is one extra round trip when a member joins or the creator changes the route.
4. **Rate: 30 s and 20 revisions per group.** A creator who drags points in an editor would hit it; the app should send only when he confirms. Recommendation: keep; raise the ceiling only if testing shows it hurts.
5. **Server accepts `off` up to 2,000 though the apps send at most 500.** Recommendation: keep the wider bound so a future app rule change needs no server change.
6. **Server does not verify the id hash.** Recommendation: shape and uniqueness only; two apps with different hashes would otherwise reject each other's routes. A shared reference test (the two fixtures) is the real guard.
7. **Name cleaning on the server removes `& < > " ' \` and backslash** (the display-name rule): a GPX name "Bar & Co" becomes "Bar Co". The app must clean before hashing. Recommendation: accept; say so in the apps' import code.
8. **One route per group, no history, no alternatives.** Recommendation: keep it simple; a second route would replace the first.
9. **A route set by a creator who then leaves stays for the new creator.** Recommendation: yes (decided); the UI of the new creator should say who it was set by only if needed (the server does not store that).
10. **No per-rider progress on the server.** Recommendation: compute locally from the positions already shared; no extra field.
11. **`rt` revision equals the SHA-256 of the stored JSON, so number formatting must match JavaScript's.** Recommendation: apps do not recompute it, they only compare strings returned by the server.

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
