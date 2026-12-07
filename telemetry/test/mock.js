// Minimal in-page stand-ins for what the Worker needs: Durable Object namespaces with SQLite-ish storage
// (Map-backed, values structured-cloned like real storage), alarms, and the one D1 statement the create cap uses.

export class FakeStorage {
  constructor() { this.map = new Map(); this.alarm = null; this.writes = 0; }
  async get(k) { const v = this.map.get(k); return v === undefined ? undefined : structuredClone(v); }
  async put(a, b) {
    if (typeof a === "string") { this.map.set(a, structuredClone(b)); this.writes++; return; }
    for (const [k, v] of Object.entries(a)) { this.map.set(k, structuredClone(v)); this.writes++; }
  }
  async delete(k) { this.writes++; return this.map.delete(k); }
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
