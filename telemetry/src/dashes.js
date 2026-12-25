// SPDX-License-Identifier: AGPL-3.0-or-later
// Dash compatibility list from the opt-in anonymous ping: which dash models connect and which do not.
// Only coarse values are accepted (a model id shared by thousands of bikes, the screen size, the outcome).
// Anything that looks like a serial, a MAC address, a Wi-Fi name suffix or a long number is dropped, not stored.
// Contract for the apps: telemetry/README.md.

const DASH_CHARS = /^[A-Za-z0-9 ._\-/+()]{1,40}$/;
const LINKS = ["none", "fail", "ok"]; // worst to best
/** How far the connection got, first to last. "aa" (Android Auto ready, no Wi-Fi yet) only comes from Android. */
export const STEPS = ["none", "qr", "try", "aa", "wifi", "dash", "picture"];
const PLATFORMS = ["android", "ios"];

/** The model string, trimmed, or null if it is missing, too long, oddly spelled or looks like an identifier. */
export function cleanDash(v) {
  if (typeof v !== "string") return null;
  const s = v.trim().replace(/\s+/g, " ");
  if (!DASH_CHARS.test(s)) return null;
  if (/\d{9,}/.test(s)) return null; // long number runs: serials, phone numbers
  if (/(?:[0-9a-f]{2}[-.]){5}[0-9a-f]{2}/i.test(s)) return null; // MAC address written with dashes or dots
  for (const tok of s.split(/[ ._\-/+()]+/)) {
    if (!tok) continue;
    const hasDigit = /\d/.test(tok), hasLetter = /[A-Za-z]/.test(tok);
    if (tok.length >= 6 && /^[0-9a-f]+$/i.test(tok) && hasDigit && hasLetter) return null; // hex ids, MAC pieces, SSID suffixes
    if (tok.length >= 9 && hasDigit && hasLetter) return null; // long mixed tokens: serials
    if (/^[0-9a-f]{12}$/i.test(tok)) return null; // a bare MAC
  }
  return s;
}

/** "1024x464" (each side 100..8192) or null. */
export function cleanRes(v) {
  if (typeof v !== "string") return null;
  const m = /^([1-9]\d{2,3})x([1-9]\d{2,3})$/.exec(v.trim());
  if (!m) return null;
  const w = Number(m[1]), h = Number(m[2]);
  return w <= 8192 && h <= 8192 ? `${w}x${h}` : null;
}

export const cleanLink = (v) => (LINKS.includes(v) ? v : null);
export const cleanStep = (v) => (STEPS.includes(v) ? v : null);
export const cleanPlatform = (v) => (PLATFORMS.includes(v) ? v : null);

/** Fields of a ping, validated; every one may be null. */
export function readDashFields(b) {
  return {
    platform: cleanPlatform(b.platform), dash: cleanDash(b.dash), dashRes: cleanRes(b.dashRes),
    link: cleanLink(b.link), step: cleanStep(b.step),
  };
}

const rank = (l) => LINKS.indexOf(l); // null -> -1

/**
 * What to store for an install given what it had (old, a row or {}) and what the ping carries (inc).
 * Same dash: the best outcome ever seen wins (ok > fail > none) and so does the furthest step. A different dash (the
 * rider got another bike): start again from this ping.
 */
export function mergeDash(old, inc) {
  const oldDash = old.dash ?? null, oldRes = old.dash_res ?? null, oldLink = old.link ?? null;
  const oldStep = old.step ?? null, incStep = inc.step ?? null;
  const changed = inc.dash != null && oldDash != null && inc.dash !== oldDash;
  return {
    dash: inc.dash ?? oldDash,
    dashRes: changed ? inc.dashRes : (inc.dashRes ?? oldRes),
    link: changed ? inc.link : (rank(inc.link) > rank(oldLink) ? inc.link : oldLink),
    step: changed ? incStep : (STEPS.indexOf(incStep) > STEPS.indexOf(oldStep) ? incStep : oldStep),
  };
}

/** Installs seen in the last `days` days that report a dash, grouped. Rows: {dash, platform, link, n}. */
export async function dashRows(env, since) {
  const r = await env.DB.prepare(
    `SELECT dash, platform, link, COUNT(*) AS n FROM installs
     WHERE dash IS NOT NULL AND last_seen >= ? GROUP BY dash, platform, link`
  ).bind(since).all();
  return r.results;
}

/** One entry per dash model: {dash, installs, ok, fail, none, android, ios}, most installs first. */
export function groupDashes(rows) {
  const by = new Map();
  for (const r of rows) {
    const e = by.get(r.dash) || { dash: r.dash, installs: 0, ok: 0, fail: 0, none: 0, android: 0, ios: 0 };
    e.installs += r.n;
    if (r.link === "ok") e.ok += r.n; else if (r.link === "fail") e.fail += r.n; else e.none += r.n;
    if (r.platform === "android") e.android += r.n; else if (r.platform === "ios") e.ios += r.n;
    by.set(r.dash, e);
  }
  return [...by.values()].sort((a, b) => b.installs - a.installs || a.dash.localeCompare(b.dash));
}

/** Installs seen since `since` that report a step, with or without a dash model. Rows: {platform, step, n}. */
export async function stepRows(env, since) {
  const r = await env.DB.prepare(
    `SELECT platform, step, COUNT(*) AS n FROM installs
     WHERE step IS NOT NULL AND last_seen >= ? GROUP BY platform, step`
  ).bind(since).all();
  return r.results;
}

/** One entry per platform that has data: {platform, installs, none, qr, try, aa, wifi, dash, picture}, Android first. */
export function groupSteps(rows) {
  const by = new Map();
  for (const r of rows) {
    const p = r.platform ?? "?";
    const e = by.get(p) || { platform: p, installs: 0, ...Object.fromEntries(STEPS.map((s) => [s, 0])) };
    e.installs += r.n;
    e[r.step] += r.n;
    by.set(p, e);
  }
  return [...by.values()].sort((a, b) => a.platform.localeCompare(b.platform));
}
