# Speed limits by cells (RideScreen)

The driveable roads that have a speed limit in OpenStreetMap, cut in cells of 0.05 degrees, for the limit sign of the
Android and iPhone apps. The public Overpass servers are too unreliable to ride with.

Published at `https://ridescreen.app/data/limits/`. Covered so far: **Spain** (mainland, Balearic and Canary Islands, Ceuta and Melilla: 12,292 cells, 39 MB raw; Geofabrik extracts `spain` and `canary-islands`, merged).

Data © OpenStreetMap contributors, ODbL 1.0 (https://www.openstreetmap.org/copyright). These files are a **derived
database** of OpenStreetMap data, made available under the ODbL. Extract: Geofabrik (https://download.geofabrik.de/).

## Format (`format` = 1)

- `index.json`: `cell` (degrees), `updated` (date of the data), `cells` (names of the files there are).
- `<row>_<col>.json`, with row = floor(lat / cell) and col = floor(lon / cell): `ways`, one road per line:
  `[id, highway, maxspeed, maxspeed:forward, maxspeed:backward, oneway, junction, line]`, the tags as in OpenStreetMap
  (`null` when missing) and the line as an encoded polyline (1e5), simplified to 3 m. A road that crosses several cells
  is in each of them, whole.

## Making them again

`python limites.py <extract>.osm.pbf <folder>` (needs `osmium`). Deterministic for the same extract.
