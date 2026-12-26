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
import json, math, os, sys, time, urllib.error, urllib.request

# The same Ministry service is published on two hosts. sedeaplicaciones has answered 503 since 2 Dec 2026, and since 9 Dec
# energia.serviciosmin answers only inside the European Union, while GitHub's runners are in the United States: the site
# kept the prices of that day until the 26th. So a Worker of ours in Madrid (fuel-source/) asks for us as well; its address
# is the FUEL_SOURCE_URL repository variable. Every attempt goes through the three, in this order.
SERVICE = "/ServiciosRESTCarburantes/PreciosCarburantes/EstacionesTerrestres/"
WORKER = os.environ.get("FUEL_SOURCE_URL", "").strip()
SOURCES = [  # name in the log, address, seconds to wait for an answer
    ("sedeaplicaciones.minetur.gob.es", "https://sedeaplicaciones.minetur.gob.es" + SERVICE, 60),
    ("our Worker in Madrid", WORKER, 150),
    ("energia.serviciosmin.gob.es", "https://energia.serviciosmin.gob.es" + SERVICE, 20),
]
out = os.path.join(sys.argv[1] if len(sys.argv) > 1 else "site", "fuel")


def num(s):
    try:
        return float(str(s).replace(",", "."))
    except Exception:
        return None


def github_token():
    """The identity token GitHub gives to this run: it tells our Worker who is asking. None outside GitHub Actions."""
    url, key = os.environ.get("ACTIONS_ID_TOKEN_REQUEST_URL"), os.environ.get("ACTIONS_ID_TOKEN_REQUEST_TOKEN")
    if not url or not key:
        return None
    req = urllib.request.Request(url + "&audience=ridescreen-fuel", headers={"Authorization": "bearer " + key})
    with urllib.request.urlopen(req, timeout=30) as r:
        return json.load(r)["value"]


def ask(url, timeout):
    headers = {"Accept": "application/json", "User-Agent": "RideScreenAA-fuel/1.0 (+https://github.com/mgb1982/ridescreen-aa)"}
    if url == WORKER:
        headers["Authorization"] = f"Bearer {github_token()}"
    with urllib.request.urlopen(urllib.request.Request(url, headers=headers), timeout=timeout) as r:
        data = json.loads(r.read().decode("utf-8-sig"))
    if data.get("ResultadoConsulta", "OK") != "OK" or not data.get("ListaEESSPrecio"):
        raise ValueError(f"ResultadoConsulta={data.get('ResultadoConsulta')!r}")
    return data


def fetch():
    last = None
    for attempt in range(3):
        for name, url, timeout in SOURCES:
            if not url:
                continue
            try:
                data = ask(url, timeout)
                print(f"prices from {name}", file=sys.stderr)
                return data
            except Exception as e:
                last = e
                detail = ""
                if url == WORKER and isinstance(e, urllib.error.HTTPError):  # it says what each host answered
                    detail = ": " + " / ".join(e.read(300).decode("utf-8", "replace").split("\n")).strip(" /")
                print(f"fetch failed at {name} ({e}{detail})", file=sys.stderr)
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
