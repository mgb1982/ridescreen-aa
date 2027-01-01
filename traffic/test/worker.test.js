import assert from "node:assert/strict";
import { readFileSync } from "node:fs";
import { beforeEach, test } from "node:test";
import { hereUrl } from "../src/here.js";
import worker, { refresh, SOURCES } from "../src/index.js";
import { testDb } from "./db.js";

const ASK = { from: [41.38, 2.17], to: [41.98, 2.82], course: 92.4, avoid: ["tolls"], lang: "es", alternatives: 2 };
let env, asked, answers;

beforeEach(() => {
  env = { DB: testDb(), HERE_API_KEY: "not-a-key", HERE_MONTHLY_LIMIT: "100000" };
  asked = [];
  answers = [];
  globalThis.fetch = async (url) => {
    asked.push(String(url));
    const next = answers.shift() ?? new Response('{"routes":[1]}');
    if (next instanceof Error) throw next;
    return next;
  };
});
const post = (body, headers = {}) =>
  worker.fetch(new Request("https://x/route", { method: "POST", body: typeof body === "string" ? body : JSON.stringify(body), headers }), env);
const spent = () => env.DB.sqlite.prepare("SELECT COALESCE(SUM(n), 0) AS n FROM spent").get().n;

test("what is asked of HERE", () => {
  const query = new URL(hereUrl(ASK, "k")).searchParams;
  assert.equal(query.get("origin"), "41.38000,2.17000;course=92");
  assert.equal(query.get("destination"), "41.98000,2.82000");
  assert.equal(query.get("avoid[features]"), "tollRoad");
  assert.equal(query.get("alternatives"), "2");
  assert.equal(query.get("lang"), "es");
  const stops = new URL(hereUrl({ ...ASK, via: [[41.5, 2.3], [41.6, 2.4]] }, "k")).searchParams;
  assert.deepEqual(stops.getAll("via"), ["41.50000,2.30000!passThrough=true", "41.60000,2.40000!passThrough=true"]);
  assert.equal(stops.get("alternatives"), null);
  for (const wrong of [null, {}, { from: [1, 2] }, { from: [91, 2], to: [1, 2] }, { ...ASK, via: [["a", 1]] }, { ...ASK, via: Array(21).fill([1, 2]) }]) {
    assert.equal(hereUrl(wrong, "k"), null);
  }
  assert.equal(new URL(hereUrl({ ...ASK, lang: "es&x=1", avoid: ["everything"] }, "k")).searchParams.get("lang"), "en");
});

test("the answer of HERE comes as it is, and counts as one", async () => {
  const answer = await post(ASK);
  assert.equal(answer.status, 200);
  assert.equal(await answer.text(), '{"routes":[1]}');
  assert.equal(spent(), 1);
});

test("with no key, or with the limit at zero, nobody is asked", async () => {
  delete env.HERE_API_KEY;
  assert.equal((await post(ASK)).status, 503);
  env.HERE_API_KEY = "k";
  env.HERE_MONTHLY_LIMIT = "0";
  assert.equal((await post(ASK)).status, 503);
  assert.deepEqual(asked, []);
});

test("what makes no sense does not use up a request", async () => {
  for (const body of ["", "{", "null", JSON.stringify({ from: [1, 2] }), JSON.stringify({ ...ASK, x: "y".repeat(5000) })]) {
    assert.equal((await post(body)).status, 400);
  }
  assert.equal(spent(), 0);
  assert.deepEqual(asked, []);
});

test("when today's share is gone it says so, with the time left, and HERE is not asked", async () => {
  env.HERE_MONTHLY_LIMIT = "31"; // one a day, or two at the end of a short month
  for (let i = 0; i < 40; i++) await post(ASK);
  const before = asked.length;
  const answer = await post(ASK);
  assert.equal(answer.status, 429);
  const { retry } = await answer.json();
  assert.equal(answer.headers.get("Retry-After"), String(retry));
  assert.ok(retry > 0 && retry <= 86_400);
  assert.equal(asked.length, before);
  assert.ok(before <= 31);
});

test("a course that HERE refuses is left out, and that counts as two", async () => {
  answers = [new Response("{}", { status: 400 })];
  assert.equal((await post(ASK)).status, 200);
  assert.match(asked[0], /course/);
  assert.doesNotMatch(asked[1], /course/);
  assert.equal(spent(), 2);
});

test("when HERE says it is enough, it is left alone for a while", async () => {
  answers = [new Response("{}", { status: 429 })];
  const answer = await post(ASK);
  assert.equal(answer.status, 503);
  assert.equal((await answer.json()).retry, 3600);
  await post(ASK);
  assert.equal(asked.length, 1);
  assert.equal(spent(), 1);
});

test("HERE down", async () => {
  answers = [new Error("no answer"), new Response("x", { status: 500 })];
  assert.equal((await post(ASK)).status, 502);
  assert.equal((await post(ASK)).status, 502);
});

test("the same address cannot take them all", async () => {
  env.PER_ADDRESS = { limit: async ({ key }) => ({ success: key !== "1.2.3.4" }) };
  assert.equal((await post(ASK, { "CF-Connecting-IP": "1.2.3.4" })).status, 429);
  assert.equal((await post(ASK, { "CF-Connecting-IP": "1.2.3.5" })).status, 200);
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

test("anything else", async () => {
  assert.equal((await worker.fetch(new Request("https://x/"), env)).status, 404);
  assert.equal((await worker.fetch(new Request("https://x/route"), env)).status, 404);
});
