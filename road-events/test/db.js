// A D1 of our own, on the SQLite of Node, with the tables of migrations/.
import { readFileSync } from "node:fs";
import { DatabaseSync } from "node:sqlite";

export function testDb() {
  const sqlite = new DatabaseSync(":memory:");
  sqlite.exec(readFileSync(new URL("../migrations/0001_init.sql", import.meta.url), "utf8"));
  return {
    sqlite,
    prepare(sql) {
      const statement = sqlite.prepare(sql);
      const bound = (args) => ({
        bind: (...values) => bound(values),
        first: async () => statement.get(...args) ?? null,
        all: async () => ({ results: statement.all(...args) }),
        run: async () => statement.run(...args),
      });
      return bound([]);
    },
  };
}
