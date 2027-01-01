"""Turns the list of stretches of Barcelona's traffic map into src/streets.js.

  python scripts/barcelona_streets.py trams.csv

The list (Ajuntament de Barcelona, CC BY 4.0) hardly changes: https://opendata-ajuntament.barcelona.cat/data/ca/dataset/transit-relacio-trams
"""
import csv, json, pathlib, sys

out = {}
with open(sys.argv[1], encoding="utf-8-sig", newline="") as f:
    for row in csv.DictReader(f):
        n = [round(float(x), 5) for x in row["Coordenades"].split(",")]
        name = row["Descripció"].split(" (")[0].strip()
        out[row["Tram"]] = [name] + [v for lon, lat in zip(n[::2], n[1::2]) for v in (lat, lon)]
lines = ",\n".join(f"{json.dumps(k)}:{json.dumps(v, ensure_ascii=False, separators=(',', ':'))}" for k, v in out.items())
target = pathlib.Path(__file__).resolve().parent.parent / "src" / "streets.js"
target.write_text("// Made by scripts/barcelona_streets.py. Source: Ajuntament de Barcelona (CC BY 4.0).\nexport default {\n" + lines + "\n};\n", encoding="utf-8", newline="\n")
print(len(out), "stretches,", target.stat().st_size, "bytes")
