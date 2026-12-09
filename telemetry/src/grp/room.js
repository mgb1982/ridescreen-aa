// SPDX-License-Identifier: AGPL-3.0-or-later
// One Durable Object per group (name = the normalized code). Persisted: meta + members (name, token hash).
// In memory only: positions. After an eviction the members are still there and positions come back with
// each rider's next post (until then a member shows st "lost" with null coordinates).
// Nothing is logged, no IP ever reaches this class.

import {
  LIMITS, MAX_RIDERS, MAX_LIFE_MS, MAX_JOINS, KEEP_ALIVE_MS, LEFT_VISIBLE_MS, formatCode, cleanDisplay, generateRiderId, generateToken,
  sha, ctEq, bearer, validatePos, applyPos, isThrottled, statusOf, wipeAt, isAlive,
} from "./core.js";
import { gjson } from "./http.js";

export class GroupRoom {
  constructor(state, env) {
    this.state = state;
    this.env = env || {};
    this.now = () => (this.env.__now ? this.env.__now() : Date.now()); // __now: test hook only
    this.meta = null; // {createdAt, expiresAt, creator, endedAt, emptySince}
    this.members = new Map(); // id -> {id, n, th, joinedAt}
    this.live = new Map(); // id -> position record (memory only)
    this.left = new Map(); // id -> {n, at} (memory only, shown as "left" for a minute)
    this.ready = state.blockConcurrencyWhile ? state.blockConcurrencyWhile(() => this.read()) : this.read();
  }

  async read() {
    this.meta = (await this.state.storage.get("meta")) || null;
    this.members = new Map();
    if (this.meta) {
      const all = await this.state.storage.list({ prefix: "m:" });
      for (const [, v] of all) this.members.set(v.id, v);
    }
  }

  async fetch(request) {
    await this.ready;
    const op = new URL(request.url).pathname.slice(1);
    const raw = await request.text();
    let b = {};
    try { b = raw ? JSON.parse(raw) : {}; } catch { /* the Worker already validated */ }
    if (!b || typeof b !== "object" || Array.isArray(b)) b = {};
    const now = this.now();
    switch (op) {
      case "init": return this.init(b, now, request.headers.get("x-grp-code") || "");
      case "join": return this.join(b, now);
      case "pos": return this.pos(request, b, now);
      case "leave": return this.leave(request, now);
      case "end": return this.end(request, now);
      default: return gjson({ error: "not_found" }, 404);
    }
  }

  async alarm() {
    await this.ready;
    if (!this.meta) return;
    const now = this.now();
    const at = wipeAt(this.meta);
    if (now >= at) await this.wipe();
    else await this.state.storage.setAlarm(at);
  }

  /** Positions live in memory: a pending timer keeps the object from hibernating (10 s idle) between posts. */
  keepAlive() {
    if (this.ka != null) clearTimeout(this.ka);
    this.ka = setTimeout(() => { this.ka = null; }, KEEP_ALIVE_MS);
  }

  async wipe() {
    if (this.ka != null) { clearTimeout(this.ka); this.ka = null; }
    await this.state.storage.deleteAll(); // members, meta: nothing about the group survives
    this.meta = null;
    this.members = new Map();
    this.live = new Map();
    this.left = new Map();
  }

  async newMember(display, now) {
    const token = generateToken();
    const th = await sha(token);
    let id;
    do id = generateRiderId(); while (this.members.has(id) || this.left.has(id));
    return { token, rec: { id, n: cleanDisplay(display), th, joinedAt: now } };
  }

  async init(b, now, code) {
    if (this.meta && now < this.meta.expiresAt) return gjson({ error: "exists" }, 409);
    const { token, rec } = await this.newMember(b.display, now);
    if (this.meta && now < this.meta.expiresAt) return gjson({ error: "exists" }, 409); // re-check after the await
    if (this.meta) await this.state.storage.deleteAll(); // an expired group not wiped yet: no old member may survive
    this.members = new Map([[rec.id, rec]]);
    this.live = new Map();
    this.left = new Map();
    this.meta = { createdAt: now, expiresAt: now + MAX_LIFE_MS, creator: rec.id, endedAt: null, emptySince: null, joined: 1 };
    await this.state.storage.put({ meta: this.meta, ["m:" + rec.id]: rec });
    await this.state.storage.setAlarm(wipeAt(this.meta));
    this.keepAlive();
    return gjson({ code: formatCode(code), riderId: rec.id, token, expiresAt: this.meta.expiresAt, creator: rec.id, limits: LIMITS });
  }

