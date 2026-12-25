// Minimal in-page stand-ins for what the Worker needs: Durable Object namespaces with SQLite-ish storage
// (Map-backed, values structured-cloned like real storage), alarms, and the one D1 statement the create cap uses.

export class FakeStorage {
  constructor() { this.map = new Map(); this.alarm = null; this.writes = 0; }
  async get(k) { const v = this.map.get(k); return v === undefined ? undefined : structuredClone(v); }
  async put(a, b) {
    if (typeof a === "string") { this.map.set(a, structuredClone(b)); this.writes++; return; }
    for (const [k, v] of Object.entries(a)) { this.map.set(k, structuredClone(v)); this.writes++; }
  }
  async delete(k) { this.writes++; if (Array.isArray(k)) { let n = 0; for (const x of k) if (this.map.delete(x)) n++; return n; } return this.map.delete(k); }
  async list({ prefix = "" } = {}) {
    const out = new Map();
    for (const k of [...this.map.keys()].sort()) if (k.startsWith(prefix)) out.set(k, structuredClone(this.map.get(k)));
    return out;
  }
  async deleteAll() { this.map.clear(); } // like the real one: the alarm is not touched
  async setAlarm(t) { this.alarm = t; }
  async getAlarm() { return this.alarm; }
  async deleteAlarm() { this.alarm = null; }
}

export class FakeNamespace {
  constructor(Cls, env) { this.Cls = Cls; this.env = env; this.storages = new Map(); this.instances = new Map(); this.requests = 0; }
  idFromName(name) { return { name }; }
  storage(name) { if (!this.storages.has(name)) this.storages.set(name, new FakeStorage()); return this.storages.get(name); }
  instance(name) {
    if (!this.instances.has(name)) {
      const st = this.storage(name);
      const state = { storage: st, blockConcurrencyWhile: (fn) => fn() };
      this.instances.set(name, new this.Cls(state, this.env));
    }
    return this.instances.get(name);
  }
  evict(name) { this.instances.delete(name); } // memory gone, storage kept
  get(id) {
    return { fetch: (url, init) => { this.requests++; return this.instance(id.name).fetch(new Request(url, init)); } };
  }
  async fireAlarms(now) {
    for (const [name, st] of this.storages) {
      if (st.alarm != null && st.alarm <= now) { st.alarm = null; await this.instance(name).alarm(); }
    }
  }
}

export function fakeDb() {
  const rate = new Map();
  return {
    rate,
    prepare(sql) {
      return {
        bind: (...a) => ({
          first: async () => {
            if (/INSERT INTO rate/.test(sql) && /RETURNING n/.test(sql)) {
              const k = a[0]; rate.set(k, (rate.get(k) || 0) + 1); return { n: rate.get(k) };
            }
            return null;
          },
          run: async () => ({}),
          all: async () => ({ results: [] }),
        }),
      };
    },
  };
}

// In-memory stand-in for the D1 statements of the ping path (installs, rate) and the dash summary; not real SQL.
export function fakeInstallsDb() {
  const rate = new Map(), installs = new Map();
  const run = (sql, a) => {
    if (/INSERT INTO rate/.test(sql)) { const k = a[0] + "|" + a[1]; rate.set(k, (rate.get(k) || 0) + 1); return { n: rate.get(k) }; }
    if (/SELECT dash, dash_res, link, step FROM installs/.test(sql)) { const r = installs.get(a[0]); return r ? { dash: r.dash, dash_res: r.dash_res, link: r.link, step: r.step } : null; }
    if (/INSERT INTO installs/.test(sql)) {
      const [uuid, now, version, , , , , device, , platform, dash, dash_res, link, country, step] = a;
      const o = installs.get(uuid) || {};
      installs.set(uuid, { ...o, uuid, last_seen: now, version, device: device ?? o.device ?? null, platform: platform ?? o.platform ?? null, dash, dash_res, link, step, country: country ?? o.country ?? null });
      return null;
    }
    if (/FROM installs\s+WHERE dash IS NOT NULL/.test(sql)) {
      const g = new Map();
      for (const r of installs.values()) {
        if (r.dash == null || r.last_seen < a[0]) continue;
        const k = [r.dash, r.platform, r.link].join("|");
        g.set(k, { dash: r.dash, platform: r.platform ?? null, link: r.link ?? null, n: (g.get(k)?.n || 0) + 1 });
      }
      return { results: [...g.values()] };
    }
    if (/FROM installs\s+WHERE step IS NOT NULL/.test(sql)) {
      const g = new Map();
      for (const r of installs.values()) {
        if (r.step == null || r.last_seen < a[0]) continue;
        const k = r.platform + "|" + r.step;
        g.set(k, { platform: r.platform ?? null, step: r.step, n: (g.get(k)?.n || 0) + 1 });
      }
      return { results: [...g.values()] };
    }
    if (/SELECT country, COUNT\(\*\)/.test(sql)) {
      const g = new Map();
      for (const r of installs.values()) g.set(r.country ?? null, (g.get(r.country ?? null) || 0) + 1);
      return { results: [...g].map(([country, n]) => ({ country, n })) };
    }
    if (/COUNT\(\*\)|SELECT 1/.test(sql)) return { n: installs.size };
    return null;
  };
  return {
    rate, installs,
    prepare(sql) {
      return { bind: (...a) => ({
        sql, a,
        first: async () => run(sql, a),
        all: async () => run(sql, a) || { results: [] },
        run: async () => { run(sql, a); return {}; },
      }) };
    },
    async batch(stmts) { for (const s of stmts) await s.run(); return []; },
  };
}
