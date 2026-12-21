// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen group rides: the pure logic (no Cloudflare imports, so it also runs in a browser for tests).
// Protocol: docs/GROUP-RIDES.md

export const PROTO_MIN = 1;
export const PROTO_MAX = 1;

export const MAX_RIDERS = 40;
export const MAX_LIFE_MS = 12 * 3_600_000;
export const CODE_LEN = 8;
// 31 symbols: A-Z without I, L, O, plus 2-9 (no 0 / 1). Rejection sampling keeps it unbiased.
export const CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789";
export const NAME_MAX = 12;
export const POS_MIN_GAP_MS = 3_000; // at most one position write per rider in this time
export const STOP_AFTER_MS = 60_000; // speed ~0 for longer than this => "stopped"
export const LOST_AFTER_MS = 45_000; // no fresh position for this long => "lost"
export const LEFT_VISIBLE_MS = 60_000; // a rider who left is shown as "left" this long, then forgotten
export const TS_SKEW_MS = 120_000; // |ts - server time| allowed
export const STILL_KMH = 2;
export const EMPTY_GRACE_MS = 10 * 60_000; // wipe this long after the last member left
export const END_GRACE_MS = 2 * 60_000; // wipe this long after the creator ended it (others learn "ended")
export const MAX_BODY = 2048;
// Profile (docs/GROUP-RIDES.md, "Nickname and photo"): a small JPEG as base64, sent with /me only.
export const AV_MAX_B64 = 8000; // about 6 KB of JPEG: a 96 px face
export const MAX_BODY_ME = AV_MAX_B64 + 512;
export const ME_MIN_GAP_MS = 5_000; // at most one profile change per rider in this time (each one is a storage write)
export const ME_MAX_PER_GROUP = 200; // profile changes in a group's whole life (each is 3 rows written)
export const CAPS = ["me", "av", "rt", "mq"]; // sent with every /pos answer: what this server can do beyond phase 1
export const MAX_JOINS = 200; // joins per group in its whole life (join/leave loops would burn the free write quota)
export const KEEP_ALIVE_MS = 60_000; // keep the object out of hibernation this long after the last request (positions live in memory)

export const LIMITS = {
  riders: MAX_RIDERS,
  maxHours: MAX_LIFE_MS / 3_600_000,
  codeLength: CODE_LEN,
  nameChars: NAME_MAX,
  posMinGapMs: POS_MIN_GAP_MS,
  stoppedAfterMs: STOP_AFTER_MS,
  lostAfterMs: LOST_AFTER_MS,
};

// ---------------------------------------------------------------- profile photo

/**
 * A rider's photo as sent with /me: "" removes it; otherwise base64 (standard alphabet) of a JPEG, at most AV_MAX_B64
 * characters. Returns {av: string} or {error}. Only the JPEG frame (FF D8 FF ... FF D9) and the base64 form are checked: the apps draw it, the server never does.
 */
export function validateAvatar(v) {
  if (typeof v !== "string") return { error: "bad_av" };
  if (v === "") return { av: "" };
  if (v.length > AV_MAX_B64 || v.length < 16 || v.length % 4 !== 0 || !/^[A-Za-z0-9+/]+={0,2}$/.test(v)) return { error: "bad_av" };
  let bin;
  try { bin = atob(v); } catch { return { error: "bad_av" }; }
  if (btoa(bin) !== v) return { error: "bad_av" }; // canonical base64 only (no stray bits after the padding)
  // Frame of a JPEG: starts FF D8 FF, ends FF D9. That is all that is checked: the server does not decode the image.
  const c = (i) => bin.charCodeAt(i);
  if (bin.length < 12 || c(0) !== 0xff || c(1) !== 0xd8 || c(2) !== 0xff || c(bin.length - 2) !== 0xff || c(bin.length - 1) !== 0xd9) {
    return { error: "bad_av" };
  }
  return { av: v };
}

