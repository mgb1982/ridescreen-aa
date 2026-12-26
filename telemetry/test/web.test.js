// Website counter tests (src/web.js) against an in-memory D1 stand-in. Runs in Chromium via run_web.py (no Node on the dev PC).
// The stand-in re-implements the SQL semantics of web.js; run_web.py also runs the real SQL strings in SQLite (Python) to check them.
import worker from "../src/index.js";
import { RateGuard } from "../src/grp/guard.js";
import { FakeNamespace } from "./mock.js";
import { SQL, normPath, dayOf, resetBudget } from "../src/web.js";
import { parsePricesTime, fuelWarning, checkFuel } from "../src/fuel.js";

export { SQL };
const T0 = Date.UTC(2026, 11, 14, 10, 0, 0);
const BASE = "https://t.example";
const UA = "Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 Safari/604.1";

function webDb() {
  const rows = new Map(); // day|kind|key -> n
  const key = (d, k, x) => d + "|" + k + "|" + x;
  const split = (s) => s.split("|");
  const live = [...[]];
  const run = (sql, a) => {
    if (sql === SQL.count) {
      const [day, kind, k] = a;
      let use = k;
      const exists = rows.has(key(day, kind, k));
      let distinct = 0;
      for (const kk of rows.keys()) { const [d, kd, x] = split(kk); if (d === day && kd === kind && x !== "_other") distinct++; }
      if (!exists && distinct >= 300) use = "_other";
      rows.set(key(day, kind, use), (rows.get(key(day, kind, use)) || 0) + 1);
      return { results: [] };
    }
    const agg = (pred) => { const m = new Map(); for (const [kk, n] of rows) { const [d, kd, x] = split(kk); if (d >= a[0] && pred(kd)) { const o = m.get(x) || { key: x, dl: 0, send: 0, big: 0, app: 0, n: 0 }; o.n += n; if (kd in o) o[kd] += n; if (kd.startsWith("dl-")) o.app += n; m.set(x, o); } } return [...m.values()]; };
    if (sql === SQL.totals) {
      const t = {}; for (const [kk, n] of rows) { const [d, kd] = split(kk); if (d >= a[0] && ["view", "visit", "appstore", "android", "dl", "dl-ios", "dl-android"].includes(kd)) t[kd] = (t[kd] || 0) + n; }
      return { results: Object.entries(t).map(([kind, n]) => ({ kind, n })) };
    }
    if (sql === SQL.pages) return { results: agg((k) => k === "view").map(({ key, n }) => ({ key, n })).sort((p, q) => q.n - p.n || (p.key < q.key ? -1 : 1)).slice(0, 8) };
    if (sql === SQL.packs) return { results: agg((k) => ["dl", "send", "big", "dl-ios", "dl-android"].includes(k)).sort((p, q) => q.dl + q.send + q.app - (p.dl + p.send + p.app) || q.big - p.big || (p.key < q.key ? -1 : 1)).slice(0, 15) };
    if (sql === SQL.cleanup) { for (const kk of [...rows.keys()]) if (split(kk)[0] < a[0]) rows.delete(kk); return { results: [] }; }
    throw new Error("unexpected SQL in web test: " + sql.slice(0, 60));
  };
  return {
    rows,
    prepare(sql) { return { bind: (...a) => ({ run: async () => run(sql, a), all: async () => run(sql, a), first: async () => run(sql, a) }) }; },
    get: (d, k, x) => rows.get(key(d, k, x)) || 0,
  };
}

