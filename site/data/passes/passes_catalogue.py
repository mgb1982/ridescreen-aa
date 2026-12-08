#!/usr/bin/env python3
"""Builds the RideScreen mountain-pass catalogue (site/data/passes/passes.json) from OpenStreetMap.

Standard library only. Two steps, so the (slow, polite) download is separate from the (deterministic) build:

    py -3 -I -X utf8 passes_catalogue.py fetch RAW_DIR            # Overpass -> RAW_DIR/box_*.json (resumable)
    py -3 -I -X utf8 passes_catalogue.py build RAW_DIR OUT_DIR    # RAW_DIR -> OUT_DIR/passes.json + build-report.json

`build` is deterministic: same raw files, same bytes out (the "updated"/"version" fields come from the OSM
timestamp in the raw answers, never from the clock). Format and licence: see README.md next to this file.
Data (c) OpenStreetMap contributors, ODbL 1.0.
"""
import gzip
import json
import math
import os
import re
import sys
import time
import unicodedata
import urllib.parse
import urllib.request

OVERPASS = "https://overpass-api.de/api/interpreter"
# Used in turn when the main server is at capacity (it often is). Same software, same OSM data (timestamps differ a bit); tried in this order, alternating on failures.
ENDPOINTS = ["https://maps.mail.ru/osm/tools/overpass/api/interpreter", OVERPASS]
USER_AGENT = "ridescreen-passes-catalogue/1.0"
PAUSE_SECONDS = 8           # between queries (one at a time)

# ----------------------------------------------------------------------------------------------------------------
# Overpass queries
# ----------------------------------------------------------------------------------------------------------------
# The world is split in a 4 x 4 grid so no single answer is huge (the public server refuses or times out on big
# ones). (south, west, north, east). A node on a border can come back twice: the build de-duplicates by node id.
LAT_BANDS = [(-90, 0), (0, 35), (35, 47), (47, 90)]
LON_BANDS = [(-180, -30), (-30, 10), (10, 40), (40, 180)]
BOXES = [(s, w, n, e) for (s, n) in LAT_BANDS for (w, e) in LON_BANDS]

# Start from the pass nodes and go to their parent ways (never from all roads): .all = every node with the tag
# (counted for the report), .p = those with a name, .w = the highways those named nodes belong to.
QUERY = ('[out:json][timeout:200];'
         'node["mountain_pass"="yes"]({s},{w},{n},{e})->.all;'
         'node.all["name"]->.p;'
         'way(bn.p)->.w;'
         '.w out body;')   # highway filtering is done in Python: the same query with ["highway"] made the mirror fail

# An empty .p makes way(bn.p) fail on some servers (504), so the nodes are asked first and the ways only when
# at least one named node exists in the box.
QUERY_NODES = ('[out:json][timeout:200];'
               'node["mountain_pass"="yes"]({s},{w},{n},{e})->.all;'
               '.all out body;')


def box_name(b):
    return "box_%s_%s_%s_%s.json" % tuple(("%d" % v).replace("-", "m") for v in b)


def overpass(query, tries=4):
    """Returns the parsed answer, or None when the servers did not answer after `tries` attempts."""
    body = urllib.parse.urlencode({"data": query}).encode()
    for attempt in range(1, tries + 1):
        try:
            req = urllib.request.Request(ENDPOINTS[(attempt - 1) % len(ENDPOINTS)], data=body,
                                         headers={"User-Agent": USER_AGENT})
            with urllib.request.urlopen(req, timeout=240) as r:
                data = json.loads(r.read())
            remark = data.get("remark", "")
            if "runtime error" in remark.lower() or "out of memory" in remark.lower():
                raise RuntimeError(remark)
            return data
        except Exception as e:  # 429 / 502 / 504 / timeout: wait longer each time and retry
            wait = 10 * attempt
            print("  attempt %d failed (%s); waiting %ds" % (attempt, e, wait), flush=True)
            time.sleep(wait)
    return None


def fetch_box(raw_dir, b, depth=0):
    """Downloads one box; when it keeps failing, splits it in four (up to 2 levels) and tries the parts."""
    path = os.path.join(raw_dir, box_name(b))
    if os.path.exists(path):
        return
    if os.path.exists(path.replace(".json", ".splitting")) or os.path.exists(path.replace(".json", ".split")):
        pass  # already decided to split in a previous run: go on with the parts
    else:
        print("fetching", b, flush=True)
        data = overpass(QUERY_NODES.format(s=b[0], w=b[1], n=b[2], e=b[3]))
        if data is not None and any((el.get("tags") or {}).get("name", "").strip() for el in data["elements"]):
            time.sleep(PAUSE_SECONDS)
            ways = overpass(QUERY.format(s=b[0], w=b[1], n=b[2], e=b[3]))
            data = None if ways is None else dict(data, elements=data["elements"] + ways["elements"])
        if data is not None:
            with open(path + ".tmp", "w", encoding="utf-8") as f:
                json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
            os.replace(path + ".tmp", path)
            print("  %d elements" % len(data.get("elements", [])), flush=True)
            time.sleep(PAUSE_SECONDS)
            return
        if depth >= 3:
            raise SystemExit("Overpass did not answer for %r" % (b,))
        print("  splitting", b, flush=True)
        with open(path.replace(".json", ".splitting"), "w") as f:
            f.write("in progress")
    for q in quarters(b):
        fetch_box(raw_dir, q, depth + 1)
    # a marker so build knows this box was covered by its parts
    with open(path.replace(".json", ".split"), "w") as f:
        f.write("covered by 4 quarter boxes")


