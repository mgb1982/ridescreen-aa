# Browser check of site/s.js and the dash-pack page hooks (Python Playwright, no Node):
#   py -3 -I -X utf8 telemetry\test\run_site.py        (PLAYWRIGHT_CHROMIUM = chromium/headless shell path, optional)
# Serves site/ on 127.0.0.1 with s.js's endpoint pointing at a local collector (the same replace + <script> injection that
# .github/workflows/pages.yml does at deploy time) and checks what the page sends.
import functools, http.server, json, os, sys, threading, time
from playwright.sync_api import sync_playwright

SITE = os.path.abspath(os.path.join(os.path.dirname(__file__), "..", "..", "site"))
got = []  # bodies the collector received

class Collector(http.server.BaseHTTPRequestHandler):
    def do_POST(self):
        n = int(self.headers.get("content-length") or 0)
        got.append({"body": self.rfile.read(n).decode(), "ctype": self.headers.get("content-type"), "path": self.path})
        self.send_response(204); self.send_header("access-control-allow-origin", "*"); self.end_headers()
    def do_OPTIONS(self):
        self.send_response(204); self.send_header("access-control-allow-origin", "*"); self.send_header("access-control-allow-headers", "content-type"); self.end_headers()
    def log_message(self, *a): pass

col = http.server.ThreadingHTTPServer(("127.0.0.1", 0), Collector)
threading.Thread(target=col.serve_forever, daemon=True).start()
ENDPOINT = f"http://127.0.0.1:{col.server_address[1]}"

class Site(http.server.SimpleHTTPRequestHandler):
    def log_message(self, *a): pass
    def do_GET(self):
        p = self.path.split("?")[0]
        if p == "/s.js":
            data = open(os.path.join(SITE, "s.js"), encoding="utf-8").read().replace("__TELEMETRY_URL__", ENDPOINT).encode()
            return self.out(data, "text/javascript")
        if p.endswith("/") or p.endswith(".html"):
            f = os.path.join(SITE, p.lstrip("/"), "index.html") if p.endswith("/") else os.path.join(SITE, p.lstrip("/"))
            if os.path.isfile(f):
                html = open(f, encoding="utf-8").read().replace("</head>", '<script defer src="/s.js"></script></head>', 1).encode()
                return self.out(html, "text/html; charset=utf-8")
        return super().do_GET()
    def out(self, data, ctype):
        self.send_response(200); self.send_header("content-type", ctype); self.send_header("content-length", str(len(data))); self.end_headers(); self.wfile.write(data)

class S(http.server.ThreadingHTTPServer):
    request_queue_size = 256  # the gallery asks for more than a hundred pictures at once
    def handle_error(self, *a): pass
srv = S(("127.0.0.1", 0), functools.partial(Site, directory=SITE))
threading.Thread(target=srv.serve_forever, daemon=True).start()
BASE = f"http://127.0.0.1:{srv.server_address[1]}"

results = []
def check(name, cond, extra=""):
    results.append((name, bool(cond), extra))
def events(want=0):
    """What the collector got. Beacons can take seconds on a slow PC: wait for `want` of them, then a bit more for extra ones."""
    end = time.time() + 15
    while len(got) < want and time.time() < end: time.sleep(0.05)
    time.sleep(1.0)
    return [json.loads(g["body"]) for g in got]
def reset(): got.clear()

