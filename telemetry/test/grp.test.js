// Group-rides tests: pure modules + the full Worker fetch handler against in-page mocks.
// Runs in Chromium via run_playwright.py (no Node on the dev PC); uses only standard APIs, so it also runs in Node 20+.
import worker from "../src/index.js";
import { GroupRoom } from "../src/grp/room.js";
import { RateGuard } from "../src/grp/guard.js";
import * as core from "../src/grp/core.js";
import { FakeNamespace, fakeDb, fakeInstallsDb } from "./mock.js";
import * as dashes from "../src/dashes.js";
import { webhookSecret } from "../src/index.js";
import * as rt from "../src/grp/route.js";
import { handleLive, cleanupLive } from "../src/live.js";

const T0 = Date.UTC(2026, 11, 7, 10, 0, 0);
const BASE = "https://t.example";

function mk() {
  const clock = { t: T0 };
  const env = { __now: () => clock.t };
  env.GROUPS = new FakeNamespace(GroupRoom, env);
  env.RATEGUARD = new FakeNamespace(RateGuard, env);
  env.DB = fakeDb();
  const seen = []; // every response body text, to look for leaked tokens
  async function call(path, { method = "POST", token, body, proto, ip = "1.1.1.1", raw } = {}) {
    const headers = { "cf-connecting-ip": ip };
    if (token) headers.authorization = "Bearer " + token;
    if (proto !== undefined) headers["x-rs-proto"] = String(proto);
    const init = { method, headers };
    if (raw !== undefined) init.body = raw; else if (body !== undefined) init.body = JSON.stringify(body);
    const res = await worker.fetch(new Request(BASE + path, init), env, { waitUntil() {} });
    const text = await res.text();
    seen.push({ path, text });
    let json = null;
    try { json = JSON.parse(text); } catch { /* not json */ }
    return { status: res.status, json, text, headers: res.headers };
  }
  const create = (display = "Manel", opts = {}) => call("/v2/grp", { body: { display }, ...opts });
  const norm = (c) => core.normalizeCode(c);
  return { clock, env, call, create, seen, norm };
}

const tests = [];
const test = (name, fn) => tests.push([name, fn]);
function eq(a, b, msg) { if (JSON.stringify(a) !== JSON.stringify(b)) throw new Error(`${msg || "eq"}: got ${JSON.stringify(a)} expected ${JSON.stringify(b)}`); }
function ok(c, msg) { if (!c) throw new Error("not ok: " + (msg || "")); }
const ride = async (w, n = 3) => { // create + (n-1) joins
  const c = await w.create("Ana");
  ok(c.status === 200, "create " + c.text);
  const code = c.json.code;
  const riders = [{ id: c.json.riderId, token: c.json.token }];
  for (let i = 1; i < n; i++) {
    const j = await w.call(`/v2/grp/${code}/join`, { body: { display: "R" + i } });
    ok(j.status === 200, "join " + j.text);
    riders.push({ id: j.json.riderId, token: j.json.token });
  }
  return { code, riders };
};
const pos = (w, code, r, body = {}) => w.call(`/v2/grp/${code}/pos`, { token: r.token, body });

// ------------------------------------------------------------------ pure logic
test("code: alphabet, format, normalisation", () => {
  ok(core.CODE_ALPHABET.length === 31 && !/[01ILO]/.test(core.CODE_ALPHABET), "alphabet");
  const c = core.generateCode();
  ok(/^[A-Z2-9]{8}$/.test(c) && !/[ILO]/.test(c), c);
  eq(core.formatCode("ABCDEFGH"), "ABCD-EFGH");
  eq(core.normalizeCode("abcd-efgh"), "ABCDEFGH");
  eq(core.normalizeCode(" abcd efgh "), "ABCDEFGH");
  eq(core.normalizeCode("ABCDEFG"), null);
  eq(core.normalizeCode("ABCD-EFG0"), null);
  eq(core.normalizeCode("ABCD-EFGI"), null);
  eq(core.normalizeCode(null), null);
  const seen = new Set(); for (let i = 0; i < 2000; i++) seen.add(core.generateCode());
  ok(seen.size === 2000, "unique");
});
test("display names", () => {
  eq(core.cleanDisplay("  Manel  "), "Manel");
  eq(core.cleanDisplay("A\u0000B\u0007C\tD\nE"), "A B C D E".replace(/ /g, " "));
  eq(core.cleanDisplay("<b>Pep</b> & \"co\""), "bPep/b co");
  eq(core.cleanDisplay("abc\u202Edef"), "abc def");
  eq(core.cleanDisplay("x\u200By"), "x y");
  eq(core.cleanDisplay("0123456789ABCDEFG"), "0123456789AB");
  eq(core.cleanDisplay("🏍️".repeat(20)), "🏍️".repeat(12));
  eq(core.cleanDisplay("👨‍👩‍👧x"), "👨‍👩‍👧x");
  eq(core.cleanDisplay("   "), "Rider");
  eq(core.cleanDisplay(42), "Rider");
  eq(core.cleanDisplay("<>"), "Rider");
});
test("validatePos", () => {
  const n = T0;
  eq(core.validatePos({}, n), { none: true });
  eq(core.validatePos({ lat: 41.123456789, lon: 2.987654321, spd: 55.6, hdg: 370, ts: n }, n).pos,
    { lat: 41.12346, lon: 2.98765, spd: 56, hdg: 10, ts: n });
  eq(core.validatePos({ lat: 91, lon: 0 }, n).error, "bad_pos");
  eq(core.validatePos({ lat: 0, lon: 181 }, n).error, "bad_pos");
  eq(core.validatePos({ lat: 1 }, n).error, "bad_pos");
  eq(core.validatePos({ lat: "1", lon: "2" }, n).error, "bad_pos");
  eq(core.validatePos({ lat: NaN, lon: 2 }, n).error, "bad_pos");
  eq(core.validatePos({ lat: 1, lon: 2, ts: n + 10 * 60_000 }, n).error, "bad_ts");
  eq(core.validatePos({ lat: 1, lon: 2, ts: n - 10 * 60_000 }, n).error, "bad_ts");
  eq(core.validatePos({ lat: 1, lon: 2, spd: 999 }, n).pos.spd, 400);
  eq(core.validatePos({ lat: 1, lon: 2, spd: -5 }, n).pos.spd, 0);
  eq(core.validatePos({ lat: 1, lon: 2, hdg: -90 }, n).pos.hdg, 270);
  eq(core.validatePos({ lat: 1, lon: 2 }, n).pos.hdg, null);
});
test("status machine with a fake clock", () => {
  let r = core.applyPos(null, { lat: 1, lon: 1, spd: 50, hdg: 0, ts: 0 }, 0);
  eq(core.statusOf(r, 1000), "moving");
  eq(core.statusOf(r, 45_000), "moving");
  eq(core.statusOf(r, 45_001), "lost");
  eq(core.statusOf(null, 0), "lost");
  r = core.applyPos(r, { lat: 1, lon: 1, spd: 0, hdg: 0, ts: 0 }, 10_000);
  eq(core.statusOf(r, 40_000), "moving");
  r = core.applyPos(r, { lat: 1, lon: 1, spd: 1, hdg: 0, ts: 0 }, 40_000);
  eq(core.statusOf(r, 70_000), "moving"); // exactly 60 s is not yet "over 60 s"
  eq(core.statusOf(r, 70_001), "stopped");
  eq(core.statusOf(r, 85_001), "lost");
  r = core.applyPos(r, { lat: 1, lon: 1, spd: 30, hdg: 0, ts: 0 }, 71_000);
  eq(core.statusOf(r, 72_000), "moving");
  ok(core.isThrottled(r, 73_000) && !core.isThrottled(r, 74_000), "throttle edge");
});
test("proto check and wipe time", () => {
  eq(core.checkProto(null), null);
  eq(core.checkProto("1"), null);
  eq(core.checkProto("2").status, 426);
  eq(core.checkProto("0").status, 426);
  eq(core.checkProto("x").status, 400);
  const m = { expiresAt: 1000, endedAt: null, emptySince: null };
  eq(core.wipeAt(m), 1000);
  eq(core.wipeAt({ ...m, expiresAt: 10 ** 9, endedAt: 0 }), core.END_GRACE_MS);
  eq(core.wipeAt({ ...m, expiresAt: 10 ** 9, emptySince: 5 }), 5 + core.EMPTY_GRACE_MS);
});