def quarters(b):
    s, w, n, e = b
    ms, mw = (s + n) // 2, (w + e) // 2
    return [(s, w, ms, mw), (s, mw, ms, e), (ms, w, n, mw), (ms, mw, n, e)]


def cmd_fetch(raw_dir):
    os.makedirs(raw_dir, exist_ok=True)
    for b in BOXES:
        fetch_box(raw_dir, b)


# ----------------------------------------------------------------------------------------------------------------
# Build
# ----------------------------------------------------------------------------------------------------------------
# Road classes, lowest to highest; the index is what the file stores. "service" and "track" were kept only with
# the stricter rule below (see README, "Decisions").
CLASSES = ["track", "service", "residential", "unclassified", "tertiary", "secondary", "primary", "trunk", "motorway"]
CLASS_INDEX = {c: i for i, c in enumerate(CLASSES)}
SURFACES = ["unknown", "paved", "unpaved"]
LANGS = ("en", "es", "fr", "de", "it")
ELE_MIN, ELE_MAX = -50, 6000
DEDUP_METERS = 300.0

PAVED = {"asphalt", "paved", "concrete", "concrete:plates", "concrete:lanes", "paving_stones", "sett", "cobblestone",
         "cobblestone:flattened", "unhewn_cobblestone", "metal", "chipseal", "bricks", "brick", "tarmac", "bitumen",
         "paving_stones:lanes", "asphalt:lanes", "grass_paver"}
UNPAVED = {"unpaved", "gravel", "fine_gravel", "dirt", "ground", "compacted", "sand", "grass", "mud", "earth",
           "pebblestone", "rock", "stone", "gravel;dirt", "dirt/sand", "clay", "woodchips", "salt", "snow", "ice"}

GENERIC = {"pass", "col", "port", "paso", "passo", "pas", "puerto", "collado", "coll", "mountain pass", "gap", "saddle",
           "pass road", "unnamed", "unknown", "no name", "noname", "none", "yes", "no", "col de", "bealach", "puerto de",
           "paso de", "passo di", "pass de", "hill", "mountain", "summit", "peak", "road", "pass top", "top", "highest point",
           "collet", "portella", "porto", "pasul", "sedlo", "przelecz", "przełęcz", "pereval", "перевал", "gecit", "geçit",
           "bergpass", "joch", "sattel", "scharte", "kreuzung", "?", "-"}


def fold(s):
    s = unicodedata.normalize("NFKD", s.casefold())
    return "".join(ch for ch in s if not unicodedata.combining(ch)).strip()


def usable_name(name):
    n = name.strip()
    if not n:
        return False
    f = fold(n)
    if f in {fold(g) for g in GENERIC}:
        return False
    if not re.search(r"[^\W\d_]", n):  # no letter at all (only digits/punctuation)
        return False
    return True


def parse_ele(raw):
    """'2 072', '2072 m', '2072.5', '2.072', '2072,5', '6000 ft' -> metres (float) or None."""
    if raw is None:
        return None
    s = str(raw).strip().lower().replace(" ", " ")
    if not s:
        return None
    feet = bool(re.search(r"(ft|feet|foot|')", s))
    s = re.sub(r"(metres|meters|meter|metre|ft|feet|foot|m|')", "", s).strip()
    s = s.replace(" ", "").replace(" ", "")
    if re.fullmatch(r"-?\d{1,3}([.,]\d{3})+", s):        # 2.072 / 2,072 / 1.234.567: thousands separators
        s = re.sub(r"[.,]", "", s)
    elif re.fullmatch(r"-?\d+,\d+", s):                  # 2072,5: decimal comma
        s = s.replace(",", ".")
    if not re.fullmatch(r"-?\d+(\.\d+)?", s):
        return None
    v = float(s)
    if feet:
        v *= 0.3048
    return v


def clean_ele(raw):
    v = parse_ele(raw)
    if v is None or not (ELE_MIN <= v <= ELE_MAX):
        return None
    return int(math.floor(v + 0.5))


