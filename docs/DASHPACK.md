# Dash packs (`.rsdash`): dashboards as files

A dash pack is a dashboard design in a file. Riders import it without updating the app (Home ▸ dashboard ▸ Style ▸
*Import…*, or open/share the file from WhatsApp, Telegram or Files) and pass it on with *Share*.
**Data only, never code**: the app draws every pack with its own engine (`DashPackRenderer`), so a pack can't do
anything a dashboard can't. The reader is `DashPack.kt`; anything it doesn't know makes the whole pack invalid,
with a short reason.

**Making one**: the editor (`app/src/main/assets/editor/`) opens from Style ▸ *Create…* / *Edit* in the app
(offline, saves straight into the rider's list) and is the same page published at ridescreen.app/editor
(`scripts/editor_to_site.sh` copies it into `site/`), which downloads the `.rsdash`. It draws with `render.js`, the
JavaScript twin of `DashPackRenderer.kt`: a change to one goes to the other. The official packs are built from
`dashpacks/<id>/pack.py` with `python3 -I dashpacks/build.py <id>` (see `dashpacks/`).

## The file

A zip with:

- `dash.json`: the manifest (below), at most 512 KB.
- Pictures: `png`, `webp` or `jpg`, names `a-z 0-9 _ -`, optionally one folder deep (`bulbs/red.png`), each at most
  2048×2048 px and 6 MB. At most 128 files, 16 MB zipped and 32 MB unzipped. Nothing else (no folders above the
  pack, no other file types; `__MACOSX/` and `.DS_Store` are skipped).

## Design space

Everything is placed in **800×416 units** (the size of the built-in designs). The app scales the design uniformly
into the bike's canvas and centres it; on a wider or taller dash the sides continue the pack's first picture if it
covers the whole space. Draw pictures at 2× (1600×832) for sharp results.

The bike's dash lays its own strip over the bottom of the frame: keep anything readable **above y = 326**, and right
of x = 676 above y = 284.

### Portrait dashes

On a dash at least 1.15 times as tall as it is wide, a pack can bring its own layout (Android 3.2 or later):

```json
"portrait": {"night": {"layers": [ ... ]}, "day": {"layers": [ ... ]}}
```

- It is placed in **400×508 units**, scaled uniformly by `min(width / 400, height / 508)` and centred.
- Dashes differ a little in shape, so a background should go on past the edges: from x = -14 to 414 and from y = -75 to 583.
- The app's own notices come out at the top: keep anything readable **below y = 26**. Nothing is covered at the bottom.
- `night` is required inside it and `day` is optional; `group_list` is not allowed. Everything else is as in the rest of
  the file, and any mistake refuses the whole pack.
- It doesn't raise `format`: older apps ignore the block and show the landscape design whole, in the middle, which is also
  what every app does with a pack that has no `portrait`.

## Manifest

```json
{
  "format": 1,
  "id": "vice-neon",
  "name": "Vice Neon",
  "names": {"es": "Vice Neon", "ca": "Vice Neon"},
  "author": "RideScreen",
  "version": 1,
  "available": {"from": "12-01", "until": "01-06"},
  "night": {"layers": [ ... ]},
  "day":   {"layers": [ ... ]}
}
```

| Field | |
|---|---|
| `format` | `1`, or `2` when the design uses the group list or a `group_*` reading (Android 3.0 or later; older versions refuse it), or `3` when it uses the bike's own readings (Android 3.2 or later). The editor sets it by itself. |
| `id` | `a-z 0-9 -`, up to 40. Importing a pack with the same id replaces it. |
| `name`, `names` | Up to 40 characters; `names` by language code. |
| `author`, `version` | Shown in the list; `version` is a whole number. |
| `available` | Optional, `MM-DD` both included; wraps over New Year. Outside it the pack can't be chosen and the bike shows the built-in design. |
| `night` | Required. `day` is optional (night is used by day too). |
| `portrait` | Optional: the layout for portrait dashes (see above). |

Layers are drawn in order (first = bottom), at most 200 per variant. Colours are `#RRGGBB` or `#AARRGGBB`. Angles as
on Android: 0° = east (right), clockwise. A layer without a reading is drawn once and cached; layers with `bind`
are redrawn every frame, so keep the heavy art in pictures.

### Readings (`bind`)

`speed` (km/h), `rpm`, `coolant` (°C), `throttle` (%), `volt`, `load` (%), `intake` (°C), `baro` (kPa),
`absolute_load`, `relative_throttle`, `clock` (shows as HH:mm), `trip_km`, `avg_kmh`, `max_kmh`, `phone_battery` (%),
`altitude` (m), `heading` (°), `outside` (°C), `next_turn_m`.

With `"format": 2`, from a group ride: `group_count` (riders, you included), `group_last_km`, `group_first_km` (to the
rider furthest behind and furthest ahead), `group_stop_km` (to the next common stop). Missing without a group.

With `"format": 3`, what the bike says of itself through an OBD adapter: `tyre_front_bar`, `tyre_rear_bar`,
`tyre_front_c`, `tyre_rear_c`, `odo_km`, `bike_trip_km`, `fuel_pct`, `range_km`, `service_km`, `engine_min`, `engine_hours`,
`live_l100`, `ride_l100`, `avg_l100`, `wheel_a`, `wheel_b` (km/h), `bike_coolant_c`, `bike_engine_c`, `bike_module_c`,
`bike_volt`, `bike_map_kpa`. Checked on the Zontes 125X; other bikes may give some of them or none, and those show as
missing. The app always shows them in these units.

Without OBD most engine readings are missing: text shows `missing` (default `—`), gauges and lamps stay unlit.

### Layer types

**image**: `src`, `x`, `y`, `w`, `h`, `alpha` (0–1).

**text**: fixed `text`, or a reading: `bind`, `decimals` (0–3), `div` (e.g. 1000 for rpm), `unit`, `unitSize`
(smaller unit after the value), `missing`. Then `x`, `y` (baseline), `size`, `font`, `align` (`left`, `center`,
`right`), `color` and/or `gradient` (colours top to baseline) with optional `stops` (0–1), `stroke`
`{color, width}`, `glow` `{color, radius}`, `skew` (-1–1, italic look ≈ -0.22), `spacing` (em), `maxWidth`
(shrinks to fit), `alpha`, `rot` + `rx`, `ry` (turn round a point).
Fonts: `archivo-black`, `archivo-extrabold`, `archivo-semibold`, `archivo-medium`, `archivo-regular`, `barlow-bold`,
`barlow-bold-italic`, `barlow-semibold-italic`, `barlow-medium`.
From Android version 3.1 (same ids as the iPhone app and the web editor; older versions refuse the pack with
"unknown font"):
- Display / digital: `dseg7-classic-bold`, `dseg7-classic-bold-italic`, `dseg14-classic-bold`, `doto-black`, `vt323`,
  `press-start-2p`, `share-tech-mono`.
- Handwritten: `caveat-bold`, `cabin-sketch-bold`, `permanent-marker`, `pacifico`.
- Signs / sport: `bebas-neue`, `oswald-bold`, `big-shoulders-stencil-black`, `orbitron-black`, `russo-one`, `bangers`.
- Print: `playfair-display-black`, `abril-fatface`, `cinzel-bold`, `eb-garamond-bold`, `courier-prime-bold`,
  `special-elite`, `limelight`, `rye`, `unifrakturmaguntia`.

Characters a font does not have (Greek, Cyrillic, Thai...) are drawn in Archivo ExtraBold. The DSEG fonts only have
digits, a few letters and symbols.

**arc**: `bind`, `min`, `max`, `cx`, `cy`, `r`, `width`, `start`, `sweep`, `color` or `colors` (spread along the
whole sweep), `track` (static colour of the unlit part), `cap` (`round`/`butt`), `glow`, `core` `{color, width}`
(thin bright line on top), `dot` `{color, r, glow}` (at the tip).

**bar**: `bind`, `min`, `max`, `x`, `y`, `w`, `h`, `dir` (`right`/`up`), a `color` (with `radius`, `glow`) or a
picture `src` revealed as the value grows, `steps` (0 = smooth, 20 = twenty segments), `track`, `rot` + `rx`, `ry`.

**needle**: `bind`, `min`, `max`, `cx`, `cy`, `start`, `sweep`; either a picture `src`, `w`, `h` pointing east with
its pivot at `pivotX`, `pivotY`, or a line `length`, `tail`, `width`, `color`, `glow`.

**lamps**: `bind`, `min`, `max`, `items` (1–64) of `{x, y, w, h, rot, on, off}`: `off` pictures are static, the
first N `on` pictures light up (N = share of the value). Bulbs, shift lights, LED rows.

**ticks**: the numbers and marks of a dial that follow the bike's scale: `scale` (`speed`/`rpm`), `cx`, `cy`, `r`
(where the numbers sit), `start`, `sweep`, `size`, `font`, `color`, `glow`, `div` (1000 for rpm), `every` (0 = a
round step giving at most 7 numbers), `tick` `{r1, r2, width, color}` at each number, `minor` (same) `minorPer` times
between two numbers.

**screen** (app 2.6.1 or later; older versions refuse the pack): `x`, `y`, `w`, `h` (at least 60 each way), `fit`
(`contain`, the default: the whole picture fitted like in the built-in window design, or `cover`: the rectangle is
filled and the picture cut where it does not fit), `color` (what shows while there is no picture and in the bars of a
fitted one; black by default). The app lays the projected screen (Android Auto: the map) over this rectangle, on top
of everything else of the pack inside it, and touches there go to Android Auto. At most one per variant; it is a plain
rectangle (no rounded corners, nothing of the pack over it), and the rider's bottom crop for the window applies. Keep
it above the dash's own strip, and big enough to read: a small one is better with `cover`.

**group_list** (`"format": 2`): the riders of the group, a row each. `x`, `y`, `w` (at least 160), `h`, `rows` (1–8, each
at least 24 high), `gap` (4), `font` (nickname), `numFont` (distance), `color`, `numColor`, `aheadColor`, `behindColor`,
`dim` (state marks and the "+N" circle), and three optional pictures as `{"src": …}`: `row` behind a taken row,
`rowEmpty` behind a free one, `empty` over the whole rectangle when there is no group. At most one per variant.

**Following the bike's scale**: `arc`, `bar`, `needle` and `lamps` take `"scale": "speed"` or `"rpm"`; their top is
then the rider's setting (Settings ▸ Dashboard: 120–240 km/h, 10,000–14,000 rpm) and `max` is only a preview value.
Draw the dial's numbers as a `ticks` layer, not in the picture, so they match.

## Checking a pack

The import refuses a pack with a reason ("layer 3 (text): unknown font …"). To see exactly what the app draws, the
official packs are rendered through the real renderer with a local Robolectric test before release; screenshots
from a browser are only a guide.