// ------------------------------------------------------------------ whole handler
test("happy path with 3 riders", async () => {
  const w = mk();
  const c = await w.create("Manel");
  eq(c.status, 200);
  ok(/^[A-Z2-9]{4}-[A-Z2-9]{4}$/.test(c.json.code), c.json.code);
  eq(c.json.limits.riders, 40); eq(c.json.limits.maxHours, 12); eq(c.json.limits.codeLength, 8);
  eq(c.json.expiresAt, T0 + 12 * 3_600_000); eq(c.json.proto, 1);
  eq(c.headers.get("x-rs-proto"), "1");
  eq(c.headers.get("access-control-allow-origin"), "*");
  ok(core.TOKEN_RE.test(c.json.token));
  const code = c.json.code.toLowerCase().replace("-", ""); // any case, no dash
  const a = { id: c.json.riderId, token: c.json.token };
  const b = (await w.call(`/v2/grp/${code}/join`, { body: { display: "Berta" } })).json;
  const d = (await w.call(`/v2/grp/${c.json.code}/join`, { body: { display: "Dani" } })).json;
  ok(b.riderId && d.riderId && b.riderId !== d.riderId);
  eq(b.expiresAt, c.json.expiresAt);
  // positions
  let r = await pos(w, code, a, { lat: 41.38879, lon: 2.15899, spd: 80, hdg: 90, ts: w.clock.t });
  eq(r.status, 200); eq(r.json.you, a.id); eq(r.json.serverTs, w.clock.t);
  eq(r.json.members.length, 3);
  const me = r.json.members.find((m) => m.id === a.id);
  eq([me.n, me.lat, me.lon, me.spd, me.hdg, me.st], ["Manel", 41.38879, 2.15899, 80, 90, "moving"]);
  const other = r.json.members.find((m) => m.id === b.riderId);
  eq([other.n, other.lat, other.st], ["Berta", null, "lost"]); // no position yet
  w.clock.t += 5000;
  await pos(w, code, b, { lat: 41.4, lon: 2.16, spd: 70, hdg: 80, ts: w.clock.t });
  r = await pos(w, code, d, {}); // no fix: just give me the others
  eq(r.status, 200);
  const seenB = r.json.members.find((m) => m.id === b.riderId);
  eq([seenB.lat, seenB.st], [41.4, "moving"]);
  eq(r.json.members.find((m) => m.id === d.riderId).lat, null);
  // leave
  eq((await w.call(`/v2/grp/${code}/leave`, { token: b.token })).json.ok, true);
  r = await pos(w, code, a, { lat: 41.3888, lon: 2.1591, spd: 80, ts: w.clock.t + 4000 });
  eq(r.json.members.length, 3);
  eq(r.json.members.find((m) => m.id === b.riderId).st, "left");
  eq(r.json.members.find((m) => m.id === b.riderId).lat, null);
  ok(!(await w.env.GROUPS.storage("g:" + w.norm(code)).get("m:" + b.riderId)), "entry removed at once");
  w.clock.t += 61_000;
  r = await pos(w, code, a, {});
  eq(r.json.members.length, 2);
  eq((await pos(w, code, b, {})).status, 401); // its token is gone with it
  // end: creator only
  eq((await w.call(`/v2/grp/${code}/end`, { token: d.token })).status, 403);
  eq((await w.call(`/v2/grp/${code}/end`, { token: a.token })).json.ok, true);
  eq((await pos(w, code, d, {})).status, 410);
  eq((await w.call(`/v2/grp/${code}/join`, { body: {} })).status, 404);
  w.clock.t += core.END_GRACE_MS + 1;
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(w.env.GROUPS.storage("g:" + w.norm(code)).map.size, 0, "storage wiped after end");
  eq((await pos(w, code, d, {})).status, 404);
});
test("a rider over the limit is refused, place frees up after a leave", async () => {
  const w = mk();
  const { code, riders } = await ride(w, core.MAX_RIDERS);
  const j = await w.call(`/v2/grp/${code}/join`, { body: { display: "Late" } });
  eq([j.status, j.json.error], [409, "full"]);
  await w.call(`/v2/grp/${code}/leave`, { token: riders[5].token });
  eq((await w.call(`/v2/grp/${code}/join`, { body: { display: "Late" } })).status, 200);
});
test("concurrent joins cannot exceed the limit", async () => {
  const w = mk();
  const { code } = await ride(w, core.MAX_RIDERS - 2);
  const rs = await Promise.all([1, 2, 3, 4, 5].map((i) => w.call(`/v2/grp/${code}/join`, { body: { display: "C" + i } })));
  eq(rs.filter((r) => r.status === 200).length, 2);
  eq(rs.filter((r) => r.status === 409).length, 3);
});
test("wrong and malformed codes; unknown code persists nothing", async () => {
  const w = mk();
  for (const bad of ["ABC", "ABCD-EFG0", "ABCD-EFGI", "ÄBCD-EFGH", "ABCDEFGHJ"]) {
    const r = await w.call(`/v2/grp/${bad}/join`, { body: { display: "x" } });
    eq([bad, r.status, r.json.error], [bad, 400, "bad_code"]);
  }
  const rp = await w.call("/v2/grp/ABC/pos", { token: "a".repeat(32), body: {} });
  eq(rp.status, 400);
  const before = w.env.GROUPS.requests;
  const ghost = await w.call("/v2/grp/ABCD-EFGH/join", { body: { display: "x" } });
  eq([ghost.status, ghost.json.error], [404, "unknown_group"]);
  const gp = await w.call("/v2/grp/ABCD-EFGH/pos", { token: "a".repeat(32), body: { lat: 1, lon: 1 } });
  eq(gp.status, 404);
  const st = w.env.GROUPS.storages.get("g:ABCDEFGH");
  ok(!st || (st.writes === 0 && st.map.size === 0 && st.alarm === null), "no state written for an unknown code");
  ok(w.env.GROUPS.requests - before === 2);
  eq((await w.call("/v2/grp/ABCD-EFGH/pos", { body: {} })).status, 401);
  eq(w.env.GROUPS.requests - before, 2, "no token => no Durable Object woken");
  eq((await w.call("/v2/grp/ABCD-EFGH/pos", { token: "short", body: {} })).status, 401);
});
test("token of another group is refused", async () => {
  const w = mk();
  const A = await ride(w, 2), B = await ride(w, 2);
  const r = await pos(w, B.code, A.riders[0], {});
  eq([r.status, r.json.error], [401, "bad_token"]);
  eq((await w.call(`/v2/grp/${B.code}/leave`, { token: A.riders[1].token })).status, 401);
  eq((await w.call(`/v2/grp/${B.code}/end`, { token: A.riders[0].token })).status, 401);
  eq((await pos(w, B.code, B.riders[0], {})).status, 200);
});
test("throttling: one position write per 3 s, answer still has the members", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 2);
  const [a, b] = riders;
  let r = await pos(w, code, a, { lat: 10, lon: 10, spd: 50, ts: w.clock.t });
  ok(!r.json.throttled);
  w.clock.t += 1000;
  r = await pos(w, code, a, { lat: 11, lon: 11, spd: 50, ts: w.clock.t });
  eq([r.status, r.json.throttled, r.json.members.length], [200, true, 2]);
  eq(r.json.members.find((m) => m.id === a.id).lat, 10);
  w.clock.t += 2100;
  r = await pos(w, code, a, { lat: 12, lon: 12, spd: 50, ts: w.clock.t });
  ok(!r.json.throttled);
  eq(r.json.members.find((m) => m.id === a.id).lat, 12);
  eq((await pos(w, code, b, {})).json.throttled, undefined);
});
test("stopped and lost transitions", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 2);
  const [a, b] = riders;
  const st = async () => (await pos(w, code, b, {})).json.members.find((m) => m.id === a.id).st;
  await pos(w, code, a, { lat: 1, lon: 1, spd: 0, ts: w.clock.t });
  eq(await st(), "moving");
  for (let i = 0; i < 5; i++) { w.clock.t += 10_000; await pos(w, code, a, { lat: 1, lon: 1, spd: 0, ts: w.clock.t }); }
  eq(await st(), "moving"); // 50 s still
  w.clock.t += 11_000; await pos(w, code, a, { lat: 1, lon: 1, spd: 0, ts: w.clock.t });
  eq(await st(), "stopped"); // 61 s
  w.clock.t += 30_000; await pos(w, code, a, { lat: 1, lon: 1, spd: 0, ts: w.clock.t });
  eq(await st(), "stopped"); // posting every 30 s keeps it fresh
  w.clock.t += 46_000;
  eq(await st(), "lost");
  w.clock.t += 5000; await pos(w, code, a, { lat: 2, lon: 2, spd: 60, ts: w.clock.t });
  eq(await st(), "moving");
  // a no-fix post does not make a rider "fresh"
  w.clock.t += 46_000; await pos(w, code, a, {});
  eq(await st(), "lost");
});
test("expiry alarm wipes storage; eviction keeps members", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 3);
  const name = "g:" + w.norm(code);
  const store = w.env.GROUPS.storage(name);
  eq(store.alarm, T0 + 12 * 3_600_000);
  ok(store.map.size === 4, "meta + 3 members: " + store.map.size);
  // never any token or position in storage
  ok(![...store.map.values()].some((v) => JSON.stringify(v).includes(riders[0].token)), "token stored");
  const hash = (await store.get("m:" + riders[0].id)).th;
  eq(hash, await core.sha(riders[0].token));
  await pos(w, code, riders[0], { lat: 5, lon: 5, spd: 40, ts: w.clock.t });
  w.env.GROUPS.evict(name); // memory lost, storage kept
  w.clock.t += 5000;
  const r = await pos(w, code, riders[1], {});
  eq(r.status, 200); eq(r.json.members.length, 3);
  const m0 = r.json.members.find((m) => m.id === riders[0].id);
  eq([m0.lat, m0.st, m0.n], [null, "lost", "Ana"]);
  await pos(w, code, riders[0], { lat: 6, lon: 6, spd: 40, ts: w.clock.t });
  eq((await pos(w, code, riders[1], {})).json.members.find((m) => m.id === riders[0].id).lat, 6);
  // an alarm too early reschedules, does not wipe
  w.clock.t += 3_600_000; store.alarm = w.clock.t - 1; await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(store.alarm, T0 + 12 * 3_600_000); ok(store.map.size === 4);
  // expiry
  w.clock.t = T0 + 12 * 3_600_000 + 1;
  eq((await pos(w, code, riders[1], {})).status, 410);
  eq((await w.call(`/v2/grp/${code}/join`, { body: {} })).status, 404);
  w.env.GROUPS.evict(name);
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(store.map.size, 0, "everything deleted");
  eq((await pos(w, code, riders[1], {})).status, 404);
});
test("last member leaving: wipe after the grace period; a join cancels it; creator is handed on", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 2);
  const store = w.env.GROUPS.storage("g:" + w.norm(code));
  await w.call(`/v2/grp/${code}/leave`, { token: riders[0].token }); // creator leaves
  eq((await w.call(`/v2/grp/${code}/end`, { token: riders[1].token })).status, 200, "creator handed to the next rider");
  // (that ended it; start over for the rest)
  const w2 = mk();
  const g = await ride(w2, 1);
  const s2 = w2.env.GROUPS.storage("g:" + w2.norm(g.code));
  await w2.call(`/v2/grp/${g.code}/leave`, { token: g.riders[0].token });
  eq(s2.alarm, T0 + core.EMPTY_GRACE_MS);
  w2.clock.t += 5 * 60_000;
  const j = await w2.call(`/v2/grp/${g.code}/join`, { body: { display: "Back" } });
  eq(j.status, 200);
  eq(s2.alarm, T0 + 12 * 3_600_000, "alarm back to expiry");
  await w2.call(`/v2/grp/${g.code}/leave`, { token: j.json.token });
  w2.clock.t += core.EMPTY_GRACE_MS + 1;
  await w2.env.GROUPS.fireAlarms(w2.clock.t);
  eq(s2.map.size, 0);
  ok(store.map.size >= 0);
});
test("versioning: 426, bad header, proto in every answer", async () => {
  const w = mk();
  let r = await w.call("/v2/grp", { body: { display: "x" }, proto: 2 });
  eq([r.status, r.json.error, r.json.min, r.json.max, r.json.proto], [426, "upgrade_required", 1, 1, 1]);
  r = await w.call("/v2/grp/ABCD-EFGH/pos", { token: "a".repeat(32), body: {}, proto: 0 });
  eq(r.status, 426);
  eq((await w.call("/v2/grp", { body: {}, proto: "abc" })).status, 400);
  eq((await w.call("/v2/grp", { body: { display: "x" }, proto: 1 })).status, 200);
  for (const s of w.seen) { const j = JSON.parse(s.text); eq(j.proto, 1, s.path); }
  // unknown fields are ignored
  const c = await w.call("/v2/grp", { body: { display: "x", future: { a: 1 } } });
  eq(c.status, 200);
  const p = await w.call(`/v2/grp/${c.json.code}/pos`, { token: c.json.token, body: { lat: 1, lon: 2, flavour: "x", ts: w.clock.t } });
  eq(p.status, 200);
});
test("body size, bad json, method, CORS preflight, errors are small JSON", async () => {
  const w = mk();
  let r = await w.call("/v2/grp", { raw: JSON.stringify({ display: "x".repeat(5000) }) });
  eq([r.status, r.json.error], [413, "too_large"]);
  r = await w.call("/v2/grp", { raw: "{nope" });
  eq([r.status, r.json.error], [400, "bad_json"]);
  r = await w.call("/v2/grp", { raw: "[1]" });
  eq(r.status, 400);
  r = await w.call("/v2/grp", { method: "GET" });
  eq([r.status, r.json.error], [405, "method"]);
  r = await w.call("/v2/grp", { method: "OPTIONS" });
  eq(r.status, 204);
  ok(/authorization/.test(r.headers.get("access-control-allow-headers")) && /x-rs-proto/.test(r.headers.get("access-control-allow-headers")));
  r = await w.call("/v2/grp/ABCD-EFGH/nothing", { body: {} });
  eq(r.status, 404);
  eq((await w.create("ok", { raw: "" })).status, 200, "empty body = default name");
  ok(w.seen.every((s) => s.text.length < 600), "responses stay small");
  eq((await pos(w, "ABCDEFGH", { token: "a".repeat(32) }, { lat: 1, lon: 1 })).status, 404);
});
test("display names through the API", async () => {
  const w = mk();
  const c = await w.create("  \u0001Man\u202Eel<script>🏍️🏍️🏍️🏍️🏍️🏍️🏍️🏍️  ");
  const p = await pos(w, c.json.code, c.json, {});
  const n = p.json.members[0].n;
  ok([...new Intl.Segmenter(undefined, { granularity: "grapheme" }).segment(n)].length <= 12, n);
  ok(!/[<>\u0001\u202E]/.test(n), n);
  eq((await w.create(12345)).status, 200);
});
test("bad positions over the API", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 1);
  let r = await pos(w, code, riders[0], { lat: 95, lon: 0 });
  eq([r.status, r.json.error], [400, "bad_pos"]);
  r = await pos(w, code, riders[0], { lat: 1, lon: 1, ts: w.clock.t + 3_600_000 });
  eq([r.status, r.json.error, r.json.serverTs], [400, "bad_ts", w.clock.t]);
  r = await pos(w, code, riders[0], { lat: 41.123456789, lon: 2.987654321, spd: 12.4, hdg: 361, ts: w.clock.t });
  eq(r.json.members[0].lat, 41.12346); eq(r.json.members[0].hdg, 1);
});
test("abuse: failed-join limiter keyed per client, create caps", async () => {
  const w = mk();
  for (let i = 0; i < 8; i++) eq((await w.call("/v2/grp/ABCD-EFGH/join", { body: {}, ip: "9.9.9.9" })).status, 404);
  let r = await w.call("/v2/grp/ABCD-EFGH/join", { body: {}, ip: "9.9.9.9" });
  eq([r.status, r.json.error], [429, "too_many_attempts"]);
  ok(r.json.retryMs > 0);
  const real = await ride(w, 1); // other client (default ip) still fine, and a valid code from the blocked one is also refused:
  eq((await w.call(`/v2/grp/${real.code}/join`, { body: {}, ip: "9.9.9.9" })).status, 429);
  eq((await w.call(`/v2/grp/${real.code}/join`, { body: {}, ip: "8.8.8.8" })).status, 200);
  w.clock.t += 10 * 60_000 + 1;
  eq((await w.call(`/v2/grp/${real.code}/join`, { body: {}, ip: "9.9.9.9" })).status, 200);
  // the counters live in memory only: names are salted hashes, no storage written
  for (const st of w.env.RATEGUARD.storages.values()) eq(st.writes, 0);
  ok(![...w.env.RATEGUARD.storages.keys()].some((k) => k.includes("9.9.9.9")), "no ip in object names");
  // per-client create cap
  const w2 = mk();
  for (let i = 0; i < 6; i++) eq((await w2.create("x", { ip: "7.7.7.7" })).status, 200);
  eq((await w2.create("x", { ip: "7.7.7.7" })).json.error, "rate_limited");
  // global cap per hour
  const w3 = mk();
  let busy = -1;
  for (let i = 1; i <= 102; i++) { const c = await w3.create("x", { ip: "10.0." + i + ".1" }); if (c.status === 429) { busy = i; break; } }
  eq(busy, 101);
  w3.clock.t += 3_600_000;
  eq((await w3.create("x", { ip: "10.9.9.9" })).status, 200);
});
test("no response ever contains another member's token (or any token hash)", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 4);
  for (let i = 0; i < 3; i++) for (const r of riders) { await pos(w, code, r, { lat: 1 + i, lon: 1, spd: 30, ts: w.clock.t }); w.clock.t += 4000; }
  await w.call(`/v2/grp/${code}/leave`, { token: riders[3].token });
  await pos(w, code, riders[0], {});
  const hashes = await Promise.all(riders.map((r) => core.sha(r.token)));
  for (const s of w.seen) {
    riders.forEach((r, i) => {
      const own = /\/join$|^\/v2\/grp$/.test(s.path) && JSON.parse(s.text).token === r.token;
      if (s.text.includes(r.token) && !own) throw new Error("token leaked in " + s.path);
      if (s.text.includes(hashes[i])) throw new Error("hash leaked in " + s.path);
    });
  }
  // and the issuing response carries exactly one token
  const withTok = w.seen.filter((s) => /"token"/.test(s.text));
  eq(withTok.length, 4);
});
test("second review: code spellings, hidden characters in names", () => {
  eq(core.normalizeCode("ABCDEFß"), null); // would fold to ABCDEFSS
  eq(core.normalizeCode("ABCDEFſS"), null);
  eq(core.normalizeCode("ABCD\u00A0EFGH"), null);
  eq(core.normalizeCode("abcd\tefgh"), "ABCDEFGH");
  eq(core.cleanDisplay("a\u00ADb\u061Cc"), "a b c");
  eq(core.cleanDisplay("x\u{E0041}\u{E0042}y"), "x y");
  const zalgo = "e" + "\u0301".repeat(150);
  ok([...core.cleanDisplay(zalgo)].length <= 12, "combining marks capped");
});
test("probing codes with a fake token shares the failed-join budget and then tells nothing", async () => {
  const w = mk();
  const real = await ride(w, 1);
  const fake = "a".repeat(32);
  for (let i = 0; i < 8; i++) eq((await w.call("/v2/grp/ABCD-EFGH/pos", { token: fake, body: {}, ip: "5.5.5.5" })).status, 404);
  let r = await w.call("/v2/grp/ABCD-EFGH/pos", { token: fake, body: {}, ip: "5.5.5.5" });
  eq([r.status, r.json.error], [429, "too_many_attempts"]);
  // an existing group now answers the same: no way to tell existing from unknown
  r = await w.call(`/v2/grp/${real.code}/pos`, { token: fake, body: {}, ip: "5.5.5.5" });
  eq([r.status, r.json.error], [429, "too_many_attempts"]);
  r = await w.call(`/v2/grp/${real.code}/end`, { token: fake, body: {}, ip: "5.5.5.5" });
  eq(r.status, 429);
  // a real member of that client is not hurt
  eq((await w.call(`/v2/grp/${real.code}/pos`, { token: real.riders[0].token, body: {}, ip: "5.5.5.5" })).status, 200);
});
test("a stranger learns nothing from an ended group; members still get 410", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 2);
  await w.call(`/v2/grp/${code}/end`, { token: riders[0].token });
  const stranger = await pos(w, code, { token: "b".repeat(32) }, {});
  eq([stranger.status, stranger.json.error], [401, "bad_token"]);
  eq((await pos(w, code, riders[1], {})).status, 410);
});
test("group left empty: the rider who comes back becomes the creator", async () => {
  const w = mk();
  const g = await ride(w, 1);
  await w.call(`/v2/grp/${g.code}/leave`, { token: g.riders[0].token });
  w.clock.t += 60_000;
  const j = await w.call(`/v2/grp/${g.code}/join`, { body: { display: "Back" } });
  eq(j.status, 200);
  eq((await w.call(`/v2/grp/${g.code}/end`, { token: j.json.token })).status, 200, "the returning rider can end it");
});
test("join/leave churn is bounded: joins per group and 'left' entries have a limit", async () => {
  const w = mk();
  const g = await ride(w, 1);
  let last = null;
  for (let i = 0; i < core.MAX_JOINS + 10; i++) {
    const j = await w.call(`/v2/grp/${g.code}/join`, { body: { display: "C" + i } });
    if (j.status !== 200) { last = [i, j.status, j.json.error]; break; }
    await w.call(`/v2/grp/${g.code}/leave`, { token: j.json.token });
  }
  eq(last, [core.MAX_JOINS - 1, 409, "full"]);
  const r = await pos(w, g.code, g.riders[0], {});
  ok(r.json.members.length <= core.MAX_RIDERS + 1, "left entries capped: " + r.json.members.length);
  ok(JSON.stringify(r.json).length < 6000, "size " + JSON.stringify(r.json).length);
});
test("only known fields are forwarded; objects in numeric fields are refused", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 1);
  let r = await pos(w, code, riders[0], { lat: { a: 1 }, lon: [1], extra: { deep: [[[[1]]]] } });
  eq([r.status, r.json.error], [400, "bad_pos"]);
  r = await pos(w, code, riders[0], { lat: 1, lon: 1e999 });
  eq(r.json.error, "bad_pos");
  r = await w.call("/v2/grp", { body: { display: { x: 1 } } });
  eq(r.status, 200);
  eq((await pos(w, r.json.code, r.json, {})).json.members[0].n, "Rider");
});
test("a pending timer keeps the object from hibernating between posts, and wipe cancels it", async () => {
  const w = mk();
  const set = globalThis.setTimeout, clr = globalThis.clearTimeout;
  const live = new Set(); let id = 0;
  globalThis.setTimeout = (fn, ms) => { live.add(++id); return id; };
  globalThis.clearTimeout = (h) => { live.delete(h); };
  try {
    const { code, riders } = await ride(w, 2);
    await pos(w, code, riders[0], { lat: 1, lon: 1, ts: w.clock.t });
    await pos(w, code, riders[1], {});
    eq(live.size, 1, "exactly one keep-alive timer at a time");
    await w.call(`/v2/grp/${code}/end`, { token: riders[0].token });
    w.clock.t += core.END_GRACE_MS + 1;
    await w.env.GROUPS.fireAlarms(w.clock.t);
    eq(live.size, 0, "wipe clears it");
  } finally { globalThis.setTimeout = set; globalThis.clearTimeout = clr; }
});
test("a new group on an expired, not yet wiped object keeps no old member", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 2);
  const name = "g:" + w.norm(code);
  w.clock.t += 12 * 3_600_000 + 1;
  const res = await w.env.GROUPS.get({ name }).fetch("https://grp.internal/init", {
    method: "POST", headers: { "x-grp-code": w.norm(code) }, body: JSON.stringify({ display: "New" }),
  });
  eq(res.status, 200);
  w.env.GROUPS.evict(name);
  eq((await pos(w, code, riders[1], {})).status, 401, "old token is gone after a reload from storage");
  eq(w.env.GROUPS.storage(name).map.size, 2, "meta + the new creator only");
});

