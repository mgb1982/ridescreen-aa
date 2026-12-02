#!/usr/bin/env python3
"""Republish the last published fuel tiles when the Ministry's server is down.

fuel_tiles.py needs the Minetur open-data server. When it is unavailable (HTTP 503 for hours happens), the whole
Pages deploy used to fail, which also blocked every change to the site. This script copies the tiles that are
currently live at https://ridescreen.app/fuel/ into <out>/fuel/, marks index.json as stale and lets the deploy go on.

  python3 scripts/fuel_restore.py <site dir>

It refuses (exit 1) when the live set cannot be read completely, so a site without fuel data is never published.
The tile list comes from fuel/keys.json (written by fuel_tiles.py since this script exists); until the live site has one
it uses scripts/fuel_keys_seed.json, and without either it probes the whole grid (slow, a last resort).
"""
import json, math, os, sys, time, urllib.error, urllib.request
from concurrent.futures import ThreadPoolExecutor

BASE = os.environ.get("FUEL_BASE", "https://ridescreen.app/fuel/")
out = os.path.join(sys.argv[1] if len(sys.argv) > 1 else "site", "fuel")
UA = {"User-Agent": "RideScreenAA-fuel-restore/1.0 (+https://github.com/mgb1982/ridescreen-aa)"}


def get(name):
    """Bytes of a live file, None when it does not exist (404). 429/5xx and network errors are retried with a pause."""
    last = None
    for attempt in range(8):
        wait = 3 * (attempt + 1)
        try:
            with urllib.request.urlopen(urllib.request.Request(BASE + name, headers=UA), timeout=30) as r:
                return r.read()
        except urllib.error.HTTPError as e:
            if e.code == 404:
                return None
            last = e
            if e.code == 429:
                try:
                    wait = max(wait, int(e.headers.get("Retry-After", 0)))
                except ValueError:
                    pass
                wait = max(wait, 10)
        except Exception as e:
            last = e
        time.sleep(wait)
    raise SystemExit(f"cannot read {BASE}{name}: {last}")


def grid():
    # floor(lat*4) for 27..44 N (Canary Islands to the Cantabrian coast), floor(lon*4) for 19 W..5 E
    spain = [f"{a}_{b}" for a in range(108, 177) for b in range(-76, 21)]
    # a few stations are published with coordinates 0,0 (bad data) and end up in tile 0_0
    return spain + [f"{a}_{b}" for a in range(-2, 2) for b in range(-2, 2)]


raw = get("index.json")
if raw is None:
    raise SystemExit("the live site has no fuel/index.json: nothing to restore")
index = json.loads(raw)
keys_raw = get("keys.json")
source = "keys.json"
if keys_raw:
    keys = json.loads(keys_raw)
else:
    seed = os.path.join(os.path.dirname(os.path.abspath(__file__)), "fuel_keys_seed.json")
    if os.path.exists(seed):
        keys, source = json.load(open(seed)), "fuel_keys_seed.json"
    else:
        keys, source = None, "grid probe"
candidates = keys if keys is not None else grid()
print(f"restoring from {BASE}: {len(candidates)} tile names to read ({source}), live set of {index.get('t')}")

os.makedirs(out, exist_ok=True)
with ThreadPoolExecutor(max_workers=12) as ex:
    results = list(ex.map(lambda k: (k, get(k + ".json")), candidates))
found = [(k, b) for k, b in results if b is not None]
expected = index.get("tiles")
if not found or (isinstance(expected, int) and len(found) < expected):
    raise SystemExit(f"read {len(found)} tiles but the live index says {expected}: refusing to publish a partial fuel set")
for k, b in found:
    json.loads(b)  # must be valid JSON
    with open(os.path.join(out, k + ".json"), "wb") as f:
        f.write(b)
index["stale"] = True
index["restored"] = int(time.time())
with open(os.path.join(out, "index.json"), "w") as f:
    json.dump(index, f)
with open(os.path.join(out, "keys.json"), "w") as f:
    json.dump(sorted(k for k, _ in found), f, separators=(",", ":"))
print(f"{len(found)} tiles restored (prices from {index.get('t')}), index.json marked stale")
