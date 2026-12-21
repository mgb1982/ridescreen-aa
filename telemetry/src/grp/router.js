// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen group rides, Worker side: routing, cheap checks, abuse guards. Protocol: docs/GROUP-RIDES.md
//
//   POST /v2/grp                 {display}                    -> {code, riderId, token, expiresAt, limits}
//   POST /v2/grp/<code>/join     {display}                    -> {riderId, token, expiresAt}
//   POST /v2/grp/<code>/pos      Bearer; {lat,lon,spd,hdg,ts}  -> {members, you, expiresAt, serverTs}
//   POST /v2/grp/<code>/leave    Bearer
//   POST /v2/grp/<code>/end      Bearer, creator only
//   POST /v2/grp/<code>/me       Bearer; {display?, av?}       -> {id, n, av}      (own nickname / photo)
//   POST /v2/grp/<code>/av       Bearer; {id}                  -> {id, rev, av}    (a member's photo)
//   POST /v2/grp/<code>/route    Bearer, creator; the route    -> {rt, points, stops}
//   POST /v2/grp/<code>/route-clear | route-get   (docs/GROUP-RIDES.md, "Shared route")

import { MAX_BODY, MAX_BODY_ME, checkProto, normalizeCode, generateCode, bearer, sha } from "./core.js";
import { gjson, CORS } from "./http.js";
import { ROUTE_MAX_BODY } from "./route.js";

export async function handleGrp(request, env, url) {
  try {
    return await route(request, env, url);
  } catch (e) {
    console.log("grp", e && e.message);
    return gjson({ error: "server" }, 500);
  }
}

const now = (env) => (env.__now ? env.__now() : Date.now()); // __now: test hook only

async function route(request, env, url) {
  const m = url.pathname.match(/^\/v2\/grp(?:\/([^/]+)(?:\/([^/]+))?)?\/?$/);
  if (!m) return gjson({ error: "not_found" }, 404);
  const [, codeIn, op] = m;
  if (request.method === "OPTIONS") return new Response(null, { status: 204, headers: CORS });

  const bad = checkProto(request.headers.get("x-rs-proto"));
  if (bad) return gjson(bad.body, bad.status);
  if (request.method !== "POST") return gjson({ error: "method" }, 405);
  if (!env.GROUPS) return gjson({ error: "unavailable" }, 503);

  const kind = codeIn === undefined ? "create" : ["join", "pos", "leave", "end", "me", "av", "route", "route-clear", "route-get", "msg"].includes(op) ? op : null;
  if (!kind) return gjson({ error: "not_found" }, 404);

  const text = await readCapped(request, kind === "me" ? MAX_BODY_ME : kind === "route" ? ROUTE_MAX_BODY : MAX_BODY);
  if (text === null) return gjson({ error: "too_large" }, 413);
  let body = {};
  if (text.trim()) {
    try { body = JSON.parse(text); } catch { return gjson({ error: "bad_json" }, 400); }
    if (!body || typeof body !== "object" || Array.isArray(body)) return gjson({ error: "bad_json" }, 400);
  }
  // the route is validated field by field in the group object (only known fields are kept); the text goes on as it came
  const payload = kind === "route" ? text : JSON.stringify(pick(body)); // only the known fields go on: no nested junk reaches the group object

  if (kind === "create") return create(env, request, payload);

  const code = normalizeCode(codeIn);
  if (kind === "join") return join(env, request, code, payload);
  if (!code) return gjson({ error: "bad_code" }, 400);
  if (!bearer(request)) return gjson({ error: "bad_token" }, 401); // no Durable Object is woken for this
  const res = await callRoom(env, code, kind, payload, request.headers.get("authorization"));
  // Wrong token / unknown group count as failed attempts too (same budget as failed joins), so these routes cannot be
  // used to probe codes without limit: once the budget is spent every such failure answers 429 and tells nothing.
  if ((res.status === 401 || res.status === 404) && env.RATEGUARD) {
    const g = await guard(env, request, "join", "add");
    if (g.blocked) return gjson({ error: "too_many_attempts", retryMs: g.retryMs }, 429);
  }
  return res;
}

const FIELDS = ["display", "lat", "lon", "spd", "hdg", "ts", "av", "id", "k", "n"];
function pick(b) {
  const o = {};
  for (const k of FIELDS) {
    const v = b[k];
    if (v === undefined || (k === "display" && typeof v !== "string")) continue;
    o[k] = v !== null && typeof v === "object" ? "invalid" : v; // objects/arrays become a value the validators refuse
  }
  return o;
}

async function create(env, request, payload) {
  const t = now(env);
  if (env.RATEGUARD && (await guard(env, request, "create", "take")).blocked) return gjson({ error: "rate_limited" }, 429);
  // Abuse guard without storing IPs: a global cap of new groups per hour (same `rate` table as live links).
  if (env.DB) {
    const r = await env.DB.prepare(
      "INSERT INTO rate (key, bucket, n) VALUES ('grp', ?, 1) ON CONFLICT(key, bucket) DO UPDATE SET n = n + 1 RETURNING n"
    ).bind(Math.floor(t / 3_600_000)).first();
    if (r && r.n > 100) return gjson({ error: "busy" }, 429);
  }
  for (let i = 0; i < 4; i++) {
    const res = await callRoom(env, generateCode(), "init", payload, null);
    if (res.status !== 409) return res; // 409 = that code is taken: draw another
  }
  return gjson({ error: "busy" }, 503);
}

async function join(env, request, code, payload) {
  const g = env.RATEGUARD;
  if (g) {
    const c = await guard(env, request, "join", "check");
    if (c.blocked) return gjson({ error: "too_many_attempts", retryMs: c.retryMs }, 429);
  }
  if (!code) {
    if (g) await guard(env, request, "join", "add");
    return gjson({ error: "bad_code" }, 400);
  }
  const res = await callRoom(env, code, "join", payload, null);
  if (res.status === 404 && g) await guard(env, request, "join", "add"); // counts failures only
  return res;
}

function callRoom(env, code, op, payload, authorization) {
  const stub = env.GROUPS.get(env.GROUPS.idFromName("g:" + code));
  const headers = { "content-type": "application/json", "x-grp-code": code };
  if (authorization) headers.authorization = authorization;
  return stub.fetch("https://grp.internal/" + op, { method: "POST", headers, body: payload });
}

/** The client key is a salted hash that changes every UTC day; it only names an in-memory counter. */
async function guard(env, request, kind, op) {
  const day = Math.floor(now(env) / 86_400_000);
  const ip = request.headers.get("cf-connecting-ip") || "-";
  const key = (await sha(`${env.GRP_SALT || "rs-grp-1"}|${day}|${ip}`)).slice(0, 24);
  const stub = env.RATEGUARD.get(env.RATEGUARD.idFromName("rg:" + key));
  const r = await stub.fetch("https://grp.internal/" + op, { method: "POST", body: JSON.stringify({ kind }) });
  return r.json();
}

/** Body as text, or null if it is larger than max bytes (read in chunks, stops early). */
async function readCapped(request, max) {
  const len = Number(request.headers.get("content-length") || 0);
  if (len > max) return null;
  if (!request.body) return "";
  const reader = request.body.getReader();
  const chunks = [];
  let n = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    n += value.byteLength;
    if (n > max) { reader.cancel().catch(() => {}); return null; }
    chunks.push(value);
  }
  const all = new Uint8Array(n);
  let o = 0;
  for (const c of chunks) { all.set(c, o); o += c.byteLength; }
  return new TextDecoder().decode(all);
}
