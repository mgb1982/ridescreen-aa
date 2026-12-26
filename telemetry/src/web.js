// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen website counters: anonymous daily totals of page views, dash-pack downloads and clicks on the download buttons.
//
//   POST /v1/web      body (JSON sent as text/plain, so navigator.sendBeacon needs no preflight):
//                       {"k":"dl"|"send"|"big","id":"<pack id>"}  or
//                       {"k":"view"|"visit"|"appstore"|"android","p":"/path/"}  (the last two: a click on the App Store
//                       link or on the link to the Android releases page, with the page where it was made)
//                     from the apps' own galleries (no Origin header), a design just installed:
//                       {"k":"dl-ios"|"dl-android","id":"<pack id>"}
//   OPTIONS /v1/web   CORS preflight
//
// Always answers 204 (never an error page): invalid input, other origins, bots and over-budget clients store nothing.
// Stored: one counter per (UTC day, kind, key) in `web_stats`. No IP, no User-Agent, no identifier of any kind.
// The only per-client state is a short-lived counter in this isolate's memory (abuse limit), never written anywhere.

export const ORIGIN = "https://ridescreen.app";
const MAX_BODY = 300;
const MAX_KEYS_PER_DAY_KIND = 300;
const RETENTION_DAYS = 400;
const PACK_KINDS = new Set(["dl", "send", "big"]);
const APP_KINDS = new Set(["dl-ios", "dl-android"]); // designs installed from the gallery inside the apps
const PAGE_KINDS = new Set(["view", "visit", "appstore", "android"]);
const BOT = /bot|crawl|spider|slurp|headless|curl|wget|python|preview|monitor/i;

export const SQL = {
  // The key is stored as it is while the day/kind still has room (or already has that key), else it counts into '_other'.
  count:
    `INSERT INTO web_stats (day, kind, key, n)
     SELECT ?1, ?2, CASE WHEN EXISTS (SELECT 1 FROM web_stats WHERE day = ?1 AND kind = ?2 AND key = ?3)
                           OR (SELECT COUNT(*) FROM web_stats WHERE day = ?1 AND kind = ?2 AND key <> '_other') < ${MAX_KEYS_PER_DAY_KIND}
                         THEN ?3 ELSE '_other' END, 1
     WHERE true
     ON CONFLICT(day, kind, key) DO UPDATE SET n = n + 1`,
  totals: "SELECT kind, SUM(n) AS n FROM web_stats WHERE day >= ? AND kind IN ('view', 'visit', 'appstore', 'android', 'dl', 'dl-ios', 'dl-android') GROUP BY kind",
  pages: "SELECT key, SUM(n) AS n FROM web_stats WHERE day >= ? AND kind = 'view' GROUP BY key ORDER BY n DESC, key LIMIT 8",
  packs:
    `SELECT key, SUM(CASE WHEN kind = 'dl' THEN n ELSE 0 END) AS dl, SUM(CASE WHEN kind = 'send' THEN n ELSE 0 END) AS send,
            SUM(CASE WHEN kind = 'big' THEN n ELSE 0 END) AS big, SUM(CASE WHEN kind IN ('dl-ios', 'dl-android') THEN n ELSE 0 END) AS app
     FROM web_stats WHERE day >= ? AND kind IN ('dl', 'send', 'big', 'dl-ios', 'dl-android')
     GROUP BY key ORDER BY dl + send + app DESC, big DESC, key LIMIT 15`,
  cleanup: "DELETE FROM web_stats WHERE day < ?",
};

const now = (env) => (env.__now ? env.__now() : Date.now()); // __now: test hook only
export const dayOf = (ms) => new Date(ms).toISOString().slice(0, 10);

/** The allowed origin to echo back, or null. */
export function allowedOrigin(env, origin) {
  if (origin === ORIGIN) return origin;
  if (env.WEB_DEV && /^http:\/\/(localhost|127\.0\.0\.1):\d{1,5}$/.test(origin || "")) return origin;
  return null;
}

/** "/Guia/?x=1#top" -> "/guia/"; null when it is not a plausible site path. */
export function normPath(p) {
  if (typeof p !== "string") return null;
  let s = p.split("#")[0].split("?")[0].toLowerCase().replace(/\/{2,}/g, "/");
  s = s.replace(/index\.html$/, "");
  if (s.length > 64) s = s.slice(0, 64);
  return /^\/[a-z0-9/_.-]*$/.test(s) ? s : null;
}

/** Validated {kind, key} from the request JSON, or null. */
export function parseEvent(b) {
  if (!b || typeof b !== "object" || Array.isArray(b)) return null;
  const k = b.k;
  if (PACK_KINDS.has(k) || APP_KINDS.has(k)) return typeof b.id === "string" && /^[a-z0-9-]{1,40}$/.test(b.id) ? { kind: k, key: b.id } : null;
  if (PAGE_KINDS.has(k)) {
    const p = normPath(b.p);
    return p ? { kind: k, key: p } : null;
  }
  return null;
}

