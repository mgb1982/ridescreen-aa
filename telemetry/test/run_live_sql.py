# Runs every SQL statement of src/live.js against real SQLite with the real migration:
#   py -3 -I -X utf8 telemetry/test/run_live_sql.py
import os, re, sqlite3

ROOT = os.path.abspath(os.path.join(os.path.dirname(__file__), ".."))
src = open(os.path.join(ROOT, "src", "live.js"), encoding="utf-8").read()
sql = [s for s in re.findall(r'prepare\(\s*"([^"]+)"', src) if " rate " not in s]
one = lambda start: next(s for s in sql if s.startswith(start))
db = sqlite3.connect(":memory:")
db.executescript(open(os.path.join(ROOT, "migrations", "0003_live.sql"), encoding="utf-8").read())

for s in sql:
    db.execute("EXPLAIN " + s, [None] * (1 if "?1" in s else s.count("?")))

db.execute(one("INSERT INTO live ("), ("a", "h", "Ana", 1, 1000))
def put(ts):
    db.execute(one("UPDATE live SET lat = ?"), (41.5, 2.1, 50, ts, ts, "a"))
    db.execute(one("INSERT INTO live_points"), (ts, 41.5, 2.1, "a"))
row = lambda: db.execute("SELECT lat, last_ts, ended_at FROM live WHERE id = 'a'").fetchone()
points = lambda: db.execute("SELECT id, ts, lat, lon FROM live_points").fetchall()
put(5)
assert points() == [("a", 5, 41.5, 2.1)] and row() == (41.5, 5, None)
db.execute(one("UPDATE live SET ended_at"), (9, "a"))
db.execute(one("DELETE FROM live_points"), ("a",))
db.execute(one("UPDATE live SET lat = NULL"), ("a",))
assert points() == [] and row() == (None, None, 9)
put(10)
assert points() == [] and row() == (None, None, 9), "a late position was stored after the end"
db.execute(one("UPDATE live SET ended_at"), (99, "a"))
assert row()[2] == 9, "ending twice moved the end"
print("live SQL ok:", len(sql), "statements")
