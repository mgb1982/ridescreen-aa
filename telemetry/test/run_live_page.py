# The live page never gets a point twice: runs src/live.js and the page it serves in Chromium (Python Playwright).
#   py -3 -I -X utf8 telemetry/test/run_live_page.py        (PLAYWRIGHT_CHROMIUM = path to the browser, optional)
# No server and no network: every request of the page is answered here, by handleLive with a made-up database.
import os, sys
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
SRC = open(os.path.join(ROOT, "src", "live.js"), encoding="utf-8").read()
ORIGIN = "https://live.test"
ID = "ABCDEFGHJKLM"

# The two reads of GET /pos: the session, and its points newer than `since`, newest first.
WORKER = """async (path) => {
  const { handleLive } = await import('/live.js');
  const row = () => { const p = window.points.at(-1); return { name: 'Ana', lat: p[1], lon: p[2], spd: 50, last_ts: p[0], ended_at: null, expires_at: Date.now() + 1e6 }; };
  const DB = { prepare: (sql) => ({ bind: (id, since, limit) => ({
    first: async () => row(),
    all: async () => {
      if (!/ts > \\? ORDER BY ts DESC LIMIT \\?/.test(sql)) throw new Error('unexpected SQL: ' + sql);
      return { results: window.points.filter((p) => p[0] > since).sort((a, b) => b[0] - a[0]).slice(0, limit).map(([ts, lat, lon]) => ({ ts, lat, lon })) };
    },
  }) }) };
  const url = new URL(path, location.origin);
  const r = await handleLive(new Request(url), { DB }, url);
  return await r.text();
}"""

# Leaflet, only what the page uses; the drawn line is left in window.drawn.
LEAFLET = """const o = () => new Proxy({}, { get: (t, k) => k === 'then' ? undefined : k === 'contains' ? () => true : () => o() });
window.L = { map: o, tileLayer: o, divIcon: o, marker: o,
  polyline: (p) => { window.drawn = p.slice(); return { setLatLngs: (q) => { window.drawn = q.slice(); } }; } };"""

fails = []
def check(name, got, want):
    if got != want: fails.append(f"{name}: {got!r} != {want!r}")

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None)
    ctx = b.new_context()
    worker = ctx.new_page()   # stands in for the Worker

    def answer(route):
        path = route.request.url.replace(ORIGIN, "", 1)
        if path == "/live.js": route.fulfill(content_type="text/javascript", body=SRC)
        elif path == "/": route.fulfill(content_type="text/html", body="<!doctype html>")
        elif path.startswith("/l/") or path.startswith("/v1/live/"):
            kind = "text/html; charset=utf-8" if path.startswith("/l/") else "application/json"
            route.fulfill(content_type=kind, body=worker.evaluate(WORKER, path))
        elif path.endswith("leaflet.js"): route.fulfill(content_type="text/javascript", body=LEAFLET)
        else: route.fulfill(body="")
    ctx.route("**/*", answer)

    worker.goto(ORIGIN + "/")
    worker.evaluate("window.points = [[1000, 41.1, 2.1], [2000, 41.2, 2.2], [3000, 41.3, 2.3]]")
    ask = lambda since: worker.evaluate("async ([f, u]) => JSON.parse(await eval(f)(u))", [WORKER, f"/v1/live/{ID}/pos?since={since}"])
    r = ask(0)
    check("trail oldest first", r["trail"], [[41.1, 2.1], [41.2, 2.2], [41.3, 2.3]])
    check("last is the newest", r["last"], 3000)
    r = ask(3000)
    check("nothing new", (r["trail"], r["last"]), ([], 3000))

    # The page itself, polled by hand.
    page = ctx.new_page()
    page.goto(f"{ORIGIN}/l/{ID}")
    page.wait_for_function("window.drawn && window.drawn.length >= 3")
    worker.evaluate("window.points.push([4000, 41.4, 2.4])")
    page.evaluate("tick()")
    page.evaluate("tick()")
    check("line without going back", page.evaluate("window.drawn"), [[41.1, 2.1], [41.2, 2.2], [41.3, 2.3], [41.4, 2.4]])
    b.close()

for f in fails: print("FAIL:", f)
print("live page:", "ok" if not fails else f"{len(fails)} failed")
sys.exit(1 if fails else 0)