test("creator is reported on create, join and every pos, and follows hand-over", async () => {
  const w = mk();
  const c = await w.create("A");
  eq(c.json.creator, c.json.riderId);
  const code = c.json.code;
  const b = await w.call(`/v2/grp/${code}/join`, { body: { display: "B" } });
  eq(b.json.creator, c.json.riderId);
  eq((await pos(w, code, b.json, {})).json.creator, c.json.riderId);
  await w.call(`/v2/grp/${code}/leave`, { token: c.json.token });
  eq((await pos(w, code, b.json, {})).json.creator, b.json.riderId, "oldest remaining rider");
  // empty group, rider comes back
  await w.call(`/v2/grp/${code}/leave`, { token: b.json.token });
  w.clock.t += 30_000;
  const d = await w.call(`/v2/grp/${code}/join`, { body: { display: "D" } });
  eq(d.json.creator, d.json.riderId);
  const r = await pos(w, code, d.json, {});
  eq([r.json.creator, r.json.you], [d.json.riderId, d.json.riderId]);
  ok(r.json.members.every((m) => m.id !== undefined));
});

test("standing still: stopped after 60 s even with a no-fix post and a long gap (real-deployment sequence)", async () => {
  const w = mk();
  const { code, riders } = await ride(w, 2);
  const [a, b] = riders;
  const P = { lat: 41.389, lon: 2.159, spd: 0, hdg: 90 };
  await pos(w, code, a, { ...P, ts: w.clock.t });
  w.clock.t += 500; await pos(w, code, b, { ...P, ts: w.clock.t });
  w.clock.t += 34_500; await pos(w, code, a, {}); // t=35 s, no fix
  w.clock.t += 40_000; // t=75 s
  const r = await pos(w, code, a, { ...P, ts: w.clock.t });
  const me = r.json.members.find((m) => m.id === a.id), ob = r.json.members.find((m) => m.id === b.id);
  eq([me.st, ob.st, ob.lat], ["stopped", "lost", 41.389]);
  // but a rider who moved away during the gap starts counting again
  w.clock.t += 80_000;
  const r2 = await pos(w, code, a, { lat: 41.4, lon: 2.17, spd: 0, ts: w.clock.t });
  eq(r2.json.members.find((m) => m.id === a.id).st, "moving");
});

// ------------------------------------------------------------------ dash model in the ping
const UUID = "3b1f6c3e-8a2d-4f0e-9c11-0a1b2c3d4e5f";
const ping = (env, extra = {}, uuid = UUID) => worker.fetch(new Request(BASE + "/v1/ping", {
  method: "POST", body: JSON.stringify({ uuid, type: "ping", version: "2.6", versionCode: 84, androidSdk: 34, locale: "es-ES", ...extra }),
}), env, { waitUntil() {} });
const mkEnv = () => ({ DB: fakeInstallsDb() });

