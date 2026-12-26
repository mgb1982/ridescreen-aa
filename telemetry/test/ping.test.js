// Limits of /v1/ping and of the Telegram alerts, against an in-memory stand-in. Runs in Chromium via run_ping.py.
import worker, { resetClientLimit } from "../src/index.js";

function fakeDb() {
  const rate = new Map(), fps = new Map(), installs = new Set();
  const run = (sql, a) => {
    if (sql.startsWith("INSERT INTO rate")) { const k = a[0] + "|" + a[1]; rate.set(k, (rate.get(k) || 0) + 1); return { n: rate.get(k) }; }
    if (sql.startsWith("SELECT dash")) return installs.has(a[0]) ? {} : null;
    if (sql.startsWith("INSERT INTO installs")) { installs.add(a[0]); return null; }
    if (sql.startsWith("INSERT INTO fingerprints")) { fps.set(a[0], (fps.get(a[0]) || 0) + 1); return null; }
    if (sql.startsWith("SELECT count FROM fingerprints")) return { count: fps.get(a[0]) || 1 };
    if (sql.startsWith("SELECT COUNT")) return { n: installs.size };
    return null;
  };
  const prepare = (sql) => { const s = { a: [], bind(...a) { return { ...s, a, first: s.first, run: s.run }; }, async first() { return run(sql.trim(), this.a); }, async run() { return run(sql.trim(), this.a); } }; return s; };
  return { rate, prepare, async batch(l) { for (const s of l) await s.run(); } };
}

export async function runAll() {
  const failures = []; let passed = 0;
  const eq = (name, got, want) => { if (JSON.stringify(got) === JSON.stringify(want)) passed++; else failures.push(`${name}: ${JSON.stringify(got)} != ${JSON.stringify(want)}`); };
  const sent = [];
  const realFetch = globalThis.fetch, realNow = Date.now;
  let now = Date.UTC(2026, 11, 14, 10, 1, 0);
  Date.now = () => now;
  globalThis.fetch = async (u, o) => { sent.push(JSON.parse(o.body).text); return new Response("ok"); };
  let seq = 0;
  const uuid = () => "00000000-0000-4000-8000-" + String(++seq).padStart(12, "0");
  const post = async (env, ip, body) => {
    const jobs = [];
    const req = new Request("https://t.example/v1/ping", { method: "POST", body: JSON.stringify(body), headers: { "cf-connecting-ip": ip } });
    const r = await worker.fetch(req, env, { waitUntil: (p) => jobs.push(p) });
    await Promise.all(jobs);
    return r.status;
  };
  const env = () => ({ DB: fakeDb(), TELEGRAM_BOT_TOKEN: "x", TELEGRAM_CHAT_ID: "1", GRP_SALT: "salt-for-tests" });
  try {
    // One client changing its install id every time: 40 in ten minutes, then "slow down".
    let e = env(); resetClientLimit();
    const st = []; for (let i = 0; i < 45; i++) st.push(await post(e, "10.0.0.1", { uuid: uuid(), type: "ping" }));
    eq("first 40 pass", st.slice(0, 40).every((s) => s === 200), true);
    eq("the rest are refused", st.slice(40), [429, 429, 429, 429, 429]);
    eq("another client is not affected", await post(e, "10.0.0.2", { uuid: uuid(), type: "ping" }), 200);
    eq("the address is not stored", [...e.DB.rate.keys()].some((k) => k.includes("10.0.0")), false);
    now += 10 * 60_000;
    eq("ten minutes later it may again", await post(e, "10.0.0.1", { uuid: uuid(), type: "ping" }), 200);

    // A flood of fake crashes from many addresses: ten alerts, and errors still get through.
    e = env(); resetClientLimit(); sent.length = 0;
    const crash = (i, type) => ({ uuid: uuid(), type, version: "3.1", payload: `java.lang.Fake${"abcdefghijklmnopqrstuvwxyz"[i]}Exception: x\n\tat dev.zanderp.opencfmoto.C${i}.run(C.kt:1)` });
    for (let i = 0; i < 15; i++) await post(e, "10.0.1." + i, crash(i, "crash"));
    eq("crash alerts stop at 10", sent.filter((t) => t.includes("💥")).length, 10);
    await post(e, "10.0.2.1", crash(20, "error"));
    eq("an error still alerts", sent.filter((t) => t.includes("⚠️")).length, 1);
    // Something for the rider to do first is counted, but wakes nobody up.
    sent.length = 0;
    eq("a notice is taken", await post(e, "10.0.2.2", { uuid: uuid(), type: "error", version: "3.2", payload: "Notice: phone Wi-Fi off" }), 200);
    eq("and doesn't alert", sent.length, 0);
    await post(e, "10.0.2.3", { uuid: uuid(), type: "error", version: "3.2", payload: "Connection: Android Auto did not attach" });
    eq("a failed connection does", sent.filter((t) => t.includes("⚠️") && t.includes("did not attach")).length, 1);
    eq("the purchase budget is untouched", [...e.DB.rate.keys()].some((k) => k.startsWith("alerts:apple")), false);

    // The per-install limit stays.
    e = env(); resetClientLimit(); const same = uuid(); const s2 = [];
    for (let i = 0; i < 32; i++) s2.push(await post(e, "10.0.3." + i, { uuid: same, type: "ping" }));
    eq("30 an hour per install", [s2[29], s2[30]], [200, 429]);
    resetClientLimit();
    eq("bad json", await (async () => (await worker.fetch(new Request("https://t.example/v1/ping", { method: "POST", body: "{" }), e, { waitUntil() {} })).status)(), 400);
  } finally { globalThis.fetch = realFetch; Date.now = realNow; }
  return { passed, failed: failures.length, failures, total: passed + failures.length };
}
