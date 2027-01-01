#!/usr/bin/env python3
"""Add Italy's petrol prices to the fuel tiles, in the same format as Spain's (see fuel_tiles.py).

  python3 scripts/fuel_italy.py <site dir>                          (in the Pages job, after Spain's tiles)
  python3 scripts/fuel_italy.py <site dir> --from <folder>          (from two files already downloaded, for a test)

Source: Ministero delle Imprese e del Made in Italy (MIMIT), open data, licence IODL 2.0 (https://www.dati.gov.it/iodl/2.0/):
  https://www.mimit.gov.it/it/open-data/elenco-dataset/carburanti-prezzi-praticati-e-anagrafica-degli-impianti
One list of stations and one of prices, once a day, with the prices in force at 8:00 of the day BEFORE. So they are always at
least a day old, and "t" says which day they are from.

- The released apps read these tiles as they are and write "€" themselves: only euros may go in them, and every row needs a
  price (Android drops the whole tile for one row without it).
- Price: petrol 95 ("Benzina") at the self-service pump, or the attended one where there is no other. price98: a petrol of 98
  octane or more, whatever its brand calls it.
- Left out: prices declared more than MAX_AGE_DAYS before the list (the law asks for one a week), prices that cannot be, and
  stations placed far from the rest of their province.
- The Ministry is asked every ASK_EVERY_H at most. In between, and when it does not answer, the tiles come from
  fuel/italy.json of the live site, which holds them all. Older than KEEP_DAYS, Italy is left without prices.
- It never stops the deploy: whatever goes wrong here, the site and Spain's prices go out as always.
"""
import datetime, json, math, os, re, statistics, sys, time, urllib.request

LIVE = os.environ.get("FUEL_BASE", "https://ridescreen.app/fuel/") + "italy.json"
FILES = "https://www.mimit.gov.it/images/exportCSV/"
STATIONS, PRICES = "anagrafica_impianti_attivi.csv", "prezzo_alle_8.csv"
ASK_EVERY_H, KEEP_DAYS, MAX_AGE_DAYS = 6, 7, 8
LEAST_STATIONS = 15_000            # there are 21,000; fewer means a broken list
PRICE_MIN, PRICE_MAX = 1.2, 2.9    # euros per litre, petrol with its taxes
FAR_KM = 130                       # from the middle of its province
ISLANDS = {"LAMPEDUSA E LINOSA", "PANTELLERIA", "USTICA"}   # far from their province, and right
KINDS = ("Stradale", "Autostradale", "Altro")
HIGH_OCTANE = {"Blue Super", "HiQ Perform+", "HiQ Perform B100 Ottani", "Benzina Shell V Power", "V-Power", "F101", "F-101",
               "Benzina WR 100", "Benzina Energy 98 ottani", "Benzina Plus 98", "Benzina Speciale 98 Ottani",
               "Benzina 100 ottani", "Benzina 102 Ottani"}
CREDIT = "Prezzi: Ministero delle Imprese e del Made in Italy, IODL 2.0 - https://www.dati.gov.it/iodl/2.0/"


def number(text):
    try:
        value = float(text)
        return value if math.isfinite(value) else None
    except ValueError:
        return None


def clean(text, most):
    return " ".join(re.sub(r"(?i)\bgestori\.prezzibenzina\.it\b", " ", text).split())[:most].strip()   # someone's web address in 112


def station(columns):
    """(id, brand, address, town, province, lat, lon). Some texts have a "|" inside: the kind of station is the landmark."""
    kind = next((i for i in range(3, len(columns) - 5) if columns[i] in KINDS), None)
    if kind is None:
        return None
    return (columns[0], columns[kind - 1], " ".join(columns[kind + 2:-4]), columns[-4], columns[-3],
            number(columns[-2]), number(columns[-1]))