def road_class(tags):
    hw = tags.get("highway")
    if hw == "track":
        return CLASS_INDEX["track"] if tags.get("tracktype") == "grade1" else None
    return CLASS_INDEX.get(hw)


def simplify_surface(raw):
    if not raw:
        return 0
    vals = [v.strip() for v in raw.split(";")]
    kinds = set()
    for v in vals:
        if v in PAVED:
            kinds.add(1)
        elif v in UNPAVED:
            kinds.add(2)
    if kinds == {1}:
        return 1
    if kinds == {2}:
        return 2
    return 0


def hav(lat1, lon1, lat2, lon2):
    p = math.pi / 180
    a = (math.sin((lat2 - lat1) * p / 2) ** 2 +
         math.cos(lat1 * p) * math.cos(lat2 * p) * math.sin((lon2 - lon1) * p / 2) ** 2)
    return 12742000.0 * math.asin(math.sqrt(a))


def load_raw(raw_dir):
    nodes, ways, stamps = {}, {}, []
    files = sorted(f for f in os.listdir(raw_dir) if f.startswith("box_") and f.endswith(".json"))
    for b in BOXES:
        name = box_name(b)
        if not (os.path.exists(os.path.join(raw_dir, name)) or os.path.exists(os.path.join(raw_dir, name.replace(".json", ".split")))):
            raise SystemExit("box %r missing in %s: run fetch first" % (b, raw_dir))
    for f in files:
        with open(os.path.join(raw_dir, f), encoding="utf-8") as fh:
            data = json.load(fh)
        ts = data.get("osm3s", {}).get("timestamp_osm_base")
        if ts:
            stamps.append(ts)
        for el in data["elements"]:
            if el["type"] == "node":
                nodes[el["id"]] = el
            elif el["type"] == "way":
                ways[el["id"]] = el
    return nodes, ways, min(stamps)