TEST = "window.__rsStatTest = true;"
with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None, args=["--unsafely-treat-insecure-origin-as-secure",
        "--host-resolver-rules=MAP apps.apple.com ~NOTFOUND, MAP github.com ~NOTFOUND"])  # the stores are never contacted
    # 1) first load: view + visit; reload in the same tab: view only
    ctx = b.new_context(accept_downloads=True)
    ctx.add_init_script(TEST)
    pg = ctx.new_page(); errs = []
    pg.on("pageerror", lambda e: errs.append(str(e)))
    pg.goto(BASE + "/dashpacks/"); pg.wait_for_load_state("load")
    ev = events()
    check("first load: one view and one visit", sorted(e["k"] for e in ev) == ["view", "visit"] and all(e["p"] == "/dashpacks/" for e in ev), ev)
    check("beacon is text/plain (no preflight)", all((g["ctype"] or "").startswith("text/plain") for g in got), [g["ctype"] for g in got])
    check("posts go to /v1/web", all(g["path"] == "/v1/web" for g in got))
    reset(); pg.reload(); pg.wait_for_load_state("load"); ev = events()
    check("reload in the same tab: only a view", [e["k"] for e in ev] == ["view"], ev)
    # 2) open a design from its card (the buttons live in the open design since the gallery of 23 Dec 2026)
    reset()
    pg.locator(".pack:visible h3 a").first.click()
    pg.wait_for_selector("dialog[open] a[download]")
    pid = pg.locator("dialog[open] a[download]").first.get_attribute("href").split("/")[-1].replace(".rsdash", "")
    ev = events()
    check("opening a card counts big with the pack id", ev == [{"k": "big", "id": pid}], ev)
    # 3) plain download link
    reset()
    with pg.expect_download():
        pg.locator("dialog[open] a[download]").first.click()
    ev = events()
    check("clicking a download link counts dl with the pack id", ev == [{"k": "dl", "id": pid}], ev)
    # 4) send: fallback download (headless has no file share) counts dl once
    reset()
    with pg.expect_download():
        pg.locator("dialog[open] .send").first.click()
    ev = events()
    check("Enviar with no share sheet falls back to a download: one dl", ev == [{"k": "dl", "id": pid}], ev)
    # 5) send: share resolves -> send; cancelled share -> nothing
    pg.evaluate("navigator.canShare = () => true; navigator.share = () => Promise.resolve();")
    reset(); pg.locator("dialog[open] .send").first.click(); ev = events()
    check("share sheet resolved: one send, no dl", ev == [{"k": "send", "id": pid}], ev)
    pg.evaluate("void (navigator.share = () => Promise.reject(Object.assign(new Error('x'), {name: 'AbortError'})))")
    reset(); pg.locator("dialog[open] .send").first.click(); ev = events()
    check("cancelled share (AbortError): nothing counted", ev == [], ev)
    check("no page errors", not errs, errs)
    # 6) a new tab (new context = new sessionStorage) visits again; other page works too
    reset(); pg2 = ctx.new_page(); pg2.goto(BASE + "/guia/"); pg2.wait_for_load_state("load"); ev = events()
    check("another tab of the same context: view + visit for /guia/", sorted(e["k"] for e in ev) == ["view", "visit"] and all(e["p"] in ("/guia/", "/en/guide/") for e in ev), ev)  # /guia/ may redirect to the visitor language
    # 6b) the download buttons: every App Store / Android releases link of these pages counts once, with its page; the
    #     repository link, a right click and other links do not.
    ctx.add_init_script("document.addEventListener('click', e => { const a = e.target.closest && e.target.closest('a[href]'); if (a) e.preventDefault(); });")
    for lang in ("", "en/", "ca/", "it/", "el/", "ru/", "de/", "fr/", "pt/", "th/"):
        path = "/" + lang
        pg3 = ctx.new_page(); pg3.add_init_script(f"localStorage.setItem('rs_lang', '{lang.strip('/') or 'es'}')")
        reset(); pg3.goto(BASE + path); pg3.wait_for_load_state("load"); events(2)
        for kind, sel in (("appstore", "a[href^='https://apps.apple.com/']"), ("android", "a[href*='/ridescreen-aa/releases']")):
            n = pg3.locator(sel).count(); reset()
            pg3.eval_on_selector_all(sel, "as => as.forEach(a => (a.querySelector('*') || a).dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true})))")
            ev = events(n)
            check(f"{path}: {n} {kind} links, one event each with the page", n > 0 and ev == [{"k": kind, "p": path}] * n, ev)
        reset()
        pg3.eval_on_selector_all("a[href]", "as => as.filter(a => !/apps\\.apple\\.com|ridescreen-aa\\/releases/.test(a.href)).forEach(a => a.dispatchEvent(new MouseEvent('click', {bubbles: true, cancelable: true})))")
        check(f"{path}: the other links count nothing", events() == [], events())
        pg3.close()
    reset(); pg4 = ctx.new_page(); pg4.goto(BASE + "/ios/"); pg4.wait_for_load_state("load"); events(2); where = pg4.evaluate("location.pathname"); reset()
    pg4.eval_on_selector("a[href^='https://apps.apple.com/']", "a => { for (const b of [1, 2]) a.dispatchEvent(new MouseEvent('auxclick', {bubbles: true, cancelable: true, button: b})); }")
    ev = events(1)
    check("middle click counts, right click does not", ev == [{"k": "appstore", "p": where}], ev)
    ctx.close()
    # 7) Do Not Track / Global Privacy Control: nothing, and rsStat is not even defined
    for label, js in [("doNotTrack=1", "Object.defineProperty(navigator,'doNotTrack',{get:()=>'1'});"), ("globalPrivacyControl", "Object.defineProperty(navigator,'globalPrivacyControl',{get:()=>true});")]:
        c2 = b.new_context(); c2.add_init_script(TEST + js); q = c2.new_page(); reset()
        q.goto(BASE + "/dashpacks/"); q.wait_for_load_state("load")
        q.eval_on_selector("a[download]", "a => a.addEventListener('click', e => e.preventDefault())")
        q.eval_on_selector("a[download]", "a => a.click()")
        check(label + ": nothing sent", events() == [] and q.evaluate("typeof window.rsStat") == "undefined", events())
        c2.close()
    # 8) localhost without the test override, and an unreplaced placeholder: no-ops
    c3 = b.new_context(); q = c3.new_page(); reset(); q.goto(BASE + "/dashpacks/"); q.wait_for_load_state("load")
    check("localhost without the test flag: nothing sent", events() == [] and q.evaluate("typeof window.rsStat") == "undefined")
    c3.close()
    c4 = b.new_context(); c4.add_init_script(TEST); q = c4.new_page(); reset()
    q.route("**/s.js", lambda r: r.fulfill(status=200, content_type="text/javascript", body=open(os.path.join(SITE, "s.js"), encoding="utf-8").read()))
    q.goto(BASE + "/dashpacks/"); q.wait_for_load_state("load")
    check("placeholder not replaced: nothing sent, no errors", events() == [] and q.evaluate("typeof window.rsStat") == "undefined")
    q.eval_on_selector("a[download]", "a => a.addEventListener('click', e => e.preventDefault())")
    q.eval_on_selector("a[download]", "a => a.click()")  # page code must not break without rsStat
    check("download click without s.js loaded does not throw", events() == [])
    c4.close()
    b.close()
srv.shutdown(); col.shutdown()
bad = 0
for n, okk, extra in results:
    print(("PASS " if okk else "FAIL ") + n + ("" if okk else "  -> " + str(extra))); bad += (not okk)
print(f"SUMMARY: {len(results) - bad} passed, {bad} failed, {len(results)} total")
sys.exit(1 if bad else 0)
