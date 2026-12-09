#!/usr/bin/env python3
"""Simulates N riders of a RideScreen group ride against a TEST deployment (standard library only).

  py -3 -I -X utf8 telemetry/tools/sim_group.py https://<test-worker>.workers.dev --yes-test-url [--riders 3] [--minutes 3] [--every 10]

Creates a group, joins the other riders, every `--every` seconds each rider posts its position (moving east along a
line, about 60 km/h, riders 150 m apart) and prints what it sees; at the end everybody leaves and the creator ends
the group. Do not point it at the production Worker: it burns requests of the same free-plan quota.
"""
import argparse, json, sys, threading, time, urllib.request, urllib.error

PROTO = "1"


def call(base, path, body=None, token=None):
    headers = {"content-type": "application/json", "x-rs-proto": PROTO, "user-agent": "rs-group-sim/1"}
    if token:
        headers["authorization"] = "Bearer " + token
    req = urllib.request.Request(base + path, data=json.dumps(body or {}).encode(), headers=headers, method="POST")
    try:
        with urllib.request.urlopen(req, timeout=15) as r:
            return r.status, json.loads(r.read() or b"{}")
    except urllib.error.HTTPError as e:
        try:
            return e.code, json.loads(e.read() or b"{}")
        except Exception:
            return e.code, {"error": "non-json"}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("base", help="base URL of a test deployment, e.g. https://x.workers.dev")
    ap.add_argument("--yes-test-url", action="store_true", help="confirm this is NOT the production Worker")
    ap.add_argument("--riders", type=int, default=3)
    ap.add_argument("--minutes", type=float, default=3)
    ap.add_argument("--every", type=float, default=10)
    a = ap.parse_args()
    if not a.yes_test_url:
        sys.exit("refusing to run without --yes-test-url (this must be a test deployment)")
    a.every = max(a.every, 3.0)  # the server stores at most one position per rider every 3 s
    base = a.base.rstrip("/")
    n = max(1, min(a.riders, 12))

    st, c = call(base, "/v2/grp", {"display": "Sim 1"})
    if st != 200:
        sys.exit(f"create failed: {st} {c}")
    code = c["code"].replace("-", "")
    riders = [{"name": "Sim 1", "id": c["riderId"], "token": c["token"]}]
    print(f"group {c['code']} expires {time.strftime('%H:%M:%S', time.localtime(c['expiresAt'] / 1000))} limits {c['limits']}")
    for i in range(2, n + 1):
        st, j = call(base, f"/v2/grp/{code}/join", {"display": f"Sim {i}"})
        if st != 200:
            print(f"join {i} failed: {st} {j}")
            continue
        riders.append({"name": f"Sim {i}", "id": j["riderId"], "token": j["token"]})

    lock = threading.Lock()
    stop = time.time() + a.minutes * 60

    def run(idx, r):
        k = 0
        while time.time() < stop:
            now_ms = int(time.time() * 1000)
            lat, lon = 41.3900 + idx * 0.00002, 2.1600 + k * 0.00015 - idx * 0.002  # ~60 km/h east, 150 m apart
            st, d = call(base, f"/v2/grp/{code}/pos", {"lat": lat, "lon": lon, "spd": 60, "hdg": 90, "ts": now_ms}, r["token"])
            with lock:
                if st == 200:
                    others = ", ".join(f"{m['n']}:{m['st']}" for m in d["members"] if m["id"] != r["id"])
                    print(f"[{r['name']}] t+{k * a.every:>4.0f}s ok{' (throttled)' if d.get('throttled') else ''} sees {others}")
                else:
                    print(f"[{r['name']}] t+{k * a.every:>4.0f}s HTTP {st} {d}")
            k += 1
            time.sleep(a.every)

    ts = [threading.Thread(target=run, args=(i, r)) for i, r in enumerate(riders)]
    for t in ts:
        t.start()
    for t in ts:
        t.join()
    for r in riders[1:]:
        print(r["name"], "leave", call(base, f"/v2/grp/{code}/leave", token=r["token"])[0])
    print("end by creator", call(base, f"/v2/grp/{code}/end", token=riders[0]["token"]))


if __name__ == "__main__":
    main()
