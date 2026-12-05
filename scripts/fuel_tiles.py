#!/usr/bin/env python3
"""Build small per-area files with the SP95 (Gasolina 95 E5) price of every station in Spain, plus its SP98 price.

Source: Ministerio para la Transición Ecológica (open data, updated every ~30 min):
  https://sedeaplicaciones.minetur.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/
The whole list is ~10 MB, too much for a phone, so we cut it into 0.25° tiles (~25 km):
  <out>/fuel/<floor(lat*4)>_<floor(lon*4)>.json = {"t": "<source date>", "s": [[lat, lon, price, brand, address, town, hours, price98], ...]}
  price98 is null when the station does not sell Gasolina 98. Readers ignore columns they do not know
  (Android reads the first seven; iOS 1.3 also reads price98).
The app downloads only the tiles around the rider.
"""
import json, math, os, sys, time, urllib.request

# The same Ministry service is published on two hosts. sedeaplicaciones answered 503 from 2 to 5 Dec 2026 while
# energia.serviciosmin kept serving fresh data, so both are tried on every attempt.
URLS = [
    "https://sedeaplicaciones.minetur.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/",
    "https://energia.serviciosmin.gob.es/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/",
]
out = os.path.join(sys.argv[1] if len(sys.argv) > 1 else "site", "fuel")


def num(s):
    try:
        return float(str(s).replace(",", "."))
    except Exception:
        return None


def fetch():
    last = None
    for attempt in range(3):
        for url in URLS:
            host = url.split("/")[2]
            try:
                req = urllib.request.Request(url, headers={"Accept": "application/json", "User-Agent": "RideScreenAA-fuel/1.0 (+https://github.com/mgb1982/ridescreen-aa)"})
                with urllib.request.urlopen(req, timeout=120) as r:
                    data = json.loads(r.read().decode("utf-8-sig"))
                if data.get("ResultadoConsulta", "OK") != "OK" or not data.get("ListaEESSPrecio"):
                    raise ValueError(f"ResultadoConsulta={data.get('ResultadoConsulta')!r}")
                print(f"prices from {host}", file=sys.stderr)
                return data
            except Exception as e:
                last = e
                print(f"fetch failed at {host} ({e})", file=sys.stderr)
        time.sleep(20 * (attempt + 1))
    raise SystemExit(f"could not download prices: {last}")


data = fetch()
when = data.get("Fecha", "")
tiles = {}
n = 0
for s in data.get("ListaEESSPrecio", []):
    lat, lon, p = num(s.get("Latitud")), num(s.get("Longitud (WGS84)")), num(s.get("Precio Gasolina 95 E5"))
    if lat is None or lon is None or not p:
        continue
    p98 = num(s.get("Precio Gasolina 98 E5"))
    key = f"{math.floor(lat * 4)}_{math.floor(lon * 4)}"
    tiles.setdefault(key, []).append([round(lat, 5), round(lon, 5), round(p, 3),
                                      (s.get("Rótulo") or "").strip()[:40], (s.get("Dirección") or "").strip()[:60],
                                      (s.get("Localidad") or "").strip().title()[:40], (s.get("Horario") or "").strip()[:60],
                                      round(p98, 3) if p98 else None])
    n += 1
if n < 1000:
    raise SystemExit(f"only {n} stations with SP95 — refusing to publish a broken set")
os.makedirs(out, exist_ok=True)
for key, st in tiles.items():
    with open(os.path.join(out, key + ".json"), "w") as f:
        json.dump({"t": when, "s": st}, f, ensure_ascii=False, separators=(",", ":"))
with open(os.path.join(out, "index.json"), "w") as f:
    json.dump({"t": when, "stations": n, "tiles": len(tiles), "built": int(time.time())}, f)
# List of tile names, so scripts/fuel_restore.py can republish the last good set if the source is down.
with open(os.path.join(out, "keys.json"), "w") as f:
    json.dump(sorted(tiles), f, separators=(",", ":"))
print(f"{n} stations with SP95 in {len(tiles)} tiles (source {when})")