test("dash fields: accepted values", () => {
  eq(dashes.cleanDash("37426"), "37426");
  eq(dashes.cleanDash("66660703"), "66660703");
  eq(dashes.cleanDash("  Zontes 350E  "), "Zontes 350E");
  eq(dashes.cleanDash("CLC450"), "CLC450");
  eq(dashes.cleanDash("CFDL16 / MotoPlay (66660742)"), "CFDL16 / MotoPlay (66660742)");
  eq(dashes.cleanRes("1024x464"), "1024x464");
  eq([dashes.cleanLink("ok"), dashes.cleanLink("fail"), dashes.cleanLink("none")], ["ok", "fail", "none"]);
  eq([dashes.cleanPlatform("android"), dashes.cleanPlatform("ios")], ["android", "ios"]);
});
test("dash fields: every rejection case becomes null", () => {
  for (const bad of ["aa:bb:cc:dd:ee:ff", "AA-BB-CC-DD-EE-FF", "aabbccddeeff", "ZT_aabbccddeeff", "CFMOTO-1A2B3C", "SN1234567890AB",
    "123456789012", "x".repeat(41), "mod<b>el", "ssid=Casa", "模型", "", "   ", null, 42, { a: 1 }, ["37426"]]) {
    eq([JSON.stringify(bad), dashes.cleanDash(bad)], [JSON.stringify(bad), null]);
  }
  for (const bad of ["800*480", "800x", "0x480", "99x480", "100000x480", "9000x480", "800x480x2", " 800 x 480", 800, null]) eq([String(bad), dashes.cleanRes(bad)], [String(bad), null]);
  for (const bad of ["OK", "success", "", 1, null, "ok "]) eq(dashes.cleanLink(bad), null);
  for (const bad of ["Android", "windows", null]) eq(dashes.cleanPlatform(bad), null);
});
test("step: the agreed values pass, anything else becomes null", () => {
  for (const s of ["none", "qr", "try", "aa", "wifi", "dash", "picture"]) eq(dashes.cleanStep(s), s);
  for (const bad of ["WIFI", "link", "", 3, null, undefined, ["wifi"], "constructor"]) eq([String(bad), dashes.cleanStep(bad)], [String(bad), null]);
});
test("step merge: the furthest for the same dash, restart for another, and it works without a dash", () => {
  const f = (o, i) => dashes.mergeDash(o, { dash: null, dashRes: null, link: null, ...i }).step;
  eq(f({}, { step: "none" }), "none");
  eq(f({ step: "none" }, { step: "try" }), "try", "no dash model at all");
  eq(f({ dash: "37426", step: "picture" }, { dash: "37426", step: "wifi" }), "picture");
  eq(f({ dash: "37426", step: "wifi" }, { dash: "37426", step: "dash" }), "dash");
  eq(f({ dash: "37426", step: "picture" }, { dash: "21340", step: "try" }), "try", "another bike");
  eq(f({ dash: "37426", step: "wifi" }, {}), "wifi", "an old app version doesn't wipe it");
  eq(f({ step: "qr" }, { dash: "37426", step: "aa" }), "aa", "first ping with a dash");
});
test("dash merge: best outcome for the same dash, restart for another", () => {
  const f = (o, i) => dashes.mergeDash(o, { dash: null, dashRes: null, link: null, ...i });
  eq(f({}, { dash: "37426", link: "none" }), { dash: "37426", dashRes: null, link: "none", step: null });
  eq(f({ dash: "37426", link: "none" }, { dash: "37426", link: "fail" }).link, "fail");
  eq(f({ dash: "37426", link: "ok" }, { dash: "37426", link: "fail" }).link, "ok");
  eq(f({ dash: "37426", link: "ok" }, { link: "none" }).dash, "37426", "a ping without a dash keeps it");
  eq(f({ dash: "37426", dash_res: "800x951", link: "ok" }, { dash: "21340", link: "fail" }), { dash: "21340", dashRes: null, link: "fail", step: null });
  eq(f({ dash: "37426", dash_res: "800x951", link: "ok" }, { dashRes: "1024x464" }).dashRes, "1024x464");
});
test("ping: valid dash fields are stored; bad ones are dropped, the rest of the ping still works", async () => {
  const env = mkEnv();
  let r = await ping(env, { platform: "android", dash: "37426", dashRes: "800x951", link: "ok" });
  eq(r.status, 200);
  let row = env.DB.installs.get(UUID);
  eq([row.platform, row.dash, row.dash_res, row.link], ["android", "37426", "800x951", "ok"]);
  const env2 = mkEnv();
  r = await ping(env2, { platform: "symbian", dash: "aa:bb:cc:dd:ee:ff", dashRes: "big", link: "maybe", device: "samsung SM-X1" });
  eq(r.status, 200);
  row = env2.DB.installs.get(UUID);
  eq([row.platform, row.dash, row.dash_res, row.link, row.device], [null, null, null, null, "samsung SM-X1"]);
  const env3 = mkEnv(); // old app: no new fields at all
  eq((await ping(env3)).status, 200);
  eq([env3.DB.installs.get(UUID).dash, env3.DB.installs.get(UUID).link], [null, null]);
  // a later ping from the same old app does not wipe what a new one reported
  await ping(env, {});
  eq(env.DB.installs.get(UUID).dash, "37426");
  eq(env.DB.installs.get(UUID).link, "ok");
});
test("dash summary: grouping by model, outcome and platform; /cuadros and /v1/export", async () => {
  const env = { ...mkEnv(), TELEGRAM_BOT_TOKEN: "123:TEST", TELEGRAM_CHAT_ID: "42", EXPORT_TOKEN: "t".repeat(40) };
  const u = (n) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
  await ping(env, { platform: "android", dash: "37426", link: "ok" }, u(1));
  await ping(env, { platform: "android", dash: "37426", link: "fail" }, u(2));
  await ping(env, { platform: "ios", dash: "37426", link: "ok" }, u(3));
  await ping(env, { platform: "ios", dash: "21340", link: "none" }, u(4));
  await ping(env, {}, u(5)); // no dash: not listed
  const g = dashes.groupDashes(await dashes.dashRows(env, 0));
  eq(g, [
    { dash: "37426", installs: 3, ok: 2, fail: 1, none: 0, android: 2, ios: 1 },
    { dash: "21340", installs: 1, ok: 0, fail: 0, none: 1, android: 0, ios: 1 },
  ]);
  const sent = [];
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url, init) => { sent.push(JSON.parse(init.body)); return new Response("{}"); };
  try {
    const secret = await webhookSecret(env.TELEGRAM_BOT_TOKEN);
    const res = await worker.fetch(new Request(BASE + "/tg/" + secret, { method: "POST", body: JSON.stringify({ message: { text: "/cuadros", chat: { id: 42 } } }) }), env, { waitUntil() {} });
    eq(res.status, 200);
  } finally { globalThis.fetch = realFetch; }
  ok(sent.length === 1 && /37426<\/code> ✅2 ❌1 ⏳0 · Android 2 · iOS 1/.test(sent[0].text) && /21340<\/code> ✅0 ❌0 ⏳1/.test(sent[0].text), sent[0] && sent[0].text);
  const ex = await worker.fetch(new Request(BASE + "/v1/export", { headers: { authorization: "Bearer " + env.EXPORT_TOKEN } }), env, {});
  eq(ex.status, 200);
  eq((await ex.json()).installs.byDash[0], { dash: "37426", installs: 3, ok: 2, fail: 1, none: 0, android: 2, ios: 1 });
});

test("step: stored, a second ping the same day updates the same install, and the summaries count it", async () => {
  const env = { ...mkEnv(), TELEGRAM_BOT_TOKEN: "123:TEST", TELEGRAM_CHAT_ID: "42", EXPORT_TOKEN: "t".repeat(40) };
  const u = (n) => "00000000-0000-4000-8000-" + String(n).padStart(12, "0");
  await ping(env, { platform: "android", step: "qr", link: "none", dash: "37426" }, u(1));
  await ping(env, { platform: "android", step: "dash", link: "fail", dash: "37426" }, u(1));
  eq([env.DB.installs.size, env.DB.installs.get(u(1)).step], [1, "dash"]);
  await ping(env, { platform: "ios", step: "none" }, u(2)); // no dash: still counted
  await ping(env, { platform: "ios", step: "picture", link: "ok", dash: "37426" }, u(3));
  await ping(env, { platform: "ios", step: "bogus" }, u(4));
  await ping(env, {}, u(5)); // old app
  const zero = { none: 0, qr: 0, try: 0, aa: 0, wifi: 0, dash: 0, picture: 0 };
  const want = [{ platform: "android", installs: 1, ...zero, dash: 1 }, { platform: "ios", installs: 2, ...zero, none: 1, picture: 1 }];
  eq(dashes.groupSteps(await dashes.stepRows(env, 0)), want);
  const ex = await worker.fetch(new Request(BASE + "/v1/export", { headers: { authorization: "Bearer " + env.EXPORT_TOKEN } }), env, {});
  eq((await ex.json()).installs.byStep, want);
  const sent = [], realFetch = globalThis.fetch;
  globalThis.fetch = async (url, init) => { sent.push(JSON.parse(init.body)); return new Response("{}"); };
  try {
    const secret = await webhookSecret(env.TELEGRAM_BOT_TOKEN);
    await worker.fetch(new Request(BASE + "/tg/" + secret, { method: "POST", body: JSON.stringify({ message: { text: "/cuadros", chat: { id: 42 } } }) }), env, { waitUntil() {} });
  } finally { globalThis.fetch = realFetch; }
  ok(/Android \(1\): cuadro contesta 1\niOS \(2\): sin código 1 · imagen 1/.test(sent[0].text), sent[0] && sent[0].text);
});

// ------------------------------------------------------------------ country and App Store notifications (combined worker)
const pingFrom = (env, country, extra = {}, uuid = UUID) => {
  const req = new Request(BASE + "/v1/ping", { method: "POST", body: JSON.stringify({ uuid, type: "ping", version: "2.6", versionCode: 84, androidSdk: 34, locale: "es-ES", ...extra }) });
  if (country !== undefined) Object.defineProperty(req, "cf", { value: { country } });
  return worker.fetch(req, env, { waitUntil() {} });
};
test("ping stores the country together with the dash fields; unknown or odd countries become null", async () => {
  const env = mkEnv();
  eq((await pingFrom(env, "es", { platform: "ios", dash: "37426", dashRes: "800x951", link: "ok", device: "iPhone15,2" })).status, 200);
  let row = env.DB.installs.get(UUID);
  eq([row.country, row.platform, row.dash, row.dash_res, row.link, row.device], ["ES", "ios", "37426", "800x951", "ok", "iPhone15,2"]);
  await pingFrom(env, "XX"); // unknown: keeps what is known
  eq(env.DB.installs.get(UUID).country, "ES");
  await pingFrom(env, undefined);
  eq(env.DB.installs.get(UUID).country, "ES");
  const env2 = mkEnv();
  for (const bad of ["T1", "ESP", "1A", "", undefined]) { await pingFrom(env2, bad); eq([String(bad), env2.DB.installs.get(UUID).country], [String(bad), null]); }
  await pingFrom(env, "TH");
  eq(env.DB.installs.get(UUID).country, "TH");
});
test("export lists installs by country", async () => {
  const env = { ...mkEnv(), EXPORT_TOKEN: "t".repeat(40) };
  await pingFrom(env, "ES", {}, "00000000-0000-4000-8000-000000000001");
  await pingFrom(env, "TH", {}, "00000000-0000-4000-8000-000000000002");
  await pingFrom(env, "ES", {}, "00000000-0000-4000-8000-000000000003");
  const ex = await worker.fetch(new Request(BASE + "/v1/export", { headers: { authorization: "Bearer " + env.EXPORT_TOKEN } }), env, {});
  eq(ex.status, 200);
  const j = await ex.json();
  eq(j.installs.byCountry.find((r) => r.country === "ES").n, 2);
  ok(Array.isArray(j.installs.byDash), "dash list still there");
});
const b64u = (o) => btoa(JSON.stringify(o)).replace(/\+/g, "-").replace(/\//g, "_").replace(/=+$/, "");
const fakeJws = (payload) => b64u({ alg: "ES256", x5c: ["AAAA", "BBBB"] }) + "." + b64u(payload) + "." + "c2ln"; // made-up, not signed by anyone
test("/v1/apple: never 404; empty or malformed body is 400; a well-formed but unsigned notice alerts as unverified, once", async () => {
  const env = { ...mkEnv(), TELEGRAM_BOT_TOKEN: "123:TEST", TELEGRAM_CHAT_ID: "42" };
  const post = (body) => worker.fetch(new Request(BASE + "/v1/apple", { method: "POST", body }), env, { waitUntil() {} });
  eq((await post("")).status, 400);
  eq((await post("{}")).status, 400);
  eq((await post("not json")).status, 400);
  eq((await post(JSON.stringify({ signedPayload: "a.b" }))).status, 400);
  eq((await post(JSON.stringify({ signedPayload: 7 }))).status, 400);
  const sent = [];
  const realFetch = globalThis.fetch;
  globalThis.fetch = async (url, init) => { sent.push(JSON.parse(init.body)); return new Response("{}"); };
  try {
    const body = JSON.stringify({ signedPayload: fakeJws({ notificationType: "TEST", notificationUUID: "11111111-2222-4333-8444-555555555555", data: { environment: "Sandbox" } }) });
    eq((await post(body)).status, 200);
    eq((await post(body)).status, 200); // Apple retry: ignored
    eq(sent.length, 1, "one Telegram message");
    ok(/firma sin verificar/.test(sent[0].text) && /Aviso de prueba/.test(sent[0].text), sent[0].text);
    // another app of the account is ignored without an alert
    const other = JSON.stringify({ signedPayload: fakeJws({ notificationType: "ONE_TIME_CHARGE", notificationUUID: "11111111-2222-4333-8444-666666666666", data: { bundleId: "com.example.other" } }) });
    eq((await post(other)).status, 200);
    eq(sent.length, 1);
  } finally { globalThis.fetch = realFetch; }
  eq((await worker.fetch(new Request(BASE + "/v1/apple", { method: "GET" }), env, {})).status, 404, "only POST is routed");
});
test("combined worker: ping, apple, live and groups routes all answer", async () => {
  const env = { ...mkEnv(), GROUPS: undefined };
  eq((await pingFrom(env, "ES")).status, 200);
  eq((await worker.fetch(new Request(BASE + "/v1/apple", { method: "POST", body: "" }), env, {})).status, 400);
  eq((await worker.fetch(new Request(BASE + "/v2/grp", { method: "POST", body: "{}" }), env, {})).status, 503, "groups: not configured here");
  eq((await worker.fetch(new Request(BASE + "/"), env, {})).status, 200);
});

test("existing routes unchanged", async () => {
  const w = mk();
  const r = await worker.fetch(new Request(BASE + "/"), w.env, {});
  eq([r.status, await r.text()], [200, "RideScreen AA telemetry: ok"]);
  const n = await worker.fetch(new Request(BASE + "/v2/grpx", { method: "POST" }), w.env, {});
  eq([n.status, await n.text()], [404, "not found"]);
  const l = await worker.fetch(new Request(BASE + "/v1/live/ABCDEFGHJKLM/pos"), w.env, {});
  eq(l.status, 404);
  const o = await worker.fetch(new Request(BASE + "/v1/live", { method: "OPTIONS" }), w.env, {});
  eq(o.status, 404);
});

// A made-up "JPEG": the frame the server checks (FF D8 FF ... FF D9) around n filler bytes, as standard padded base64.
const jpgB64 = (n = 120, fill = 0x41) => { const b = new Uint8Array(n).fill(fill); b[0] = 0xff; b[1] = 0xd8; b[2] = 0xff; b[n - 2] = 0xff; b[n - 1] = 0xd9; return btoa(String.fromCharCode(...b)); };
const JPG = jpgB64(120);

test("profile: a rider changes its own nickname and photo; the others see the revision and can fetch it", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const first = await pos(w, code, a);
  eq(first.json.caps, ["me", "av", "rt", "mq"], "the server says what it can do");
  eq(first.json.members.map((m) => m.av), [null, null]);
  const me = await w.call(`/v2/grp/${code}/me`, { token: b.token, body: { display: "  Berta<b> ", av: JPG } });
  eq([me.status, me.json.n, typeof me.json.av, me.json.av.length], [200, "Bertab", "string", 8]);
  const seen = (await pos(w, code, a)).json.members.find((m) => m.id === b.id);
  eq([seen.n, seen.av], ["Bertab", me.json.av]);
  const got = await w.call(`/v2/grp/${code}/av`, { token: a.token, body: { id: b.id } });
  eq([got.status, got.json.rev, got.json.av], [200, me.json.av, JPG]);
  // no photo is a normal answer (a 404 would count as a failed attempt)
  const none = await w.call(`/v2/grp/${code}/av`, { token: b.token, body: { id: a.id } });
  eq([none.status, none.json.av, none.json.rev], [200, null, null]);
  eq((await w.call(`/v2/grp/${code}/av`, { token: b.token, body: { id: "nobody" } })).json.av, null);
  // the photo survives an eviction (it is stored), and goes with the rider
  w.env.GROUPS.evict("g:" + w.norm(code));
  eq((await w.call(`/v2/grp/${code}/av`, { token: a.token, body: { id: b.id } })).json.av, JPG);
  await w.call(`/v2/grp/${code}/leave`, { token: b.token });
  eq((await w.call(`/v2/grp/${code}/av`, { token: a.token, body: { id: b.id } })).json.av, null);
});

