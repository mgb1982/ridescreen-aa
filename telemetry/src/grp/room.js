// SPDX-License-Identifier: AGPL-3.0-or-later
// One Durable Object per group (name = the normalized code). Persisted: meta + members (name, token hash) and each
// member's optional photo (key "a:<id>"; the member record carries only its short revision).
// In memory only: positions. After an eviction the members are still there and positions come back with
// each rider's next post (until then a member shows st "lost" with null coordinates).
// Nothing is logged, no IP ever reaches this class.

import {
  LIMITS, CAPS, ME_MIN_GAP_MS, ME_MAX_PER_GROUP, validateAvatar, MAX_RIDERS, MAX_LIFE_MS, MAX_JOINS, KEEP_ALIVE_MS, LEFT_VISIBLE_MS, formatCode, cleanDisplay, generateRiderId, generateToken,
  sha, ctEq, bearer, validatePos, applyPos, isThrottled, statusOf, wipeAt, isAlive,
  validateMsg, msgTooSoon, addMsg, pruneMsgs,
} from "./core.js";
import { gjson } from "./http.js";
import { validateRoute, ROUTE_MIN_GAP_MS, ROUTE_MAX_CHANGES, cleanName } from "./route.js";

export class GroupRoom {
  constructor(state, env) {
    this.state = state;
    this.env = env || {};
    this.now = () => (this.env.__now ? this.env.__now() : Date.now()); // __now: test hook only
    this.meta = null; // {createdAt, expiresAt, creator, endedAt, emptySince}
    this.members = new Map(); // id -> {id, n, th, joinedAt}
    this.live = new Map(); // id -> position record (memory only)
    this.left = new Map(); // id -> {n, at} (memory only, shown as "left" for a minute)
    this.msgs = []; // quick messages {id, from, k, t, n?, lat?, lon?} (memory only, like positions)
    this.msgAt = new Map(); // id -> time of that rider's last message (memory only)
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
      case "me": return this.me(request, b, now);
      case "av": return this.av(request, b, now);
      case "route": return this.setRoute(request, b, now);
      case "route-clear": return this.clearRoute(request, now);
      case "route-get": return this.getRoute(request, now);
      case "msg": return this.msg(request, b, now);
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
    this.routeCache = null;
    this.msgs = [];
    this.msgAt = new Map();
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
    this.routeCache = null;
    this.msgs = [];
    this.msgAt = new Map();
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
        id: m.id, n: m.n, av: m.av || null,
        lat: r ? r.lat : null, lon: r ? r.lon : null, spd: r ? r.spd : null, hdg: r ? r.hdg : null, ts: r ? r.ts : null,
        st: statusOf(r, now),
      };
    });
    for (const [id, l] of this.left) {
      list.push({ id, n: l.n, av: null, lat: null, lon: null, spd: null, hdg: null, ts: null, st: "left" });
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
    this.msgs = pruneMsgs(this.msgs, now);
    const out = { members: this.view(now), you: me.id, creator: this.meta.creator, expiresAt: this.meta.expiresAt, serverTs: now, caps: CAPS, rt: this.meta.rt || null, mq: this.msgs };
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
    await this.state.storage.delete(["m:" + me.id, "a:" + me.id]);
    await this.state.storage.put("meta", this.meta);
    await this.state.storage.setAlarm(wipeAt(this.meta));
    return gjson({ ok: true });
  }

  /** The caller changes its own nickname and/or photo. Nobody can change another rider's. */
  async me(request, b, now) {
    if (!this.meta) return gjson({ error: "unknown_group" }, 404);
    const me = await this.who(request);
    if (!me) return gjson({ error: "bad_token" }, 401);
    if (!isAlive(this.meta, now)) return gjson({ error: "ended" }, 410);
    const wantName = typeof b.display === "string";
    if (!wantName && b.av === undefined) return gjson({ id: me.id, n: me.n, av: me.av || null }); // nothing asked: no write
    let v = null;
    if (b.av !== undefined) {
      v = validateAvatar(b.av);
      if (v.error) return gjson({ error: v.error }, 400);
    }
    const name = wantName ? cleanDisplay(b.display) : me.n;
    if (name === me.n && (v === null || (v.av === "" ? !me.av : false))) return gjson({ id: me.id, n: me.n, av: me.av || null });
    if (me.meAt != null && now - me.meAt < ME_MIN_GAP_MS) return gjson({ error: "slow_down", retryMs: ME_MIN_GAP_MS - (now - me.meAt) }, 429);
    if ((this.meta.profiles || 0) >= ME_MAX_PER_GROUP) return gjson({ error: "profile_limit" }, 429);
    // claim the slot before the first await, so two requests of the same rider cannot both pass the checks
    this.members.set(me.id, { ...me, meAt: now });
    let rev = me.av || null, photo = null;
    if (v) {
      if (v.av === "") rev = null;
      else { rev = (await sha(v.av)).slice(0, 8); photo = v.av; }
    }
    const cur = this.members.get(me.id);
    if (!cur) return gjson({ error: "bad_token" }, 401); // left while the hash was computed
    if (rev === (me.av || null) && name === me.n) return gjson({ id: me.id, n: me.n, av: rev }); // same photo again: no write
    const next = { ...cur, n: name, av: rev };
    this.members.set(me.id, next);
    this.meta = { ...this.meta, profiles: (this.meta.profiles || 0) + 1 };
    const puts = { ["m:" + me.id]: next, meta: this.meta };
    if (photo) puts["a:" + me.id] = photo;
    await this.state.storage.put(puts);
    if (v && v.av === "") await this.state.storage.delete("a:" + me.id);
    this.keepAlive();
    return gjson({ id: me.id, n: next.n, av: next.av || null });
  }

  /** One member's photo, for a member. `rev` lets the app keep it until it changes. */
  async av(request, b, now) {
    if (!this.meta) return gjson({ error: "unknown_group" }, 404);
    const me = await this.who(request);
    if (!me) return gjson({ error: "bad_token" }, 401);
    if (!isAlive(this.meta, now)) return gjson({ error: "ended" }, 410);
    const of = typeof b.id === "string" ? this.members.get(b.id) : null;
    const data = of && of.av ? await this.state.storage.get("a:" + of.id) : null;
    this.keepAlive();
    // "no photo" is a normal answer, not a 404: a 404 here would count against the caller as a failed attempt
    return gjson({ id: typeof b.id === "string" ? b.id.slice(0, 40) : null, rev: data ? of.av : null, av: data || null });
  }

  // ---------------------------------------------------------------- shared route (docs/GROUP-RIDES.md)

  /** Common start of the three route calls: the member, or the answer to give. */
  async routeMember(request, now, creatorOnly) {
    if (!this.meta) return { res: gjson({ error: "unknown_group" }, 404) };
    const me = await this.who(request);
    if (!me) return { res: gjson({ error: "bad_token" }, 401) };
    if (!isAlive(this.meta, now)) return { res: gjson({ error: "ended" }, 410) };
    if (creatorOnly && me.id !== this.meta.creator) return { res: gjson({ error: "not_creator" }, 403) };
    return { me };
  }

  /** Only the creator; the whole route every time. Same route again: no write, no slot used. */
  async setRoute(request, b, now) {
    const { res } = await this.routeMember(request, now, true);
    if (res) return res;
    const v = validateRoute(b);
    if (v.error) return gjson({ error: "bad_route", ...v.error }, 400);
    const meta0 = this.meta;
    const rev0 = meta0.rt || null;
    const last = meta0.rtAt;
    // claim the slot before the first await, so two simultaneous changes cannot both pass
    if (last != null && now - last < ROUTE_MIN_GAP_MS) {
      const rev = (await sha(v.json)).slice(0, 8);
      if (rev === rev0) return gjson({ rt: rev, points: v.points, stops: v.route.stops.length });
      return gjson({ error: "slow_down", retryMs: ROUTE_MIN_GAP_MS - (now - last) }, 429);
    }
    this.meta = { ...meta0, rtAt: now };
    const rev = (await sha(v.json)).slice(0, 8);
    if (!this.meta) return gjson({ error: "unknown_group" }, 404); // wiped while the hash was computed
    if (rev === rev0) { this.meta = { ...this.meta, rtAt: last }; return gjson({ rt: rev, points: v.points, stops: v.route.stops.length }); }
    if ((meta0.rtN || 0) >= ROUTE_MAX_CHANGES) { this.meta = { ...this.meta, rtAt: last }; return gjson({ error: "route_limit" }, 429); }
    this.meta = { ...this.meta, rt: rev, rtAt: now, rtN: (meta0.rtN || 0) + 1 };
    await this.state.storage.put({ r: v.json, meta: this.meta }); // 2 rows
    this.routeCache = { rev, route: v.route };
    this.keepAlive();
    return gjson({ rt: rev, points: v.points, stops: v.route.stops.length });
  }

  async clearRoute(request, now) {
    const { res } = await this.routeMember(request, now, true);
    if (res) return res;
    if (!this.meta.rt) return gjson({ rt: null }); // nothing to clear: no write
    if (this.meta.rtAt != null && now - this.meta.rtAt < ROUTE_MIN_GAP_MS) return gjson({ error: "slow_down", retryMs: ROUTE_MIN_GAP_MS - (now - this.meta.rtAt) }, 429);
    if ((this.meta.rtN || 0) >= ROUTE_MAX_CHANGES) return gjson({ error: "route_limit" }, 429);
    this.meta = { ...this.meta, rt: null, rtAt: now, rtN: (this.meta.rtN || 0) + 1 };
    this.routeCache = null;
    await this.state.storage.delete("r");
    await this.state.storage.put("meta", this.meta);
    this.keepAlive();
    return gjson({ rt: null });
  }

  async getRoute(request, now) {
    const { res } = await this.routeMember(request, now, false);
    if (res) return res;
    this.keepAlive();
    if (!this.meta.rt) return gjson({ rt: null, name: null, len: null, line: null, m: null, stops: [] });
    if (!this.routeCache || this.routeCache.rev !== this.meta.rt) {
      const text = await this.state.storage.get("r");
      this.routeCache = text ? { rev: this.meta.rt, route: JSON.parse(text) } : null;
    }
    if (!this.routeCache) return gjson({ rt: null, name: null, len: null, line: null, m: null, stops: [] });
    return gjson({ rt: this.meta.rt, ...this.routeCache.route });
  }

  // ---------------------------------------------------------------- quick messages (docs/GROUP-RIDES.md)

  /** fuel / wait / stop / help / ok from a member; everyone gets the live list with /pos. Nothing is stored. */
  async msg(request, b, now) {
    if (!this.meta) return gjson({ error: "unknown_group" }, 404);
    const me = await this.who(request);
    if (!me) return gjson({ error: "bad_token" }, 401);
    if (!isAlive(this.meta, now)) return gjson({ error: "ended" }, 410);
    const v = validateMsg(b, cleanName);
    if (v.ignore) return gjson({ ignored: true }); // a kind this server does not know: newer app, older server
    if (v.error) return gjson({ error: v.error }, 400);
    const last = this.msgAt.has(me.id) ? this.msgAt.get(me.id) : null;
    if (msgTooSoon(last, v.msg.k, now)) return gjson({ error: "slow_down", retryMs: Math.max(0, (v.msg.k === "help" ? 10_000 : 20_000) - (now - last)) }, 429);
    this.msgAt.set(me.id, now);
    const m = { id: generateRiderId(), from: me.id, t: now, ...v.msg };
    this.msgs = addMsg(this.msgs, m, now);
    this.keepAlive();
    return gjson({ id: m.id, t: now });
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
