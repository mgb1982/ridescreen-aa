# Runs the /v1/ping limit tests in Chromium: py -3 -I -X utf8 telemetry\test\run_ping.py
import functools, http.server, os, sys, threading
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))

class H(http.server.SimpleHTTPRequestHandler):
    extensions_map = {**http.server.SimpleHTTPRequestHandler.extensions_map, ".js": "text/javascript", ".html": "text/html"}
    def log_message(self, *a): pass

srv = http.server.ThreadingHTTPServer(("127.0.0.1", 0), functools.partial(H, directory=ROOT))
threading.Thread(target=srv.serve_forever, daemon=True).start()
with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None)
    page = b.new_page()
    page.goto(f"http://127.0.0.1:{srv.server_address[1]}/test/ping.html")
    page.wait_for_function("window.__done === true", timeout=60000)
    r = page.evaluate("window.__result")
    b.close()
print(f"{r['passed']}/{r['total']}", *r["failures"], sep="\n  ")
sys.exit(1 if r["failed"] else 0)
