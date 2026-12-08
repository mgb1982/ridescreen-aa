# Mountain-pass catalogue (RideScreen)

`passes.json`: the named mountain passes of the world that a **road** goes over, for the "pass passport" of the
Android and iPhone apps (a recorded trip that goes through a pass stamps it). Published at
`https://ridescreen.app/data/passes/passes.json` (same place and conventions as `data/cameras/`).

Data (c) OpenStreetMap contributors, ODbL 1.0. See "Licence" below: this file is a **derived database** under the ODbL.

## Files

| file | what |
|---|---|
| `passes.json` | the catalogue (one file for the whole world, ~600 KB raw, ~245 KB gzip) |
| `passes_catalogue.py` | generator (stdlib only): `fetch` from Overpass, `build` the file. Deterministic for the same raw input |
| `test_passes.py` | checks the published file: `py -3 -I -X utf8 test_passes.py` |
| `README.md` | this |

GitHub Pages compresses JSON on the fly (`Content-Encoding: gzip`), so the phone downloads ~245 KB. Do not
publish a `.gz` next to it (Pages would not send it with the right headers).

## Format (`format` = 1)

UTF-8 JSON, a single object. Header fields first, then `passes`, one pass per line (readable diffs).

```
{"format":1,"version":20261208,"updated":"2026-12-08T00:38:36Z","count":8472,
 "attribution":"© OpenStreetMap contributors",
 "license":"Open Database License (ODbL) 1.0 - https://opendatacommons.org/licenses/odbl/1-0/",
 "copyright":"Data © OpenStreetMap contributors, ODbL 1.0. https://www.openstreetmap.org/copyright. This file is a derived database of OpenStreetMap data, made available under the ODbL.",
 "scale":100000,
 "classes":["track","service","residential","unclassified","tertiary","secondary","primary","trunk","motorway"],
 "surfaces":["unknown","paved","unpaved"],
 "columns":["osm_id","lat_e5","lon_e5","ele_m","class","surface","ref","name","names"],
 "passes":[
[2731591048,-4607086,-7203987,1120,7,1,"7","Portezuelo Ibáñez",null],
[...],
[4353043451,4652862,1045321,2758,5,1,"SS38","Passo dello Stelvio - Stilfser Joch",{"en":"Stelvio Pass","de":"Stilfser Joch"}]
]}
```

| field | meaning |
|---|---|
| `format` | layout version of the file (1). Change only when a reader of format 1 would break |
| `version` | integer `YYYYMMDD` of the OpenStreetMap data the file was built from (oldest answer used). Compare with the stored one |
| `updated` | ISO-8601 UTC time of that OSM data |
| `count` | number of rows in `passes` |
| `attribution`, `license`, `copyright` | licence texts, see below. Show `attribution` in the app |
| `scale` | divisor of the integer coordinates: degrees = value / 100000 (5 decimals, ~1.1 m) |
| `classes` | road classes, **lowest to highest**; a row stores the index. The class is the highest `highway` of the roads through the pass. `track` is only `tracktype=grade1` |
| `surfaces` | `0` unknown, `1` paved, `2` unpaved (OSM `surface` of the road, simplified) |
| `columns` | names of the row columns, in order |

Row = JSON array in this order:

1. `osm_id` integer: OSM **node** id (stable key of a pass; `https://www.openstreetmap.org/node/<id>`). Over 2^32: use 64-bit integers.
2. `lat_e5` integer: latitude x 100000 (e.g. 4652862 = 46.52862).
3. `lon_e5` integer: longitude x 100000.
4. `ele_m` integer metres, or `null` when OSM has none or it is absurd (below -50 or above 6000 m).
5. `class` integer index into `classes`.
6. `surface` integer index into `surfaces`.
7. `ref` string (road reference such as `"D 918"`, `"SS38"`) or `null`.
8. `name` string: OSM `name` (as mapped; often bilingual, e.g. "Passo dello Stelvio - Stilfser Joch").
9. `names` object or `null`: `name:en`, `name:es`, `name:fr`, `name:de`, `name:it` as `{"en":..,"de":..}`, only those that differ from `name`.

**Sort order**: ascending `lat_e5`, then `lon_e5`, then `osm_id`. The app can rely on it for binary search.

## Finding "the passes within 150 m of this track"

1. Load once, keep the rows in memory (8.5 k rows). Latitudes are sorted.
2. Take the track's bounding box and grow it by 150 m: `dLat = 150 / 111320` degrees, `dLon = dLat / cos(lat)` (use the
   box's most poleward latitude). Convert to e5 integers.
3. Binary-search the first row with `lat_e5 >= minLat` and walk forward until `lat_e5 > maxLat`; keep rows with
   `lon_e5` inside the box (handle the antimeridian by two boxes if needed). That is a few dozen rows at most.
4. For each candidate, compute the distance to the track *segments* (project the point on each segment, planar
   approximation around the point is enough) and keep the pass when it is <= 150 m. To make it cheaper, only test
   the segments whose own bounding box (grown by 150 m) contains the pass.