test("profile: limits, bad photos, removal, strangers", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  eq((await w.call(`/v2/grp/${code}/me`, { body: { display: "x" } })).status, 401, "no token");
  eq((await w.call(`/v2/grp/${code}/av`, { token: "nope", body: { id: a.id } })).status, 401, "a stranger gets no photo");
  for (const bad of ["hello", "AAAA" + "A".repeat(60), "/9j/" + "A".repeat(core.AV_MAX_B64), "/9j/<svg>AAAAAAAAAAAAAAAA", 7,
    "/9j/" + "A".repeat(60), // right start, no end marker
    JPG.replace(/.$/, "").replace(/=*$/, "") + "=", // wrong padding
    JPG.slice(0, 20) + "\n" + JPG.slice(20), // line break inside
    JPG.replace(/\+/g, "-").replace(/\//g, "_") + "!", // not the standard alphabet
    btoa("<svg xmlns='http://www.w3.org/2000/svg'><script>1</script></svg>".padEnd(120, " ")), // not a JPEG
    null, {}, [JPG]]) {
    const r = await w.call(`/v2/grp/${code}/me`, { token: a.token, body: { av: bad } });
    eq([r.status, r.json.error], [400, "bad_av"], "bad photo " + String(bad).slice(0, 12));
  }
  eq((await w.call(`/v2/grp/${code}/me`, { token: a.token, raw: "x".repeat(core.MAX_BODY_ME + 1) })).status, 413);
  // a photo of the largest size fits in the body allowed for /me, and in no other route
  const big = jpgB64(6000); // exactly 8000 characters
  eq((await w.call(`/v2/grp/${code}/me`, { token: a.token, body: { av: big } })).status, 200);
  eq((await w.call(`/v2/grp/${code}/pos`, { token: a.token, body: { av: big } })).status, 413);
  // not too often: each change is a storage write
  const soon = await w.call(`/v2/grp/${code}/me`, { token: a.token, body: { display: "Ana2" } });
  eq([soon.status, soon.json.error], [429, "slow_down"]);
  w.clock.t += core.ME_MIN_GAP_MS;
  const off = await w.call(`/v2/grp/${code}/me`, { token: a.token, body: { av: "" } });
  eq([off.status, off.json.av], [200, null]);
  eq((await w.call(`/v2/grp/${code}/av`, { token: b.token, body: { id: a.id } })).json.av, null);
  // a rename alone keeps the photo; nobody can touch another rider's profile (there is no field for it)
  const m = await w.call(`/v2/grp/${code}/me`, { token: b.token, body: { av: JPG } });
  w.clock.t += core.ME_MIN_GAP_MS;
  const r = await w.call(`/v2/grp/${code}/me`, { token: b.token, body: { display: "Be", id: a.id } });
  eq([r.json.id, r.json.n, r.json.av], [b.id, "Be", m.json.av]);
});

