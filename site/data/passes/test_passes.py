#!/usr/bin/env python3
"""Checks the published passes.json. Usage: py -3 -I -X utf8 test_passes.py [path/to/passes.json]
Exit code 0 = all good. Standard library only."""
import json
import math
import os
import sys

path = sys.argv[1] if len(sys.argv) > 1 else os.path.join(os.path.dirname(os.path.abspath(__file__)), "passes.json")
errors = []


def check(cond, msg):
    if not cond:
        errors.append(msg)


with open(path, "rb") as f:
    raw = f.read()
doc = json.loads(raw.decode("utf-8"))

for k in ("format", "version", "updated", "count", "attribution", "license", "copyright", "scale", "classes",
          "surfaces", "columns", "passes"):
    check(k in doc, "missing key " + k)
rows = doc["passes"]
check(doc["count"] == len(rows), "count does not match rows")
check("OpenStreetMap contributors" in doc["attribution"], "attribution")
check("ODbL" in doc["copyright"] and "openstreetmap.org/copyright" in doc["copyright"], "copyright notice")
check("opendatacommons.org/licenses/odbl" in doc["license"], "licence link")
check(len(rows) > 2000, "suspiciously few passes: %d" % len(rows))
check(len(raw) < 1_000_000, "raw file is over 1 MB")

ids = set()
prev = None
by_name = {}
for r in rows:
    check(len(r) == 9, "row length %r" % (r,))
    oid, lat, lon, ele, cls, surf, ref, name, alt = r
    check(isinstance(oid, int) and oid > 0 and oid not in ids, "id %r" % oid)
    ids.add(oid)
    check(-9000000 <= lat <= 9000000 and -18000000 <= lon <= 18000000, "coords %r" % (r,))
    check(ele is None or (isinstance(ele, int) and -50 <= ele <= 6000), "ele %r" % (r,))
    check(0 <= cls < len(doc["classes"]), "class %r" % (r,))
    check(0 <= surf < len(doc["surfaces"]), "surface %r" % (r,))
    check(ref is None or (isinstance(ref, str) and ref), "ref %r" % (r,))
    check(isinstance(name, str) and name == name.strip() and any(ch.isalpha() for ch in name), "name %r" % (r,))
    check(alt is None or (isinstance(alt, dict) and alt and set(alt) <= {"en", "es", "fr", "de", "it"}
                          and all(v != name for v in alt.values())), "names %r" % (r,))
    key = (lat, lon, oid)
    check(prev is None or key > prev, "not sorted at id %d" % oid)
    prev = key
    by_name.setdefault(name.casefold(), []).append((lat / 1e5, lon / 1e5, oid))


def hav(a, b):
    p = math.pi / 180
    x = (math.sin((b[0] - a[0]) * p / 2) ** 2 +
         math.cos(a[0] * p) * math.cos(b[0] * p) * math.sin((b[1] - a[1]) * p / 2) ** 2)
    return 12742000 * math.asin(math.sqrt(x))


for name, pts in by_name.items():
    for i in range(len(pts)):
        for j in range(i + 1, len(pts)):
            check(hav(pts[i], pts[j]) > 300, "duplicate within 300 m: %s %r %r" % (name, pts[i], pts[j]))

# Sanity passes: (substring of name, lat, lon, expected elevation, tolerance m). Matched by place, not only by name.
SANITY = [
    ("bonaigua", 42.664, 0.982, 2072, 30),
    ("creueta", 41.9, 1.5, None, 0),          # several "Coll de la Creueta" exist (Catalonia, Mallorca, Alicante): any in Spain
    ("navacerrada", 40.789, -4.004, 1858, 30),
    ("tourmalet", 42.908, 0.145, 2115, 30),
    ("galibier", 45.064, 6.408, 2642, 30),
    ("stelvio", 46.529, 10.453, 2757, 30),
    ("pordoi", 46.488, 11.812, 2239, 30),
    ("furka", 46.573, 8.415, 2429, 30),
    ("hochtor", 47.081, 12.843, 2504, 30),     # Grossglockner Hochalpenstrasse
    ("envalira", 42.540, 1.719, 2408, 30),
    ("transf", 45.602, 24.614, 2040, 30),      # Transfagarasan, Balea
]
found = set()
for r in rows:
    oid, lat, lon, ele, cls, surf, ref, name, alt = r
    allnames = " ".join([name] + list((alt or {}).values())).casefold()
    for key, la, lo, exp, tol in SANITY:
        if key in allnames and abs(lat / 1e5 - la) < (1.5 if exp is None else 0.1) and                 abs(lon / 1e5 - lo) < (2.0 if exp is None else 0.1):
            if exp is None or (ele is not None and abs(ele - exp) <= tol):
                found.add(key)
for key, la, lo, exp, tol in SANITY:
    check(key in found, "sanity pass missing or wrong elevation: %s" % key)

if errors:
    print("FAILED (%d):" % len(errors))
    for e in errors[:50]:
        print(" -", e)
    sys.exit(1)
print("OK: %d passes, %d bytes, version %s" % (len(rows), len(raw), doc["version"]))