5. A pass is the point on the saddle, which is on the road within a few metres: 150 m tolerates GPS noise.
   Pass the stamp only when the track *crosses* the pass (points before and after it), not when it merely passes close on a
   parallel road, if you want to be strict.

## Updating

`version` grows with each rebuild. The apps should do what they do for the camera catalogue: conditional GET with
`If-None-Match` (GitHub Pages sends an `ETag`; `304` = nothing new, `404` = nothing published), keep the file on disk (iOS: Application
Support; Android: files dir), and re-check at most about once a week. After downloading, check `format == 1` and that
the JSON parses and `count == passes.count`; otherwise keep the file you have. A new `format` number means "update the app".
`osm_id` is stable, so a stamp keeps pointing to its pass across versions; a pass that disappears from a new version
(deleted or retagged in OSM) must keep its stamp in the app (store name and coordinates with the stamp).

## How it is built

`passes_catalogue.py` (stdlib only). Overpass queries, from the pass nodes to their parent ways, never from all roads
(the world is asked in a 4x4 grid of boxes; a box the server refuses is split in four, up to three levels):

```
node["mountain_pass"="yes"](S,W,N,E)->.all;         // every node with the tag (counted in the build report)
node.all["name"]->.p;                                // those with a name
way(bn.p)->.w;  .w out body;                         // the ways they belong to; highways are filtered in Python
```

Rules (in `build`):
* Keep named nodes that belong to a way with `highway` in motorway, trunk, primary, secondary, tertiary, unclassified,
  residential, service, or `track` with `tracktype=grade1`. Paths, footways, bridleways, cycleways, steps,
  pedestrian, via_ferrata, and `*_link` are out (hiking cols).
* Highest road class through the node; `ref` from the highest-class road that has one; `surface` from the highest-class
  road that has a recognised one (else any road, else the node), paved / unpaved / unknown.
* `ele`: parses `2 072`, `2072 m`, `2072.5`, `2.072`, `2072,5`, `6000 ft`; rounded to metres; `null` when missing, not a
  number, below -50 or above 6000 (the pass is kept, only the elevation is dropped).
* Dropped: names with no letter, and generic words ("Pass", "Col", "Puerto", "Gap", "Saddle"...), see `GENERIC`.
* Duplicates: same name (case and accent folded) within 300 m: the one on the higher class stays (then the one with
  elevation, then the lower id).
* The build writes `build-report.json` (counts for the notes below) next to the output; it is not published.

Run: `py -3 -I -X utf8 passes_catalogue.py fetch RAW_DIR` then `... build RAW_DIR OUT_DIR`, copy `OUT_DIR/passes.json` here,
run `test_passes.py`. The public Overpass server is often at capacity: the script tries
`maps.mail.ru/osm/tools/overpass` and `overpass-api.de` in turn (one query at a time, `User-Agent:
ridescreen-passes-catalogue/1.0`, pauses, retries). The build is a pure function of the raw answers.

### Decisions

* `service` and `track` (grade1) are **kept**, with their class in the row so an app can ignore them: 99 and 116 passes, with
  elevations as mountain-like as the other classes (median 1044 m and 877 m, 80 %+ above 500 m), mostly real cols on forest
  or farm roads (e.g. Col de Mela). Only 116 of the 2329 named pass nodes on any `track` are grade1.
  Stamping suggestion: ignore classes `track`, `service` and `residential` unless the user turns them on.
* Passes without `name` are not included (5624 nodes worldwide; 255 of them have some `name:*`/`alt_name`: not used).
* Passes whose nodes are not on any road way are not included, even if a road passes a few metres away.

## Licence

OpenStreetMap data is licensed under the Open Data Commons Open Database License (ODbL) 1.0
(<https://opendatacommons.org/licenses/odbl/1-0/>, summary <https://www.openstreetmap.org/copyright>).
This file is a **derived database** of OpenStreetMap data and is made available under the same licence (ODbL 1.0).
You may use, share and adapt it if you credit "(c) OpenStreetMap contributors", say that the data is available under
the ODbL, and keep derived databases under the ODbL.

What this relies on:
* <https://www.openstreetmap.org/copyright>: "Provide credit to OpenStreetMap by displaying our attribution notice" and
  "Make clear that the data is available under the Open Database License"; "If you are distributing OSM in data form, please name
  and link directly to the license(s)"; "If you alter or build upon our data, you may distribute the result only under the same license."
* <https://osmfoundation.org/wiki/Licence/Attribution_Guidelines>: "Attribution must be to OpenStreetMap" (the form
  "(c) OpenStreetMap contributors" is also acceptable); for databases "You must include attribution to OpenStreetMap and
  either the text of the ODbL or a link to it as part of the database", with the notice "such as a readme file, or within
  the data or metadata"; the credit text should link to openstreetmap.org/copyright.

Done here: attribution, licence name and link, and the derived-database statement are in this README **and** in the file
(`attribution`, `license`, `copyright`). In the apps: show "(c) OpenStreetMap contributors" (linked to
<https://www.openstreetmap.org/copyright>) where the passes are shown, for example in the pass passport screen and the credits / licences screen,
and state that the data is available under the ODbL.