// ------------------------------------------------------------------ profile: review additions
const me = (w, code, r, body) => w.call(`/v2/grp/${code}/me`, { token: r.token, body });
const av = (w, code, r, id) => w.call(`/v2/grp/${code}/av`, { token: r.token, body: { id } });
test("profile: no-op requests and repeated photos write nothing and do not use the 5 s slot", async () => {
  const w = mk();
  const { code, riders: [a] } = await ride(w, 1);
  const st = w.env.GROUPS.storage("g:" + w.norm(code));
  let before = st.writes;
  eq((await me(w, code, a, {})).status, 200);
  eq((await me(w, code, a, { display: "Ana" })).status, 200); // same name as at creation
  eq((await me(w, code, a, { av: "" })).json.av, null); // removing a photo that is not there
  eq(st.writes, before, "nothing written");
  eq((await me(w, code, a, { av: JPG })).status, 200);
  before = st.writes;
  w.clock.t += core.ME_MIN_GAP_MS;
  eq((await me(w, code, a, { av: JPG })).status, 200, "same photo again");
  eq(st.writes, before, "no write for the same photo");
});
test("profile: photo is stored under a:<id>, three rows per change, and leaves with the rider", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const st = w.env.GROUPS.storage("g:" + w.norm(code));
  const before = st.writes;
  await me(w, code, b, { av: JPG, display: "Bea" });
  eq(st.writes - before, 3, "member + meta + photo");
  ok(st.map.has("a:" + b.id) && !st.map.has("a:" + a.id));
  ok(!JSON.stringify(st.map.get("m:" + b.id)).includes(JPG), "the member record keeps only the revision");
  await w.call(`/v2/grp/${code}/leave`, { token: b.token });
  ok(!st.map.has("a:" + b.id) && !st.map.has("m:" + b.id), "photo and member gone at once");
  const j = await w.call(`/v2/grp/${code}/join`, { body: { display: "New" } });
  eq((await av(w, code, a, j.json.riderId)).json.av, null, "a new rider never inherits a photo");
  eq((await av(w, code, a, b.id)).json.av, null);
  // end and expiry: nothing is served and everything is deleted by the alarm
  await me(w, code, a, { av: jpgB64(300) });
  await w.call(`/v2/grp/${code}/end`, { token: a.token });
  eq((await av(w, code, a, a.id)).status, 410);
  eq((await me(w, code, a, { display: "x" })).status, 410);
  w.clock.t += core.END_GRACE_MS + 1;
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(st.map.size, 0, "photos wiped with the group");
});
test("profile: last member leaving, then the wipe, removes the photo", async () => {
  const w = mk();
  const { code, riders: [a] } = await ride(w, 1);
  const st = w.env.GROUPS.storage("g:" + w.norm(code));
  await me(w, code, a, { av: JPG });
  await w.call(`/v2/grp/${code}/leave`, { token: a.token });
  w.clock.t += core.EMPTY_GRACE_MS + 1;
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(st.map.size, 0);
});
test("profile: strangers get nothing and are counted like failed pos calls; the answers have one shape", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  await me(w, code, b, { av: JPG });
  for (let i = 0; i < 8; i++) eq((await w.call(`/v2/grp/${code}/av`, { token: "z".repeat(32), body: { id: b.id }, ip: "6.6.6.6" })).status, 401);
  const r = await w.call(`/v2/grp/${code}/av`, { token: "z".repeat(32), body: { id: b.id }, ip: "6.6.6.6" });
  eq([r.status, r.json.error], [429, "too_many_attempts"]);
  eq((await w.call(`/v2/grp/ABCD-EFGH/me`, { token: "z".repeat(32), body: { display: "x" }, ip: "6.6.6.6" })).status, 429);
  ok(!JSON.stringify(w.seen.filter((s) => s.path.endsWith("/av") && /"error"/.test(s.text)).map((s) => s.text)).includes(JPG.slice(0, 20)), "no photo in any error");
  // same shape for: member with a photo gone, member without photo, unknown id, junk id
  const shapes = [];
  for (const id of ["nobody", a.id, "x".repeat(500), 12, null]) shapes.push(Object.keys((await av(w, code, a, id)).json).sort().join());
  ok(new Set(shapes).size === 1, shapes.join(" | "));
  eq((await w.call(`/v2/grp/${code}/av`, { token: a.token, body: {}, ip: "7.7.7.7" })).status, 200);
});
test("profile: /me cannot touch another rider and takes no id", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  await me(w, code, b, { av: JPG });
  await me(w, code, a, { id: b.id, rider: b.id, av: "", display: "Mine" });
  const seen = (await pos(w, code, b)).json.members;
  eq(seen.find((m) => m.id === a.id).n, "Mine");
  ok(seen.find((m) => m.id === b.id).av, "b keeps its photo");
});
test("profile: two changes at once from one rider: one wins, the other waits", async () => {
  const w = mk();
  const { code, riders: [a] } = await ride(w, 1);
  const rs = await Promise.all([me(w, code, a, { av: JPG }), me(w, code, a, { av: jpgB64(300) })]);
  eq(rs.map((r) => r.status).sort(), [200, 429]);
});
test("profile: a limited number of changes in the life of a group", async () => {
  const w = mk();
  const { code, riders: [a] } = await ride(w, 1);
  let last = null;
  for (let i = 0; i < core.ME_MAX_PER_GROUP + 5; i++) {
    w.clock.t += core.ME_MIN_GAP_MS;
    const r = await me(w, code, a, { display: "N" + i });
    if (r.status !== 200) { last = [i, r.status, r.json.error]; break; }
  }
  eq(last, [core.ME_MAX_PER_GROUP, 429, "profile_limit"]);
});
test("profile: /pos stays small with a full group with photos (revisions only) and old fields are unchanged", async () => {
  const w = mk();
  const { code, riders } = await ride(w, core.MAX_RIDERS);
  for (const r of riders) { await me(w, code, r, { av: jpgB64(6000, 0x42) }); }
  const p = await pos(w, code, riders[0], { lat: 1, lon: 1, ts: w.clock.t });
  ok(p.text.length < 8000, "answer size " + p.text.length);
  ok(!/\/9j\//.test(p.text), "no image in /pos");
  const m = p.json.members[0];
  for (const k of ["id", "n", "lat", "lon", "spd", "hdg", "ts", "st"]) ok(k in m, k);
  eq(p.json.proto, 1);
  ok(riders.length === core.MAX_RIDERS && p.json.members.every((x) => /^[0-9a-f]{8}$/.test(x.av)));
});
test("profile: a rider can remove the photo; the revision changes with the picture", async () => {
  const w = mk();
  const { code, riders: [a] } = await ride(w, 1);
  const r1 = (await me(w, code, a, { av: JPG })).json.av;
  w.clock.t += core.ME_MIN_GAP_MS;
  const r2 = (await me(w, code, a, { av: jpgB64(121) })).json.av;
  ok(r1 !== r2 && /^[0-9a-f]{8}$/.test(r2));
  w.clock.t += core.ME_MIN_GAP_MS;
  eq((await me(w, code, a, { av: "" })).json.av, null);
  eq((await av(w, code, a, a.id)).json.av, null);
});
test("every route of the combined worker still answers (a vanished route would be a bare 404)", async () => {
  const env = { ...mkEnv(), TELEGRAM_BOT_TOKEN: "123:TEST", TELEGRAM_CHAT_ID: "42", EXPORT_TOKEN: "t".repeat(40) };
  const call = (path, init) => worker.fetch(new Request(BASE + path, init), env, { waitUntil() {} });
  const realFetch = globalThis.fetch;
  globalThis.fetch = async () => new Response("{}");
  try {
    eq((await call("/")).status, 200);
    eq((await call("/v1/ping", { method: "POST", body: JSON.stringify({ uuid: UUID, type: "ping", version: "2.6" }) })).status, 200);
    eq((await call("/v1/ping", { method: "POST", body: "nope" })).status, 400);
    eq((await call("/v1/apple", { method: "POST", body: "" })).status, 400);
    eq((await call("/v1/export", { headers: { authorization: "Bearer " + "t".repeat(40) } })).status, 200);
    eq((await call("/v1/export")).status, 401);
    const secret = await webhookSecret(env.TELEGRAM_BOT_TOKEN);
    eq((await call("/tg/" + secret, { method: "POST", body: JSON.stringify({ message: { text: "/cuadros", chat: { id: 42 } } }) })).status, 200);
    eq((await call("/tg/wrong", { method: "POST", body: "{}" })).status, 404);
    const live = await call("/v1/live", { method: "POST", body: "{}" });
    eq(live.status, 200); ok((await live.json()).id);
    ok((await (await call("/v1/live/ABCDEFGHJKLM/pos")).text()) !== "not found", "live pos route is handled by live.js");
    const page = await call("/l/ABCDEFGHJKLM");
    eq(page.status, 200); ok(/html/.test(page.headers.get("content-type")));
    const g = await call("/v2/grp", { method: "POST", body: "{}" });
    eq([g.status, (await g.json()).error], [503, "unavailable"], "groups route present (no Durable Object bound in this env)");
  } finally { globalThis.fetch = realFetch; }
});

// ------------------------------------------------------------------ shared route
const NOTES = [];
const stepsOf = (i) => [40 + (i % 7), 60 + (i % 5)];
function mkRoute({ n = 50, stops = 3, name = "Ruta de prueba", nameLen = 12 } = {}) {
  const pts = [];
  let la = 4138879, lo = 215899;
  for (let i = 0; i < n; i++) { pts.push([la, lo]); const [a, b] = stepsOf(i); la += a; lo += b; }
  const m = [0];
  for (let i = 1; i < n; i++) m.push(m[i - 1] + Math.round(rt.chord(pts[i - 1], pts[i]) * 1.02) + 1);
  const len = m[n - 1];
  const list = [];
  for (let k = 0; k < stops; k++) {
    const at = pts[Math.floor(((k + 1) * (n - 1)) / (stops + 1))];
    list.push({ id: (k + 1).toString(16).padStart(8, "0"), n: ("Parada " + k).padEnd(nameLen, "x").slice(0, nameLen), lat: at[0] + 3, lon: at[1] - 2, along: Math.floor((len * (k + 1)) / (stops + 1)), off: Math.min(2000, k * 3) });
  }
  return { name, len, line: rt.encodePolyline(pts), m: rt.encodeSeries(m), stops: list };
}
const route = (w, code, r, body, extra = {}) => w.call(`/v2/grp/${code}/route`, { token: r.token, body, ...extra });
const routeGet = (w, code, r) => w.call(`/v2/grp/${code}/route-get`, { token: r.token, body: {} });
const routeClear = (w, code, r) => w.call(`/v2/grp/${code}/route-clear`, { token: r.token, body: {} });
const parseVectors = (txt) => txt.split("\n").map((l) => l.trim()).filter((l) => l && !l.startsWith("#"));

test("route codec: every shared vector (vectores.txt) decodes and encodes to the same values", async () => {
  const txt = await (await fetch("vectores.txt")).text();
  const lines = parseVectors(txt);
  let nm = 0, np = 0;
  for (const l of lines) {
    const [left, right] = l.split(" -> ");
    if (right.includes("| enteros")) {
      const [text, ints] = right.split(" | enteros ");
      const want = JSON.parse(ints.replace(/\(/g, "[").replace(/\)/g, "]"));
      eq(rt.decodePolyline(text), want, "decode " + text);
      eq(rt.encodePolyline(want), text, "encode " + text);
      const floats = JSON.parse(left.replace(/\(/g, "[").replace(/\)/g, "]"));
      eq(floats.map(([a, b]) => [Math.floor(a * 1e5 + 0.5), Math.floor(b * 1e5 + 0.5)]), want, "rounding floor(v*1e5+0.5) " + left);
      np++;
    } else {
      const vals = JSON.parse(left);
      eq(rt.decodeSeries(right), vals, "decode m " + right);
      eq(rt.encodeSeries(vals), right, "encode m " + right);
      nm++;
    }
  }
  eq([nm, np], [5, 4], "all vectors of the file were checked");
  // decoder strictness
  eq(rt.decodePolyline("_p~iF~ps|U_ulLnnqC_mqNvxq`"), null, "a cut number");
  eq(rt.decodePolyline("_p~iF~ps|U_"), null, "odd count of values (and a cut number)");
  eq(rt.decodePolyline("??_"), null, "odd count");
  eq(rt.decodeSeries("?\u007f"), null, "character out of 63..126");
  eq(rt.decodeSeries("?\n"), null);
  eq(rt.decodeSeries("~~~~~~~~?"), null, "more chunks than a value can have");
});
test("route names: the closed White_Space list, Cc/Cf removal, 40 code points", () => {
  const clean = (s) => rt.cleanName(s);
  eq(clean("  a\t\tb\u0085c\u001fd\ufeffe "), "a b cde");
  for (const cp of [0x09, 0x0a, 0x0b, 0x0c, 0x0d, 0x20, 0x85, 0xa0, 0x1680, 0x2000, 0x2005, 0x200a, 0x2028, 0x2029, 0x202f, 0x205f, 0x3000]) {
    eq(clean("a" + String.fromCodePoint(cp) + "b"), "a b", "white space U+" + cp.toString(16));
  }
  for (const cp of [0x1c, 0x1d, 0x1e, 0x1f, 0x00, 0x7f, 0x9f, 0xad, 0x200b, 0x200e, 0x202e, 0x2060, 0xfeff]) {
    eq(clean("a" + String.fromCodePoint(cp) + "b"), "ab", "removed U+" + cp.toString(16));
  }
  eq(clean("a\u200cb\u200dc"), "a\u200cb\u200dc", "ZWNJ and ZWJ stay inside");
  eq(clean("a\u200d"), "a", "trailing ZWJ goes");
  eq(clean("Bar & \"Grill\" <b> 'x' \\"), "Bar & \"Grill\" <b> 'x' \\", "markup characters are allowed");
  eq(clean("x".repeat(39) + " " + "y".repeat(10)), "x".repeat(39), "cut at 40 then trailing space removed");
  eq(clean("a".repeat(39) + "😀😀"), "a".repeat(39) + "😀", "a surrogate pair is never split");
  eq(clean("a".repeat(38) + "b\u200dc"), "a".repeat(38) + "b", "trailing ZWJ after the cut is removed");
  eq(clean("\ud800"), null, "unpaired surrogate");
  eq(rt.nameProblem("Bar Can Pep"), null);
  eq(rt.nameProblem(""), null);
  eq(rt.nameProblem(" a"), "name");
  eq(rt.nameProblem("a  b"), "name");
  eq(rt.nameProblem("a\u0085b"), "name");
  eq(rt.nameProblem("a\ufeffb"), "name");
  eq(rt.nameProblem("x".repeat(41)), "name_long");
  eq(rt.nameProblem("😀".repeat(40)), null);
  eq(rt.nameProblem("😀".repeat(41)), "name_long");
  eq(rt.nameProblem("a\ud800b"), "name");
  eq(rt.nameProblem(5), "name");
  eq(clean(clean("  x \u200b y\u0085")), clean("  x \u200b y\u0085"), "idempotent");
});
test("route: creator sets it, a member sees the capability and the revision, fetches it once per revision", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const before = await pos(w, code, b);
  eq([before.json.caps.includes("rt"), before.json.rt], [true, null]);
  eq((await routeGet(w, code, b)).json, { rt: null, name: null, len: null, line: null, m: null, stops: [], proto: 1 });
  const body = mkRoute();
  const set = await route(w, code, a, { ...body, junk: { deep: [1] } });
  eq([set.status, set.json.points, set.json.stops], [200, 50, 3]);
  ok(/^[0-9a-f]{8}$/.test(set.json.rt));
  const seen = await pos(w, code, b);
  eq(seen.json.rt, set.json.rt);
  ok(seen.text.length < 1400 && !seen.text.includes(body.line), "/pos carries the revision only");
  const got = await routeGet(w, code, b);
  eq([got.status, got.json.rt, got.json.name, got.json.len, got.json.line, got.json.m, got.json.stops], [200, set.json.rt, body.name, body.len, body.line, body.m, body.stops]);
  ok(!("junk" in got.json), "only the known fields are stored");
  const st = w.env.GROUPS.storage("g:" + w.norm(code));
  ok(st.map.has("r") && typeof st.map.get("r") === "string");
  // the same route again: same revision, no write, no slot used
  w.clock.t += 31_000;
  const writes = st.writes;
  eq((await route(w, code, a, body)).json.rt, set.json.rt);
  eq(st.writes, writes, "no write for the same route");
  // a change: new revision
  const next = await route(w, code, a, mkRoute({ name: "Otra" }));
  ok(next.status === 200 && next.json.rt !== set.json.rt);
  eq((await pos(w, code, b)).json.rt, next.json.rt);
  eq(st.writes - writes, 2, "two rows per change (route and meta)");
  // survives eviction, like members and photos
  w.env.GROUPS.evict("g:" + w.norm(code));
  eq((await routeGet(w, code, b)).json.name, "Otra");
  eq((await pos(w, code, b)).json.rt, next.json.rt);
});
test("route: only the creator; the route stays when the creator leaves and the new creator may replace it", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const body = mkRoute();
  const no = await route(w, code, b, body);
  eq([no.status, no.json.error], [403, "not_creator"]);
  eq((await routeClear(w, code, b)).status, 403);
  eq((await route(w, code, a, body)).status, 200);
  await w.call(`/v2/grp/${code}/leave`, { token: a.token });
  eq((await routeGet(w, code, b)).json.name, body.name, "the route stays");
  w.clock.t += 31_000;
  eq((await route(w, code, b, mkRoute({ name: "Mía" }))).status, 200);
  eq((await routeGet(w, code, b)).json.name, "Mía");
  eq((await w.call(`/v2/grp/${code}/route`, { token: "z".repeat(32), body })).status, 401);
});
test("route: one change per 30 s, 20 changes per group, clear and get", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  eq((await route(w, code, a, mkRoute({ name: "r0" }))).status, 200);
  w.clock.t += 12_000;
  const slow = await route(w, code, a, mkRoute({ name: "r1" }));
  eq([slow.status, slow.json.error, slow.json.retryMs], [429, "slow_down", 18_000]);
  eq((await routeClear(w, code, a)).json.error, "slow_down", "a clear counts as a change too");
  w.clock.t += 18_000;
  eq((await routeClear(w, code, a)).json, { rt: null, proto: 1 });
  eq((await routeGet(w, code, b)).json.rt, null);
  eq((await pos(w, code, b)).json.rt, null);
  const st = w.env.GROUPS.storage("g:" + w.norm(code));
  ok(!st.map.has("r"), "the route is deleted");
  const writes = st.writes;
  w.clock.t += 31_000;
  eq((await routeClear(w, code, a)).json, { rt: null, proto: 1 });
  eq(st.writes, writes, "clearing nothing writes nothing");
  // 2 changes so far; 18 more are allowed, the 21st is refused
  let last = null;
  for (let i = 0; i < 25; i++) {
    w.clock.t += 31_000;
    const r = await route(w, code, a, mkRoute({ name: "v" + i }));
    if (r.status !== 200) { last = [i, r.status, r.json.error]; break; }
  }
  eq(last, [18, 429, "route_limit"]);
  eq((await route(w, code, a, mkRoute({ name: "v17" }))).status, 200, "the route in force sent again is still a no-op 200");
});
test("route: every validation error answers 400 bad_route with its reason", async () => {
  const w = mk();
  const { code, riders: [a] } = await ride(w, 1);
  const good = mkRoute({ stops: 4 });
  let clock = 0;
  const bad = async (mut, why, index) => {
    const b = JSON.parse(JSON.stringify(good));
    mut(b);
    const r = await route(w, code, a, b);
    eq([r.status, r.json.error, r.json.why, r.json.index], [400, "bad_route", why, index], JSON.stringify([why, index]));
  };
  await bad((b) => { b.line = 5; }, "line");
  await bad((b) => { b.line = b.line + "~"; }, "line");
  await bad((b) => { b.line = "??"; }, "line", undefined); // one point
  await bad((b) => { b.line = rt.encodePolyline([[10, 10], [9_100_000, 0]]); }, "line");
  await bad((b) => { b.line = "x".repeat(40_001); }, "line");
  await bad((b) => { b.line = rt.encodePolyline(Array.from({ length: 6001 }, (_, i) => [i, i])); }, "line");
  await bad((b) => { b.len = 0; }, "len");
  await bad((b) => { b.len = 3_000_001; }, "len");
  await bad((b) => { b.len = 1.5; }, "len");
  await bad((b) => { b.m = "x"; }, "m");
  await bad((b) => { b.len += 1; }, "m", undefined); // last value of m is not len
  await bad((b) => { b.m = rt.encodeSeries([0, 5, 4].concat(rt.decodeSeries(b.m).slice(3))); }, "m");
  await bad((b) => { const v = rt.decodeSeries(b.m); v[1] = 1; v.forEach((x, i) => { if (i > 1) v[i] = Math.max(v[i], 1); }); b.m = rt.encodeSeries(v); }, "m"); // a step shorter than the chord
  await bad((b) => { b.m = rt.encodeSeries([1].concat(rt.decodeSeries(b.m).slice(1))); }, "m");
  await bad((b) => { b.stops = "no"; }, "stops");
  await bad((b) => { b.stops = Array.from({ length: 201 }, (_, i) => ({ ...good.stops[0], id: i.toString(16).padStart(8, "0") })); }, "stops");
  await bad((b) => { b.stops[2] = 7; }, "stops", 2);
  await bad((b) => { b.stops[1].id = "ABCDEFGH"; }, "id", 1);
  await bad((b) => { b.stops[1].id = "0000001-2"; }, "id", 1);
  await bad((b) => { b.stops[1].id = "00000001-1"; }, "id", 1);
  await bad((b) => { b.stops[3].id = b.stops[0].id; }, "id", 3);
  await bad((b) => { b.stops[0].n = " Bar"; }, "name", 0);
  await bad((b) => { b.stops[0].n = "a\u0085b"; }, "name", 0);
  await bad((b) => { b.stops[0].n = "x".repeat(41); }, "name_long", 0);
  await bad((b) => { b.stops[0].n = undefined; }, "name", 0);
  await bad((b) => { b.name = "Ruta  doble"; }, "name");
  await bad((b) => { b.name = "y".repeat(41); }, "name_long");
  await bad((b) => { b.stops[2].lat = 41.38879; }, "lat", 2);
  await bad((b) => { b.stops[2].lat = 9_000_001; }, "lat", 2);
  await bad((b) => { b.stops[2].lon = -18_000_001; }, "lon", 2);
  await bad((b) => { b.stops[2].lon = "1"; }, "lon", 2);
  await bad((b) => { b.stops[2].along = b.stops[1].along - 1; }, "along", 2);
  await bad((b) => { b.stops[3].along = b.len + 1; }, "along", 3);
  await bad((b) => { b.stops[0].along = -1; }, "along", 0);
  await bad((b) => { b.stops[1].off = 2001; }, "off", 1);
  await bad((b) => { b.stops[1].off = -1; }, "off", 1);
  await bad((b) => { b.stops[1].off = 1.5; }, "off", 1);
  w.clock.t += clock;
  // nothing was stored by any of that, and the good one still goes through
  const st = w.env.GROUPS.storage("g:" + w.norm(code));
  ok(!st.map.has("r"));
  eq((await route(w, code, a, good)).status, 200);
  // stops may be absent, the name may be null or empty
  w.clock.t += 31_000;
  const r2 = await route(w, code, a, { ...good, stops: undefined, name: "" });
  eq([r2.status, r2.json.stops], [200, 0]);
  eq((await routeGet(w, code, a)).json.name, null);
});
test("route: body cap 112 KiB, bad json, and the largest legitimate route fits with time measured", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const tooBig = await w.call(`/v2/grp/${code}/route`, { token: a.token, raw: " ".repeat(rt.ROUTE_MAX_BODY + 1) });
  eq([tooBig.status, tooBig.json.error], [413, "too_large"]);
  eq((await w.call(`/v2/grp/${code}/route`, { token: a.token, raw: "{nope" })).status, 400);
  eq((await w.call(`/v2/grp/${code}/route-get`, { token: a.token, raw: "x".repeat(3000) })).status, 413, "the larger cap is for /route only");
  const big = mkRoute({ n: 6000, stops: 200, nameLen: 40 });
  const size = JSON.stringify(big).length;
  ok(size < rt.ROUTE_MAX_BODY, "max route is " + size + " bytes");
  const t0 = performance.now();
  const r = await route(w, code, a, big);
  const t1 = performance.now();
  eq([r.status, r.json.points, r.json.stops], [200, 6000, 200]);
  const g = await routeGet(w, code, b);
  const t2 = performance.now();
  eq(g.json.stops.length, 200);
  const g2 = await routeGet(w, code, b);
  const t3 = performance.now();
  NOTES.push(`route 6000 points + 200 stops: body ${size} bytes (line ${big.line.length}, m ${big.m.length} characters); set ${(t1 - t0).toFixed(1)} ms, first get ${(t2 - t1).toFixed(1)} ms, cached get ${(t3 - t2).toFixed(1)} ms (Chromium, mocks, not workerd)`);
  const text = JSON.stringify(big);
  const p0 = performance.now(); JSON.parse(text); const p1 = performance.now();
  const v = rt.validateRoute(big); const p2 = performance.now();
  await core.sha(v.json); const p3 = performance.now();
  NOTES.push(`pieces for the same route: JSON.parse ${(p1 - p0).toFixed(1)} ms (Worker and group object each), validateRoute ${(p2 - p1).toFixed(1)} ms, SHA-256 ${(p3 - p2).toFixed(1)} ms`);
  ok(g2.status === 200 && t1 - t0 < 2000);
});
test("route: wiped with the group (end, expiry, last member), and strangers learn nothing", async () => {
  const w = mk();
  const g1 = await ride(w, 2);
  await route(w, g1.code, g1.riders[0], mkRoute());
  await w.call(`/v2/grp/${g1.code}/end`, { token: g1.riders[0].token });
  eq((await routeGet(w, g1.code, g1.riders[1])).status, 410);
  eq((await route(w, g1.code, g1.riders[0], mkRoute())).status, 410);
  w.clock.t += core.END_GRACE_MS + 1;
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(w.env.GROUPS.storage("g:" + w.norm(g1.code)).map.size, 0, "route gone with the group");
  const g2 = await ride(w, 1);
  await route(w, g2.code, g2.riders[0], mkRoute());
  await w.call(`/v2/grp/${g2.code}/leave`, { token: g2.riders[0].token });
  w.clock.t += core.EMPTY_GRACE_MS + 1;
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(w.env.GROUPS.storage("g:" + w.norm(g2.code)).map.size, 0);
  const g3 = await ride(w, 1);
  await route(w, g3.code, g3.riders[0], mkRoute());
  w.clock.t += 12 * 3_600_000 + 1;
  eq((await routeGet(w, g3.code, g3.riders[0])).status, 410);
  await w.env.GROUPS.fireAlarms(w.clock.t);
  eq(w.env.GROUPS.storage("g:" + w.norm(g3.code)).map.size, 0);
  // failed attempts are counted like pos/leave/end: the 9th is a 429
  const g4 = await ride(w, 1);
  await route(w, g4.code, g4.riders[0], mkRoute());
  for (let i = 0; i < 8; i++) eq((await w.call(`/v2/grp/${g4.code}/route-get`, { token: "q".repeat(32), body: {}, ip: "4.4.4.4" })).status, 401);
  eq((await w.call(`/v2/grp/${g4.code}/route-get`, { token: "q".repeat(32), body: {}, ip: "4.4.4.4" })).status, 429);
  eq((await w.call(`/v2/grp/${g4.code}/route-get`, { token: "q".repeat(32), body: {}, ip: "5.4.4.4" })).json.error, "bad_token");
  eq((await w.call(`/v2/grp/ABCD-EFGH/route`, { token: "q".repeat(32), body: {}, ip: "5.4.4.4" })).json.error, "unknown_group");
});
test("route: a rider that ignores the capability sees the same /pos as before plus two ignorable fields", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const p1 = (await pos(w, code, b, { lat: 41, lon: 2, ts: w.clock.t })).json;
  await route(w, code, a, mkRoute());
  const p2 = (await pos(w, code, b, {})).json;
  for (const k of ["members", "you", "creator", "expiresAt", "serverTs", "proto"]) ok(k in p2, k);
  eq(Object.keys(p2.members[0]).sort(), Object.keys(p1.members[0]).sort(), "member fields unchanged");
  eq(Object.keys(p2).filter((k) => !(k in p1)), [], "same top-level fields (rt was already there as null)");
  eq([p1.rt, typeof p2.rt], [null, "string"]);
});

