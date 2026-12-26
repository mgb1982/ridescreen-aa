Speed-camera catalogues for the RideScreen iOS app, one file per country (ISO code), in the shape of an Overpass
answer. Built from OpenStreetMap with `scripts/camera_catalog.py` of the iOS repository.
Data (c) OpenStreetMap contributors, ODbL 1.0 — https://www.openstreetmap.org/copyright
Never add FR, DE or CH: camera warnings are restricted there.

## Once a month

From the iOS repository (one query per country to the public OpenStreetMap server; nothing else is downloaded):

    py -3 -I -X utf8 scripts/camera_catalog.py --refresh SITE/data/cameras OUT_DIR ES PT AD

It keeps the line (`paths`) of every average-speed section that has not moved, says what is new, gone or changed, and
writes nothing when too many cameras are missing: look into it first (the history of the missing nodes says who removed
them and why), then add `--accept-loss`. New sections come without a line, which the apps accept; the same command the
same day with `--pbf CC=FILE` works them out. Then copy `ES.json`, `PT.json` and `AD.json` here.

## `paths`: the line of each average-speed section

Every `type=enforcement` relation with `enforcement=average_speed` may carry an extra key:

    "paths": ["<polyline>", null, ...]

* One entry per section the apps derive from the relation, in this order. With `from` and `to` members: one entry per
  `from` member, in the order of `members`, going to the `to` farthest from that `from` (haversine). Without `from`/`to`
  and with at least two `device` members: a single entry for the pair of devices farthest apart, first to second in
  `members` order. The index is always the index of the `from`; a pair of 200 m or less (which the apps skip) is `null`.
  A relation with no section has `"paths": []`.
* Each entry is a Google encoded polyline at precision 1e5 (each coordinate is rounded with `floor(v * 1e5 + 0.5)` first,
  then the differences of the rounded integers are encoded), from the section's start to its end in the riding
  direction, simplified with Douglas-Peucker at 10 m, at most 2,000 points, first and last point within 100 m of the
  section's start and end. `null` when no line is kept.
* Readers that ignore unknown keys see exactly the same data as before.

How the line is computed (OpenStreetMap ways only, no routing engine, no Overpass): a Geofabrik extract is read offline
(Spain and Portugal 2026-12-10 21:21 UTC, Canary Islands 2026-12-11 21:21 UTC); the drivable ways (motorway, trunk,
primary, secondary, tertiary, unclassified, residential and their `_link`s) in a box around each section (ends padded by
400 m, proportionally less for long sections) form a directed graph that respects `oneway` (`yes/true/1`, `-1/reverse`,
implied for motorways, motorway links and roundabouts, so separate carriageways are never used backwards). The ends are
snapped to the graph (the relation's own node if it lies on a way, else the nearest way within 60 m) and the shortest path
by length is taken, using only the start's road class or higher (plus links), one class lower if nothing is found, and
residential only when the start is residential. The line is kept only if its length is between 0.98 and
1.5 times the straight distance (+ 500 m). Sections longer than 40 km straight get no line.

Regenerate (standard-library Python, from the iOS repository; the published JSON is kept as is and only `paths` is added;
BASE_DIR holds `base-ES.json`, `base-PT.json`):

    curl -L --fail -C - -O https://download.geofabrik.de/europe/spain-latest.osm.pbf
    curl -L --fail -C - -O https://download.geofabrik.de/europe/portugal-latest.osm.pbf
    curl -L --fail -C - -O https://download.geofabrik.de/africa/canary-islands-latest.osm.pbf
    py -3 -I -X utf8 scripts/camera_catalog.py --add-paths BASE_DIR OUT_DIR --pbf ES=spain-latest.osm.pbf \
        --pbf ES=canary-islands-latest.osm.pbf --pbf PT=portugal-latest.osm.pbf ES PT
    py -3 -I -X utf8 scripts/camera_catalog.py --self-test