function mk(extra = {}) {
  const clock = { t: T0 };
  const env = { __now: () => clock.t, ...extra };
  env.DB = webDb();
  resetBudget();
  const sent = [];
  async function post(body, { origin = "https://ridescreen.app", ua = UA, ip = "1.1.1.1", method = "POST", raw, headers = {} } = {}) {
    const h = { "cf-connecting-ip": ip, ...headers };
    if (origin !== null) h.origin = origin;
    if (ua !== null) h["user-agent"] = ua;
    // A plain object instead of `new Request`: browsers drop Origin / User-Agent from Request headers (forbidden names), the Worker gets them.
    const text = method === "GET" ? "" : raw !== undefined ? raw : typeof body === "string" ? body : JSON.stringify(body);
    const bytes = new TextEncoder().encode(text);
    if (bytes.length && !("content-length" in h)) h["content-length"] = String(bytes.length);
    const lower = Object.fromEntries(Object.entries(h).map(([k, v]) => [k.toLowerCase(), v]));
    const req = { method, url: BASE + "/v1/web", headers: { get: (n) => lower[n.toLowerCase()] ?? null }, body: method === "GET" ? null : new Blob([bytes]).stream(), text: async () => text };
    const res = await worker.fetch(req, env, { waitUntil() {} });
    return res;
  }
  return { clock, env, post, db: env.DB };
}

const tests = [];
const test = (n, f) => tests.push([n, f]);
const eq = (a, b, m) => { if (JSON.stringify(a) !== JSON.stringify(b)) throw new Error((m || "eq") + ": " + JSON.stringify(a) + " !== " + JSON.stringify(b)); };
const ok = (c, m) => { if (!c) throw new Error(m || "not ok"); };
const DAY = "2026-12-14";

test("valid events are counted and aggregated per day, kind and key", async () => {
  const { post, db } = mk();
  for (const b of [{ k: "dl", id: "arcade" }, { k: "dl", id: "arcade" }, { k: "send", id: "arcade" }, { k: "big", id: "cinta" }, { k: "view", p: "/dashpacks/" }, { k: "view", p: "/dashpacks/" }, { k: "visit", p: "/guia/" }, { k: "appstore", p: "/ios/" }, { k: "android", p: "/en/" }, { k: "android", p: "/en/" }]) {
    const r = await post(b);
    eq(r.status, 204);
  }
  eq(db.get(DAY, "dl", "arcade"), 2); eq(db.get(DAY, "send", "arcade"), 1); eq(db.get(DAY, "big", "cinta"), 1);
  eq(db.get(DAY, "view", "/dashpacks/"), 2); eq(db.get(DAY, "visit", "/guia/"), 1);
  eq(db.get(DAY, "appstore", "/ios/"), 1); eq(db.get(DAY, "android", "/en/"), 2);
  eq(db.rows.size, 7);
});

test("a new UTC day starts new rows", async () => {
  const { post, db, clock } = mk();
  await post({ k: "dl", id: "a" });
  clock.t = Date.UTC(2026, 11, 15, 0, 0, 1);
  await post({ k: "dl", id: "a" });
  eq(db.get("2026-12-14", "dl", "a"), 1); eq(db.get("2026-12-15", "dl", "a"), 1);
});

test("response: 204, CORS echo of the allowed origin, no-store, empty body", async () => {
  const { post } = mk();
  const r = await post({ k: "view", p: "/" });
  eq(r.status, 204);
  eq(r.headers.get("access-control-allow-origin"), "https://ridescreen.app");
  eq(r.headers.get("cache-control"), "no-store");
  eq(await r.text(), "");
});

test("sendBeacon style: text/plain body is accepted", async () => {
  const { post, db } = mk();
  await post(null, { raw: '{"k":"dl","id":"x-1"}', headers: { "content-type": "text/plain;charset=UTF-8" } });
  eq(db.get(DAY, "dl", "x-1"), 1);
});

test("OPTIONS preflight: 204 with CORS for the site, none for others", async () => {
  const { post } = mk();
  const r = await post(null, { method: "OPTIONS" });
  eq(r.status, 204); eq(r.headers.get("access-control-allow-origin"), "https://ridescreen.app"); ok(/POST/.test(r.headers.get("access-control-allow-methods")));
  const o = await post(null, { method: "OPTIONS", origin: "https://evil.example" });
  eq(o.status, 204); eq(o.headers.get("access-control-allow-origin"), null);
});

test("wrong or missing origin stores nothing, still 204 without CORS header", async () => {
  const { post, db } = mk();
  for (const origin of ["https://evil.example", "https://ridescreen.app.evil.example", "http://ridescreen.app", "https://www.ridescreen.app", "https://ridescreen.app/", "http://localhost:8000", "http://127.0.0.1:5000", null]) {
    const r = await post({ k: "dl", id: "arcade" }, { origin });
    eq(r.status, 204, String(origin)); eq(r.headers.get("access-control-allow-origin"), null, String(origin));
  }
  eq(db.rows.size, 0);
});

