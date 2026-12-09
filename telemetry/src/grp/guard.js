// SPDX-License-Identifier: AGPL-3.0-or-later
// Per-client abuse counters, in memory only (no storage, no IP: the object's name is a salted daily hash).
// POST /check|/add|/take with {kind: "join"|"create"} -> {blocked, retryMs}
import { GUARDS, guardStep } from "./core.js";

export class RateGuard {
  constructor(state, env) {
    this.env = env || {};
    this.now = () => (this.env.__now ? this.env.__now() : Date.now());
    this.ents = {};
  }
  async fetch(request) {
    const op = new URL(request.url).pathname.slice(1);
    let kind = "join";
    try { kind = (await request.json()).kind; } catch { /* default */ }
    if (!GUARDS[kind]) kind = "join";
    const r = guardStep(this.ents[kind], kind, this.now(), op === "add" || op === "take");
    this.ents[kind] = r.ent;
    return new Response(JSON.stringify({ blocked: r.blocked, retryMs: r.retryMs }), {
      headers: { "content-type": "application/json" },
    });
  }
}