  async join(b, now) {
    if (!isAlive(this.meta, now)) return gjson({ error: "unknown_group" }, 404);
    if (this.members.size >= MAX_RIDERS || (this.meta.joined || 1) >= MAX_JOINS) return gjson({ error: "full" }, 409);
    const { token, rec } = await this.newMember(b.display, now);
    // re-check after the await: another join may have taken the last place
    if (!isAlive(this.meta, now)) return gjson({ error: "unknown_group" }, 404);
    if (this.members.size >= MAX_RIDERS || (this.meta.joined || 1) >= MAX_JOINS) return gjson({ error: "full" }, 409);
    const wasEmpty = this.meta.emptySince != null;
    this.members.set(rec.id, rec);
    // a group that had been left empty has no valid creator any more: the one who comes back becomes it
    this.meta = { ...this.meta, joined: (this.meta.joined || 1) + 1, emptySince: null, creator: wasEmpty ? rec.id : this.meta.creator };
    await this.state.storage.put({ ["m:" + rec.id]: rec, meta: this.meta });
    if (wasEmpty) await this.state.storage.setAlarm(wipeAt(this.meta));
    this.keepAlive();
    return gjson({ riderId: rec.id, token, expiresAt: this.meta.expiresAt, creator: this.meta.creator });
  }

  /** The member whose token this is (hash compared in constant time against every member), or null. */
  async who(request) {
    const t = bearer(request);
    if (!t) return null;
    const h = await sha(t);
    let found = null;
    for (const m of this.members.values()) if (ctEq(h, m.th)) found = m;
    return found;
  }

  view(now) {
    for (const [id, l] of this.left) if (now - l.at > LEFT_VISIBLE_MS) this.left.delete(id);
    const list = [...this.members.values()].sort((a, b) => a.joinedAt - b.joinedAt).map((m) => {
      const r = this.live.get(m.id);
      return {
        id: m.id, n: m.n,
        lat: r ? r.lat : null, lon: r ? r.lon : null, spd: r ? r.spd : null, hdg: r ? r.hdg : null, ts: r ? r.ts : null,
        st: statusOf(r, now),
      };
    });
    for (const [id, l] of this.left) {
      list.push({ id, n: l.n, lat: null, lon: null, spd: null, hdg: null, ts: null, st: "left" });
    }
    return list;
  }

  async pos(request, b, now) {
    if (!this.meta) return gjson({ error: "unknown_group" }, 404);
    const me = await this.who(request); // token first: without one, "ended" must not tell a stranger that the group exists
    if (!me) return gjson({ error: "bad_token" }, 401);
    if (!isAlive(this.meta, now)) return gjson({ error: "ended" }, 410);
    const v = validatePos(b, now);
    if (v.error) return gjson({ error: v.error, serverTs: now }, 400);
    let throttled = false;
    if (v.pos) {
      const prev = this.live.get(me.id);
      if (isThrottled(prev, now)) throttled = true;
      else this.live.set(me.id, applyPos(prev, v.pos, now));
    }
    this.keepAlive();
    const out = { members: this.view(now), you: me.id, creator: this.meta.creator, expiresAt: this.meta.expiresAt, serverTs: now };
    if (throttled) out.throttled = true;
    return gjson(out);
  }

  async leave(request, now) {
    if (!this.meta) return gjson({ error: "unknown_group" }, 404);
    const me = await this.who(request);
    if (!me) return gjson({ error: "bad_token" }, 401);
    this.members.delete(me.id);
    this.live.delete(me.id);
    this.left.set(me.id, { n: me.n, at: now });
    while (this.left.size > MAX_RIDERS) this.left.delete(this.left.keys().next().value); // join/leave churn stays bounded
    if (this.members.size === 0) {
      this.meta = { ...this.meta, emptySince: now };
    } else if (this.meta.creator === me.id) {
      const next = [...this.members.values()].sort((a, b) => a.joinedAt - b.joinedAt)[0];
      this.meta = { ...this.meta, creator: next.id }; // the oldest remaining rider becomes the creator
    }
    await this.state.storage.delete("m:" + me.id);
    await this.state.storage.put("meta", this.meta);
    await this.state.storage.setAlarm(wipeAt(this.meta));
    return gjson({ ok: true });
  }

  async end(request, now) {
    if (!this.meta) return gjson({ error: "unknown_group" }, 404);
    const me = await this.who(request);
    if (!me) return gjson({ error: "bad_token" }, 401);
    if (me.id !== this.meta.creator) return gjson({ error: "not_creator" }, 403);
    if (this.meta.endedAt == null) {
      this.meta = { ...this.meta, endedAt: now };
      await this.state.storage.put("meta", this.meta);
    }
    await this.state.storage.setAlarm(wipeAt(this.meta)); // others still get "ended" for END_GRACE_MS, then it is wiped
    return gjson({ ok: true });
  }
}