test("apps' galleries: dl-ios and dl-android count without an Origin, and only then", async () => {
  const { post, db } = mk();
  const ios = { origin: null, ua: "RideScreen/57 CFNetwork/3826 Darwin/26.0.0" }, and = { origin: null, ua: "RideScreen-AA" };
  await post({ k: "dl-ios", id: "arcade" }, ios); await post({ k: "dl-ios", id: "arcade" }, ios);
  await post({ k: "dl-android", id: "arcade-en" }, and);
  eq(db.get(DAY, "dl-ios", "arcade"), 2); eq(db.get(DAY, "dl-android", "arcade-en"), 1); eq(db.get(DAY, "dl", "arcade"), 0);
  for (const origin of ["https://ridescreen.app", "https://evil.example", "null"]) eq((await post({ k: "dl-ios", id: "x" }, { origin })).status, 204);
  for (const b of [{ k: "dl", id: "x" }, { k: "view", p: "/" }, { k: "appstore", p: "/" }, { k: "dl-ios", id: "X Y" }, { k: "dl-ios" }, { k: "dl-web", id: "x" }]) await post(b, ios);
  await post({ k: "dl-ios", id: "x" }, { origin: null, ua: null });
  eq(db.rows.size, 2);
});

test("localhost origins count only when WEB_DEV is set", async () => {
  const { post, db } = mk({ WEB_DEV: "1" });
  const r = await post({ k: "dl", id: "arcade" }, { origin: "http://localhost:8000" });
  eq(r.headers.get("access-control-allow-origin"), "http://localhost:8000");
  await post({ k: "dl", id: "arcade" }, { origin: "http://127.0.0.1:5000" });
  await post({ k: "dl", id: "arcade" }, { origin: "https://localhost:8000" });
  await post({ k: "dl", id: "arcade" }, { origin: "http://localhost.evil.example:80" });
  await post({ k: "dl", id: "arcade" }, { origin: "http://localhost" });
  eq(db.get(DAY, "dl", "arcade"), 2);
});

test("bot and empty user agents store nothing", async () => {
  const { post, db } = mk();
  for (const ua of ["Googlebot/2.1", "Mozilla/5.0 (compatible; bingbot)", "Baiduspider", "Yahoo! Slurp", "HeadlessChrome/120", "curl/8.0", "Wget/1.21", "python-requests/2.31", "WhatsApp link preview", "UptimeMonitor", "SomeCrawler", "FOOBOT", ""]) {
    const r = await post({ k: "dl", id: "arcade" }, { ua });
    eq(r.status, 204, ua);
  }
  const r = await post({ k: "dl", id: "arcade" }, { ua: null });
  eq(r.status, 204);
  eq(db.rows.size, 0);
});

test("invalid input stores nothing and answers 204", async () => {
  const { post, db } = mk();
  const bad = [
    { k: "nope", id: "a" }, { k: "dl" }, { k: "dl", id: "" }, { k: "dl", id: "A" }, { k: "dl", id: "a b" }, { k: "dl", id: "a_b" }, { k: "dl", id: "x".repeat(41) },
    { k: "dl", id: 5 }, { k: "dl", id: ["a"] }, { k: "dl", p: "/x/" }, { k: "view" }, { k: "view", p: "x/" }, { k: "view", p: "/a b/" }, { k: "view", p: "/%41/" },
    { k: "view", p: "/é/" }, { k: "view", p: 5 }, { k: "view", id: "a" }, { k: "view", p: "?x=1" }, { k: "__proto__", id: "a" }, { k: ["dl"], id: "a" }, [], null, 5, "dl",
  ];
  for (const b of bad) eq((await post(b)).status, 204, JSON.stringify(b));
  for (const raw of ["", "{", "not json", "{'k':'dl'}"]) eq((await post(null, { raw })).status, 204, raw);
  eq((await post(null, { method: "GET" })).status, 204);
  eq(db.rows.size, 0);
});