test("route m check: short segments and rounding never refuse a correctly built route; absurd steps still do", () => {
  const mkLine = (pts, mv) => ({ name: null, len: mv[mv.length - 1], line: rt.encodePolyline(pts), m: rt.encodeSeries(mv), stops: [] });
  const A = [4138879, 215899], far = [4139879, 215899]; // far: about 1.1 km north
  const L = Math.round(rt.chord(A, far));
  eq(rt.validateRoute(mkLine([A, A, far], [0, 0, L])).error, undefined, "duplicate consecutive points, step 0");
  eq(rt.validateRoute(mkLine([A, [A[0] + 1, A[1]], far], [0, 0, L])).error, undefined, "a 0.6-1.1 m segment with step 0");
  eq(rt.validateRoute(mkLine([A, [A[0] + 1, A[1] + 1], far], [0, 1, L])).error, undefined, "a 1.4 m segment with step 1");
  eq(rt.validateRoute(mkLine([A, [A[0] + 2, A[1] + 2], far], [0, 2, L])).error, undefined, "a 2.8 m segment with step 2");
  // the worst honest case of the derivation: original points 0.93 m apart, step 0, rounded chord 2.5 m
  const wc = [A, [A[0] + 2, A[1] + 1], far];
  ok(rt.chord(wc[0], wc[1]) > 2.2 && rt.chord(wc[0], wc[1]) < 2.8, "chord " + rt.chord(wc[0], wc[1]));
  eq(rt.validateRoute(mkLine(wc, [0, 0, L])).error, undefined, "step 0 on a chord of about 2.5 m");
  // still refused: a 10 km segment claiming 9 km, a step of 0 on a 100 m segment, a shrinking series
  const north10 = [A[0] + 8993, A[1]];
  eq(rt.validateRoute(mkLine([A, north10], [0, 9000])).error, { why: "m" });
  eq(rt.validateRoute(mkLine([A, north10], [0, 9600])).error, undefined, "9.6 km on 10 km is within the 5 %");
  eq(rt.validateRoute(mkLine([A, [A[0] + 90, A[1]], far], [0, 0, L])).error, { why: "m" });
  eq(rt.validateRoute(mkLine([A, far], [0, 3])).error, { why: "m" });
});
test("route m check: 300 random honestly built routes (0.3-30 m segments, duplicates, any latitude) are never refused", () => {
  let seed = 123456789;
  const rnd = () => { seed = (seed + 0x6d2b79f5) | 0; let t = Math.imul(seed ^ (seed >>> 15), 1 | seed); t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t; return ((t ^ (t >>> 14)) >>> 0) / 4294967296; };
  const rad = Math.PI / 180, K = 6_371_000 * rad;
  const hv = (a, b) => { const dp = (b[0] - a[0]) * rad, dl = (b[1] - a[1]) * rad; const h = Math.sin(dp / 2) ** 2 + Math.cos(a[0] * rad) * Math.cos(b[0] * rad) * Math.sin(dl / 2) ** 2; return 2 * 6_371_000 * Math.asin(Math.sqrt(h)); };
  let refused = 0, segments = 0, shortest = Infinity;
  for (let r = 0; r < 300; r++) {
    let p = [(rnd() * 2 - 1) * 70, (rnd() * 2 - 1) * 170];
    const orig = [p], cum = [0];
    const n = 20 + Math.floor(rnd() * 280);
    for (let i = 1; i < n; i++) {
      const d = i % 11 === 0 ? 0 : 0.3 + rnd() * 29.7, b = rnd() * 2 * Math.PI;
      const q = [p[0] + (d * Math.cos(b)) / K, p[1] + (d * Math.sin(b)) / (K * Math.cos(p[0] * rad))];
      cum.push(cum[i - 1] + hv(p, q)); orig.push(q); p = q;
    }
    const ints = orig.map(([a, o]) => [Math.floor(a * 1e5 + 0.5), Math.floor(o * 1e5 + 0.5)]);
    const mv = cum.map((c) => Math.floor(c + 0.5));
    if (mv[n - 1] < 1) continue;
    segments += n - 1;
    const v = rt.validateRoute({ name: null, len: mv[n - 1], line: rt.encodePolyline(ints), m: rt.encodeSeries(mv), stops: [] });
    if (v.error) { refused++; NOTES.push("refused random route " + r + ": " + JSON.stringify(v.error)); }
  }
  eq(refused, 0);
  ok(segments > 30000, "segments checked: " + segments);
});

