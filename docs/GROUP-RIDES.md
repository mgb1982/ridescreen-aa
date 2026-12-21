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
- `limits`: `{riders:40, maxHours:12, codeLength:8, nameChars:12, posMinGapMs:3000, stoppedAfterMs:60000, lostAfterMs:45000}`.
- Errors: `429 rate_limited` (too many groups from this client), `429 busy` (global cap per hour; retry later).

### `POST /v2/grp/<code>/join`  body `{display}`
`200 {riderId, token, expiresAt, creator}` (`creator`: id of the group's current creator). `404 unknown_group` (unknown, ended or expired: the same answer),
`409 full` (40 riders at the moment, or 200 joins in the life of this group: join/leave loops are cut off),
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
        "limits":{"riders":40,"maxHours":12,"codeLength":8,"nameChars":12,"posMinGapMs":3000,"stoppedAfterMs":60000,"lostAfterMs":45000},"proto":1}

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
  at most **200 changes per group** in its life, then `429 profile_limit` (no `retryMs`: keep what you have, stop sending changes).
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
5. Cost to keep in mind: 40 riders changing photos at once means up to 1,560 `/av` calls; apps do not poll `/av`.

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

## Shared route (capability `rt`; deployed on the test Worker only, not in production)

**Status: agreed by the owner and both app developers and implemented in the code of this branch; deployed on the test Worker only, not in production** (a server that does not announce `"rt"` in `caps` does not have these routes, and apps must not call them). The rules in the first
list were decided by the owner and the two app developers; the rest are server-side details, with the reason. Like the
photo (whose capabilities `me` and `av` are already announced in production), it is additive: the protocol number stays `1`.

### Rules (decided)
1. The creator's app draws a route; **every app follows it exactly as drawn and never recalculates it**.
2. **Only the creator** of the group sets, replaces or removes it (`403 not_creator` for anyone else). "Creator" is the one in
   `/pos` -> `creator`, with the same hand-over as today (leave, rejoin of an empty group). **The route stays when the creator
   leaves**; the new creator may replace or remove it.
3. The line travels as a **Google encoded polyline, precision 1e5**, in a JSON string, made by the creator's app after Douglas-Peucker
   simplification with a **20 m** tolerance. Receivers draw exactly that line.
4. **Stops travel already computed** and receivers use them as they arrive (no re-projection, no re-capping, no new ids). The apps send
   every stop they show, i.e. those with `off` up to **2,000 m**; "on route" (`off` 500 m or less) is only a display matter for the apps.
   Sorted by `along` (ties in the creator's file order), at most **200**; the server rejects more.
5. **The server never rewrites a name.** A stop name and the route name must already be in the common clean form below, otherwise
   `400 bad_route`. The apps apply the same form before computing the stop id, also outside groups.
6. Announced like the photo: `"rt"` in `caps`, and a top-level `rt` in every `/pos` answer (`null` or an 8-hex revision). An app calls the
   route endpoints only after it has seen `"rt"` in `caps`, and fetches the route **once per revision**.

### The common clean form of a name (stops and route)
Applied in this order, to code points (never splitting a surrogate pair):
- (a) every character of this **closed list** (the Unicode `White_Space` property) becomes a space (U+0020): U+0009 to U+000D, U+0020, U+0085, U+00A0, U+1680, U+2000 to U+200A,
  U+2028, U+2029, U+202F, U+205F, U+3000. The list is spelled out because each language's own "is white space" differs (Python also counts U+001C to U+001F; Swift, Kotlin and JavaScript
  disagree among themselves and on U+0085): **do not use a library's whitespace test**, compare against this list;
- (b) every character of general category **Cc** or **Cf** is removed, **except U+200C and U+200D** (they are needed in Persian and in emoji sequences); this includes the Cc characters U+001C to U+001F, which are not in the list of (a);
- (c) runs of spaces collapse to one space and the result is trimmed;
- (d) at most **40 Unicode code points**; after cutting, any trailing space, U+200C or U+200D is removed (repeat until none is left).

