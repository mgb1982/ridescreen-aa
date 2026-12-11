# Runs the group-rides tests in Chromium (Python Playwright), no Node needed:
#   py -3 -I -X utf8 telemetry\test\run_playwright.py
# Serves telemetry/ on 127.0.0.1 and loads test/index.html (ES modules).
import functools, http.server, os, sys, threading
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

class H(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript", ".html": "text/html"}
    def log_message(self, *a): pass

class S(http.server.ThreadingHTTPServer):
    def handle_error(self, *a): pass

srv = S(("127.0.0.1", 0), functools.partial(H, directory=ROOT))
threading.Thread(target=srv.serve_forever, daemon=True).start()
url = f"http://127.0.0.1:{srv.server_address[1]}/test/index.html"

with sync_playwright() as p:
    # Use PLAYWRIGHT_CHROMIUM env var (path to chrome.exe / headless shell) when the installed browser build
    # differs from the one this playwright package expects.
    exe = os.environ.get("PLAYWRIGHT_CHROMIUM") or None
    b = p.chromium.launch(executable_path=exe)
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
    b.close()
srv.shutdown()
for f in r["failures"]:
    print("FAIL:", f)
for n in r.get("notes", []):
    print("NOTE:", n)
print(f"SUMMARY: {r['passed']} passed, {r['failed']} failed, {r['total']} total")
sys.exit(1 if r["failed"] else 0)