// ------------------------------------------------------------------ quick messages (docs/GROUP-RIDES.md)
test("msg: pure rules (kinds, fuel place, gaps, ok ends help/fuel, one fuel per group, expiry)", () => {
  eq(core.validateMsg({ k: "beer" }, rt.cleanName), { ignore: true }, "unknown kind is ignored");
  eq(core.validateMsg({}, rt.cleanName), { ignore: true });
  eq(core.validateMsg({ k: "wait", lat: 41 }, rt.cleanName), { msg: { k: "wait" } }, "only fuel carries a place");
  eq(core.validateMsg({ k: "fuel" }, rt.cleanName), { msg: { k: "fuel" } }, "fuel without a place (no coverage)");
  eq(core.validateMsg({ k: "fuel", lat: 41.1234567, lon: 2.7654321, n: "  Repsol <b>Km 12</b> " }, rt.cleanName).msg,
    { k: "fuel", lat: 41.12346, lon: 2.76543, n: rt.cleanName("  Repsol <b>Km 12</b> ") });
  eq(core.validateMsg({ k: "fuel", lat: 41 }, rt.cleanName), { error: "bad_pos" }, "both or neither");
  eq(core.validateMsg({ k: "fuel", lat: 91, lon: 2 }, rt.cleanName), { error: "bad_pos" });
  eq(core.validateMsg({ k: "fuel", lat: "41", lon: 2 }, rt.cleanName), { error: "bad_pos" });
  eq([core.msgTooSoon(null, "wait", 0), core.msgTooSoon(0, "wait", 19_999), core.msgTooSoon(0, "wait", 20_000)], [false, true, false]);
  eq([core.msgTooSoon(0, "help", 9_999), core.msgTooSoon(0, "help", 10_000)], [true, false]);
  let L = [];
  L = core.addMsg(L, { id: "1", from: "A", k: "help", t: 0 }, 0);
  L = core.addMsg(L, { id: "2", from: "B", k: "fuel", t: 1 }, 1);
  L = core.addMsg(L, { id: "3", from: "A", k: "fuel", t: 2 }, 2);
  eq(L.map((m) => m.id), ["1", "3"], "a new fuel replaces the earlier one");
  L = core.addMsg(L, { id: "4", from: "B", k: "ok", t: 3 }, 3);
  eq(L.map((m) => m.id), ["1", "3", "4"], "B's ok does not end A's help");
  L = core.addMsg(L, { id: "5", from: "A", k: "ok", t: 4 }, 4);
  eq(L.map((m) => m.id), ["4", "5"], "A's ok ends A's help and fuel");
  L = core.addMsg(L, { id: "6", from: "C", k: "help", t: 5 }, 5);
  L = core.addMsg(L, { id: "7", from: "C", k: "wait", t: 6 }, 6);
  eq(core.pruneMsgs(L, 6 + 120_000).map((m) => m.id), ["6"], "wait/ok live 120 s, help 15 min");
  eq(core.pruneMsgs(L, 5 + 15 * 60_000).map((m) => m.id), [], "help gone after 15 min");
  let big = [];
  for (let i = 0; i < core.MSG_KEEP + 5; i++) big = core.addMsg(big, { id: "x" + i, from: "R" + i, k: "wait", t: 100 }, 100);
  eq([big.length, big[0].id], [core.MSG_KEEP, "x5"], "bounded, oldest dropped");
});

test("msg: end to end through the Worker; /pos carries mq; gaps; bad token; ended", async () => {
  const w = mk();
  const { code, riders: [a, b] } = await ride(w, 2);
  const p0 = (await pos(w, code, b)).json;
  ok(p0.caps.includes("mq"), "capability");
  eq(p0.mq, [], "empty list at first");
  const s1 = await w.call(`/v2/grp/${code}/msg`, { token: a.token, body: { k: "fuel", lat: 41.5, lon: 2.1, n: "Gasolinera", junk: { x: 1 } } });
  eq([s1.status, typeof s1.json.id, s1.json.t], [200, "string", w.clock.t]);
  const p1 = (await pos(w, code, b)).json;
  eq(p1.mq, [{ id: s1.json.id, from: a.id, t: w.clock.t, k: "fuel", lat: 41.5, lon: 2.1, n: "Gasolinera" }]);
  const again = await w.call(`/v2/grp/${code}/msg`, { token: a.token, body: { k: "wait" } });
  eq([again.status, again.json.error], [429, "slow_down"]);
  ok(again.json.retryMs > 0 && again.json.retryMs <= 20_000, "retry " + again.json.retryMs);
  const unknown = await w.call(`/v2/grp/${code}/msg`, { token: b.token, body: { k: "party" } });
  eq([unknown.status, unknown.json.ignored], [200, true]);
  const badPlace = await w.call(`/v2/grp/${code}/msg`, { token: b.token, body: { k: "fuel", lat: 200, lon: 1 } });
  eq([badPlace.status, badPlace.json.error], [400, "bad_pos"]);
  w.clock.t += 20_000;
  eq((await w.call(`/v2/grp/${code}/msg`, { token: a.token, body: { k: "ok" } })).status, 200);
  eq((await pos(w, code, b)).json.mq.map((m) => m.k), ["ok"], "ok ended the fuel stop");
  w.clock.t += 120_000;
  eq((await pos(w, code, b)).json.mq, [], "expired");
  eq((await w.call(`/v2/grp/${code}/msg`, { token: "q".repeat(32), body: { k: "ok" }, ip: "6.6.6.6" })).status, 401);
  eq((await w.call(`/v2/grp/${code}/end`, { token: a.token, body: {} })).status, 200);
  eq((await w.call(`/v2/grp/${code}/msg`, { token: b.token, body: { k: "ok" } })).status, 410);
  for (const s of w.seen) ok(!s.text.includes(a.token) || s.path === "/v2/grp", "no token echoed");
});
// ------------------------------------------------------------------ share my ride live (src/live.js)
// Stand-in for the live.js statements only; the same SQL is checked against SQLite by run_live_sql.py.
function liveDb() {
  const live = new Map(), points = [], order = [];
  const exec = (sql, a) => {
    order.push(sql);
    if (/^INSERT INTO rate/.test(sql)) return { n: 1 };
    if (/^INSERT INTO live \(/.test(sql)) { live.set(a[0], { id: a[0], token_hash: a[1], name: a[2], created_at: a[3], expires_at: a[4], ended_at: null, lat: null, lon: null, spd: null, last_ts: null, last_update: null }); return {}; }
    if (/^SELECT \* FROM live WHERE id/.test(sql)) return live.has(a[0]) ? { ...live.get(a[0]) } : null;
    if (/^UPDATE live SET lat = \?/.test(sql)) { const r = live.get(a[5]); if (r && r.ended_at == null) Object.assign(r, { lat: a[0], lon: a[1], spd: a[2], last_ts: a[3], last_update: a[4] }); return {}; }
    if (/^INSERT INTO live_points/.test(sql)) { const r = live.get(a[3]); if (r && r.ended_at == null) points.push({ id: a[3], ts: a[0], lat: a[1], lon: a[2] }); return {}; }
    if (/^UPDATE live SET ended_at/.test(sql)) { const r = live.get(a[1]); if (r && r.ended_at == null) r.ended_at = a[0]; return {}; }
    if (/^UPDATE live SET lat = NULL/.test(sql)) { const r = live.get(a[0]); if (r) Object.assign(r, { lat: null, lon: null, spd: null, last_ts: null, last_update: null }); return {}; }
    if (/^DELETE FROM live_points/.test(sql)) { for (let i = points.length - 1; i >= 0; i--) if (points[i].id === a[0]) points.splice(i, 1); return {}; }
    if (/^DELETE FROM live WHERE/.test(sql)) { live.delete(a[0]); return {}; }
    if (/^SELECT lat, lon, ts FROM live_points/.test(sql)) return { results: points.filter((p) => p.id === a[0] && p.ts > a[1]).sort((x, y) => y.ts - x.ts).slice(0, a[2]) };
    if (/last_ts IS NOT NULL$/.test(sql)) return { results: [...live.values()].filter((r) => (r.ended_at != null || r.expires_at < a[0]) && r.last_ts != null) };
    if (/^SELECT id FROM live/.test(sql)) return { results: [...live.values()].filter((r) => (r.ended_at != null && r.ended_at < a[0]) || r.expires_at < a[0]) };
    throw new Error("statement not covered: " + sql);
  };
  const prepare = (sql) => ({ bind: (...a) => ({ first: async () => exec(sql, a), run: async () => exec(sql, a), all: async () => exec(sql, a), go: () => exec(sql, a) }) });
  return { live, points, prepare, batch: async (l) => l.map((s) => s.go()) };
}
const liveWorld = async () => {
  const env = { DB: liveDb() };
  const call = async (path, { method = "POST", token, body } = {}) => {
    const u = new URL(BASE + path);
    const r = await handleLive(new Request(u, { method, headers: token ? { authorization: "Bearer " + token } : {}, body: method === "POST" ? JSON.stringify(body || {}) : undefined }), env, u);
    return { status: r.status, json: await r.json() };
  };
  const s = (await call("/v1/live", { body: { name: "Ana" } })).json;
  const get = () => call(`/v1/live/${s.id}/pos?since=0`, { method: "GET" });
  return { env, call, s, get, row: () => env.DB.live.get(s.id) };
};

test("live: while open the link shows the position; ending wipes it at once and can be repeated", async () => {
  const w = await liveWorld(), at = Date.now() - 1000;
  eq((await w.call(`/v1/live/${w.s.id}`, { token: w.s.token, body: { lat: 41.5, lon: 2.1, spd: 50, ts: at } })).status, 200);
  const open = (await w.get()).json;
  eq([open.lat, open.lon, open.spd, open.ts, open.ended, open.trail], [41.5, 2.1, 50, at, false, [[41.5, 2.1]]]);
  eq((await w.call(`/v1/live/${w.s.id}/end`, { token: "x".repeat(32) })).status, 404, "a stranger cannot end it");
  eq((await w.get()).json.ended, false);
  for (let i = 0; i < 2; i++) eq((await w.call(`/v1/live/${w.s.id}/end`, { token: w.s.token })).status, 200, "repeatable");
  const over = (await w.get()).json;
  eq([over.ended, over.trail, over.name], [true, [], "Ana"]);
  for (const k of ["lat", "lon", "spd", "ts"]) ok(!(k in over), k + " must not be sent");
  eq([w.env.DB.points.length, w.row().lat, w.row().last_ts], [0, null, null], "nothing left stored");
});

test("live: a position that crosses with the end is not stored again", async () => {
  const w = await liveWorld();
  const real = w.env.DB.batch;
  w.env.DB.batch = async (l) => { w.env.DB.batch = real; w.row().ended_at = Date.now(); return real(l); }; // the end lands after the checks
  await w.call(`/v1/live/${w.s.id}`, { token: w.s.token, body: { lat: 41.5, lon: 2.1, ts: Date.now() } });
  eq([w.env.DB.points.length, w.row().lat], [0, null]);
  eq((await w.call(`/v1/live/${w.s.id}`, { token: w.s.token, body: { lat: 41, lon: 2 } })).status, 410);
});

test("live: an expired session hides its position at once; the cleanup deletes it, and a day later the session", async () => {
  const w = await liveWorld();
  await w.call(`/v1/live/${w.s.id}`, { token: w.s.token, body: { lat: 41.5, lon: 2.1, ts: Date.now() } });
  w.row().expires_at = Date.now() - 1;
  const p = (await w.get()).json;
  eq([p.ended, "lat" in p, p.trail], [true, false, []]);
  await cleanupLive(w.env);
  eq([w.env.DB.points.length, w.row().lat, !!w.row()], [0, null, true]);
  w.row().expires_at = Date.now() - 25 * 3_600_000;
  await cleanupLive(w.env);
  eq((await w.get()).status, 404);
});

export async function runAll() {
  const failures = [];
  let passed = 0;
  for (const [name, fn] of tests) {
    try { await fn(); passed++; } catch (e) { failures.push(name + " -> " + (e && e.message)); }
  }
  return { passed, failed: failures.length, total: tests.length, failures, notes: NOTES };
}