export async function handleWeb(request, env) {
  const from = request.headers.get("origin");
  const origin = allowedOrigin(env, from);
  const headers = { "cache-control": "no-store" };
  if (origin) { headers["access-control-allow-origin"] = origin; headers["vary"] = "Origin"; }
  const done = () => new Response(null, { status: 204, headers });
  if (request.method === "OPTIONS") {
    if (origin) { headers["access-control-allow-methods"] = "POST, OPTIONS"; headers["access-control-allow-headers"] = "content-type"; headers["access-control-max-age"] = "86400"; }
    return done();
  }
  try {
    if ((!origin && from) || request.method !== "POST") return done(); // another website
    const ua = request.headers.get("user-agent") || "";
    if (!ua || BOT.test(ua)) return done();
    const raw = await readCapped(request, MAX_BODY);
    if (raw === null) return done();
    let b = null;
    try { b = JSON.parse(raw); } catch { return done(); }
    const ev = parseEvent(b);
    if (!ev || APP_KINDS.has(ev.kind) !== !from) return done(); // the site always sends an Origin, the apps never do
    if (overBudget(env, request)) return done();
    await env.DB.prepare(SQL.count).bind(dayOf(now(env)), ev.kind, ev.key).run();
  } catch (e) {
    console.log("web", e && e.message); // never an error page for a counter
  }
  return done();
}

/** Body as text, or null when it is longer than max bytes (stops reading early). */
async function readCapped(request, max) {
  if (Number(request.headers.get("content-length") || 0) > max) return null;
  if (!request.body) return "";
  const reader = request.body.getReader();
  const chunks = [];
  let n = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    n += value.length;
    if (n > max) { try { await reader.cancel(); } catch { /* ignore */ } return null; }
    chunks.push(value);
  }
  const all = new Uint8Array(n);
  let o = 0;
  for (const c of chunks) { all.set(c, o); o += c.length; }
  return new TextDecoder().decode(all);
}

// Abuse limits kept in this isolate's memory only: nothing is stored and no Durable Object is used (the group rides'
// RateGuard has a daily request quota of its own that a flood of counter events must never spend). Approximate by
// design: each isolate counts on its own, which is enough to stop one client or one flood from bloating the table.
const BUDGET = { max: 120, windowMs: 10 * 60_000, perDay: 30_000, clients: 5_000 };
let seen = new Map(); // client -> [window start ms, events in it]
let total = { day: "", n: 0 };
export function resetBudget() { seen = new Map(); total = { day: "", n: 0 }; } // tests

function overBudget(env, request) {
  const t = now(env);
  const day = dayOf(t);
  if (total.day !== day) total = { day, n: 0 };
  if (total.n >= BUDGET.perDay) return true;
  const ip = request.headers.get("cf-connecting-ip") || "-";
  let c = seen.get(ip);
  if (!c || t - c[0] >= BUDGET.windowMs) {
    if (seen.size >= BUDGET.clients) seen = new Map(); // bounded memory: forget everybody rather than grow
    c = [t, 0];
    seen.set(ip, c);
  }
  if (c[1] >= BUDGET.max) return true;
  c[1]++;
  total.n++;
  return false;
}

export async function cleanupWeb(env) {
  await env.DB.prepare(SQL.cleanup).bind(dayOf(now(env) - RETENTION_DAYS * 86_400_000)).run();
}

// ---------------------------------------------------------------- Telegram /web

const esc = (s) => String(s).replace(/&/g, "&amp;").replace(/</g, "&lt;").replace(/>/g, "&gt;");

export async function webReport(env, days) {
  const since = dayOf(now(env) - (days - 1) * 86_400_000);
  const q = (sql) => env.DB.prepare(sql).bind(since).all();
  const [tot, pages, packs] = await Promise.all([q(SQL.totals), q(SQL.pages), q(SQL.packs)]);
  const t = { view: 0, visit: 0, appstore: 0, android: 0, dl: 0, "dl-ios": 0, "dl-android": 0 };
  for (const r of tot.results) t[r.kind] = r.n;
  if (!t.view && !t.visit && !t.appstore && !t.android && !packs.results.length) return `🌐 Web (${days} d): sin datos todavía.`;
  let s = `🌐 <b>Web en ${days} días</b>\nVisitas: ${t.visit} · páginas vistas: ${t.view}\nClics de descarga: App Store ${t.appstore} · Android ${t.android}`;
  if (pages.results.length) {
    s += "\n\n<b>Páginas más vistas</b>";
    for (const r of pages.results) s += `\n${r.n}× <code>${esc(r.key)}</code>`;
  }
  if (packs.results.length) {
    s += "\n\n<b>Diseños</b> (descargas en la web · enviados · vista grande · instalados desde las apps)";
    s += `\nTotal: web ${t.dl} · iPhone ${t["dl-ios"]} · Android ${t["dl-android"]}`;
    for (const r of packs.results) s += `\n<code>${esc(r.key)}</code> ⬇️${r.dl} · 📤${r.send} · 🔍${r.big} · 📱${r.app}`;
  }
  return s;
}
