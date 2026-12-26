# The live page never gets a point twice, speaks the viewer's language and works without a map: runs src/live.js and the
# page it serves in Chromium (Python Playwright).
#   py -3 -I -X utf8 telemetry/test/run_live_page.py        (PLAYWRIGHT_CHROMIUM = path to the browser, optional)
# No server and no network: every request of the page is answered here, by handleLive with a made-up database.
import json, os, re, sys
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
SRC = open(os.path.join(ROOT, "src", "live.js"), encoding="utf-8").read()
ORIGIN = "https://live.test"
ID = "ABCDEFGHJKLM"

# The two reads of GET /pos: the session, and its points newer than `since`, newest first.
WORKER = """async ([path, accept]) => {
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
  const r = await handleLive(new Request(url, { headers: accept ? { "accept-language": accept } : {} }), { DB }, url);
  return await r.text();
}"""

# MapLibre, only what the page uses; the drawn line is left in window.drawn and the marker's place in window.at.
MAPLIBRE = """window.maplibregl = {
  Map: class {
    constructor(o) { window.mapOptions = o; }
    addControl() {} addSource() {} addLayer() {} easeTo() {}
    on(event, f) { if (event === 'load') setTimeout(f); }
    getSource() { return { setData: (d) => { window.drawn = d.geometry.coordinates.slice(); } }; }
    project() { return { x: 50, y: 50 }; }
    getContainer() { return { clientWidth: 100, clientHeight: 100 }; }
  },
  AttributionControl: class {},
  Marker: class { setLngLat(ll) { window.at = ll; return this; } addTo() { return this; } remove() {} },
};"""

fails = []
def check(name, got, want):
    if got != want: fails.append(f"{name}: {got!r} != {want!r}")

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None)
    ctx = b.new_context()
    worker = ctx.new_page()   # stands in for the Worker

    with_map = True
    def answer(route):
        path = route.request.url.replace(ORIGIN, "", 1)
        if path == "/live.js": route.fulfill(content_type="text/javascript", body=SRC)
        elif path == "/": route.fulfill(content_type="text/html", body="<!doctype html>")
        elif path.startswith("/l/") or path.startswith("/v1/live/"):
            kind = "text/html; charset=utf-8" if path.startswith("/l/") else "application/json"
            body = worker.evaluate(WORKER, [path, route.request.headers.get("accept-language")])
            route.fulfill(content_type=kind, body=re.sub(r' integrity="[^"]+"', "", body))   # the stand-in below has another hash
        elif path.endswith("maplibre-gl.js") and with_map: route.fulfill(content_type="text/javascript", body=MAPLIBRE)
        else: route.fulfill(body="")
    ctx.route("**/*", answer)

    worker.goto(ORIGIN + "/")
    worker.evaluate("window.points = [[1000, 41.1, 2.1], [2000, 41.2, 2.2], [3000, 41.3, 2.3]]")
    ask = lambda since: worker.evaluate("async ([f, u]) => JSON.parse(await eval(f)([u]))", [WORKER, f"/v1/live/{ID}/pos?since={since}"])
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
    check("line without going back", page.evaluate("window.drawn"), [[2.1, 41.1], [2.2, 41.2], [2.3, 41.3], [2.4, 41.4]])
    check("marker at the last position", page.evaluate("window.at"), [2.4, 41.4])
    check("no notice about the map", page.locator("#nomap").is_visible(), False)

    # The viewer's language.
    lang = lambda accept: worker.evaluate("async (a) => (await import('/live.js')).pageLanguage(a)", accept)
    for accept, want in (("zh-CN,zh;q=0.9,en;q=0.8", "zh"), ("zh-Hans-HK", "zh"), ("zh-TW,zh-HK;q=0.9,en;q=0.8", "en"), ("es-ES,es;q=0.9", "es"),
                         ("pt-BR", "pt"), ("ja,ko;q=0.5", "ko"), ("sv", "en"), ("constructor, __proto__", "en"), ("", "en"), (None, "en")):
        check(f"language of {accept!r}", lang(accept), want)
    html = lambda accept: worker.evaluate(WORKER, [f"/l/{ID}", accept])
    texts = lambda accept: json.loads(re.search(r",T=(\{.*?\}),lang=", html(accept)).group(1))
    english = texts("en")
    for l in "es ca pt fr it ro de nl pl cs hu el tr bg ru uk ko th zh ms".split():
        t = texts(l)
        check(f"{l}: same texts as English", sorted(t), sorted(english))
        check(f"{l}: nothing left in English", [k for k in t if t[k] == english[k]], [])
        check(f"{l}: the gaps are there", ["{name}" in t["riding"], "{name}" in t["ended"], "{ago}" in t["updated"]], [True] * 3)
    check("the library is pinned", len(re.findall(r'integrity="sha256-[A-Za-z0-9+/]{43}="', html("en"))), 2)

    # Without a map the card still tells who rides and how fast.
    with_map = False
    chinese = b.new_context(locale="zh-CN")
    chinese.route("**/*", answer)
    page = chinese.new_page()
    page.goto(f"{ORIGIN}/l/{ID}")
    page.wait_for_function("document.querySelector('.spd')")
    check("who, in Chinese", page.locator("#who").inner_text(), "Ana 正在骑行")
    check("speed without a map", page.locator(".spd").inner_text(), "50 km/h")
    check("the notice", page.locator("#nomap").inner_text(), "地图加载失败")
    check("html lang", page.evaluate("document.documentElement.lang"), "zh-Hans")
    b.close()

for f in fails: print("FAIL:", f)
print("live page:", "ok" if not fails else f"{len(fails)} failed")
sys.exit(1 if fails else 0)
