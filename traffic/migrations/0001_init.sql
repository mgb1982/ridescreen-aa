-- How many requests HERE has had each day (UTC). Nothing else: no address, no place, no rider.
CREATE TABLE spent (day TEXT PRIMARY KEY, n INTEGER NOT NULL);

-- The last reading of each public source, ready to be handed over as it is.
CREATE TABLE feed (source TEXT PRIMARY KEY, at INTEGER NOT NULL, body TEXT NOT NULL);

-- Until when HERE is left alone, after it has said no (ms).
CREATE TABLE pause (id INTEGER PRIMARY KEY CHECK (id = 1), until INTEGER NOT NULL);
