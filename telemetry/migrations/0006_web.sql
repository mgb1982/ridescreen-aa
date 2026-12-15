-- Anonymous website counters (src/web.js): daily totals per kind and key, nothing else.
-- kind: dl | send | big (key = dash pack id) · view | visit (key = page path). Rows older than 400 days are deleted weekly.
CREATE TABLE IF NOT EXISTS web_stats (day TEXT NOT NULL, kind TEXT NOT NULL, key TEXT NOT NULL, n INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (day, kind, key));