test("oversized body (content-length or streamed) stores nothing", async () => {
  const { post, db } = mk();
  const pad = " ".repeat(400);
  eq((await post(null, { raw: '{"k":"dl","id":"arcade"}' + pad })).status, 204);
  eq((await post(null, { raw: '{"k":"dl","id":"arcade","x":"' + "y".repeat(300) + '"}' })).status, 204);
  eq((await post(null, { raw: '{"k":"dl","id":"arcade"}', headers: { "content-length": "5000" } })).status, 204);
  eq(db.rows.size, 0);
  eq((await post(null, { raw: '{"k":"dl","id":"arcade"}' + " ".repeat(200) })).status, 204);
  eq(db.get(DAY, "dl", "arcade"), 1, "under 300 bytes is fine");
});

test("path normalisation", () => {
  eq(normPath("/Guia/?utm=1#top"), "/guia/");
  eq(normPath("/dashpacks/index.html"), "/dashpacks/");
  eq(normPath("//a///b/"), "/a/b/");
  eq(normPath("/"), "/");
  eq(normPath("/en/guide/#x"), "/en/guide/");
  eq(normPath("/" + "a".repeat(100)), "/" + "a".repeat(63));
  eq(normPath("/a/b.html"), "/a/b.html");
  eq(normPath("guia"), null); eq(normPath("/a b"), null); eq(normPath("/a%20b"), null); eq(normPath(null), null); eq(normPath("/é"), null);
  eq(dayOf(Date.UTC(2026, 0, 2, 23, 59, 59)), "2026-01-02");
});

test("paths from the page are normalised before counting", async () => {
  const { post, db } = mk();
  await post({ k: "view", p: "/Dashpacks/?x=1#a" });
  await post({ k: "view", p: "/dashpacks/index.html" });
  eq(db.get(DAY, "view", "/dashpacks/"), 2);
});

test("per-day key cap: 300 distinct keys per kind, then _other (existing keys keep counting)", async () => {
  const { post, db } = mk();
  for (let i = 0; i < 305; i++) await post({ k: "dl", id: "p" + i }, { ip: "3.3.3." + (i % 5) });
  eq([...db.rows.keys()].filter((k) => k.includes("|dl|")).length, 301);
  eq(db.get(DAY, "dl", "_other"), 5);
  await post({ k: "dl", id: "p0" }, { ip: "4.4.4.4" });
  eq(db.get(DAY, "dl", "p0"), 2);
  await post({ k: "dl", id: "p300" }, { ip: "4.4.4.4" });
  eq(db.get(DAY, "dl", "_other"), 6);
  await post({ k: "view", p: "/new/" }, { ip: "4.4.4.4" }); // another kind has its own budget
  eq(db.get(DAY, "view", "/new/"), 1);
});

test("per-client budget: 120 events per 10 minutes, then nothing stored; other clients and later windows are fine", async () => {
  const { post, db, clock } = mk();
  for (let i = 0; i < 130; i++) eq((await post({ k: "view", p: "/" })).status, 204);
  eq(db.get(DAY, "view", "/"), 120);
  await post({ k: "view", p: "/" }, { ip: "2.2.2.2" });
  eq(db.get(DAY, "view", "/"), 121);
  clock.t += 10 * 60_000 + 1;
  await post({ k: "view", p: "/" });
  eq(db.get(DAY, "view", "/"), 122);
});

test("invalid events do not spend the client's budget", async () => {
  const { post, db } = mk();
  for (let i = 0; i < 200; i++) await post({ k: "zzz" });
  await post({ k: "view", p: "/" });
  eq(db.get(DAY, "view", "/"), 1);
});

test("no per-client data is written: the table has only day|kind|key rows, and a missing RateGuard still counts", async () => {
  const { post, db, env } = mk();
  delete env.RATEGUARD;
  await post({ k: "dl", id: "arcade" }, { ip: "9.9.9.9" });
  for (const k of db.rows.keys()) ok(!/9\.9\.9\.9|Mozilla/.test(k));
  eq(db.get(DAY, "dl", "arcade"), 1);
});