`& < > " '` and backslash are **allowed** (they are escaped in JSON as usual). Truncation counts **code points on purpose**: the tables of grapheme clusters
differ between platforms and OS versions, code points do not. **How the server checks a name:** it applies (a) to (d) to the string it received and answers `400 bad_route` if the result differs from what was sent: more than 40 code points ->
`why: "name_long"`; any other difference, or text with an unpaired surrogate -> `why: "name"`. So the server code needs exactly the list of (a) and the categories of (b) (the server tests Cc and Cf with the Unicode property tables of its runtime, so a character assigned to Cf only in a very recent Unicode version could differ between platforms; the apps' fixtures catch the common ones); JavaScript's `\s` and
`String.prototype.trim` use a different set (they include U+FEFF, which is Cf and must be removed) and **must not be used for this**. A name may be empty (a stop with no name; for the route, empty means no name). The route name has the same rule and the same limit of 40 code points.

### Data model (the stored and transmitted route)
```
{ "name": string|null, "len": int, "line": string, "m": string, "stops": [ {id, n, lat, lon, along, off}, ... ] }
```
1. `name`: optional route name (clean form, at most 40 code points), `null` or absent for none.
2. `line`: Google encoded polyline, 2 to 6,000 points, at most 40,000 characters.
3. `m`: **cumulative distance along the full-resolution track at each vertex of `line`**, whole metres, encoded like the polyline (zigzag signed varints of the **differences**,
   5-bit chunks plus 63): one value per point, **the first value is 0**. At most 24,000 characters.
4. `len`: whole metres, 1 to 3,000,000; **equal to the last value of `m`**.
5. `stops`: list of at most 200 objects, see 6 to 11.
6. `id`: 8 lowercase hex characters, with an optional suffix `-2` to `-999` only for a true hash collision.
7. `n`: the stop name in clean form (may be empty).
8. `lat`, `lon`: **signed integers, degrees x 1e5** (`4139130` is 41.39130), |lat| up to 9,000,000 and |lon| up to 18,000,000. No rounding question exists on the wire.
9. `along`: integer metres along the full-resolution track, in the same scale as `m`, 0 to `len`.
10. `off`: integer metres from the track, 0 to 2,000.

- **Stop id**: FNV-1a 32-bit (offset basis `0x811C9DC5`, prime `0x01000193`) over the UTF-8 of `<clean name>|<lat>|<lon>` where lat and lon are the **same integers** printed with
  exactly 5 decimals: sign `-` only if negative, integer part `abs(v) div 100000`, a point, then `abs(v) mod 100000` padded with zeros to 5 digits (so `-0.00000` cannot occur); the id is the hash as
  8 lowercase hex digits. A second stop with the same hash gets `-2`, a third `-3`. **The server checks only the shape**
  (`^[0-9a-f]{8}(-[2-9]|-[1-9][0-9]{1,2})?$`) and uniqueness, never the hash.
- **Why `m` and not one scale factor.** The simplification shortens curvy stretches and leaves straight ones alone, so `len / (length of the line)` is wrong in the middle of a route. Example: 150 km of
  motorway followed by 150 km of mountain road; the mountain part simplifies to 142.5 km, the motorway stays 150 km. Full track 300 km, simplified line 292.5 km, factor 1.0256.
  A rider at the junction (150 km on the line) would be placed at 153.85 km: **almost 4 km of error**, while his true place is 150 km. With `m`, a receiver projects the rider on segment `i` of the line and
  gets `along = m[i] + t * (m[i+1] - m[i])` (`t` from 0 to 1 on that segment): exact at every vertex, and in the same scale as the stops' `along`.

### Endpoints (all `POST`, Bearer, JSON, same errors and limiter rules as `/pos`)
| route | who | body | answer |
|---|---|---|---|
| `/v2/grp/<code>/route` | creator | the route (data model above) | `200 {rt, points, stops}` |
| `/v2/grp/<code>/route-clear` | creator | `{}` | `200 {rt: null}` |
| `/v2/grp/<code>/route-get` | any member | `{}` | `200 {rt, name, len, line, m, stops}`; no route: `200` with `rt`, `name`, `len`, `line`, `m` all `null` and `stops: []` |

(Path names are single segments so the existing router works unchanged.) The route is always sent whole: the server keeps one route per group and never merges.

Status codes and the client action:
- `200` done. After `route`, store the route in your cache under the returned `rt` (the server computes it; nobody else recomputes it).
- `400 bad_route {why, index?}`: nothing changed; a bug in the app. `why` is one of `line` (not decodable, not canonical, fewer than 2 or more than 6,000 points, a point out of range,
  over 40,000 characters), `m` (not decodable or not canonical, wrong count, first value not 0, decreasing, over 24,000 characters, last value different from `len`, a step too short for its segment: `step + 3 < 0.95 x` the great-circle length of the segment),
  `len`, `stops` (not a list, more than 200, bad item), `id` (shape or duplicate), `name` (not in clean form), `name_long` (over 40 code points), `lat`/`lon` (not integers, out of range),
  `along` (decreasing, or above `len`), `off`; `index` is the stop number when it applies. Show a generic error, do not loop.
- `401 bad_token`, `404 unknown_group`, `410 ended`, `429 too_many_attempts`: exactly as for `/pos`. `403 not_creator`: refresh `creator` from `/pos`, hide the editor.
- `413 too_large`: the body is over **112 KiB** (114,688 bytes): simplify harder or send fewer stops.
- `429 slow_down {retryMs}`: one change (set or clear) per group every **30 s**; wait and send the latest version once.
  `429 route_limit`: at most **20 changes per group** in its life (set and clear both count); keep the route you have.
- The same route again changes nothing, writes nothing and does not use the 30 s slot; it answers `200` with the same `rt` (also inside the 30 s window and after the ceiling of 20 changes).
- `stops` may be absent (no stops); `name` may be absent, `null` or `""` (no name).
- `route-clear` with no route: `200 {rt:null}`, writes nothing. `route-get` never answers 404 for "no route". `426`, `5xx`, network errors: as everywhere.

### Validation (server)
- `line`: strict decoding (characters 63 to 126, complete values, even count), 2 to 6,000 points inside lat +-90 / lon +-180, re-encoding gives the same string (canonical).
- `m`: decodes to exactly as many values as points; first value 0; non-decreasing; last value = `len`; every step satisfies **`step + 3 >= 0.95 x` the great-circle length** (haversine, radius 6,371,000 m) of
  its segment (the full track between two kept vertices cannot be shorter than the chord; the 5 % is slack for rounding).
- `stops`: each field of the right type and range; `along` non-decreasing in list order and not above `len`; ids well-formed and unique; names in clean form (above).
- **Only the fields named above are read and stored**; anything else in the body is dropped. The body is read in chunks and capped at 112 KiB **for `route` only** (2,048 bytes elsewhere, 8,512 for `/me`) before any parsing.

### Revision
`rt` is 8 hex characters that the **server** derives from the stored route (the first 8 hex of a SHA-256 of it). It changes when the stored route changes and not otherwise. Apps compare it
as a string and never compute it.

### Storage, deletion, cost
- One key `r` in the group's Durable Object storage holds the stored route (at most about 105 KB, see below); `meta` carries the current revision, the time of the last change and the change counter.
  The value limit for SQLite-backed objects is 8 MB for key and value together (https://developers.cloudflare.com/durable-objects/platform/limits/), so size is not a constraint.
- **Rows written per change: 2** (`r` and `meta`; a clear is a delete of `r` plus `meta`). At most 20 changes: 40 rows per group, against the 100,000 per day of the free plan
  (https://developers.cloudflare.com/durable-objects/platform/pricing/).
- Deleted with everything else when the group is wiped (creator ends it + 2 minutes, last member leaves + 10 minutes, 12 hours at most: `deleteAll`) and by `route-clear`. **Not** deleted when a rider leaves,
  so it survives a hand-over. It survives eviction (stored, like members and photos).
- `/pos` carries only `rt` (about 15 bytes); the route is never in a `/pos` answer, so that answer keeps its size.
- Requests per revision with 12 riders: 1 set (1 Worker + 1 Durable Object request) + 11 fetches (11 + 11) = **12 + 12**; at the ceiling of 20 revisions, 240 + 240 for the whole ride.
  A fetch answer is at most about 105 KB. Nothing is polled: apps fetch only when `rt` changes.
- CPU, measured in the test suite on the largest legitimate route (6,000 points, 200 stops, 59 KB) in Chromium with the mocks, so only indicative: `JSON.parse` 0.2 ms (done in the Worker and again in the group object), validation 7.5 ms (cold),
  SHA-256 0.8 ms. The Worker invocation only reads the body and parses it (well under the 10 ms of the free plan); the validation runs in the group's Durable Object, whose limit is 30 s of CPU per request
  on every plan (https://developers.cloudflare.com/durable-objects/platform/limits/). Real workerd numbers are **not measured**: look at the CPU time of the Worker and of the Durable Object on `route` in the first test deployment.
- Nothing about the route is logged by the server code (names, coordinates, lines). Cloudflare's own request logs hold only the URL (the group code), not the body.

### Size arithmetic (why 112 KiB, 6,000 points, 200 stops)
- `line`: each coordinate delta is `ceil(bits(zigzag(delta)) / 5)` characters. After a 20 m simplification points are 20 m to about 500 m apart: delta at most about 450 units of 1e-5 degree, zigzag 900,
  10 bits, **2 characters per value, 4 per point**: 6,000 points = **24,000 characters** typical; at 3 km spacing 3 characters per value, **36,000**. Cap: **40,000 characters**.
- `m`: one value per point, a delta of 20 to 500 m (zigzag 40 to 1,000, 6 to 10 bits) is **2 characters**, 3 km spacing (zigzag 6,000, 13 bits) is **3 characters**: **12,000 to 18,000 characters** at 6,000 points. Cap: **24,000**.
  The character `\` (code 92) is escaped in JSON (`\\`), about 1 in 64 characters: about 1.6 % more on `line` and `m`.
- Stops (integer coordinates are shorter than decimals): per stop keys and punctuation about 70 bytes + id up to 12 + name + lat up to 8 + lon up to 9 + along up to 7 + off up to 4. A typical name is 20 bytes:
  **about 125 bytes**; a legitimate worst name (40 code points of 3 bytes, such as CJK, 120 bytes): **about 230 bytes**. 200 stops = **25 KB** typical, **46 KB** worst.
- Whole body: typical 24,000 + 15,000 + 25,000 = **about 64 KB**. Legitimate worst: 36,000 + 18,000 + 46,000 + 500 + escapes (about 900) = **about 101 KB**, below **112 KiB = 114,688 bytes**. Only a body of
  200 stops with 40 four-byte characters each (about 54 KB of stops) could pass 112 KiB; it is refused with `413`, and is not a real route. A body of backslashes is refused by the same cap.
- The 64 KiB first suggested would not hold a full route with `m` and long names; 112 KiB does with about 12 % to spare.

### Privacy
A route can reveal where somebody lives or works if it starts or ends there. It is sent only by the creator, only members of the group with a valid token can read it (`route-get` answers anyone else `401`/`404`,
counted by the failed-attempt limiter), it is stored only while the group lives and is deleted with it, and it is never logged. Apps should offer the creator to trim the start and end before sharing.
Consent text to add before a route is shared (Spanish source, for the owner): "La ruta y las paradas que compartas las ven los demás miembros del grupo y se borran cuando termina la salida."
`PRIVACY.md` (Group rides section) would need one bullet saying the same: what is sent (line and stops, no more), who sees it, how long it is kept.

### Compatibility
Old apps ignore `caps` entries they do not know and the `rt` field; nothing they send or read changes; the creator rule, limits, `/pos` fields, the photo capability and the protocol number (`1`) are untouched.
A server without the capability does not list `"rt"`; an app that does not find it hides the feature.

### Informative: how the apps build the stop list from a file (not done by the server)
1. Decide which points are stops: every `wpt`; the named `rtept` unless there are more than 50 named ones.
2. Take every name from the GPX **already decoded as XML** (named, decimal and hexadecimal character references, and CDATA sections), then clean it with the common clean form; drop identical strings (keep the first).
3. Project each on the full-resolution track: local plane per stop (111,320 m per degree of latitude, longitude scaled by the cosine of the stop's latitude); cumulative distances with haversine, radius 6,371,000 m;
   choose the first segment within 30 m of the global minimum distance, then advance while the next segment is strictly closer.
4. Round `along` and `off` to whole metres with `floor(x + 0.5)`; drop stops whose `off` is over 2,000 m.
5. If more than 200 remain: keep the 200 with the smallest `off` (ties: smaller `along`, then file order); sort by `along` (ties: file order); convert lat and lon to integers x 1e5; compute the ids.
   (`off` of 500 m or less means "on route", which the apps use only to draw and to choose what to highlight.)
6. The line and `m` come from the same full-resolution track: simplify (Douglas-Peucker, 20 m), keep the cumulative distance of each surviving vertex as `m`.

Each app is checked against the three common fixtures kept by the developers, `comun-01.gpx`, `comun-02.gpx` and `comun-03.gpx` (awkward names), and their reference outputs (not reproduced here),
and against the shared codec vectors in **`vectores.txt`** next to them: the polyline rounding `floor(v * 1e5 + 0.5)` on each coordinate, then differences between the integers, and the `m` series (whole metres, differences, first value 0).

**Reversing a route (creator only).** The creator who reverses sends the route **already reversed**; the server and the receivers never reverse anything. Order of operations: reverse the track; re-project the stops on the reversed
track with the common rule; apply the same 2,000 m cut, cap of 200 and sort; compute the ids (the id does not depend on `along`, so a stop keeps its id). `along` is always measured on the track **as sent, in its direction**:
it is not `len - along` of the other direction (the projection can pick a different segment on a track that passes the same place twice).

### Informative: what the apps can then compute without the server
Project each rider's position on the line (local plane) and read `along` from `m`: **distance ahead or behind along the route** between riders; the **next common stop** (the first stop with `along` greater than the rearmost
rider's) and each rider's distance to it; **regroup at a stop**. The server computes none of this.
- **Common next stop of the group**: the first stop whose `along` is greater than the `along` of the rider furthest back **among the members with a fresh position** (state neither `lost` nor `left`). Computed by each app from the `/pos` answer.
- **A rider who joins mid-ride**: the stops behind his position count as passed, silently, **for him only** (nothing is sent, nothing changes for the others).

### Informative: agreed app behaviour (both apps)
**Receiving and holding a route**
- `rt` **absent** in a `/pos` answer means an old server or no change: keep what you hold. Only an explicit **`null`** withdraws the held route.
- On receive an app **checks shape and limits again**: count of `m` equals the number of points, first value 0, non-decreasing, last value = `len`; stops with non-decreasing `along` within 0 to `len`; id shape and uniqueness;
  names in clean form. (`m` is **not** re-checked against the chords.) A route that fails is treated as **undecodable**: dropped once and **not requested again until the revision changes**.
- Fetch retries after a failure: **10, 20, 40, 60 s**, or the wait the server asks for (`retryMs`).
- A received route is **offered, never started**, also for a rider who joins mid-ride. "Follow" starts from the nearest point of the line.
- If the route **changes while the rider follows one**: a notice; the app switches only if the rider accepts. Declining keeps the previous route locally and is remembered for that revision; the card keeps offering the newer one.
  The creator gets the same offer for his own new revision.
- When the creator **stops sharing**, receivers lose the card but **keep following what they have**.
- A received route is kept for the life of the group unless the rider saves it. A saved route holds only name, line, `m`, `len` and stops, **with no sender and no group**. It may be shared again exactly as received
  (decoded and re-encoded gives identical text) and cannot be reversed or have its stops edited.

**Sending**
- The creator sees a sentence about who will see the route **before the first share in each group**.
- After `slow_down` there is **no automatic resend**. A resend with the same body is not sent.
- Wire simplification is the creator's choice: 20 m to start, coarser only if the body would not fit. `m` is always the honest value.

**Common next stop (computed by each app)**
- A rider's distance to the line is the distance to the **nearest point of the received line**, on a local plane per rider: 111,320 m per degree of latitude, longitude times the cosine of the rider's latitude. The rider's `along` is
  `m[i] + t * (m[i+1] - m[i])` on the segment `i` of that nearest point (`t` from 0 to 1).
- On an **out-and-back** (the line passes the same place twice) the candidate passes are those whose nearest point is **no more than 30 m farther than the minimum**; the one nearest the rider's **previous `along`** wins, and the first
  one when there is no previous value.
- A rider **counts** when fresh (state not `lost` and not `left`) and **closer than 2,000 m** to the line; he stops counting beyond **2,500 m** (hysteresis, per rider).
- The common next stop is the first stop with `along` greater than that of the **counting rider furthest back**. If nobody counts there is **none**: never fall back to the first stop.

### Worked example
```
POST /v2/grp/K7QM-3WXD/route      Bearer <creator>
{"name":"Costa y Carmel","len":3529,"line":"}vr{FutdLaNag@oZ{h@gm@kp@wj@gw@","m":"?yd@sm@}bAecA",
 "stops":[{"id":"b78e7d0d","n":"Bar Can Pep","lat":4139130,"lon":216600,"along":650,"off":25},
          {"id":"692ce952","n":"Cal Pep & Fills","lat":4139980,"lon":217640,"along":1958,"off":12},
          {"id":"d801ebc6","n":"Gasolinera Nord","lat":4140950,"lon":218850,"along":3459,"off":9}]}
-> 200 {"rt":"d6f8dd83","points":5,"stops":3,"proto":1}

POST /v2/grp/K7QM-3WXD/pos        Bearer <another member>   {}
-> 200 {"members":[...],"you":"P9CE5A","creator":"HT4N2R","caps":["me","av","rt"],"rt":"d6f8dd83",...}
POST /v2/grp/K7QM-3WXD/route-get  Bearer <another member>   {}
-> 200 {"rt":"d6f8dd83","name":"Costa y Carmel","len":3529,"line":"...","m":"...","stops":[...as sent...],"proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <not the creator>  {...}   -> 403 {"error":"not_creator","proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <creator> (12 s later)     -> 429 {"error":"slow_down","retryMs":18000,"proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <creator> (stops out of order) -> 400 {"error":"bad_route","why":"along","index":2,"proto":1}
POST /v2/grp/K7QM-3WXD/route      Bearer <creator> (a stop named " Bar  Can Pep") -> 400 {"error":"bad_route","why":"name","index":0,"proto":1}
POST /v2/grp/K7QM-3WXD/route-clear Bearer <creator> {}              -> 200 {"rt":null,"proto":1}
```
The line decodes to the points (41.38879, 2.15899), (41.39120, 2.16540), (41.39560, 2.17210), (41.40300, 2.18000), (41.41000, 2.18900); `m` decodes to 0, 605, 1351, 2438, 3529 metres (the full track is a little longer than the chords).
The revision `d6f8dd83` is only an illustration of the format: the real value is whatever the server derives.

### Open questions (with my recommendation)
1. **Route by fetch, not inside `/pos`.** Recommendation: fetch (keeps `/pos` small); cost: one extra round trip when a member joins or the creator changes the route.
2. **Rate 30 s and 20 changes per group.** A creator who drags points in an editor would hit it. Recommendation: the app sends only when the creator confirms; keep the numbers and raise the ceiling only if testing shows it hurts.
3. **The server does not verify the id hash.** Recommendation: shape and uniqueness only; the three shared fixtures are the real guard between the two apps.
4. **The check on `m`.** It assumes the full track between two kept vertices is at least the chord, and allows 3 m absolute for rounding. Recommendation: keep; if a real track fails it, relax the 0.95 to 0.9 rather than drop the check.
5. **Caps `m` 24,000 and `line` 40,000 characters, 6,000 points.** The real route length at 20 m simplification is about 6,000 points per 300 km on winding roads. Recommendation: confirm with a long real route (a 400 km GPX) that it fits, else raise the point cap together with the body cap.
6. **Unpaired surrogates in names** are refused with `name`. Recommendation: keep (JSON from the apps never has them).
7. **One route per group, no history, no alternatives.** Recommendation: keep it simple; a second route replaces the first.
8. **A route set by a creator who then leaves stays for the new creator.** Recommendation: yes (decided); the server does not store who set it.
9. **Stops beyond 200 by `off`.** The cap keeps the closest to the track. Recommendation: keep; the app tells the creator that some stops were left out.
10. **CPU in real workerd is not measured** (validation about 7.5 ms cold in Chromium, in the Durable Object, limit 30 s). Recommendation: look at the CPU time of both invocations on the first deployment; nothing to change unless the Worker's share (parse only) approaches 10 ms.

## Quick messages (capability `mq`)

Four calls and one answer, decided on 13 Dec 2026 (`D:\Claude\gpx-prueba-comun\grupos-escalones-comun.md`, step 0): `fuel`, `wait`, `stop`, `help`, and `ok`, which is both an answer and a way to cancel your own call. They act on the group's route. They are not free text.

### `POST /v2/grp/<code>/msg`  Bearer  body `{k}` or `{k:"fuel", lat?, lon?, n?}`

- `k` must be one of the five kinds. An unknown `k` answers `200 {ignored:true}` and changes nothing, so a newer app can talk to an older server.
- Only `fuel` carries a place:
  - `lat`/`lon` are degrees, kept to 5 decimals; send both or neither. Without coverage to search for a station, send `{k:"fuel"}` alone.
  - `n` is the station's name, cleaned with the common clean form (at most 40 code points). Send it only where the data licence allows; it may be left out.
- Answer: `{id, t}`, the message id and the server time.
- Errors:
  - `400 bad_pos`: a bad place.
  - `429 slow_down {retryMs}`: too soon.
  - `401`, `404` and `410` as for `/pos`.
- Rate: one message per rider every 20 s; `help` may be repeated after 10 s.

### Delivery

Every `/pos` answer carries `mq`: the group's live list, oldest first, each item `{id, from, k, t, lat?, lon?, n?}`.

`from` is a member id. An app shows each `id` once; an id already seen is not shown again.

How long an item stays:
- `fuel`: 30 min.
- `help`: 15 min.
- `wait`, `stop`, `ok`: 120 s.

How items replace each other:
- A rider's `ok` removes that rider's own open `help` and `fuel` at once.
- A new `fuel` replaces any earlier one: there is one temporary stop per group.
- At most 60 items are kept; the oldest go first.

Everything lives in the group object's memory, like positions. It is never stored, never logged, and gone with the group. After an eviction the list is empty again; that is acceptable for messages that live 2 minutes.

### What the apps do (agreed)

- The cue for the rider on a `fuel` item:
  - the app projects the place on the route as a temporary stop;
  - the stop ends when the sender arrives (40 m), sends `ok`, or after 30 min.
- On the dash a message is one line, e.g. "Marta: fuel · 6 km", in its own lane, shown at once. Voice goes through the intercom.
- Sending:
  - from the phone, only below 5 km/h;
  - while riding, only with handlebar buttons where they exist;
  - on the watch, from the watch screen.
- An app that does not know `mq` ignores the extra field.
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
  e.g. 4 riders for 2 h = 2,880 posts, so about **34 such rides a day** by requests; a full group (40 riders) for 2 h = 28,800 posts,
  so at most **3 full groups a day** on the Free plan.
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
