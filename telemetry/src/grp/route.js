// SPDX-License-Identifier: AGPL-3.0-or-later
// Shared route of a group ride (docs/GROUP-RIDES.md, "Shared route"): pure validation, no Cloudflare imports.
// The server never rewrites anything: a body is stored exactly as validated or refused with {why, index?}.

export const ROUTE_MAX_BODY = 112 * 1024; // 114,688 bytes
export const ROUTE_MAX_POINTS = 6000;
export const ROUTE_MAX_LINE_CHARS = 40_000;
export const ROUTE_MAX_M_CHARS = 24_000;
export const ROUTE_MAX_STOPS = 200;
export const ROUTE_MAX_LEN_M = 3_000_000;
export const ROUTE_MAX_OFF_M = 2000;
export const ROUTE_NAME_MAX = 40; // Unicode code points, never grapheme clusters
export const ROUTE_MIN_GAP_MS = 30_000; // one change (set or clear) per group in this time
export const ROUTE_MAX_CHANGES = 20; // changes in a group's life
const LAT_MAX = 9_000_000, LON_MAX = 18_000_000; // degrees x 1e5
// The check on `m`: a step must satisfy  step + STEP_ABS >= STEP_SLACK * chord.
// Why an absolute allowance is needed (derivation). Honest build: m_i = floor(C_i + 0.5), C_i = cumulative haversine of the ORIGINAL
// unrounded points along the full-resolution track, so a step = m_i - m_(i-1) > d - 1 (each rounding is off by at most 0.5 m), where d >= the
// distance between the two original vertices. The server only sees the vertices rounded to 1e-5 degree: each coordinate is off by at most
// 0.5e-5 degree = 0.556 m, an endpoint by at most sqrt(2) * 0.556 = 0.786 m, and by the triangle inequality the chord c it computes is at most
// 2 * 0.786 = 1.573 m longer than d. So step > c - 2.573 and step >= 0. The need is step + A >= 0.95 c for every c: for c <= 2.573 the worst case
// is step = 0, which needs A >= 0.95 * 2.573 = 2.444; for c >= 2.573 it needs A >= 2.573 - 0.05 c, at most 2.444. The smallest whole number is 3
// (2 would refuse a correct route: original points 0.93 m apart, step 0, rounded chord 2.5 m). For long segments 0.95 of the chord stays the rule.
const STEP_SLACK = 0.95;
const STEP_ABS = 3; // metres

// ---------------------------------------------------------------- codec (zigzag varints, 5-bit chunks, +63)

/** One signed integer -> text. */
export function encodeInt(d) {
  let v = d < 0 ? -2 * d - 1 : 2 * d; // zigzag without 32-bit overflow
  let out = "";
  while (v >= 0x20) { out += String.fromCharCode(((v % 32) | 0x20) + 63); v = Math.floor(v / 32); }
  return out + String.fromCharCode(v + 63);
}

/** Text -> signed integers, or null if a character is out of 63..126, a number is cut or has too many chunks. */
export function decodeInts(text) {
  const out = [];
  let v = 0, mul = 1, chunks = 0;
  for (let i = 0; i < text.length; i++) {
    const c = text.charCodeAt(i) - 63;
    if (c < 0 || c > 63) return null;
    v += (c & 0x1f) * mul;
    chunks++;
    if (c & 0x20) { // more chunks follow
      mul *= 32;
      if (chunks >= 7) return null; // a value beyond 35 bits is no coordinate and no distance
    } else {
      out.push(v % 2 === 1 ? -(v + 1) / 2 : v / 2);
      v = 0; mul = 1; chunks = 0;
    }
  }
  return chunks === 0 ? out : null; // a number cut at the end
}

/** Encoded polyline (1e5) -> [[lat1e5, lon1e5], ...] with absolute values, or null (also for an odd count of values). */
export function decodePolyline(text) {
  const d = decodeInts(text);
  if (!d || d.length % 2 !== 0) return null;
  const pts = [];
  let la = 0, lo = 0;
  for (let i = 0; i < d.length; i += 2) { la += d[i]; lo += d[i + 1]; pts.push([la, lo]); }
  return pts;
}
export function encodePolyline(pts) {
  let out = "", pla = 0, plo = 0;
  for (const [a, o] of pts) { out += encodeInt(a - pla) + encodeInt(o - plo); pla = a; plo = o; }
  return out;
}

/** The `m` series: whole metres, cumulative, text of the differences, first value 0. Returns the values or null. */
export function decodeSeries(text) {
  const d = decodeInts(text);
  if (!d) return null;
  const vals = [];
  let acc = 0;
  for (const x of d) { acc += x; vals.push(acc); }
  return vals;
}
export function encodeSeries(vals) {
  let out = "", prev = 0;
  for (const x of vals) { out += encodeInt(x - prev); prev = x; }
  return out;
}

// ---------------------------------------------------------------- names

/** The Unicode White_Space property as a closed list: the "is white space" test of each language differs, this one does not. */
export function isWhite(cp) {
  return (cp >= 0x09 && cp <= 0x0d) || cp === 0x20 || cp === 0x85 || cp === 0xa0 || cp === 0x1680 ||
    (cp >= 0x2000 && cp <= 0x200a) || cp === 0x2028 || cp === 0x2029 || cp === 0x202f || cp === 0x205f || cp === 0x3000;
}
const CONTROL_OR_FORMAT = /^[\p{Cc}\p{Cf}]$/u;
const isSurrogate = (cp) => cp >= 0xd800 && cp <= 0xdfff;

