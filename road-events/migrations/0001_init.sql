-- The last reading of each public source, ready to be handed over as it is. Nothing of who asks for it.
CREATE TABLE feed (source TEXT PRIMARY KEY, at INTEGER NOT NULL, body TEXT NOT NULL);
