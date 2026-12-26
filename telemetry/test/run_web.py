# Runs the website-counter tests in Chromium (Python Playwright), then checks the real SQL strings of src/web.js in SQLite:
#   py -3 -I -X utf8 telemetry\test\run_web.py        (PLAYWRIGHT_CHROMIUM = path to the chromium/headless shell, optional)
import functools, http.server, os, sqlite3, sys, threading
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

class H(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript", ".html": "text/html"}
    def log_message(self, *a): pass

class S(http.server.ThreadingHTTPServer):
    def handle_error(self, *a): pass

srv = S(("127.0.0.1", 0), functools.partial(H, directory=ROOT))
threading.Thread(target=srv.serve_forever, daemon=True).start()
url = f"http://127.0.0.1:{srv.server_address[1]}/test/web.html"

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None)
    page = b.new_page()
    logs = []
    page.on("console", lambda m: logs.append(m.text))
    page.on("pageerror", lambda e: logs.append("PAGEERROR " + str(e)))
    page.goto(url)
    try:
        page.wait_for_function("window.__done === true", timeout=60000)
    except Exception:
        print("timeout; console:", *logs, sep="\n  "); sys.exit(2)
    r = page.evaluate("window.__result")
    sql = page.evaluate("window.__sql")
    b.close()
srv.shutdown()

# ---- the real SQL, in SQLite
fails = []
def check(name, got, want):
    if got != want: fails.append(f"{name}: {got!r} != {want!r}")
db = sqlite3.connect(":memory:")
db.execute(open(os.path.join(ROOT, "migrations", "0006_web.sql"), encoding="utf-8").read())
def count(day, kind, key): db.execute(sql["count"], (day, kind, key))
for _ in range(2): count("2026-12-14", "dl", "arcade")
count("2026-12-14", "send", "arcade"); count("2026-12-15", "dl", "arcade")
check("agg", db.execute("select n from web_stats where day='2026-12-14' and kind='dl' and key='arcade'").fetchone(), (2,))
check("rows", db.execute("select count(*) from web_stats").fetchone(), (3,))
for i in range(305): count("2026-12-14", "big", f"p{i}")
check("cap rows", db.execute("select count(*) from web_stats where day='2026-12-14' and kind='big'").fetchone(), (301,))
check("cap other", db.execute("select n from web_stats where kind='big' and key='_other'").fetchone(), (5,))
count("2026-12-14", "big", "p0")
check("cap existing keeps counting", db.execute("select n from web_stats where kind='big' and key='p0'").fetchone(), (2,))
count("2026-12-14", "view", "/x/")
check("other kind own budget", db.execute("select n from web_stats where kind='view' and key='/x/'").fetchone(), (1,))
check("other day own budget", db.execute("select count(*) from web_stats where day='2026-12-15'").fetchone(), (1,))
db.execute("delete from web_stats")
for k, key, n in [("view", "/", 5), ("view", "/guia/", 3), ("visit", "/", 4), ("dl", "a", 2), ("send", "a", 3), ("big", "a", 9), ("dl", "b", 1), ("big", "b", 20), ("dl", "c", 9), ("appstore", "/ios/", 2), ("android", "/en/", 6), ("dl-ios", "b", 4), ("dl-android", "b", 7)]:
    for _ in range(n): count("2026-12-14", k, key)
for _ in range(7): count("2026-12-01", "view", "/old/")
check("totals", sorted(db.execute(sql["totals"], ("2026-12-08",)).fetchall()), [("android", 6), ("appstore", 2), ("dl", 12), ("dl-android", 7), ("dl-ios", 4), ("view", 8), ("visit", 4)])
check("pages", db.execute(sql["pages"], ("2026-12-08",)).fetchall(), [("/", 5), ("/guia/", 3)])
check("pages (wide window)", db.execute(sql["pages"], ("2026-11-01",)).fetchall()[:2], [("/old/", 7), ("/", 5)])
check("packs", db.execute(sql["packs"], ("2026-12-08",)).fetchall(), [("b", 1, 0, 20, 11), ("c", 9, 0, 0, 0), ("a", 2, 3, 9, 0)])
db.execute(sql["cleanup"], ("2026-12-10",))
check("cleanup", db.execute("select count(*) from web_stats where day < '2026-12-10'").fetchone(), (0,))
check("cleanup keeps", db.execute("select count(*) from web_stats").fetchone()[0] > 0, True)

for f in r["failures"]: print("FAIL:", f)
for f in fails: print("FAIL (sqlite):", f)
print(f"SUMMARY: {r['passed']} passed, {r['failed']} failed, {r['total']} total JS tests; sqlite checks: {'ok' if not fails else str(len(fails)) + ' failed'}")
sys.exit(1 if r["failed"] or fails else 0)