test("a failing database still answers 204", async () => {
  const { post, env } = mk();
  env.DB = { prepare() { throw new Error("boom"); } };
  eq((await post({ k: "dl", id: "arcade" })).status, 204);
});

test("existing routes are untouched: unknown path still 404, GET / ok", async () => {
  const { env } = mk();
  const a = await worker.fetch(new Request(BASE + "/nope"), env, { waitUntil() {} });
  eq(a.status, 404);
  const b = await worker.fetch(new Request(BASE + "/"), env, { waitUntil() {} });
  eq(await b.text(), "RideScreen AA telemetry: ok");
});

async function tgCall(env, text, sent) {
  const real = globalThis.fetch;
  globalThis.fetch = async (u, init) => { sent.push(JSON.parse(init.body).text); return new Response("{}", { status: 200 }); };
  try {
    const { webhookSecret } = await import("../src/index.js");
    const secret = await webhookSecret(env.TELEGRAM_BOT_TOKEN);
    const res = await worker.fetch(new Request(BASE + "/tg/" + secret, { method: "POST", body: JSON.stringify({ message: { text, chat: { id: 7 } } }) }), env, { waitUntil() {} });
    return res.status;
  } finally { globalThis.fetch = real; }
}

test("/web report: totals, top pages, packs sorted by downloads+sends", async () => {
  const { post, env } = mk({ TELEGRAM_BOT_TOKEN: "tok", TELEGRAM_CHAT_ID: "7" });
  const ev = [];
  const add = (n, b) => { for (let i = 0; i < n; i++) ev.push(b); };
  add(5, { k: "view", p: "/" }); add(3, { k: "view", p: "/guia/" }); add(1, { k: "view", p: "/dashpacks/" });
  add(4, { k: "visit", p: "/" }); add(2, { k: "appstore", p: "/ios/" }); add(3, { k: "android", p: "/en/" });
  add(2, { k: "dl", id: "arcade" }); add(3, { k: "send", id: "arcade" }); add(9, { k: "big", id: "arcade" });
  add(1, { k: "dl", id: "cinta" }); add(4, { k: "dl-ios", id: "arcade" }); add(2, { k: "dl-android", id: "arcade" }); add(20, { k: "big", id: "cinta" });
  let ip = 0;
  for (const b of ev) await post(b, { origin: b.k.startsWith("dl-") ? null : "https://ridescreen.app", ip: "10.0.0." + (ip++ % 200) });
  const sent = [];
  eq(await tgCall(env, "/web", sent), 200);
  eq(sent.length, 1);
  const t = sent[0];
  ok(t.includes("Web en 7 días"), t);
  ok(t.includes("Visitas: 4 · páginas vistas: 9\nClics de descarga: App Store 2 · Android 3"), t);
  ok(t.indexOf("5× <code>/</code>") < t.indexOf("3× <code>/guia/</code>"), t);
  ok(t.indexOf("<code>arcade</code> ⬇️2 · 📤3 · 🔍9 · 📱6") > 0, t);
  ok(t.includes("\nTotal: web 3 · iPhone 4 · Android 2\n"), t);
  ok(t.indexOf("<code>arcade</code>") < t.indexOf("<code>cinta</code> ⬇️1 · 📤0 · 🔍20"), t);
  const s2 = []; await tgCall(env, "/web 500", s2); ok(s2[0].includes("Web en 90 días"), "max 90");
  const s3 = []; await tgCall(env, "/web 0", s3); ok(s3[0].includes("Web en 7 días"), "default 7");
  const s4 = []; await tgCall(env, "/web 1", s4); ok(s4[0].includes("Web en 1 días"));
});

test("/web with no data, and the day window", async () => {
  const { post, env, clock } = mk({ TELEGRAM_BOT_TOKEN: "tok", TELEGRAM_CHAT_ID: "7" });
  const s = []; await tgCall(env, "/web", s); ok(s[0].includes("sin datos"), s[0]);
  await post({ k: "view", p: "/" });
  clock.t += 9 * 86_400_000; // 9 days later: outside 7 days, inside 30
  const a = []; await tgCall(env, "/web", a); ok(a[0].includes("sin datos"), a[0]);
  const b = []; await tgCall(env, "/web 30", b); ok(b[0].includes("páginas vistas: 1"), b[0]);
});

