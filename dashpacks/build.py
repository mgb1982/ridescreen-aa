"""Builds the official dash packs (.rsdash) from their sources.

    python3 -I dashpacks/build.py corona vice-neon      (or: all)

Each pack folder has a pack.py with `manifest()` (the dash.json as a dict) and `assets()` ({file name: (svg, w, h)}
in pack units, 800×416 for a full background). The SVGs are drawn by Chromium (Playwright, see render.js) at 2×,
with a transparent background, using the app's own fonts; the result goes to dashpacks/dist/<id>.rsdash.
Needs: python3, node with playwright (Chromium). Format: docs/DASHPACK.md."""
import importlib.util, json, os, shutil, subprocess, sys, tempfile, zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)
FONTS = os.path.join(ROOT, "app", "src", "main", "res", "font")
SCALE = 2

def load(name):
    spec = importlib.util.spec_from_file_location(f"pack_{name.replace('-', '_')}", os.path.join(HERE, name, "pack.py"))
    m = importlib.util.module_from_spec(spec); spec.loader.exec_module(m); return m

def build(name):
    m = load(name)
    man = m.manifest()
    work = tempfile.mkdtemp(prefix=f"dashpack-{name}-")
    shutil.copytree(FONTS, os.path.join(work, "fonts"))
    jobs = []
    for fname, (svg, w, h) in m.assets().items():
        html = os.path.join(work, fname.replace("/", "__") + ".html")
        with open(html, "w", encoding="utf-8") as f:
            f.write("<!doctype html><meta charset=utf-8><style>html,body{margin:0;background:transparent}</style>" + svg)
        out = os.path.join(work, "out", fname)
        os.makedirs(os.path.dirname(out), exist_ok=True)
        jobs.append({"html": html, "out": out, "w": w, "h": h, "scale": SCALE, "opaque": fname.startswith("bg")})
    with open(os.path.join(work, "jobs.json"), "w") as f: json.dump(jobs, f)
    subprocess.run(["node", os.path.join(HERE, "render.js"), os.path.join(work, "jobs.json")], check=True)
    os.makedirs(os.path.join(HERE, "dist"), exist_ok=True)
    dest = os.path.join(HERE, "dist", f"{man['id']}.rsdash")
    with zipfile.ZipFile(dest, "w", zipfile.ZIP_DEFLATED) as z:
        z.writestr("dash.json", json.dumps(man, ensure_ascii=False, indent=1))
        for j in jobs:
            z.write(j["out"], os.path.relpath(j["out"], os.path.join(work, "out")))
    print(f"{dest}: {os.path.getsize(dest) // 1024} KB, {len(jobs)} pictures")
    shutil.rmtree(work)

if __name__ == "__main__":
    names = sys.argv[1:]
    if names == ["all"]: names = sorted(d for d in os.listdir(HERE) if os.path.isfile(os.path.join(HERE, d, "pack.py")))
    for n in names: build(n)