def build(raw_dir, out_dir):
    nodes, ways, base_ts = load_raw(raw_dir)
    report = {"osm_base": base_ts}
    report["nodes_with_tag_worldwide"] = len(nodes)
    named = {i: n for i, n in nodes.items() if (n.get("tags") or {}).get("name", "").strip()}
    report["nodes_with_name"] = len(named)

    # parent ways of each named node
    parents = {}
    for w in ways.values():
        if road_class(w.get("tags") or {}) is None:
            continue
        for nid in w.get("nodes", []):
            if nid in named:
                parents.setdefault(nid, []).append(w)
    # Evidence for the service/track decision: how many nodes touch each highway value at all (before the filter)
    raw_hw = {}
    all_parent = {}
    for w in ways.values():
        if not (w.get("tags") or {}).get("highway"):
            continue
        for nid in w.get("nodes", []):
            if nid in named:
                all_parent.setdefault(nid, []).append(w)
    for nid, ws in all_parent.items():
        top = max((CLASS_INDEX.get((w.get("tags") or {}).get("highway"), -1) for w in ws), default=-1)
        key = CLASSES[top] if top >= 0 else "other(" + ",".join(sorted({(w.get("tags") or {}).get("highway", "?") for w in ws})) + ")"
        raw_hw[key] = raw_hw.get(key, 0) + 1
    report["named_nodes_on_any_highway_by_top_class_before_filter"] = dict(sorted(raw_hw.items()))

    cands = []
    drop = {"generic_name": 0, "no_road": 0}
    by_class = {}
    for nid in sorted(parents):
        n = named[nid]
        t = n["tags"]
        ws = parents[nid]
        cls = max(road_class(w.get("tags") or {}) for w in ws)
        by_class[CLASSES[cls]] = by_class.get(CLASSES[cls], 0) + 1
        name = t["name"].strip()
        if not usable_name(name):
            drop["generic_name"] += 1
            continue
        top_ways = [w for w in ws if road_class(w.get("tags") or {}) == cls]
        ref = None
        for w in sorted(top_ways + [w for w in ws if w not in top_ways], key=lambda w: w["id"]):
            r = (w.get("tags") or {}).get("ref")
            if r and r.strip():
                ref = r.strip()
                break
        surf = 0
        for w in sorted(top_ways, key=lambda w: w["id"]):
            surf = simplify_surface((w.get("tags") or {}).get("surface"))
            if surf:
                break
        if not surf:
            for w in sorted(ws, key=lambda w: w["id"]):
                surf = simplify_surface((w.get("tags") or {}).get("surface"))
                if surf:
                    break
        if not surf:
            surf = simplify_surface(t.get("surface"))
        alt = {}
        for lang in LANGS:
            v = (t.get("name:" + lang) or "").strip()
            if v and v != name:
                alt[lang] = v
        cands.append({"id": nid, "lat": round(n["lat"], 5), "lon": round(n["lon"], 5), "ele": clean_ele(t.get("ele")),
                      "cls": cls, "surf": surf, "ref": ref, "name": name, "alt": alt,
                      "ele_raw_present": "ele" in t})
    report["named_nodes_on_a_road_by_class"] = {c: by_class.get(c, 0) for c in reversed(CLASSES)}
    report["named_nodes_on_a_road"] = sum(by_class.values())
    report["dropped_generic_or_numeric_name"] = drop["generic_name"]
    report["with_elevation_after_cleaning_before_dedup"] = sum(1 for c in cands if c["ele"] is not None)
    report["elevation_present_but_invalid_or_absurd"] = sum(1 for c in cands if c["ele"] is None and c["ele_raw_present"])

    # Duplicates: same (folded) name within 300 m -> keep the one on the higher class (then with elevation, then lowest id)
    cands.sort(key=lambda c: (-c["cls"], c["ele"] is None, c["id"]))
    kept, grid = [], {}
    dups = 0
    for c in cands:
        key = fold(c["name"])
        cell = (key, int(c["lat"] * 100), int(c["lon"] * 100))   # ~1.1 km cells, check the 9 neighbours
        dup = False
        for dy in (-1, 0, 1):
            for dx in (-1, 0, 1):
                for k in grid.get((key, cell[1] + dy, cell[2] + dx), ()):
                    if hav(c["lat"], c["lon"], k["lat"], k["lon"]) <= DEDUP_METERS:
                        dup = True
        if dup:
            dups += 1
            continue
        grid.setdefault(cell, []).append(c)
        kept.append(c)
    report["dropped_duplicates"] = dups
    # sort: latitude, longitude, id (ascending). Coordinates as integers of 1e-5 degrees.
    kept.sort(key=lambda c: (round(c["lat"] * 1e5), round(c["lon"] * 1e5), c["id"]))
    report["final_count"] = len(kept)
    report["final_with_elevation"] = sum(1 for c in kept if c["ele"] is not None)
    report["final_by_class"] = {c: sum(1 for k in kept if k["cls"] == CLASS_INDEX[c]) for c in reversed(CLASSES)}
    report["final_by_surface"] = {s: sum(1 for k in kept if k["surf"] == i) for i, s in enumerate(SURFACES)}
    report["final_with_ref"] = sum(1 for k in kept if k["ref"])
    report["final_with_alt_names"] = sum(1 for k in kept if k["alt"])

    rows = []
    for c in kept:
        rows.append([c["id"], round(c["lat"] * 1e5), round(c["lon"] * 1e5), c["ele"], c["cls"], c["surf"], c["ref"],
                     c["name"], c["alt"] or None])
    ymd = base_ts[:10]
    doc = {
        "format": 1,
        "version": int(ymd.replace("-", "")),
        "updated": base_ts,
        "count": len(rows),
        "attribution": "© OpenStreetMap contributors",
        "license": "Open Database License (ODbL) 1.0 - https://opendatacommons.org/licenses/odbl/1-0/",
        "copyright": ("Data © OpenStreetMap contributors, ODbL 1.0. https://www.openstreetmap.org/copyright. This file is a "
                      "derived database of OpenStreetMap data, made available under the ODbL."),
        "scale": 100000,
        "classes": CLASSES,
        "surfaces": SURFACES,
        "columns": ["osm_id", "lat_e5", "lon_e5", "ele_m", "class", "surface", "ref", "name", "names"],
        "passes": rows,
    }
    os.makedirs(out_dir, exist_ok=True)
    text = json.dumps(doc, ensure_ascii=False, separators=(",", ":"))
    # one pass per line keeps git diffs readable and line-oriented tools usable
    head, _, _ = text.partition('"passes":[')
    lines = [json.dumps(r, ensure_ascii=False, separators=(",", ":")) for r in rows]
    text = head + '"passes":[\n' + ",\n".join(lines) + "\n]}\n"
    with open(os.path.join(out_dir, "passes.json"), "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    raw_bytes = text.encode("utf-8")
    report["bytes_raw"] = len(raw_bytes)
    report["bytes_gzip9"] = len(gzip.compress(raw_bytes, 9, mtime=0))

    top = sorted((c for c in kept if c["ele"] is not None), key=lambda c: (-c["ele"], c["id"]))[:15]
    report["highest_15"] = [[c["name"], c["ele"], c["lat"], c["lon"], CLASSES[c["cls"]]] for c in top]
    with open(os.path.join(out_dir, "build-report.json"), "w", encoding="utf-8", newline="\n") as f:
        json.dump(report, f, ensure_ascii=False, indent=1)
    print(json.dumps(report, ensure_ascii=False, indent=1))


def main(argv):
    if len(argv) == 3 and argv[1] == "fetch":
        cmd_fetch(argv[2])
    elif len(argv) == 4 and argv[1] == "build":
        build(argv[2], argv[3])
    else:
        print(__doc__)
        return 2
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
