import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { beforeEach, test } from "node:test";
import worker, { refresh, SOURCES } from "../src/index.js";
import { testDb } from "./db.js";

let env, asked, answers;

beforeEach(() => {
  env = { DB: testDb() };
  env.SELF = { fetch: (url, init) => worker.fetch(new Request(url, init), env) };
  asked = [];
  answers = [];
  globalThis.fetch = async (url) => {
    asked.push(String(url));
    const next = answers.shift() ?? new Response("");
    if (next instanceof Error) throw next;
    return next;
  };
});

test("the lists, as they were last read", async () => {
  const sample = (name) => readFileSync(new URL(`data/${name}`, import.meta.url), "utf8");
  const now = Date.parse("2027-01-01T11:55:00Z");
  for (const [name, file] of [["dgt", "dgt.xml"], ["sct", "sct.xml"], ["bcn", "barcelona.dat"], ["madrid", "madrid.xml"]]) {
    answers = [new Response(sample(file))];
    await refresh(SOURCES.find((s) => s.name === name), env, now);
  }
  const answer = await worker.fetch(new Request("https://x/events"), env);
  const { v, feeds } = await answer.json();
  assert.equal(v, 1);
  assert.deepEqual(feeds.map((f) => f.source).sort(), ["bcn", "dgt", "madrid", "sct"]);
  for (const f of feeds) {
    assert.equal(f.at, now / 1000);
    assert.ok(f.events.length > 0, f.source);
  }
});

test("an error page does not wipe the list that was there", async () => {
  const dgt = SOURCES[0];
  env.DB.sqlite.prepare("INSERT INTO feed VALUES ('dgt', 1, '[7]')").run();
  for (const bad of [new Response("<html>down</html>"), new Response("", { status: 503 })]) {
    answers = [bad];
    await assert.rejects(refresh(dgt, env, Date.now()));
  }
  assert.equal(env.DB.sqlite.prepare("SELECT body FROM feed").get().body, "[7]");
});

test("each source in its minute, and one to rest", async () => {
  for (let minute = 0; minute < 5; minute++) {
    answers = [new Response("")];
    await worker.scheduled({ scheduledTime: Date.UTC(2027, 0, 1, 12, minute) }, env).catch(() => {});
  }
  assert.deepEqual(asked, SOURCES.map((s) => s.url));
});

test("a source that does not answer is told as a failure of the cron", async () => {
  answers = [new Response("", { status: 403 })];
  await assert.rejects(worker.scheduled({ scheduledTime: Date.UTC(2027, 0, 1, 12, 0) }, env), /dgt: HTTP 403/);
});

test("from outside nobody can make it read", async () => {
  for (const s of SOURCES) assert.equal((await worker.fetch(new Request(`https://x/${s.name}`, { method: "POST" }), env)).status, 404);
  assert.deepEqual(asked, []);
});

test("anything else", async () => {
  assert.equal((await worker.fetch(new Request("https://x/"), env)).status, 404);
  assert.equal((await worker.fetch(new Request("https://x/events", { method: "POST" }), env)).status, 404);
});