// ---------------------------------------------------------------- versioning

/** null when the request may proceed, else {status, body}. Header absent = the current protocol. */
export function checkProto(header) {
  if (header === null || header === undefined || String(header).trim() === "") return null;
  const s = String(header).trim();
  if (!/^\d{1,4}$/.test(s)) return { status: 400, body: { error: "bad_proto" } };
  const v = Number(s);
  if (v > PROTO_MAX || v < PROTO_MIN) {
    return { status: 426, body: { error: "upgrade_required", min: PROTO_MIN, max: PROTO_MAX } };
  }
  return null;
}

// ---------------------------------------------------------------- randomness, hashing

export function randomFrom(alphabet, n, getRandomValues = (a) => crypto.getRandomValues(a)) {
  const limit = 256 - (256 % alphabet.length);
  let out = "";
  while (out.length < n) {
    const bytes = getRandomValues(new Uint8Array(n * 2));
    for (const b of bytes) {
      if (b < limit && out.length < n) out += alphabet[b % alphabet.length];
    }
  }
  return out;
}

export const generateCode = (rnd) => randomFrom(CODE_ALPHABET, CODE_LEN, rnd);
export const generateRiderId = (rnd) => randomFrom(CODE_ALPHABET, 6, rnd);

/** 32 URL-safe characters (192 random bits). */
export function generateToken() {
  const bytes = crypto.getRandomValues(new Uint8Array(24));
  let s = "";
  for (const b of bytes) s += String.fromCharCode(b);
  return btoa(s).replace(/\+/g, "-").replace(/\//g, "_");
}
export const TOKEN_RE = /^[A-Za-z0-9_-]{32}$/;

export async function sha(s) {
  const h = await crypto.subtle.digest("SHA-256", new TextEncoder().encode(s));
  return [...new Uint8Array(h)].map((x) => x.toString(16).padStart(2, "0")).join("");
}

/** Constant-time comparison of two equal-length hex strings. */
export function ctEq(a, b) {
  if (typeof a !== "string" || typeof b !== "string" || a.length !== b.length) return false;
  let d = 0;
  for (let i = 0; i < a.length; i++) d |= a.charCodeAt(i) ^ b.charCodeAt(i);
  return d === 0;
}

export function bearer(request) {
  const m = /^Bearer\s+(\S+)\s*$/i.exec(request.headers.get("authorization") || "");
  return m && TOKEN_RE.test(m[1]) ? m[1] : null;
}

// ---------------------------------------------------------------- codes

/** "abcd-efgh", "ABCDEFGH", " abcd efgh " -> "ABCDEFGH"; null if not a valid code. */
export function normalizeCode(input) {
  if (typeof input !== "string" || input.length > 32) return null;
  // ASCII only: toUpperCase() folds "ß" to "SS" and "ſ" to "S", which would give several spellings of one code.
  if (/[^\x20-\x7E\t]/.test(input)) return null;
  const c = input.toUpperCase().replace(/[-\s]/g, "");
  if (c.length !== CODE_LEN) return null;
  for (const ch of c) if (!CODE_ALPHABET.includes(ch)) return null;
  return c;
}
export const formatCode = (c) => c.slice(0, 4) + "-" + c.slice(4);

// ---------------------------------------------------------------- display name

const STRIP = /[\p{Cc}\p{Cs}\p{Co}\u00AD\u061C\u180E\u200B\u200E\u200F\u2028\u2029\u202A-\u202E\u2060-\u2069\uFEFF\uFFF9-\uFFFB\u{E0000}-\u{E007F}]/gu;
const MARKUP = /[<>&"'`\\]/g;

/** Trimmed, no control / bidi / zero-width characters, no markup characters, at most 12 visible characters. */
export function cleanDisplay(input) {
  let t = typeof input === "string" ? input.slice(0, 200) : "";
  try { t = t.normalize("NFC"); } catch { /* keep */ }
  t = t.replace(STRIP, " ").replace(MARKUP, "").replace(/\s+/g, " ").trim();
  let parts;
  if (typeof Intl !== "undefined" && Intl.Segmenter) {
    parts = [...new Intl.Segmenter(undefined, { granularity: "grapheme" }).segment(t)].map((s) => s.segment);
  } else parts = [...t];
  // a cluster can carry unlimited combining marks ("zalgo"): at most 12 code points per cluster
  t = parts.slice(0, NAME_MAX).map((g) => ([...g].length > 12 ? [...g].slice(0, 12).join("") : g)).join("").trim();
  return t || "Rider";
}

// ---------------------------------------------------------------- positions

const has = (v) => v !== undefined && v !== null;
const num = (v) => typeof v === "number" && Number.isFinite(v);
const round5 = (x) => Math.round(x * 1e5) / 1e5;

/**
 * {none:true} no position in the body (allowed: "just give me the others");
 * {error} invalid; {pos:{lat,lon,spd,hdg,ts}} otherwise. spd km/h, hdg degrees, ts ms since epoch.
 */
export function validatePos(b, now) {
  if (!has(b.lat) && !has(b.lon)) return { none: true };
  if (!num(b.lat) || !num(b.lon) || Math.abs(b.lat) > 90 || Math.abs(b.lon) > 180) return { error: "bad_pos" };
  let spd = 0;
  if (has(b.spd)) {
    if (!num(b.spd)) return { error: "bad_pos" };
    spd = Math.max(0, Math.min(400, Math.round(b.spd)));
  }
  let hdg = null;
  if (has(b.hdg)) {
    if (!num(b.hdg)) return { error: "bad_pos" };
    hdg = Math.round(((b.hdg % 360) + 360) % 360) % 360;
  }
  let ts = now;
  if (has(b.ts)) {
    if (!num(b.ts)) return { error: "bad_ts" };
    if (Math.abs(b.ts - now) > TS_SKEW_MS) return { error: "bad_ts" };
    ts = Math.round(b.ts);
  }
  return { pos: { lat: round5(b.lat), lon: round5(b.lon), spd, hdg, ts } };
}

/** rec = live record kept in memory: {lat,lon,spd,hdg,ts, rx (server receive time), stillSince, wroteAt}. */
export function applyPos(rec, pos, now) {
  const fresh = rec && rec.rx != null && now - rec.rx <= LOST_AFTER_MS;
  const still = pos.spd < STILL_KMH;
  // The still period carries on while reports are regular, or after a gap if the rider is still at the same spot
  // (no coverage / no-fix posts do not make a parked rider "moving" again).
  const samePlace = !!rec && rec.lat != null && Math.abs(rec.lat - pos.lat) < 0.0005 &&
    Math.abs(rec.lon - pos.lon) * Math.cos((pos.lat * Math.PI) / 180) < 0.0005; // about 55 m
  const stillSince = still ? (rec && rec.stillSince != null && (fresh || samePlace) ? rec.stillSince : now) : null;
  return { ...pos, rx: now, stillSince, wroteAt: now };
}

export const isThrottled = (rec, now) => !!rec && rec.wroteAt != null && now - rec.wroteAt < POS_MIN_GAP_MS;

export function statusOf(rec, now) {
  if (!rec || rec.rx == null || now - rec.rx > LOST_AFTER_MS) return "lost";
  if (rec.stillSince != null && now - rec.stillSince > STOP_AFTER_MS) return "stopped";
  return "moving";
}

// ---------------------------------------------------------------- quick messages (docs/GROUP-RIDES.md, "Quick messages")

// Four calls and one answer. Memory only, like positions: nothing about them is ever written to storage.
export const MSG_KINDS = ["fuel", "wait", "stop", "help", "ok"];
export const MSG_TTL_MS = { fuel: 30 * 60_000, help: 15 * 60_000, wait: 120_000, stop: 120_000, ok: 120_000 };
export const MSG_GAP_MS = 20_000; // one message per rider in this time...
export const MSG_HELP_GAP_MS = 10_000; // ...except "help", which may be repeated sooner
export const MSG_KEEP = 60; // at most this many live messages per group (oldest dropped first)
export const MSG_NAME_MAX = 40; // place name of a fuel stop, code points

/**
 * Body of POST /msg: {k} or {k:"fuel", n?, lat?, lon?}. Returns {ignore:true} for an unknown k (newer apps may send
 * kinds this server does not know), {error} for a bad place, else {msg:{k, n?, lat?, lon?}}. Only "fuel" carries a
 * place (degrees, kept to 5 decimals, both or neither) and its name.
 */
export function validateMsg(b, cleanPlaceName) {
  const k = typeof b.k === "string" ? b.k : "";
  if (!MSG_KINDS.includes(k)) return { ignore: true };
  const msg = { k };
  if (k !== "fuel") return { msg };
  if (has(b.lat) || has(b.lon)) {
    if (!num(b.lat) || !num(b.lon) || Math.abs(b.lat) > 90 || Math.abs(b.lon) > 180) return { error: "bad_pos" };
    msg.lat = round5(b.lat);
    msg.lon = round5(b.lon);
    if (typeof b.n === "string") {
      const n = cleanPlaceName(b.n);
      if (n) msg.n = n;
    }
  }
  return { msg };
}

/** Minimum gap before this rider may send `k` again, given the time of their last message (or null). */
export function msgTooSoon(lastAt, k, now) {
  if (lastAt == null) return false;
  return now - lastAt < (k === "help" ? MSG_HELP_GAP_MS : MSG_GAP_MS);
}

/**
 * The group's live list after adding `m` ({id, from, k, t, ...}): expired ones dropped; "ok" from a rider ends that
 * rider's own open "help" and "fuel"; a new "fuel" replaces any earlier one (one temporary stop per group); at most
 * MSG_KEEP kept.
 */
export function addMsg(list, m, now) {
  let out = pruneMsgs(list, now);
  if (m.k === "ok") out = out.filter((x) => !(x.from === m.from && (x.k === "help" || x.k === "fuel")));
  if (m.k === "fuel") out = out.filter((x) => x.k !== "fuel");
  out.push(m);
  if (out.length > MSG_KEEP) out = out.slice(out.length - MSG_KEEP);
  return out;
}

export const pruneMsgs = (list, now) => list.filter((x) => now - x.t < (MSG_TTL_MS[x.k] || 120_000));

// ---------------------------------------------------------------- lifetime

/** When everything must be wiped: expiry, or shortly after end / after the last member left. */
export function wipeAt(meta) {
  let t = meta.expiresAt;
  if (meta.endedAt != null) t = Math.min(t, meta.endedAt + END_GRACE_MS);
  if (meta.emptySince != null) t = Math.min(t, meta.emptySince + EMPTY_GRACE_MS);
  return t;
}
export const isAlive = (meta, now) => !!meta && meta.endedAt == null && now < meta.expiresAt;

// ---------------------------------------------------------------- abuse limiter (in memory)

export const GUARDS = {
  join: { max: 8, windowMs: 10 * 60_000 }, // failed joins (unknown code) per client
  create: { max: 6, windowMs: 60 * 60_000 }, // groups created per client
};

/** ent = {start, n} or undefined. Returns {ent, blocked, retryMs}; `add` counts one more event. */
export function guardStep(ent, kind, now, add) {
  const g = GUARDS[kind];
  if (!ent || now - ent.start >= g.windowMs) ent = { start: now, n: 0 };
  const blocked = ent.n >= g.max;
  if (add && !blocked) ent = { start: ent.start, n: ent.n + 1 };
  return { ent, blocked, retryMs: blocked ? ent.start + g.windowMs - now : 0 };
}
