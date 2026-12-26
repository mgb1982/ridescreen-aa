# Runs the tests of the fuel source Worker in Chromium (Python Playwright):
#   py -3 -I -X utf8 fuel-source\test\run_fuel.py        (PLAYWRIGHT_CHROMIUM = path to the chromium/headless shell, optional)
import functools, http.server, os, sys, threading
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))


class H(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript", ".html": "text/html"}

    def log_message(self, *a):
        pass


srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(H, directory=ROOT))
threading.Thread(target=srv.serve_forever, daemon=True).start()

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None)
    page = b.new_page()
    logs = []
    page.on("console", lambda m: logs.append(m.text))
    page.on("pageerror", lambda e: logs.append("PAGEERROR " + str(e)))
    page.goto(f"http://127.0.0.1:{srv.server_address[1]}/test/fuel.html")
    try:
        page.wait_for_function("window.__done === true", timeout=60000)
    except Exception:
        print("timeout; console:", *logs, sep="\n  ")
        sys.exit(2)
    r = page.evaluate("window.__result")
    b.close()
srv.shutdown()

for f in r["failures"]:
    print("FAIL", f)
print(f"{r['passed']} passed, {r['failed']} failed")
sys.exit(1 if r["failed"] else 0)