def tiles(stations_text, prices_text):
    """{"t", "tiles": {name: rows}, "stations"} out of the two lists of the Ministry."""
    first, _, *lines = prices_text.lstrip("\ufeff").splitlines()
    day = datetime.datetime.strptime(first.split()[-1], "%Y-%m-%d").replace(hour=8)
    self_service, attended, high = {}, {}, {}
    for line in lines:
        c = line.split("|")
        if len(c) != 5 or not (c[1] == "Benzina" or c[1] in HIGH_OCTANE):
            continue
        price = number(c[2])
        if price is None or not PRICE_MIN <= price <= PRICE_MAX:
            continue
        try:
            said = datetime.datetime.strptime(c[4], "%d/%m/%Y %H:%M:%S")
        except ValueError:
            continue
        if (day - said).days > MAX_AGE_DAYS:
            continue
        if c[1] == "Benzina":
            (self_service if c[3] == "1" else attended)[c[0]] = price
        else:
            high[c[0]] = min(price, high.get(c[0], price))
    found = [s for s in (station(l.split("|")) for l in stations_text.lstrip("\ufeff").splitlines()[2:]) if s]
    found = [s for s in found if s[5] and s[6] and 35 < s[5] < 47.3 and 6.4 < s[6] < 18.7]
    middle = {}
    for s in found:
        middle.setdefault(s[4], []).append((s[5], s[6]))
    middle = {p: (statistics.median(a for a, _ in q), statistics.median(b for _, b in q)) for p, q in middle.items()}
    out, count = {}, 0
    for code, brand, address, town, province, lat, lon in sorted(found):
        price = self_service.get(code, attended.get(code))
        if price is None:
            continue
        a, b = middle[province]
        if town not in ISLANDS and math.hypot((lat - a) * 111, (lon - b) * 111 * math.cos(math.radians(lat))) > FAR_KM:
            continue
        name = f"{math.floor(lat * 4)}_{math.floor(lon * 4)}"
        out.setdefault(name, []).append([round(lat, 5), round(lon, 5), round(price, 3), clean(brand, 40), clean(address, 60),
                                         clean(town, 40).title(), "", round(high[code], 3) if code in high else None])
        count += 1
    return {"t": day.strftime("%d/%m/%Y %H:%M:%S"), "stations": count, "tiles": out}


def get(url, timeout=90):
    with urllib.request.urlopen(urllib.request.Request(url, headers={"User-Agent": "fuel-tiles/1.0"}), timeout=timeout) as r:
        return r.read()


def days_old(data, now):
    return (now - datetime.datetime.strptime(data["t"], "%d/%m/%Y %H:%M:%S")).total_seconds() / 86_400


def choose(live, ask, now):
    """The tiles to publish, or None: those of the live site while they are recent, otherwise those the Ministry gives now."""
    if live and 0 <= now.timestamp() - live.get("asked", 0) < ASK_EVERY_H * 3600 and days_old(live, now) <= KEEP_DAYS:
        return live
    try:
        new = ask()
        if new["stations"] < LEAST_STATIONS:
            raise ValueError(f"only {new['stations']} stations")
        if live and days_old(new, now) > days_old(live, now):
            raise ValueError(f"older than what is published ({new['t']})")
        new["asked"] = int(now.timestamp())
    except Exception as error:
        print(f"::warning::Italy's prices: the Ministry failed ({type(error).__name__}: {error})")
        new = live
    return new if new and days_old(new, now) <= KEEP_DAYS else None


def main(site, folder=None):
    out = os.path.join(site, "fuel")
    if not os.path.isdir(out):
        raise ValueError("Spain's tiles are not there")
    if folder:
        data = tiles(*(open(os.path.join(folder, f), encoding="utf-8").read() for f in (STATIONS, PRICES)))
        data["asked"] = int(time.time())
    else:
        try:
            live = json.loads(get(LIVE, 40))
        except Exception as error:
            print(f"no Italian prices on the live site yet, or unreadable ({error})")
            live = None
        data = choose(live, lambda: tiles(*(get(FILES + f).decode("utf-8") for f in (STATIONS, PRICES))),
                      datetime.datetime.now())
    if not data:
        print("::warning::Italy goes without prices: none recent enough")
        return
    data["credit"] = CREDIT
    written = 0
    for name, rows in data["tiles"].items():
        path = os.path.join(out, name + ".json")
        if os.path.exists(path):       # Spain's tiles are never touched
            continue
        with open(path, "w", encoding="utf-8") as f:
            json.dump({"t": data["t"], "s": rows, "credit": CREDIT}, f, ensure_ascii=False, separators=(",", ":"))
        written += 1
    with open(os.path.join(out, "italy.json"), "w", encoding="utf-8") as f:
        json.dump(data, f, ensure_ascii=False, separators=(",", ":"))
    print(f"::notice::Italy: {data['stations']} stations in {written} tiles (prices of {data['t']})")


if __name__ == "__main__":
    try:
        main(sys.argv[1], sys.argv[3] if len(sys.argv) > 3 and sys.argv[2] == "--from" else None)
    except Exception as error:
        print(f"::warning::Italy's prices were left out: {type(error).__name__}: {error}")