test("help text lists /web", async () => {
  const { env } = mk({ TELEGRAM_BOT_TOKEN: "tok", TELEGRAM_CHAT_ID: "7" });
  const s = []; await tgCall(env, "/ayuda", s); ok(s[0].includes("/web [días]"), s[0]);
});

test("weekly cleanup deletes rows older than 400 days", async () => {
  const { post, db, env, clock } = mk({ TELEGRAM_BOT_TOKEN: "" });
  env.DB.batch = async () => [];
  await post({ k: "dl", id: "old" });
  clock.t += 399 * 86_400_000; await post({ k: "dl", id: "mid" });
  clock.t += 2 * 86_400_000; // "old" is now 401 days old, "mid" 2
  const real = Date.now; Date.now = () => clock.t;
  try { await worker.scheduled({ cron: "0 7 * * 1" }, env, {}); } catch (e) { /* the weekly summary queries are not mocked here; the web cleanup ran before them */ } finally { Date.now = real; }
  const keys = [...db.rows.keys()];
  ok(!keys.some((k) => k.endsWith("|old")), "old gone");
  ok(keys.some((k) => k.endsWith("|mid")), "recent kept");
});

test("fuel prices: silent when they are fresh, one line when they stand still", async () => {
  const now = Date.UTC(2026, 11, 26, 8, 17);
  eq(parsePricesTime("26/12/2026 14:43:56"), Date.UTC(2026, 11, 26, 14, 43, 56));
  eq(parsePricesTime("9/12/2026 7:05:00"), Date.UTC(2026, 11, 9, 7, 5, 0));
  for (const bad of ["31/02/2026 10:00:00", "2026-12-26", "", null, undefined, 5]) eq(parsePricesTime(bad), null, String(bad));
  eq(await fuelWarning(now, async () => "26/12/2026 08:43:56"), null, "today");
  eq(await fuelWarning(now, async () => "25/12/2026 09:30:00"), null, "last night's, under a day");
  const one = await fuelWarning(now, async () => "25/12/2026 07:00:00"); ok(one.includes("un día") && one.includes("25/12/2026"), one);
  const many = await fuelWarning(now, async () => "09/12/2026 07:00:00"); ok(many.includes("17 días") && many.includes("09/12/2026"), many);
  let n = 0;
  eq(await fuelWarning(now, async () => { if (n++ === 0) throw new Error("net"); return "26/12/2026 08:00:00"; }), null, "one failure is tried again");
  ok((await fuelWarning(now, async () => { throw new Error("net"); })).includes("No he podido leer"));
  ok((await fuelWarning(now, async () => "ayer")).includes("no entiendo"));
});

test("fuel prices: looked at once a day by the hourly cron, never by the weekly one", async () => {
  const { env, clock } = mk({ TELEGRAM_BOT_TOKEN: "tok", TELEGRAM_CHAT_ID: "7" });
  env.DB.batch = async () => [];
  const realNow = Date.now, realFetch = globalThis.fetch, seen = [];
  globalThis.fetch = async (u, o) => { seen.push(String(u)); return String(u).includes("ridescreen.app") ? new Response(JSON.stringify({ t: "09/12/2026 07:00:00" })) : new Response("{}"); };
  Date.now = () => clock.t;
  try {
    for (let h = 0; h < 24; h++) { clock.t = Date.UTC(2026, 11, 26, h, 17); await worker.scheduled({ cron: "17 * * * *" }, env, {}); }
  } finally { Date.now = realNow; globalThis.fetch = realFetch; }
  eq(seen.filter((u) => u.startsWith("https://ridescreen.app/fuel/index.json")).length, 1, "one look");
  eq(seen.filter((u) => u.includes("/sendMessage")).length, 1, "one line");
});

export async function runAll() {
  const failures = [];
  let passed = 0;
  for (const [name, fn] of tests) {
    try { await fn(); passed++; } catch (e) { failures.push(name + " -> " + (e && e.message)); }
  }
  return { passed, failed: failures.length, total: tests.length, failures, notes: [] };
}