/**
 * The common clean form of a name, applied in order to code points: (a) White_Space -> space, (b) Cc and Cf removed except
 * U+200C and U+200D, (c) runs of spaces collapsed and trimmed, (d) at most 40 code points, then trailing space / U+200C / U+200D
 * removed. Never uses the language's own whitespace test or trim. Returns null for text with an unpaired surrogate.
 */
export function cleanName(input) {
  const cps = [];
  for (const ch of input) {
    const cp = ch.codePointAt(0);
    if (isSurrogate(cp)) return null;
    if (isWhite(cp)) cps.push(0x20);
    else if (cp === 0x200c || cp === 0x200d) cps.push(cp);
    else if (CONTROL_OR_FORMAT.test(ch)) continue;
    else cps.push(cp);
  }
  const col = [];
  for (const cp of cps) if (!(cp === 0x20 && (col.length === 0 || col[col.length - 1] === 0x20))) col.push(cp);
  while (col.length && col[col.length - 1] === 0x20) col.pop();
  if (col.length > ROUTE_NAME_MAX) col.length = ROUTE_NAME_MAX;
  while (col.length && (col[col.length - 1] === 0x20 || col[col.length - 1] === 0x200c || col[col.length - 1] === 0x200d)) col.pop();
  return String.fromCodePoint(...col);
}

/** null when `s` is a clean name, else "name_long" (over 40 code points) or "name" (any other difference). */
export function nameProblem(s) {
  if (typeof s !== "string") return "name";
  let n = 0;
  for (const ch of s) { n++; if (isSurrogate(ch.codePointAt(0))) return "name"; }
  if (n > ROUTE_NAME_MAX) return "name_long";
  return cleanName(s) === s ? null : "name";
}

// ---------------------------------------------------------------- geometry

const R = 6_371_000;
export function chord(a, b) { // metres between two [lat1e5, lon1e5] points
  const p1 = (a[0] / 1e5) * Math.PI / 180, p2 = (b[0] / 1e5) * Math.PI / 180;
  const dp = p2 - p1, dl = ((b[1] - a[1]) / 1e5) * Math.PI / 180;
  const h = Math.sin(dp / 2) ** 2 + Math.cos(p1) * Math.cos(p2) * Math.sin(dl / 2) ** 2;
  return 2 * R * Math.asin(Math.min(1, Math.sqrt(h)));
}

// ---------------------------------------------------------------- the whole route

const ID_RE = /^[0-9a-f]{8}(-[2-9]|-[1-9][0-9]{1,2})?$/;
const isInt = (v) => typeof v === "number" && Number.isInteger(v) && Math.abs(v) <= Number.MAX_SAFE_INTEGER;
const bad = (why, index) => ({ error: index === undefined ? { why } : { why, index } });

/**
 * Validates a parsed body. Returns {error:{why,index?}} or {route, json, points} where `json` is the stored text:
 * compact JSON of {name, len, line, m, stops:[{id,n,lat,lon,along,off}]} in this key order; nothing else is kept.
 */
export function validateRoute(b) {
  let name = null;
  if (b.name !== undefined && b.name !== null) {
    const p = nameProblem(b.name);
    if (p) return bad(p);
    name = b.name === "" ? null : b.name;
  }
  const line = b.line, m = b.m;
  if (typeof line !== "string" || line.length > ROUTE_MAX_LINE_CHARS) return bad("line");
  const pts = decodePolyline(line);
  if (!pts || pts.length < 2 || pts.length > ROUTE_MAX_POINTS || encodePolyline(pts) !== line) return bad("line");
  for (const [la, lo] of pts) if (Math.abs(la) > LAT_MAX || Math.abs(lo) > LON_MAX) return bad("line");
  if (!isInt(b.len) || b.len < 1 || b.len > ROUTE_MAX_LEN_M) return bad("len");
  if (typeof m !== "string" || m.length > ROUTE_MAX_M_CHARS) return bad("m");
  const mv = decodeSeries(m);
  if (!mv || mv.length !== pts.length || mv[0] !== 0 || mv[mv.length - 1] !== b.len || encodeSeries(mv) !== m) return bad("m");
  for (let i = 1; i < mv.length; i++) {
    const step = mv[i] - mv[i - 1];
    if (step < 0 || step + STEP_ABS < STEP_SLACK * chord(pts[i - 1], pts[i])) return bad("m");
  }
  const rawStops = b.stops === undefined ? [] : b.stops;
  if (!Array.isArray(rawStops) || rawStops.length > ROUTE_MAX_STOPS) return bad("stops");
  const stops = [];
  const seen = new Set();
  let prevAlong = 0;
  for (let i = 0; i < rawStops.length; i++) {
    const s = rawStops[i];
    if (!s || typeof s !== "object" || Array.isArray(s)) return bad("stops", i);
    if (typeof s.id !== "string" || !ID_RE.test(s.id) || seen.has(s.id)) return bad("id", i);
    seen.add(s.id);
    const p = nameProblem(s.n);
    if (p) return bad(p, i);
    if (!isInt(s.lat) || Math.abs(s.lat) > LAT_MAX) return bad("lat", i);
    if (!isInt(s.lon) || Math.abs(s.lon) > LON_MAX) return bad("lon", i);
    if (!isInt(s.along) || s.along < prevAlong || s.along > b.len) return bad("along", i);
    if (!isInt(s.off) || s.off < 0 || s.off > ROUTE_MAX_OFF_M) return bad("off", i);
    prevAlong = s.along;
    stops.push({ id: s.id, n: s.n, lat: s.lat, lon: s.lon, along: s.along, off: s.off });
  }
  const route = { name, len: b.len, line, m, stops };
  return { route, json: JSON.stringify(route), points: pts.length };
}
