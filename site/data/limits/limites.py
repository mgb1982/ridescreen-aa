"""SPDX-License-Identifier: AGPL-3.0-or-later

Speed limits for RideScreen: the driveable roads with a limit, from an OpenStreetMap extract, cut in cells.

  venv/Scripts/python.exe limites.py cataluna-261214.osm.pbf salida

Writes salida/index.json and salida/<row>_<col>.json (row = floor(lat/0.05), col = floor(lon/0.05)). A road that
crosses several cells is in each of them, whole. Data (c) OpenStreetMap contributors, ODbL 1.0.
"""
import sys, os, json, math, osmium, time
CELL = 0.05
ROADS = {"motorway", "trunk", "primary", "secondary", "tertiary", "unclassified", "residential", "living_street",
         "motorway_link", "trunk_link", "primary_link", "secondary_link", "tertiary_link"}
KEYS = ["maxspeed", "maxspeed:forward", "maxspeed:backward"]
TOL = 3.0


def simplify(pts):
    if len(pts) < 3: return pts
    k = math.cos(math.radians(pts[0][0])) * 111320.0
    xy = [(p[1] * k, p[0] * 111320.0) for p in pts]
    keep = [False] * len(pts); keep[0] = keep[-1] = True
    st = [(0, len(pts) - 1)]
    while st:
        a, b = st.pop(); ax, ay = xy[a]; bx, by = xy[b]; dx, dy = bx - ax, by - ay; l2 = dx * dx + dy * dy
        m, mi = -1.0, -1
        for i in range(a + 1, b):
            px, py = xy[i][0] - ax, xy[i][1] - ay
            t = 0.0 if l2 == 0 else max(0.0, min(1.0, (px * dx + py * dy) / l2))
            d = math.hypot(px - t * dx, py - t * dy)
            if d > m: m, mi = d, i
        if m > TOL: keep[mi] = True; st += [(a, mi), (mi, b)]
    return [p for p, q in zip(pts, keep) if q]


def encode(pts):
    out = []; la = lo = 0
    for p in pts:
        a, o = round(p[0] * 1e5), round(p[1] * 1e5)
        for v in (a - la, o - lo):
            v = ~(v << 1) if v < 0 else v << 1
            while v >= 0x20: out.append(chr((0x20 | (v & 0x1f)) + 63)); v >>= 5
            out.append(chr(v + 63))
        la, lo = a, o
    return "".join(out)


def main(src, dst):
    os.makedirs(dst, exist_ok=True); t0 = time.time(); cells = {}; n = 0; bad = 0
    with osmium.io.Reader(src) as r: stamp = r.header().get("osmosis_replication_timestamp") or ""
    fp = osmium.FileProcessor(src, osmium.osm.WAY | osmium.osm.NODE).with_locations().with_filter(osmium.filter.KeyFilter("highway"))
    for w in fp:
        if not w.is_way(): continue
        tags = w.tags
        if tags.get("highway") not in ROADS or not any(k in tags for k in KEYS): continue
        pts = [(nd.lat, nd.lon) for nd in w.nodes if nd.location.valid()]
        if len(pts) < 2: bad += 1; continue
        pts = simplify(pts); n += 1
        row = [w.id, tags["highway"]] + [tags.get(k) for k in KEYS] + [tags.get("oneway"), tags.get("junction"), encode(pts)]
        s = min(p[0] for p in pts); nn = max(p[0] for p in pts); we = min(p[1] for p in pts); e = max(p[1] for p in pts)
        for i in range(math.floor(s / CELL), math.floor(nn / CELL) + 1):
            for j in range(math.floor(we / CELL), math.floor(e / CELL) + 1): cells.setdefault((i, j), []).append(row)
    tot = 0; big = 0
    for (i, j), rows in cells.items():
        rows.sort(key=lambda r: r[0])
        s = '{"format":1,"ways":[\n' + ",\n".join(json.dumps(r, ensure_ascii=False, separators=(",", ":")) for r in rows) + "\n]}\n"
        b = s.encode(); tot += len(b); big = max(big, len(b))
        open(os.path.join(dst, f"{i}_{j}.json"), "wb").write(b)
    idx = {"format": 1, "cell": CELL, "updated": stamp, "ways": n,
           "attribution": "© OpenStreetMap contributors", "license": "Open Database License (ODbL) 1.0 - https://opendatacommons.org/licenses/odbl/1-0/",
           "cells": sorted(f"{i}_{j}" for i, j in cells)}
    open(os.path.join(dst, "index.json"), "wb").write((json.dumps(idx, ensure_ascii=False, separators=(",", ":")) + "\n").encode())
    print(f"{n} vias, {bad} sin geometria, {len(cells)} celdas, {tot/1e6:.1f} MB, la mayor {big/1e3:.0f} KB, {time.time()-t0:.0f} s, datos de {stamp}")


main(sys.argv[1], sys.argv[2])
