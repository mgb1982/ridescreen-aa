# The download for China passes on GitHub's file as it comes, and nothing else: runs src/apk.js in Chromium (Python Playwright).
#   py -3 -I -X utf8 telemetry/test/run_apk.py        (PLAYWRIGHT_CHROMIUM = path to the browser, optional)
# No network: GitHub is played here.
import os, sys
from playwright.sync_api import sync_playwright

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
SRC = open(os.path.join(ROOT, "src", "apk.js"), encoding="utf-8").read()
ORIGIN = "https://apk.test"
FILE = "https://github.com/mgb1982/ridescreen-china/releases/latest/download/RideScreen-china.apk"
PATH = "/apk/RideScreen-china.apk"

ASK = """async ([path, method, range, github]) => {
  const { handleApk } = await import('/apk.js');
  const asked = [];
  const get = async (u, o) => {
    asked.push([u, o.method, o.headers.Range || null]);
    if (github === 'down') throw new Error('no route');
    const part = o.headers.Range ? 'CDE' : 'ABCDEFGH';
    const headers = { ETag: '"1"', 'Content-Length': String(part.length), 'Set-Cookie': 'x=1', 'X-Other': 'y' };
    if (github === 206) headers['Content-Range'] = 'bytes 2-4/8';
    return new Response(o.method === 'HEAD' ? null : part, { status: github, headers });
  };
  const url = new URL(path, location.origin);
  const r = await handleApk(new Request(url, { method, headers: range ? { Range: range } : {} }), url, get);
  return { status: r.status, body: await r.text(), headers: Object.fromEntries(r.headers), asked };
}"""

fails, n = [], 0
def check(name, got, want):
    global n
    n += 1
    if got != want: fails.append(f"{name}: {got!r} != {want!r}")

with sync_playwright() as p:
    b = p.chromium.launch(executable_path=os.environ.get("PLAYWRIGHT_CHROMIUM") or None)
    page = b.new_page()
    page.route("**/*", lambda r: r.fulfill(content_type="text/javascript", body=SRC) if r.request.url.endswith("/apk.js")
               else r.fulfill(content_type="text/html", body="<!doctype html>"))
    page.goto(ORIGIN + "/")
    ask = lambda path, method="GET", range=None, github=200: page.evaluate(ASK, [path, method, range, github])

    r = ask(PATH)
    check("the file, whole", (r["status"], r["body"]), (200, "ABCDEFGH"))
    check("GitHub's latest file", r["asked"], [[FILE, "GET", None]])
    check("an installer, with its name", (r["headers"]["content-type"], r["headers"]["content-disposition"]),
          ("application/vnd.android.package-archive", 'attachment; filename="RideScreen-china.apk"'))
    check("size and mark, for the progress", (r["headers"].get("content-length"), r["headers"].get("etag")), ("8", '"1"'))
    check("none of the other headers", [h for h in ("x-other", "set-cookie") if h in r["headers"]], [])
    check("asked again next time: it may be another version", "no-cache" in r["headers"]["cache-control"], True)

    r = ask(PATH, range="bytes=2-4", github=206)
    check("a cut download goes on", (r["status"], r["body"], r["headers"].get("content-range")), (206, "CDE", "bytes 2-4/8"))
    check("the range is passed on", r["asked"][0][2], "bytes=2-4")

    r = ask(PATH, method="HEAD")
    check("only the headers", (r["status"], r["body"], r["asked"][0][1], r["headers"].get("content-length")), (200, "", "HEAD", "8"))

    for path in ("/apk/v3.1.apk", "/apk/RideScreen-AA-v3.1.apk", "/apk/RideScreen-china", "/apk/RideScreen-china.apk/x", "/apk/", "/apk/ridescreen-china.apk",
                 "/apk/x%2F..%2FRideScreen-china.apk", "/apk/../v1/export", "//apk/RideScreen-china.apk"):
        r = ask(path)
        check(f"nothing else: {path}", (r["status"], r["asked"]), (404, []))
    r = ask(PATH, method="POST")
    check("only to read", (r["status"], r["asked"]), (405, []))

    for github in (500, 403, 404, "down"):
        r = ask(PATH, github=github)
        check(f"GitHub {github}: the phone tries by itself", (r["status"], r["headers"].get("location")), (302, FILE))
    b.close()

print(f"{n - len(fails)}/{n}")
for f in fails: print("FAIL", f)
sys.exit(1 if fails else 0)
