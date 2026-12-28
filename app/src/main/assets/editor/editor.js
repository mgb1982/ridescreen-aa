// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen dash pack editor. One page for the app (Style ▸ Create design, offline, saves straight into the app
// through window.RideScreenApp) and for the web (downloads the .rsdash). The layers are kept exactly as they go into
// dash.json, so what is edited is what is exported; render.js draws them like the app does.
'use strict';

const APP = window.RideScreenApp || null;
const $ = (s) => document.querySelector(s);
function el(tag, attrs = {}, ...kids) {
  const e = document.createElement(tag);
  for (const [k, v] of Object.entries(attrs)) {
    if (v == null || v === false) continue;
    if (k.startsWith('on')) e.addEventListener(k.slice(2), v);
    else if (k === 'class') e.className = v;
    else if (k === 'text') e.textContent = v;
    else e.setAttribute(k, v === true ? '' : v);
  }
  for (const k of kids.flat()) if (k != null) e.append(k.nodeType ? k : document.createTextNode(String(k)));
  return e;
}
const clone = (o) => JSON.parse(JSON.stringify(o));
const round = (v, d = 1) => Math.round(v * 10 ** d) / 10 ** d;

// ── state ───────────────────────────────────────────────────────────────────────────────────────

const S = {
  meta: null, night: [], day: null,
  tall: null,                   // the version for portrait dashes, {night, day}; null while the design has none. DP.tall: it is the one on screen
  variant: 'night', sel: -1, tab: 'layers',
  images: new Map(),            // name → {bytes: Uint8Array, bmp: ImageBitmap}
  data: { speed: 87, rpm: 6420, coolant: 88, volt: 14.3, throttle: 34, load: 52, intake: 24, baro: 101, absolute_load: 48,
    relative_throttle: 34, clock: 10 * 60 + 42, trip_km: 123.4, avg_kmh: 54, max_kmh: 131, phone_battery: 76, altitude: 640,
    heading: 270, outside: 18, next_turn_m: 350,
    tyre_front_bar: 2.1, tyre_rear_bar: 2.3, tyre_front_c: 24, tyre_rear_c: 27, odo_km: 1284, bike_trip_km: 86.4, fuel_pct: 72, range_km: 338,
    service_km: 2716, engine_min: 48, engine_hours: 41.5, live_l100: 2.4, ride_l100: 2.6, avg_l100: 2.5, wheel_a: 87, wheel_b: 87,
    bike_coolant_c: 88, bike_engine_c: 86, bike_module_c: 29, bike_volt: 14.3, bike_map_kpa: 62 },
  riders: 6,                    // invented riders of the group in the preview; 0 = no group
  noObd: false, safe: true, dirty: false, idAuto: true,
  savedId: null,                // id of the installed design being edited; null while it is not one yet
  guides: [], demo: null, step: 1, posOpen: false,
};

/** What each reading usually needs: the gauge range and, for text, the unit and decimals. Applied when a reading is picked. */
const BIND = {
  speed: { min: 0, max: 240, unit: '' }, rpm: { min: 0, max: 14000, unit: '', div: 1000, decimals: 1 },
  coolant: { min: 40, max: 130, unit: '°C' }, throttle: { min: 0, max: 100, unit: '%' }, volt: { min: 10, max: 16, unit: 'V', decimals: 1 },
  load: { min: 0, max: 100, unit: '%' }, intake: { min: -10, max: 60, unit: '°C' }, baro: { min: 50, max: 110, unit: 'kPa' },
  absolute_load: { min: 0, max: 100, unit: '%' }, relative_throttle: { min: 0, max: 100, unit: '%' }, clock: { min: 0, max: 1439, unit: '' },
  trip_km: { min: 0, max: 500, unit: 'km', decimals: 1 }, avg_kmh: { min: 0, max: 200, unit: 'km/h' }, max_kmh: { min: 0, max: 300, unit: 'km/h' },
  phone_battery: { min: 0, max: 100, unit: '%' }, altitude: { min: 0, max: 3000, unit: 'm' }, heading: { min: 0, max: 360, unit: '°' },
  outside: { min: -10, max: 45, unit: '°C' }, next_turn_m: { min: 0, max: 1000, unit: 'm' },
  group_count: { min: 0, max: 40, unit: '' }, group_last_km: { min: 0, max: 10, unit: 'km', decimals: 1 },
  group_first_km: { min: 0, max: 10, unit: 'km', decimals: 1 }, group_stop_km: { min: 0, max: 100, unit: 'km', decimals: 1 },
  tyre_front_bar: { min: 0, max: 4, unit: 'bar', decimals: 1 }, tyre_rear_bar: { min: 0, max: 4, unit: 'bar', decimals: 1 },
  tyre_front_c: { min: -10, max: 80, unit: '°C' }, tyre_rear_c: { min: -10, max: 80, unit: '°C' },
  odo_km: { min: 0, max: 100000, unit: 'km' }, bike_trip_km: { min: 0, max: 1000, unit: 'km', decimals: 1 },
  fuel_pct: { min: 0, max: 100, unit: '%' }, range_km: { min: 0, max: 600, unit: 'km' }, service_km: { min: 0, max: 6000, unit: 'km' },
  engine_min: { min: 0, max: 600, unit: 'min' }, engine_hours: { min: 0, max: 2000, unit: 'h', decimals: 1 },
  live_l100: { min: 0, max: 12, unit: 'l/100', decimals: 1 }, ride_l100: { min: 0, max: 12, unit: 'l/100', decimals: 1 }, avg_l100: { min: 0, max: 12, unit: 'l/100', decimals: 1 },
  wheel_a: { min: 0, max: 240, unit: 'km/h' }, wheel_b: { min: 0, max: 240, unit: 'km/h' },
  bike_coolant_c: { min: 40, max: 130, unit: '°C' }, bike_engine_c: { min: 40, max: 130, unit: '°C' }, bike_module_c: { min: -10, max: 80, unit: '°C' },
  bike_volt: { min: 10, max: 16, unit: 'V', decimals: 1 }, bike_map_kpa: { min: 0, max: 110, unit: 'kPa' },
};
/** Invented riders: who they are, how far (metres; ahead > 0, behind < 0) and their state. The first N ride. */
const RIDERS = [['Marta', 'MA', 1240], ['Leo', 'LE', -350], ['Nina', 'NI', 420], ['Bruno', 'BR', -2100, 'stopped'], ['Alex', 'AL', -5300, 'lost'],
  ['Sofia', 'SO', 20], ['Max', 'MX', 3400], ['Ivan', 'IV', -900], ['Emma', 'EM', 760], ['Hugo', 'HU', -7600], ['Olga', 'OL', -1500, 'stopped'], ['Tom', 'TO', 12400]];
/** The group readings and rows of the preview, in the order of the list (GroupDashLogic.rows). */
function groupNow() {
  if (!S.riders) return { group: null, group_count: null, group_last_km: null, group_first_km: null, group_stop_km: null };
  const all = RIDERS.slice(0, S.riders).map(([name, initials, m, state], i) => ({ id: 'r' + i, name, initials, colour: i, state: state || 'moving',
    meters: Math.abs(m), side: Math.abs(m) < 30 ? 'unknown' : m > 0 ? 'ahead' : 'behind' }));
  const of = (side, d) => all.filter((r) => r.side === side).sort((a, b) => d * (a.meters - b.meters));
  const ahead = of('ahead', -1), behind = of('behind', 1), km = (r) => (r ? r.meters / 1000 : null);
  return { group: { rows: [...ahead, ...of('unknown', 1), ...behind] }, group_count: S.riders + 1,
    group_last_km: km(behind[behind.length - 1]), group_first_km: km(ahead[0]), group_stop_km: 12.4 };
}
function applyBind(l) {
  const b = BIND[l.bind]; if (!b) return;
  if (l.scale) { if (l.bind === 'speed' || l.bind === 'rpm') l.scale = l.bind; else delete l.scale; }
  if (l.type === 'text') {
    if (b.unit) { l.unit = b.unit; if (!l.unitSize) l.unitSize = round(l.size * 0.5); } else { delete l.unit; delete l.unitSize; }
    if (b.decimals) l.decimals = b.decimals; else delete l.decimals;
    if (b.div) l.div = b.div; else delete l.div;
  } else { l.min = b.min; l.max = b.max; }
}
/** Centre of the part of the screen that can be used: the dash covers the strip under y = 326; a portrait one, nothing, but the app's notices come out at the top. */
const visCy = () => (DP.tall ? (DP.TALL_TOP + DP.H) / 2 : DP.SAFE_BOTTOM / 2);
const undoStack = [], redoStack = [];
const snapshot = () => JSON.stringify({ meta: S.meta, night: S.night, day: S.day, tall: S.tall });
function restore(js) { const o = JSON.parse(js); S.meta = o.meta; S.night = o.night; S.day = o.day; S.tall = o.tall || null; }

/** The layers being edited; null by day when the pack has no day version yet (it shows the night one). */
const version = () => (DP.tall ? S.tall : S);
const of = (v) => (S.variant === 'day' ? v.day || v.night : v.night);
const editable = () => { const v = version(); return v && (S.variant === 'day' ? v.day : v.night); };
const shown = () => { const v = version(); return v ? of(v) : []; };
/** The layers of every version, a list each. */
const everyLayers = () => [S.night, S.day, S.tall && S.tall.night, S.tall && S.tall.day];
const selected = () => { const L = editable(); return L && S.sel >= 0 ? L[S.sel] : null; };

function commit(keepSel = true) {
  undoStack.push(lastSaved);
  if (undoStack.length > 60) undoStack.shift();
  redoStack.length = 0;
  lastSaved = snapshot();
  setDirty(true);
  if (!keepSel) S.sel = -1;
  refresh();
}
let lastSaved = '';
function setDirty(d) {
  S.dirty = d;
  try { APP && APP.setDirty(d); } catch (e) { /* older app */ }
  if (d) Draft.later(); else Draft.cancel();   // cleared only when saved or discarded, never by opening or starting a design
}
/** The design in progress, kept in the browser (IndexedDB) a moment after every change; cleared once saved. */
const Draft = {
  db: null, timer: 0,
  open() {
    if (this.db) return Promise.resolve(this.db);
    return new Promise((ok, ko) => {
      try {
        const r = indexedDB.open('rsdash-editor', 1);
        r.onupgradeneeded = () => r.result.createObjectStore('draft');
        r.onsuccess = () => { this.db = r.result; ok(this.db); };
        r.onerror = () => ko(r.error);
      } catch (e) { ko(e); }
    });
  },
  async tx(mode, fn) { const db = await this.open(); return new Promise((ok, ko) => { const t = db.transaction('draft', mode); const req = fn(t.objectStore('draft')); if (mode === 'readwrite' && t.commit) t.commit(); t.oncomplete = () => ok(req && req.result); t.onerror = () => ko(t.error); }); },
  later() { clearTimeout(this.timer); this.timer = setTimeout(() => this.flush(), 1500); },
  /** Nothing left to keep: a save still waiting would store a design without changes. */
  cancel() { clearTimeout(this.timer); this.timer = 0; },
  /** Save now what is waiting: the page may be closed by the system at any moment once hidden. */
  flush() { if (!this.timer) return; this.cancel(); this.save(); },
  async save() {
    try {
      const L = everyLayers().flatMap((v) => v || []);
      const used = new Set(L.flatMap(layerPictures));
      const images = [...S.images].filter(([n]) => used.has(n)).map(([n, v]) => [n, v.bytes]);
      await this.tx('readwrite', (st) => st.put({ json: snapshot(), images, savedId: S.savedId, at: Date.now() }, 'current'));
    } catch (e) { /* private mode or no storage: the editor still works */ }
  },
  async load() { try { return await this.tx('readonly', (st) => st.get('current')); } catch (e) { return null; } },
  async clear() { this.cancel(); try { await this.tx('readwrite', (st) => st.delete('current')); } catch (e) { /* nothing kept */ } },
};
async function restoreDraft(d) {
  S.images.clear();
  for (const [n, b] of d.images) await addImageBytes(n, b);
  restore(d.json); S.savedId = d.savedId ?? null; S.idAuto = false; S.sel = -1; S.variant = 'night'; DP.tall = false;
  undoStack.length = 0; redoStack.length = 0; lastSaved = snapshot(); S.dirty = true;
  try { APP && APP.setDirty(true); } catch (e) { /* older app */ }
  refresh();
}

// ── preview ─────────────────────────────────────────────────────────────────────────────────────

const cv = $('#cv'), ctx = cv.getContext('2d');
let drawQueued = false;
function draw() {
  if (drawQueued) return;
  drawQueued = true;
  requestAnimationFrame(() => {
    drawQueued = false;
    if (cv.width !== DP.W * 2 || cv.height !== DP.H * 2) { cv.width = DP.W * 2; cv.height = DP.H * 2; }
    ctx.setTransform(2, 0, 0, 2, 0, 0);
    ctx.filter = 'none';
    ctx.fillStyle = '#000'; ctx.fillRect(0, 0, DP.W, DP.H);
    const picture = (n) => S.images.get(n)?.bmp;
    if (version()) PR.draw(ctx, shown(), dataNow(), picture);
    else {   // no portrait version: what the app does then, the whole design in the middle
      const k = DP.W / DP.WIDE[0];
      ctx.save(); ctx.translate(0, (DP.H - DP.WIDE[1] * k) / 2); ctx.scale(k, k);
      ctx.beginPath(); ctx.rect(0, 0, ...DP.WIDE); ctx.clip();
      PR.draw(ctx, of(S), dataNow(), picture); ctx.restore();
    }
    if (S.safe) hiddenStrip();
    if (S.guides.length) {
      ctx.save(); ctx.strokeStyle = 'rgba(25,230,255,.9)'; ctx.lineWidth = 1; ctx.setLineDash([4, 4]);
      for (const g of S.guides) { ctx.beginPath(); if (g === 'x') { ctx.moveTo(DP.W / 2, 0); ctx.lineTo(DP.W / 2, DP.H); } else { ctx.moveTo(0, visCy()); ctx.lineTo(DP.W, visCy()); } ctx.stroke(); }
      ctx.restore();
    }
    const l = selected();
    if (l) { const b = layerBox(l, measure); if (b) { ctx.save(); ctx.setLineDash([5, 4]); ctx.lineWidth = 1.5; ctx.strokeStyle = '#f08a24'; ctx.strokeRect(b.x - 2, b.y - 2, b.w + 4, b.h + 4); ctx.restore(); } }
  });
}
function hiddenStrip() {
  ctx.save();
  if (DP.tall) {
    ctx.fillStyle = 'rgba(255,60,60,.18)'; ctx.fillRect(0, 0, DP.W, DP.TALL_TOP);
    ctx.strokeStyle = 'rgba(255,90,90,.8)'; ctx.setLineDash([6, 5]); ctx.lineWidth = 1;
    ctx.beginPath(); ctx.moveTo(0, DP.TALL_TOP); ctx.lineTo(DP.W, DP.TALL_TOP); ctx.stroke();
    ctx.setLineDash([]); ctx.fillStyle = 'rgba(255,200,200,.85)'; ctx.font = '11px archivo_extrabold';
    ctx.fillText(T('top_zone_label'), 8, 17); ctx.restore(); return;
  }
  ctx.fillStyle = 'rgba(255,60,60,.18)';
  ctx.fillRect(0, DP.SAFE_BOTTOM, DP.W, DP.H - DP.SAFE_BOTTOM);
  ctx.fillRect(DP.SAFE_RIGHT_X, DP.SAFE_RIGHT_BOTTOM, DP.W - DP.SAFE_RIGHT_X, DP.SAFE_BOTTOM - DP.SAFE_RIGHT_BOTTOM);
  ctx.strokeStyle = 'rgba(255,90,90,.8)'; ctx.setLineDash([6, 5]); ctx.lineWidth = 1;
  ctx.beginPath(); ctx.moveTo(0, DP.SAFE_BOTTOM); ctx.lineTo(DP.SAFE_RIGHT_X, DP.SAFE_BOTTOM); ctx.lineTo(DP.SAFE_RIGHT_X, DP.SAFE_RIGHT_BOTTOM); ctx.lineTo(DP.W, DP.SAFE_RIGHT_BOTTOM); ctx.stroke();
  ctx.setLineDash([]); ctx.fillStyle = 'rgba(255,200,200,.85)'; ctx.font = '11px archivo_extrabold';
  ctx.fillText(T('hidden_zone_label'), 10, DP.SAFE_BOTTOM + 16);
  ctx.restore();
}
function dataNow() {
  const base = { ...S.data, ...(S.demo && S.demo.values), ...groupNow() };
  if (!S.noObd) return base;
  const d = { ...base };
  for (const k of ['rpm', 'coolant', 'throttle', 'volt', 'load', 'intake', 'baro', 'absolute_load', 'relative_throttle', ...DP.BIKE_BINDS]) d[k] = null;
  return d;
}
function measure(l) {
  if (l.type !== 'text') return 0;
  const s = l.bind ? PR.format(l.bind, DP.GROUP_BINDS.includes(l.bind) ? groupNow()[l.bind] : S.data[l.bind], l.decimals || 0, l.div || 1, l.missing ?? '—') : l.text || '';
  ctx.save(); ctx.font = PR.fontCss(l.font || 'archivo-black', l.size); ctx.letterSpacing = `${(l.spacing || 0) * l.size}px`;
  let w = ctx.measureText(s).width;
  if (l.bind && l.unit) { ctx.font = PR.fontCss(l.font || 'archivo-black', l.unitSize || l.size); w += ctx.measureText(l.unit).width; }
  ctx.restore();
  return l.maxWidth ? Math.min(w, l.maxWidth) : w;
}

// Gestures. One finger: tap selects, drag moves what is under it; on empty space (or with the background
// selected) it frames the background. Two fingers: pinch to enlarge, with the selected element or else the
// background. Mouse wheel: the same zoom on a computer.
const pointers = new Map();
let gesture = null;
function toPack(e) { const r = cv.getBoundingClientRect(); return { x: ((e.clientX - r.left) / r.width) * DP.W, y: ((e.clientY - r.top) / r.height) * DP.H }; }
function isBackdrop(l) { return l.type === 'image' && l.x <= 0 && l.y <= 0 && l.x + l.w >= DP.W && l.y + l.h >= DP.H; }
const backdropIndex = () => { const L = editable(); return L ? L.findIndex((l) => isBackdrop(l) && !l._lock) : -1; };
/** Whether [l] draws something with the readings of now: one that is missing (the engine without OBD) may draw nothing. */
function seen(l, data) {
  if (!l.bind || data[l.bind] != null) return true;
  switch (l.type) {
    case 'text': return (l.missing ?? '—').trim() !== '';
    case 'arc': case 'bar': return !!l.track;
    case 'lamps': return (l.items || []).some((it) => it.off);
    case 'needle': return false;
  }
  return true;
}
/** The element under [p]: the top one of those that are seen, and one that is not seen only when there is no other. */
function hit(p) {
  const L = editable(); if (!L) return -1;
  const data = dataNow(); let unseen = -1;
  for (let i = L.length - 1; i >= 0; i--) {
    if (isBackdrop(L[i]) || L[i]._lock) continue;
    const b = layerBox(L[i], measure);
    if (b && p.x >= b.x - 6 && p.x <= b.x + b.w + 6 && p.y >= b.y - 6 && p.y <= b.y + b.h + 6) {
      if (seen(L[i], data)) return i;
      if (unseen < 0) unseen = i;
    }
  }
  return unseen;
}
/** The background always covers the whole screen, no gap at any edge. */
function coverClamp(l) {
  const k = Math.max(1, DP.W / l.w, DP.H / l.h);
  l.w *= k; l.h *= k;
  l.x = Math.min(0, Math.max(DP.W - l.w, l.x)); l.y = Math.min(0, Math.max(DP.H - l.h, l.y));
  for (const key of ['x', 'y', 'w', 'h']) l[key] = round(l[key], 2);
  return l;
}
/** [o] enlarged [s] times round the point [c] (pack units), then moved by [dx], [dy]. */
function scaled(o, s, c, dx = 0, dy = 0) {
  const l = clone(o);
  const px = (x) => round(c.x + (x - c.x) * s + dx, 2), py = (y) => round(c.y + (y - c.y) * s + dy, 2);
  const mul = (k, min = 0.5) => { if (l[k] != null) l[k] = round(Math.max(min, l[k] * s), 2); };
  switch (l.type) {
    case 'image': l.x = px(l.x); l.y = py(l.y); mul('w', 1); mul('h', 1); if (isBackdrop(o)) coverClamp(l); break;
    case 'text': l.x = px(l.x); l.y = py(l.y); mul('size', 2); mul('unitSize', 2); mul('maxWidth', 2); if (l.stroke) l.stroke.width = round(l.stroke.width * s, 2); break;
    case 'bar': l.x = px(l.x); l.y = py(l.y); mul('w', 1); mul('h', 1); mul('radius'); break;
    case 'screen': l.x = px(l.x); l.y = py(l.y); mul('w', DP.MIN_SCREEN); mul('h', DP.MIN_SCREEN); break;
    case 'group_list': {
      l.x = px(l.x); l.y = py(l.y); mul('w', DP.MIN_GROUP_W); if (l.gap != null) mul('gap', 0);
      mul('h', l.rows * DP.MIN_GROUP_ROW + (l.rows - 1) * (l.gap ?? DP.GROUP_GAP) + 0.1); break;
    }
    case 'arc': l.cx = px(l.cx); l.cy = py(l.cy); mul('r', 2); mul('width', 1); break;
    case 'ticks':
      l.cx = px(l.cx); l.cy = py(l.cy); mul('r', 2); mul('size', 4);
      for (const m of [l.tick, l.minor]) if (m) for (const k of ['r1', 'r2', 'width']) m[k] = round(m[k] * s, 2);
      break;
    case 'needle': l.cx = px(l.cx); l.cy = py(l.cy); mul('length', 2); mul('tail'); mul('width', 0.5); mul('w', 1); mul('h', 1); mul('pivotX'); mul('pivotY'); break;
    case 'lamps':
      l.items.forEach((it) => { const cx = it.x + it.w / 2, cy = it.y + it.h / 2, w = it.w * s, h = it.h * s; it.w = round(w, 2); it.h = round(h, 2); it.x = round(px(cx) - w / 2, 2); it.y = round(py(cy) - h / 2, 2); });
      if (l._gen) { const G = l._gen; for (const [kx, ky] of [['x1', 'y1'], ['x2', 'y2'], ['cx', 'cy']]) { G[kx] = px(G[kx]); G[ky] = py(G[ky]); } G.r = round(G.r * s, 2); G.size = round(G.size * s, 2); }
      break;
  }
  if (l.rot) { l.rx = px(l.rx); l.ry = py(l.ry); }
  return l;
}
function moved(o, dx, dy) {
  if (isBackdrop(o)) { const l = clone(o); l.x += dx; l.y += dy; return coverClamp(l); }
  return scaled(o, 1, { x: 0, y: 0 }, dx, dy);
}
/** Something dragged or enlarged never leaves the screen completely: at least 24 units of it stay inside. */
function keepInside(l) {
  if (isBackdrop(l)) return l;
  const b = layerBox(l, measure); if (!b) return l;
  const m = 24;
  const sx = b.x + b.w < m ? m - (b.x + b.w) : b.x > DP.W - m ? DP.W - m - b.x : 0;
  const sy = b.y + b.h < m ? m - (b.y + b.h) : b.y > DP.H - m ? DP.H - m - b.y : 0;
  return sx || sy ? moved(l, round(sx), round(sy)) : l;
}
/** While dragging: the centre snaps to the screen's middle (and to the middle of the visible part). */
function snapped(l) {
  S.guides = [];
  if (isBackdrop(l)) return l;
  const b = layerBox(l, measure); if (!b) return l;
  const cx = b.x + b.w / 2, cy = b.y + b.h / 2;
  let dx = 0, dy = 0;
  if (Math.abs(cx - DP.W / 2) < 5) { dx = DP.W / 2 - cx; S.guides.push('x'); }
  if (Math.abs(cy - visCy()) < 5) { dy = visCy() - cy; S.guides.push('y'); }
  return dx || dy ? moved(l, round(dx, 2), round(dy, 2)) : l;
}
function startGesture() {
  const pts = [...pointers.values()];
  const L = editable(); if (!L) { gesture = null; return; }
  if (pts.length >= 2) {
    // Pinch: the selected element, or the background when nothing (or the background) is selected.
    const target = S.sel >= 0 && !L[S.sel]._lock ? S.sel : backdropIndex();
    if (target < 0) { gesture = null; return; }
    const [a, b] = pts;
    gesture = { kind: 'pinch', i: target, orig: clone(L[target]), d0: Math.hypot(a.x - b.x, a.y - b.y) || 1,
      m0: { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 }, moved: false };
    return;
  }
  const p = pts[0], i = hit(p);
  if (i >= 0) { S.sel = i; gesture = { kind: 'move', i, p, orig: clone(L[i]), moved: false }; refresh(); return; }
  const bg = backdropIndex();
  gesture = bg >= 0 ? { kind: 'move', i: bg, p, orig: clone(L[bg]), moved: false, empty: true } : { kind: 'tap', empty: true };
}
cv.addEventListener('pointerdown', (e) => {
  try { cv.setPointerCapture(e.pointerId); } catch (err) { /* synthetic or already gone: keep going */ }
  if (gesture && gesture.moved) commit();
  pointers.set(e.pointerId, toPack(e));
  startGesture();
});
cv.addEventListener('pointermove', (e) => {
  if (!pointers.has(e.pointerId)) return;
  pointers.set(e.pointerId, toPack(e));
  const g = gesture; if (!g || g.kind === 'tap' || g.kind === 'done') return;
  const L = editable();
  if (g.kind === 'pinch') {
    const [a, b] = [...pointers.values()];
    if (!b) return;
    const s = Math.hypot(a.x - b.x, a.y - b.y) / g.d0, m = { x: (a.x + b.x) / 2, y: (a.y + b.y) / 2 };
    L[g.i] = keepInside(scaled(g.orig, s, g.m0, m.x - g.m0.x, m.y - g.m0.y));
    g.moved = true; draw(); return;
  }
  const p = pointers.get(e.pointerId), dx = round(p.x - g.p.x, 1), dy = round(p.y - g.p.y, 1);
  if (!g.moved && Math.hypot(dx, dy) < 2) return;
  g.moved = true;
  L[g.i] = keepInside(snapped(moved(g.orig, dx, dy)));
  draw();
});
function endPointer(e) {
  if (!pointers.has(e.pointerId)) return;
  pointers.delete(e.pointerId);
  const g = gesture;
  // A pinch ends finger by finger: the one left behind does nothing until it is lifted too.
  if (pointers.size > 0) { if (g && g.moved) commit(); gesture = { kind: 'done' }; return; }
  gesture = null;
  S.guides = [];
  if (!g || g.kind === 'done') return;
  if (g.moved) { commit(); if (S.tab === 'edit') renderTab(); }
  else if (g.empty) { S.sel = -1; refresh(); }
  else setTab('edit');
}
cv.addEventListener('pointerup', endPointer);
cv.addEventListener('pointercancel', endPointer);
cv.addEventListener('wheel', (e) => {
  const L = editable(); if (!L) return;
  const i = S.sel >= 0 ? S.sel : backdropIndex(); if (i < 0) return;
  e.preventDefault();
  L[i] = scaled(L[i], Math.pow(1.1, -e.deltaY / 100), toPack(e));
  clearTimeout(cv._wheel); cv._wheel = setTimeout(() => commit(), 300);
  draw();
}, { passive: false });

// ── pictures ────────────────────────────────────────────────────────────────────────────────────

async function addImageBytes(name, bytes, into = S.images) {
  const bmp = await createImageBitmap(new Blob([bytes]));
  if (bmp.width > DP.MAX_SIDE || bmp.height > DP.MAX_SIDE) throw new Error(T('err_image'));
  into.set(name, { bytes, bmp });
}
function uniqueName(base, ext) {
  let n = `${base}.${ext}`, i = 2;
  while (S.images.has(n)) n = `${base}_${i++}.${ext}`;
  return n;
}
const canvasBytes = (c, type, q) => new Promise((ok) => c.toBlob(async (b) => ok(new Uint8Array(await b.arrayBuffer())), type, q));

/** A line in the app's report about picking a picture: the step, and its type and size. Never its name or its contents. */
function notePicture(step, detail = '') {
  try { if (APP && APP.notePicture) Promise.resolve(APP.notePicture(step, String(detail).slice(0, 120))).catch(() => {}); } catch (e) { /* older app */ }
}
/** Longest file handed to the app, which gets it as text; a bigger one is opened here. */
const MAX_TO_APP = 32 * 1024 * 1024;
/**
 * The picked file, opened. The app makes it small first when it can: a camera picture of 48 megapixels takes 190 MB
 * opened at full size, enough for the phone to close this page. [side]: the longest side needed.
 */
async function openPicture(file, side) {
  if (APP && APP.shrinkPicture && file.size <= MAX_TO_APP) {
    try {
      const res = JSON.parse(await APP.shrinkPicture(b64(new Uint8Array(await file.arrayBuffer())), side));
      if (res.ok) return await createImageBitmap(new Blob([unb64(res.data)], { type: res.type }));
      notePicture('not_shrunk', res.error);
    } catch (e) { notePicture('not_shrunk', e && e.name); }
  }
  return createImageBitmap(file);
}

/**
 * A picture the rider picked. Background: kept whole (longest side up to 2048 px, JPEG) and placed to cover the
 * screen, so it can be framed later with a pinch; [rect] is where it starts. Sticker: ≤1024 px PNG.
 */
async function pictureFromFile(file, background) {
  const src = await openPicture(file, background ? DP.MAX_SIDE : 1024);
  const c = document.createElement('canvas');
  const k = Math.min(1, (background ? DP.MAX_SIDE : 1024) / Math.max(src.width, src.height));
  c.width = Math.round(src.width * k); c.height = Math.round(src.height * k);
  c.getContext('2d').drawImage(src, 0, 0, c.width, c.height);
  if (background) {
    const cover = Math.max(DP.W / c.width, DP.H / c.height), w = c.width * cover, h = c.height * cover;
    return { bytes: await canvasBytes(c, 'image/jpeg', 0.9), ext: 'jpg', rect: coverClamp({ x: (DP.W - w) / 2, y: (DP.H - h) / 2, w, h }) };
  }
  return { bytes: await canvasBytes(c, 'image/png'), ext: 'png', w: c.width / 2, h: c.height / 2 };
}

let pendingImage = null;
$('#file-image').addEventListener('change', (e) => { const f = e.target.files[0]; e.target.value = ''; usePicked(f); });
/** [f]: what was picked, a File or a Blob; it goes where it was asked for. */
async function usePicked(f) {
  if (!pendingImage) { notePicture('not_expected'); if (f) pictureFailed(); return; }
  const job = pendingImage; pendingImage = null;
  if (!f || !f.size) { notePicture('empty', f ? f.type : 'no file'); pictureFailed(); return; }
  notePicture('got', `${f.type || 'no type'}, ${Math.ceil(f.size / 1024)} KB`);
  busy(true);
  try { await job(f); notePicture('placed'); } catch (err) { notePicture('failed', err && err.name); pictureFailed(); console.error(err); }
  busy(false);
}
// Closed without a picture: the rider left, or the phone could not hand it over (it does not say which).
$('#file-image').addEventListener('cancel', () => { pendingImage = null; notePicture('none'); });
/** The app shows its own list when it can (a list of the page's closes if the phone takes the page off the screen for a moment). */
async function pickImage(job) {
  pendingImage = job; notePicture('asked');
  if (!APP || !APP.pickPicture) { $('#file-image').click(); return; }
  let res, picked;
  busy(true);
  try {
    res = JSON.parse(await APP.pickPicture(DP.MAX_SIDE)) || { error: 'no answer' };
    if (res.ok) picked = new Blob([unb64(res.data)], { type: res.type });
  } catch (e) { res = { error: e && e.name }; }
  busy(false);
  if (picked) { await usePicked(picked); return; }
  pendingImage = null;
  if (res.none) { notePicture('none'); return; }
  notePicture('failed', res.error); pictureFailed();
}
/** Stays until it is read: a passing note at the bottom was easy to miss. */
function pictureFailed() { dialog(el('p', { text: T('err_image') }), [['OK', null, 'primary']]); }

/** A dark gradient so a new design isn't empty. */
async function defaultBackground() {
  const c = document.createElement('canvas'); c.width = DP.W * 2; c.height = DP.H * 2;
  const g = c.getContext('2d');
  const gr = g.createRadialGradient(c.width * .5, c.height * .45, 40, c.width * .5, c.height * .45, c.width * .7);
  gr.addColorStop(0, '#243142'); gr.addColorStop(1, '#07090d');
  g.fillStyle = gr; g.fillRect(0, 0, c.width, c.height);
  const name = uniqueName('bg_night', 'png');
  await addImageBytes(name, await canvasBytes(c, 'image/png'));
  return name;
}

// lights (lamps): sprites drawn here, one per colour, plus the unlit one
function lerpColour(a, b, t) {
  const p = (h) => [1, 3, 5].map((i) => parseInt(h.slice(i, i + 2), 16));
  const x = p(a), y = p(b);
  return '#' + x.map((v, i) => Math.round(v + (y[i] - v) * t).toString(16).padStart(2, '0')).join('');
}
async function lampSprite(colour, lit, size) {
  const px = Math.round(size * 2 * 2.2), c = document.createElement('canvas'); c.width = c.height = px;
  const g = c.getContext('2d'), m = px / 2, r = size;   // 2× pixels: r = size → diameter = size units
  if (lit) {
    const halo = g.createRadialGradient(m, m, 0, m, m, m);
    halo.addColorStop(0, colour + 'cc'); halo.addColorStop(.45, colour + '55'); halo.addColorStop(1, colour + '00');
    g.fillStyle = halo; g.fillRect(0, 0, px, px);
  }
  const body = g.createRadialGradient(m - r * .3, m - r * .35, r * .1, m, m, r);
  body.addColorStop(0, lit ? '#ffffff' : '#5a5f66'); body.addColorStop(.35, lit ? colour : '#30343a'); body.addColorStop(1, lit ? lerpColour(colour, '#000000', .45) : '#15171a');
  g.fillStyle = body; g.beginPath(); g.arc(m, m, r, 0, Math.PI * 2); g.fill();
  g.strokeStyle = 'rgba(0,0,0,.6)'; g.lineWidth = 2; g.stroke();
  return canvasBytes(c, 'image/png');
}
async function buildLamps(l) {
  const G = l._gen, n = Math.max(2, Math.min(DP.MAX_LAMPS, G.count | 0)), size = G.size;
  const box = size * 2.2, items = [];
  const offName = uniqueName('lamp_off', 'png');
  await addImageBytes(offName, await lampSprite(G.off, false, size));
  const cache = {};
  for (let i = 0; i < n; i++) {
    const t = n === 1 ? 0 : i / (n - 1);
    let x, y;
    if (G.layout === 'arc') { const a = ((G.start + G.sweep * t) * Math.PI) / 180; x = G.cx + G.r * Math.cos(a); y = G.cy + G.r * Math.sin(a); }
    else { x = G.x1 + (G.x2 - G.x1) * t; y = G.y1 + (G.y2 - G.y1) * t; }
    const col = G.on2 ? lerpColour(G.on, G.on2, t) : G.on;
    if (!cache[col]) { const nm = uniqueName('lamp_' + col.slice(1), 'png'); await addImageBytes(nm, await lampSprite(col, true, size)); cache[col] = nm; }
    items.push({ x: round(x - box / 2), y: round(y - box / 2), w: round(box), h: round(box), on: cache[col], off: offName });
  }
  l.items = items;
}

// ── adding things ───────────────────────────────────────────────────────────────────────────────

const PRESETS = {
  speed: () => ({ type: 'text', bind: 'speed', x: 400, y: 200, size: 110, font: 'archivo-black', align: 'center', color: '#ffffff', maxWidth: 260, glow: { color: '#99f08a24', radius: 10 } }),
  value: () => ({ type: 'text', bind: 'coolant', unit: '°C', unitSize: 14, x: 120, y: 120, size: 32, font: 'archivo-black', align: 'center', color: '#ffffff' }),
  label: () => ({ type: 'text', text: 'RIDESCREEN', x: 400, y: 60, size: 16, font: 'archivo-extrabold', align: 'center', spacing: 0.2, color: '#aebaa9' }),
  clock: () => ({ type: 'text', bind: 'clock', x: 400, y: 40, size: 22, font: 'archivo-extrabold', align: 'center', color: '#ffffff' }),
  arc: () => ({ type: 'arc', bind: 'rpm', min: 0, max: 14000, cx: 400, cy: 230, r: 160, width: 10, start: 200, sweep: 140, colors: ['#19e6ff', '#ff3fb4'], track: '#33ffffff', glow: { color: '#aaff3fb4', radius: 8 } }),
  bar: () => ({ type: 'bar', bind: 'throttle', min: 0, max: 100, x: 560, y: 120, w: 200, h: 14, radius: 7, color: '#f08a24', track: '#33ffffff' }),
  needle: () => ({ type: 'needle', bind: 'speed', min: 0, max: 240, cx: 400, cy: 230, start: 135, sweep: 270, length: 120, tail: 16, width: 4, color: '#ff4040', glow: { color: '#aaff2020', radius: 6 } }),
  ticks: () => ({ type: 'ticks', scale: 'rpm', div: 1000, cx: 400, cy: 230, r: 182, start: 200, sweep: 140, size: 12, font: 'archivo-extrabold', color: '#ddffffff',
    tick: { r1: 166, r2: 174, width: 2, color: '#ccffffff' }, minor: { r1: 169, r2: 174, width: 1, color: '#66ffffff' }, minorPer: 1 }),
  screen: () => ({ type: 'screen', x: 40, y: 60, w: 300, h: 200, fit: 'cover', color: '#000000' }),
  group: () => ({ type: 'group_list', x: 412, y: 92, w: 376, h: 192, rows: 4, gap: 6, font: 'archivo-extrabold', numFont: 'archivo-black',
    color: '#ffffff', aheadColor: '#ffb21a', behindColor: '#a2a9b3', dim: '#80ffffff' }),
  lamps: () => ({ type: 'lamps', bind: 'rpm', min: 0, max: 14000, items: [], _gen: { count: 12, layout: 'line', x1: 220, y1: 40, x2: 580, y2: 40, cx: 400, cy: 230, r: 180, start: 200, sweep: 140, size: 9, on: '#25d366', on2: '#ff2a2a', off: '#30343a' } }),
};

/** Something new on the portrait version: no wider than it and whole inside. [mapped]: it comes placed for the other shape. */
function placed(l, mapped = false) {
  if (!DP.tall) return l;
  const b = layerBox(l, measure); if (!b) return l;
  const side = 10, top = DP.TALL_TOP + 4, s = Math.min(1, (DP.W - 2 * side) / b.w, (DP.H - top - side) / b.h);
  const cx = b.x + b.w / 2, cy = b.y + b.h / 2, w = b.w * s / 2, h = b.h * s / 2;
  const to = mapped ? { x: cx * DP.W / DP.WIDE[0], y: cy * DP.H / DP.WIDE[1] } : { x: cx, y: cy };
  const x = Math.min(DP.W - side - w, Math.max(side + w, to.x)), y = Math.min(DP.H - side - h, Math.max(top + h, to.y));
  return scaled(l, s, { x: cx, y: cy }, x - cx, y - cy);
}
/**
 * The first portrait version: the same design at half its size in the middle, its background included so that what is
 * drawn on it stays under its reading; behind, the background again, bigger and dimmed, over the whole dash.
 */
function tallFrom(L) {
  const [w, h] = DP.WIDE, k = DP.TALL[0] / w, down = (DP.TALL[1] - h * k) / 2;
  return L.filter((l) => l.type !== 'group_list').flatMap((l) => {
    if (l.type === 'image' && l.x <= 0 && l.y <= 0 && l.x + l.w >= w && l.y + l.h >= h) {
      const z = Math.max(DP.TALL_BLEED.w / l.w, DP.TALL_BLEED.h / l.h);   // some dashes are narrower or longer: it goes on past the edges
      return [
        { ...clone(l), x: round(DP.TALL[0] / 2 - l.w * z / 2, 2), y: round(DP.TALL[1] / 2 - l.h * z / 2, 2), w: round(l.w * z, 2), h: round(l.h * z, 2), alpha: round((l.alpha ?? 1) * 0.3, 2) },
        { ...clone(l), x: round(l.x * k, 2), y: round(l.y * k + down, 2), w: round(l.w * k, 2), h: round(l.h * k, 2) },
      ];
    }
    return scaled(l, k, { x: 0, y: 0 }, 0, down);
  });
}
async function addLayer(kind) {
  const L = editable(); if (!L) return;
  if (kind === 'bg' || kind === 'image') {
    pickImage(async (f) => {
      const pic = await pictureFromFile(f, kind === 'bg');
      const name = uniqueName(kind === 'bg' ? `bg_${S.variant}` : 'img', pic.ext);
      await addImageBytes(name, pic.bytes);
      if (kind === 'bg') {
        const i = L.findIndex(isBackdrop);
        const layer = { type: 'image', src: name, ...pic.rect };
        if (i >= 0) L[i] = layer; else L.unshift(layer);
        S.sel = -1;
      } else {
        L.push(placed({ type: 'image', src: name, x: round(DP.W / 2 - pic.w / 2), y: round(DP.H / 2 - pic.h / 2), w: round(pic.w), h: round(pic.h) }));
        S.sel = L.length - 1;
      }
      commit();
    });
    return;
  }
  if (kind === 'screen' || kind === 'group') {      // one per variant: a second tap selects the one that is there
    const at = L.findIndex((x) => x.type === (kind === 'group' ? 'group_list' : 'screen'));
    if (at >= 0) { S.sel = at; commit(); setTab('edit'); return; }
  }
  const l = PRESETS[kind]();
  if (l.type === 'lamps') { busy(true); await buildLamps(l); busy(false); }
  if (DP.tall && l.type === 'screen') { Object.assign(l, { x: 10, y: 160, w: 380, h: 330 }); L.push(l); }   // the width is what it lacks: all of it
  else L.push(placed(l, true)); S.sel = L.length - 1;
  commit(); setTab('edit');
}

// ── panels ──────────────────────────────────────────────────────────────────────────────────────

function setTab(t) {
  S.tab = t;
  document.querySelectorAll('#tabs button').forEach((b) => b.classList.toggle('on', b.dataset.tab === t));
  for (const id of ['layers', 'edit', 'test', 'pack']) $('#tab-' + id).hidden = id !== t;
  renderTab();
}
$('#tabs').addEventListener('click', (e) => { if (e.target.dataset.tab) setTab(e.target.dataset.tab); });

function refresh() {
  $('#pack-name').value = S.meta.name;
  document.querySelectorAll('#variant button').forEach((b) => b.classList.toggle('on', b.dataset.v === S.variant));
  document.querySelectorAll('#shape button').forEach((b) => b.classList.toggle('on', (b.dataset.s === 'tall') === DP.tall));
  $('.canvas-wrap').classList.toggle('tall', DP.tall);
  const missing = !version() ? 'tall' : S.variant === 'day' && !version().day ? 'day' : '';
  $('#day-banner').hidden = !missing;
  if (missing) {
    $('#day-banner span').textContent = T(missing === 'tall' ? 'tall_uses_wide' : 'day_uses_night');
    $('#btn-make-day').textContent = T(missing === 'tall' ? 'make_tall' : 'make_day');
  }
  $('#btn-undo').disabled = !undoStack.length; $('#btn-redo').disabled = !redoStack.length;
  renderTab(); draw();
}
function renderTab() {
  const host = $('#tab-' + S.tab); host.textContent = '';
  ({ layers: tabLayers, edit: tabEdit, test: tabTest, pack: tabPack })[S.tab](host);
}

function layerLabel(l) {
  if (l.type === 'ticks') return T('scale_' + l.scale);
  if (l.type === 'text') return l.bind ? T('b_' + l.bind) : `“${l.text}”`;
  if (l.type === 'image') return isBackdrop(l) ? T('add_bg') : l.src;
  return l.bind ? T('b_' + l.bind) : '';
}

function tabLayers(host) {
  host.append(el('h3', { text: T('add') }));
  const L = editable();
  const chips = el('div', { class: 'chips' });
  for (const [k, t] of [['bg', 'add_bg'], ['speed', 'add_speed'], ['value', 'add_value'], ['arc', 'add_arc'], ['bar', 'add_bar'],
    ['lamps', 'add_lamps'], ['ticks', 'add_ticks'], ['needle', 'add_needle'], ['screen', 'add_screen'], ['group', 'add_group'], ['label', 'add_label'], ['clock', 'add_clock'], ['image', 'add_image']]) {
    if (k === 'group' && DP.tall) continue;   // not in the portrait version
    chips.append(el('button', { text: T(t), disabled: !L, onclick: () => addLayer(k) }));
  }
  host.append(chips, el('h3', { text: T('tab_layers') }));
  const list = el('ul', { class: 'layers' });
  (shown() || []).slice().reverse().forEach((l, ri) => {
    const i = shown().length - 1 - ri;
    list.append(el('li', { class: i === S.sel ? 'on' : '', onclick: () => { if (S.sel === i) setTab('edit'); else { S.sel = i; refresh(); } } },
      el('span', { class: 't', text: T('type_' + l.type) }), el('span', { class: 'n', text: layerLabel(l) }),
      l._lock ? el('span', { class: 'lock', text: '🔒' }) : null));
  });
  host.append(list);
  if (selected()) host.append(layerActions());
}

function layerActions() {
  const L = editable(), i = S.sel;
  const move = (d) => { const j = i + d; if (j < 0 || j >= L.length) return; [L[i], L[j]] = [L[j], L[i]]; S.sel = j; commit(); };
  const l = L[i];
  return el('div', { class: 'row-actions' },
    el('button', { class: 'small', text: T('up'), title: T('up_hint'), onclick: () => move(1) }),
    el('button', { class: 'small', text: T('down'), title: T('down_hint'), onclick: () => move(-1) }),
    el('button', { class: 'small', text: l._lock ? T('unlock') : T('lock'), onclick: () => { if (l._lock) delete l._lock; else l._lock = true; commit(); } }),
    el('button', { class: 'small', text: T('duplicate'), disabled: l.type === 'screen' || l.type === 'group_list', onclick: () => { const c = moved(L[i], 12, 12); L.splice(i + 1, 0, c); S.sel = i + 1; commit(); } }),
    el('button', { class: 'small danger', text: T('delete'), onclick: () => { L.splice(i, 1); S.sel = -1; commit(); } }));
}

// form fields ─────────────────────────────────────────────────

/** What the app uses when a field is left empty (shown as the field's placeholder). */
const DEFAULTS = { decimals: 0, div: 1, skew: 0, spacing: 0, alpha: 1, rot: 0, steps: 0, radius: 0, tail: 0, min: 0, gap: 4, maxWidth: '∞' };
const get = (o, path) => path.split('.').reduce((a, k) => (a == null ? a : a[k]), o);
function set(o, path, v) {
  const ks = path.split('.'); let a = o;
  for (const k of ks.slice(0, -1)) a = a[k] ??= {};
  if (v === undefined) delete a[ks[ks.length - 1]]; else a[ks[ks.length - 1]] = v;
}
function field(label, input, wide) { return el('div', { class: 'field' + (wide ? ' wide' : '') }, el('span', { text: label }), input); }

function num(l, path, label, opt = {}) {
  const v = get(l, path);
  const inp = el('input', { type: 'number', step: opt.step ?? 1, value: v ?? '', min: opt.min, max: opt.max, inputmode: 'decimal', placeholder: opt.def ?? DEFAULTS[path] });
  const apply = (live) => {
    const n = parseFloat(inp.value);
    if (Number.isNaN(n)) { if (inp.value === '' && path in DEFAULTS) { set(l, path, undefined); live ? draw() : commit(); } return; }
    set(l, path, n); if (range) range.value = n; live ? draw() : commit();
  };
  inp.addEventListener('input', () => apply(true)); inp.addEventListener('change', () => apply(false));
  let range = null;
  if (opt.range) {
    range = el('input', { type: 'range', min: opt.range[0], max: opt.range[1], step: opt.step ?? 1, value: v ?? opt.range[0] });
    range.addEventListener('input', () => { inp.value = range.value; set(l, path, parseFloat(range.value)); draw(); });
    range.addEventListener('change', () => commit());
    return field(label, el('div', { class: 'inline' }, range, inp), opt.wide);
  }
  return field(label, inp, opt.wide);
}
function txt(l, path, label, opt = {}) {
  const inp = el('input', { value: get(l, path) ?? '', maxlength: opt.max ?? 40 });
  inp.addEventListener('input', () => { set(l, path, inp.value || (opt.keepEmpty ? '' : undefined)); draw(); });
  inp.addEventListener('change', () => commit());
  return field(label, inp, opt.wide);
}
function choice(l, path, label, options, opt = {}) {
  const sel = el('select', {}, options.map(([v, t]) => el('option', { value: v, text: t, selected: String(get(l, path) ?? opt.def) === String(v) })));
  sel.addEventListener('change', () => { const v = sel.value; set(l, path, v === '' ? undefined : opt.number ? +v : v); if (opt.after) opt.after(); commit(); });
  return field(label, sel, opt.wide);
}
/** '#RRGGBB' of a colour that may be '#AARRGGBB' (lamps are pictures: no opacity of their own). */
function rgbOf(v) { return v.length === 9 ? '#' + v.slice(3) : v; }
function colourInput(value, onChange, onDone) {
  const hex = value && value.length === 9 ? '#' + value.slice(3) : value || '#ffffff';
  const a = value && value.length === 9 ? parseInt(value.slice(1, 3), 16) : 255;
  const pick = el('input', { type: 'color', value: hex.toLowerCase() });
  const alpha = el('input', { type: 'range', min: 0, max: 255, value: a, title: T('f_alpha') });
  const val = () => (+alpha.value >= 255 ? pick.value : '#' + (+alpha.value).toString(16).padStart(2, '0') + pick.value.slice(1));
  for (const i of [pick, alpha]) { i.addEventListener('input', () => onChange(val())); i.addEventListener('change', () => onDone()); }
  return el('div', { class: 'inline' }, pick, alpha);
}
function colour(l, path, label, opt = {}) {
  return field(label, colourInput(get(l, path), (v) => { set(l, path, v); draw(); }, () => commit()), opt.wide);
}
function colourList(l, path, label) {
  const box = el('div', { class: 'colors' });
  const list = () => get(l, path) || [];
  list().forEach((c, i) => {
    box.append(colourInput(c, (v) => { list()[i] = v; draw(); }, () => commit()));
    if (list().length > 1) box.append(el('button', { class: 'small', text: '×', onclick: () => { list().splice(i, 1); if (l.stops && path === 'gradient') l.stops.splice(i, 1); fixColours(l, path); commit(); } }));
  });
  if (list().length < 6) box.append(el('button', { class: 'small', text: T('add_colour'), onclick: () => {
    const n = list().length, st = path === 'gradient' && l.stops;
    set(l, path, [...list(), list()[n - 1] || '#ffffff']);
    if (st) l.stops = n > 1 ? [...st.slice(0, -1), round((st[n - 2] + st[n - 1]) / 2, 3), st[n - 1]] : [0, 1];   // the last one keeps its end
    commit(); } }));
  return field(label, box, true);
}
function fixColours(l, path) { if (l.gradient && l.gradient.length < 2) delete l.stops; if (path === 'colors' && l.colors.length === 1) { l.color = l.colors[0]; delete l.colors; } }
/** An optional part (glow, outline…): a switch, and its own fields when on. */
function optional(l, key, label, def, inner) {
  const on = l[key] != null;
  const sw = el('input', { type: 'checkbox', checked: on });
  sw.addEventListener('change', () => { if (sw.checked) l[key] = clone(def); else delete l[key]; commit(); });
  const g = el('div', { class: 'group' }, el('label', {}, sw, label));
  if (on) g.append(el('div', { class: 'form' }, inner()));
  return g;
}
const bindOptions = (none) => [...(none ? [['', T('f_fixed')]] : []), ...DP.BINDS.map((b) => [b, T('b_' + b)])];
const fontOptions = () => Object.keys(DP.FONTS).map((f) => [f, f.replace(/-/g, ' ')]);
/** A button that swaps a picture the layer already has; its place and size stay. */
const swapPicture = (o, base = 'img') => field(T('f_src'), el('button', { class: 'small', text: T('replace_image'), onclick: () => pickImage(async (file) => {
  const pic = await pictureFromFile(file, false), n = uniqueName(base, pic.ext);
  await addImageBytes(n, pic.bytes); o.src = n; commit();
}) }), true);
/** An optional picture of a group list ({src}): choose, change or take away. */
const optionalPicture = (l, key, label) => field(label, el('div', { class: 'row-actions' },
  el('button', { class: 'small', text: l[key] ? T('replace_image') : T('add_image'), onclick: () => pickImage(async (file) => {
    const pic = await pictureFromFile(file, false), n = uniqueName('group', pic.ext);
    await addImageBytes(n, pic.bytes); l[key] = { src: n }; commit();
  }) }),
  l[key] ? el('button', { class: 'small danger', text: T('delete'), onclick: () => { delete l[key]; commit(); } }) : null), true);
const glowFields = (l, k) => () => [colour(l, k + '.color', T('f_color')), num(l, k + '.radius', T('f_radius'), { min: 1, max: 60, range: [1, 40] })];

function tabEdit(host) {
  const l = selected();
  if (!l) { host.append(el('p', { class: 'hint', text: !version() ? T('tall_uses_wide') : S.variant === 'day' && !version().day ? T('day_uses_night') : T('no_selection') })); return; }
  host.append(el('h3', { text: `${T('type_' + l.type)} · ${layerLabel(l)}` }), layerActions());
  if (!isBackdrop(l)) host.append(positionTools(l));
  const f = el('div', { class: 'form' });
  const scale = (b) => (b === 'rpm' ? [0, 20000] : b === 'speed' ? [0, 300] : [0, 200]);
  const minmax = () => {
    const out = [num(l, 'min', T('f_min')), num(l, 'max', T('f_max'))];
    if (l.bind === 'speed' || l.bind === 'rpm') {
      const sw = el('input', { type: 'checkbox', checked: !!l.scale });
      sw.addEventListener('change', () => { if (sw.checked) l.scale = l.bind; else delete l.scale; commit(); });
      out.push(el('div', { class: 'group' }, el('label', {}, sw, T('f_scale')), el('p', { class: 'hint', text: T('f_scale_hint') })));
      if (l.scale) out[1].querySelector('input').disabled = true;
    }
    return out;
  };
  switch (l.type) {
    case 'image':
      if (isBackdrop(l)) host.append(el('p', { class: 'hint', text: T('bg_hint') }));
      f.append(num(l, 'x', T('f_x')), num(l, 'y', T('f_y')), num(l, 'w', T('f_w'), { min: 1 }), num(l, 'h', T('f_h'), { min: 1 }),
        num(l, 'alpha', T('f_alpha'), { min: 0, max: 1, step: 0.05, range: [0, 1], wide: true }),
        field(T('f_src'), el('button', { class: 'small', text: T('replace_image'), onclick: () => pickImage(async (file) => {
          const pic = await pictureFromFile(file, isBackdrop(l)); const n = uniqueName(isBackdrop(l) ? `bg_${S.variant}` : 'img', pic.ext);
          await addImageBytes(n, pic.bytes); l.src = n; if (pic.rect) Object.assign(l, pic.rect); commit();
        }) }), true));
      break;
    case 'text': {
      f.append(choice(l, 'bind', T('f_bind'), bindOptions(true), { wide: true, after: () => { if (!l.bind && !l.text) l.text = 'TEXT'; if (l.bind) { delete l.text; applyBind(l); } } }));
      if (l.bind) f.append(num(l, 'decimals', T('f_decimals'), { min: 0, max: 3 }), num(l, 'div', T('f_div'), { min: 1 }),
        txt(l, 'unit', T('f_unit'), { max: 8 }), num(l, 'unitSize', T('f_unitSize'), { min: 1 }), txt(l, 'missing', T('f_missing'), { max: 8, keepEmpty: true }));
      else f.append(txt(l, 'text', T('f_text'), { wide: true }));
      f.append(num(l, 'x', T('f_x')), num(l, 'y', T('f_y')), num(l, 'size', T('f_size'), { min: 4, max: 400, range: [6, 200], wide: true }),
        choice(l, 'font', T('f_font'), fontOptions(), { def: 'archivo-black' }),
        choice(l, 'align', T('f_align'), [['left', T('left')], ['center', T('center')], ['right', T('right')]], { def: 'left' }));
      const mode = l.gradient ? 'g' : l.color ? 'c' : 'n';
      f.append(choice({ m: mode }, 'm', T('f_fill'), [['c', T('f_color')], ['g', T('f_gradient')], ['n', '—']], { wide: true, after: () => {} }));
      f.lastChild.querySelector('select').addEventListener('change', (e) => {
        const v = e.target.value; delete l.stops;
        if (v === 'c') { l.color = (l.gradient || [])[0] || '#ffffff'; delete l.gradient; }
        else if (v === 'g') { l.gradient = [l.color || '#ffffff', '#888888']; delete l.color; }
        else { delete l.color; delete l.gradient; if (!l.stroke) l.stroke = { color: '#ffffff', width: 2 }; }
        commit();
      });
      if (l.color) f.append(colour(l, 'color', T('f_color'), { wide: true }));
      if (l.gradient) f.append(colourList(l, 'gradient', T('f_gradient')));
      f.append(optional(l, 'stroke', T('f_stroke'), { color: '#000000', width: 2 }, () => [colour(l, 'stroke.color', T('f_color')), num(l, 'stroke.width', T('f_width'), { min: 0.5, step: 0.5 })]),
        optional(l, 'glow', T('f_glow'), { color: '#aaffffff', radius: 8 }, glowFields(l, 'glow')),
        num(l, 'skew', T('f_skew'), { min: -1, max: 1, step: 0.02, range: [-0.5, 0.5] }), num(l, 'spacing', T('f_spacing'), { min: -0.2, max: 1, step: 0.02 }),
        num(l, 'maxWidth', T('f_maxWidth'), { min: 1 }), num(l, 'alpha', T('f_alpha'), { min: 0, max: 1, step: 0.05 }),
        rotation(l));
      break;
    }
    case 'arc':
      f.append(choice(l, 'bind', T('f_bind'), bindOptions(false), { wide: true, after: () => applyBind(l) }), ...minmax(),
        num(l, 'cx', T('f_cx')), num(l, 'cy', T('f_cy')), num(l, 'r', T('f_r'), { min: 1, range: [10, 400], wide: true }),
        num(l, 'width', T('f_width'), { min: 1, range: [1, 60] }), choice(l, 'cap', T('f_cap'), [['round', T('round')], ['butt', T('butt')]], { def: 'round' }),
        num(l, 'start', T('f_start'), { range: [-360, 360] }), num(l, 'sweep', T('f_sweep'), { range: [-360, 360] }));
      if (!l.colors) { l.colors = [l.color || '#ffffff']; delete l.color; }
      f.append(colourList(l, 'colors', T('f_colors')));
      if (l.colors.length === 1) { l.color = l.colors[0]; delete l.colors; }
      f.append(optional(l, 'track', T('f_track'), '#33ffffff', () => [colour(l, 'track', T('f_color'), { wide: true })]),
        optional(l, 'glow', T('f_glow'), { color: '#aaffffff', radius: 8 }, glowFields(l, 'glow')),
        optional(l, 'core', T('f_core'), { color: '#ccffffff', width: 1.5 }, () => [colour(l, 'core.color', T('f_color')), num(l, 'core.width', T('f_width'), { min: 0.5, step: 0.5 })]),
        optional(l, 'dot', T('f_dot'), { color: '#ffffff', r: 5 }, () => [colour(l, 'dot.color', T('f_color')), num(l, 'dot.r', T('f_r'), { min: 1 })]));
      break;
    case 'bar':
      f.append(choice(l, 'bind', T('f_bind'), bindOptions(false), { wide: true, after: () => applyBind(l) }), ...minmax(),
        num(l, 'x', T('f_x')), num(l, 'y', T('f_y')), num(l, 'w', T('f_w'), { min: 1 }), num(l, 'h', T('f_h'), { min: 1 }),
        choice(l, 'dir', T('f_dir'), [['right', T('right_dir')], ['up', T('up_dir')]], { def: 'right' }),
        num(l, 'steps', T('f_steps'), { min: 0, max: 100 }), num(l, 'radius', T('f_radius'), { min: 0 }));
      f.append(l.src ? swapPicture(l) : colour(l, 'color', T('f_color'), { wide: true }));
      f.append(optional(l, 'track', T('f_track'), '#33ffffff', () => [colour(l, 'track', T('f_color'), { wide: true })]),
        optional(l, 'glow', T('f_glow'), { color: '#aaffffff', radius: 8 }, glowFields(l, 'glow')), rotation(l));
      break;
    case 'needle':
      f.append(choice(l, 'bind', T('f_bind'), bindOptions(false), { wide: true, after: () => applyBind(l) }), ...minmax(),
        num(l, 'cx', T('f_cx')), num(l, 'cy', T('f_cy')), num(l, 'start', T('f_start')), num(l, 'sweep', T('f_sweep')));
      if (!l.src) f.append(num(l, 'length', T('f_length'), { min: 1 }), num(l, 'tail', T('f_tail'), { min: 0 }),
        num(l, 'width', T('f_width'), { min: 0.5, step: 0.5 }), colour(l, 'color', T('f_color')));
      else f.append(swapPicture(l));
      f.append(optional(l, 'glow', T('f_glow'), { color: '#aaffffff', radius: 6 }, glowFields(l, 'glow')));
      break;
    case 'screen':
      f.append(num(l, 'x', T('f_x')), num(l, 'y', T('f_y')), num(l, 'w', T('f_w'), { min: DP.MIN_SCREEN }), num(l, 'h', T('f_h'), { min: DP.MIN_SCREEN }),
        choice(l, 'fit', T('f_fit'), [['contain', T('fit_contain')], ['cover', T('fit_cover')]], { def: 'contain' }),
        colour(l, 'color', T('f_color'), { wide: true }));
      host.append(el('p', { class: 'hint', text: T('screen_hint') }));
      break;
    case 'group_list': {
      const base = l.color || '#ffffff', number = l.numColor || base;
      const own = (k, label, def) => optional(l, k, label, def, () => [colour(l, k, T('f_color'), { wide: true })]);
      f.append(num(l, 'x', T('f_x')), num(l, 'y', T('f_y')), num(l, 'w', T('f_w'), { min: DP.MIN_GROUP_W }), num(l, 'h', T('f_h'), { min: DP.MIN_GROUP_ROW }),
        choice(l, 'rows', T('f_rows'), [1, 2, 3, 4, 5, 6, 7, 8].map((n) => [n, n]), { number: true }), num(l, 'gap', T('f_gap'), { min: 0, def: DP.GROUP_GAP }),
        choice(l, 'font', T('f_font'), fontOptions(), { def: 'archivo-extrabold' }), choice(l, 'numFont', T('f_num_font'), fontOptions(), { def: 'archivo-black' }),
        colour(l, 'color', T('f_color'), { wide: true }),
        own('numColor', T('f_num_color'), number), own('aheadColor', T('f_ahead'), number), own('behindColor', T('f_behind'), number), own('dim', T('f_dim'), '#80ffffff'),
        optionalPicture(l, 'row', T('f_row_img')), optionalPicture(l, 'rowEmpty', T('f_row_empty_img')), optionalPicture(l, 'empty', T('f_empty_img')));
      host.append(el('p', { class: 'hint', text: T('group_hint') + ' ' + T(needText(...everyLayers())) }));
      break;
    }
    case 'ticks': {
      f.append(choice(l, 'scale', T('f_bind'), [['speed', T('scale_speed')], ['rpm', T('scale_rpm')]], { wide: true, after: () => { if (l.scale === 'rpm') l.div = 1000; else delete l.div; } }),
        num(l, 'cx', T('f_cx')), num(l, 'cy', T('f_cy')), num(l, 'r', T('f_r'), { min: 1, range: [10, 400], wide: true }),
        num(l, 'start', T('f_start'), { range: [-360, 360] }), num(l, 'sweep', T('f_sweep'), { range: [-360, 360] }),
        num(l, 'every', T('f_every'), { min: 0, def: 'auto' }), num(l, 'size', T('f_size'), { min: 4, max: 200 }),
        choice(l, 'font', T('f_font'), fontOptions(), { def: 'archivo-extrabold' }), colour(l, 'color', T('f_color')),
        optional(l, 'glow', T('f_glow'), { color: '#aaffffff', radius: 6 }, glowFields(l, 'glow')),
        optional(l, 'tick', T('f_tick'), { r1: l.r - 16, r2: l.r - 8, width: 2, color: '#ccffffff' }, () => [num(l, 'tick.r1', T('f_r1')), num(l, 'tick.r2', T('f_r2')), num(l, 'tick.width', T('f_width'), { min: 0.5, step: 0.5 }), colour(l, 'tick.color', T('f_color'))]),
        optional(l, 'minor', T('f_minor'), { r1: l.r - 13, r2: l.r - 8, width: 1, color: '#66ffffff' }, () => [num(l, 'minor.r1', T('f_r1')), num(l, 'minor.r2', T('f_r2')), num(l, 'minor.width', T('f_width'), { min: 0.5, step: 0.5 }), colour(l, 'minor.color', T('f_color')), num(l, 'minorPer', T('f_minorPer'), { min: 0, max: 9 })]));
      host.append(el('p', { class: 'hint', text: T('ticks_hint') }));
      break;
    }
    case 'lamps': {
      f.append(choice(l, 'bind', T('f_bind'), bindOptions(false), { wide: true, after: () => applyBind(l) }), ...minmax());
      if (l._gen) {
        const G = l._gen, regen = async () => { busy(true); await buildLamps(l); busy(false); commit(); };
        const gnum = (k, label, o = {}) => { const fld = num(G, k, label, o); fld.addEventListener('change', regen); return fld; };
        const g = el('div', { class: 'group' }, el('div', { class: 'form' },
          gnum('count', T('f_count'), { min: 2, max: DP.MAX_LAMPS }), gnum('size', T('f_lamp_size'), { min: 2, max: 40 }),
          choice(G, 'layout', T('f_layout'), [['line', T('line')], ['arc', T('arc_layout')]], { after: () => regen() }),
          ...(G.layout === 'arc'
            ? [gnum('cx', T('f_cx')), gnum('cy', T('f_cy')), gnum('r', T('f_r'), { min: 1 }), gnum('start', T('f_start')), gnum('sweep', T('f_sweep'))]
            : [gnum('x1', T('f_x')), gnum('y1', T('f_y')), gnum('x2', T('f_x2')), gnum('y2', T('f_y2'))]),
          field(T('f_on'), colourInput(G.on, (v) => { G.on = rgbOf(v); }, regen)),
          field(T('f_on2'), colourInput(G.on2 || G.on, (v) => { G.on2 = rgbOf(v); }, regen)),
          field(T('f_off'), colourInput(G.off, (v) => { G.off = rgbOf(v); }, regen))));
        f.append(g);
      }
      break;
    }
  }
  host.append(f);
}
/** Centre, nudge and align: the precise way to place things on a phone. */
function positionTools(l) {
  const L = editable(), i = S.sel;
  const by = (dx, dy) => { L[i] = keepInside(moved(L[i], round(dx, 2), round(dy, 2))); commit(); };
  const box = () => layerBox(L[i], measure);
  const centre = (h, v) => { const b = box(); by(h ? DP.W / 2 - (b.x + b.w / 2) : 0, v ? visCy() - (b.y + b.h / 2) : 0); };
  const g = el('details', { class: 'group pos', open: S.posOpen });
  g.addEventListener('toggle', () => { S.posOpen = g.open; });
  g.append(el('summary', { text: T('position') }));
  g.append(el('div', { class: 'row-actions' },
    el('button', { class: 'small', text: '⟷ ' + T('centre_h'), onclick: () => centre(true, false) }),
    el('button', { class: 'small', text: '↕ ' + T('centre_v'), onclick: () => centre(false, true) }),
    el('button', { class: 'small', text: '✥ ' + T('centre_both'), onclick: () => centre(true, true) })));
  const st = () => S.step;
  const pad = el('div', { class: 'nudge' },
    el('button', { class: 'small', text: '←', onclick: () => by(-st(), 0) }), el('button', { class: 'small', text: '↑', onclick: () => by(0, -st()) }),
    el('button', { class: 'small', text: '↓', onclick: () => by(0, st()) }), el('button', { class: 'small', text: '→', onclick: () => by(st(), 0) }),
    el('button', { class: 'small step', text: `${T('step')} ${S.step}`, onclick: (e) => { S.step = S.step === 1 ? 10 : 1; e.target.textContent = `${T('step')} ${S.step}`; } }));
  g.append(pad);
  const others = L.map((o, j) => [o, j]).filter(([o, j]) => j !== i && !isBackdrop(o));
  if (others.length) {
    const ref = el('select', {}, others.map(([o, j]) => el('option', { value: j, text: `${T('type_' + o.type)} · ${layerLabel(o)}` })));
    const align = (mode) => {
      const r = layerBox(L[+ref.value], measure), b = box();
      const dx = { left: r.x - b.x, cx: r.x + r.w / 2 - (b.x + b.w / 2), right: r.x + r.w - (b.x + b.w) }[mode] ?? 0;
      const dy = { top: r.y - b.y, cy: r.y + r.h / 2 - (b.y + b.h / 2), bottom: r.y + r.h - (b.y + b.h) }[mode.slice(1)] ?? 0;
      by(dx, dy);
    };
    g.append(field(T('align_with'), ref, true), el('div', { class: 'row-actions' },
      el('button', { class: 'small', text: T('al_left'), onclick: () => align('left') }),
      el('button', { class: 'small', text: T('al_cx'), onclick: () => align('cx') }),
      el('button', { class: 'small', text: T('al_right'), onclick: () => align('right') }),
      el('button', { class: 'small', text: T('al_top'), onclick: () => align('vtop') }),
      el('button', { class: 'small', text: T('al_cy'), onclick: () => align('vcy') }),
      el('button', { class: 'small', text: T('al_bottom'), onclick: () => align('vbottom') })));
  }
  return g;
}
function rotation(l) {
  const inp = num(l, 'rot', T('f_rot'), { min: -360, max: 360, range: [-45, 45], wide: true });
  inp.addEventListener('input', () => { if (l.rot && l.rx == null) { const b = layerBox(l, measure); l.rx = round(b.x); l.ry = round(b.y + b.h); } if (!l.rot) { delete l.rot; delete l.rx; delete l.ry; } });
  return inp;
}

/** "Simulate a ride": speed, revs and the rest move on their own (gear changes included) until stopped. */
function toggleDemo() {
  if (S.demo) { cancelAnimationFrame(S.demo.raf); S.demo = null; renderTab(); draw(); return; }
  const t0 = performance.now();
  S.demo = { values: {}, raf: 0 };
  const tick = (now) => {
    if (!S.demo) return;
    const t = (now - t0) / 1000, gearT = (t % 4) / 4;          // a gear every 4 s
    const speed = 70 + 55 * Math.sin(t / 6) + 10 * gearT;
    const rpm = 3500 + 8500 * Math.pow(gearT, 0.8);
    S.demo.values = { speed: Math.max(0, speed), rpm, throttle: 25 + 70 * gearT, load: 30 + 60 * gearT,
      coolant: 88 + 8 * Math.sin(t / 10), volt: 14.1 + 0.2 * Math.sin(t / 3), intake: 24 + 4 * Math.sin(t / 8) };
    draw();
    S.demo.raf = requestAnimationFrame(tick);
  };
  S.demo.raf = requestAnimationFrame(tick);
  renderTab();
}
function tabTest(host) {
  host.append(el('p', { class: 'hint', text: T('test_hint') }));
  const box = el('label', { class: 'check' }, el('input', { type: 'checkbox', checked: S.noObd, onchange: (e) => { S.noObd = e.target.checked; draw(); } }), T('no_obd'));
  host.append(box, el('div', { class: 'row-actions' }, el('button', { class: S.demo ? 'small primary' : 'small', text: S.demo ? '■ ' + T('demo_stop') : '▶ ' + T('demo'), onclick: toggleDemo })));
  const sc = (key, opts, label) => {
    const s = el('select', {}, opts.map((v) => el('option', { value: v, text: key === 'rpm' ? `${v / 1000}k` : String(v), selected: PR.scale[key] === v })));
    s.addEventListener('change', () => { PR.scale[key] = +s.value; draw(); });
    return field(label, s);
  };
  host.append(el('div', { class: 'form' }, sc('speed', [120, 140, 160, 200, 240], T('test_scale_speed')), sc('rpm', [10000, 12000, 14000], T('test_scale_rpm'))));
  if ((shown() || []).some(usesGroup)) {
    const g = el('select', {}, [0, 1, 2, 3, 4, 6, 9, 12].map((n) => el('option', { value: n, text: n ? String(n) : T('test_no_group'), selected: S.riders === n })));
    g.addEventListener('change', () => { S.riders = +g.value; draw(); });
    host.append(el('div', { class: 'form' }, field(T('test_riders'), g, true)));
  }
  const ranges = Object.fromEntries(Object.entries(BIND).map(([k, b]) => [k, [b.min, Math.max(b.max, k === 'rpm' ? 16000 : b.max)]]));
  const used = new Set((shown() || []).map((l) => l.bind).filter((b) => b && !DP.GROUP_BINDS.includes(b)));
  const keys = [...new Set(['speed', 'rpm', ...used])].filter((k) => ranges[k]);
  const wrap = el('div', { class: 'sliders' });
  for (const k of keys) {
    const [a, b] = ranges[k], step = k === 'volt' ? 0.1 : 1;
    const out = el('span', { text: PR.format(k, S.data[k], k === 'volt' ? 1 : 0, 1, '—') });
    const r = el('input', { type: 'range', min: a, max: b, step, value: S.data[k] });
    r.addEventListener('input', () => { S.data[k] = +r.value; out.textContent = PR.format(k, S.data[k], k === 'volt' ? 1 : 0, 1, '—'); draw(); });
    wrap.append(field(T('b_' + k), el('div', { class: 'inline' }, r, out), true));
  }
  host.append(wrap);
}

function tabPack(host) {
  const need = needText(...everyLayers());
  if (need) host.append(el('p', { class: 'hint', text: T(need) }));
  if (S.tall) host.append(el('p', { class: 'hint', text: T('need_tall') }));
  const m = S.meta, f = el('div', { class: 'form' });
  const name = el('input', { value: m.name, maxlength: 40 });
  name.addEventListener('input', () => { setName(name.value); });
  name.addEventListener('change', () => commit());
  const id = el('input', { value: m.id, maxlength: 40, autocapitalize: 'off' });
  id.addEventListener('change', () => { S.idAuto = false; m.id = id.value.trim().toLowerCase(); commit(); });
  f.append(field(T('pack_name'), name, true), txt(m, 'author', T('pack_author')), num(m, 'version', T('pack_version'), { min: 1 }), field(T('pack_id'), id, true));
  const dates = el('input', { type: 'checkbox', checked: !!m.available });
  dates.addEventListener('change', () => { m.available = dates.checked ? { from: '12-01', until: '01-06' } : undefined; commit(); });
  const g = el('div', { class: 'group' }, el('label', {}, dates, T('pack_dates')));
  if (m.available) g.append(el('div', { class: 'form' }, txt(m.available, 'from', T('pack_from'), { max: 5 }), txt(m.available, 'until', T('pack_until'), { max: 5 })));
  f.append(g);
  host.append(f, el('p', { class: 'hint', text: T('pack_hint') }));
  host.append(el('h3', { text: T('day') }));
  const v = version();
  host.append(v && v.day ? el('button', { class: 'small', text: T('delete_day'), onclick: () => { v.day = null; commit(false); } })
    : el('button', { class: 'small', text: T('make_day'), disabled: !v, onclick: makeDay }));
  host.append(el('h3', { text: T('shape_tall') }));
  host.append(S.tall ? el('button', { class: 'small', text: T('delete_tall'), onclick: () => { S.tall = null; commit(false); } })
    : el('button', { class: 'small', text: T('make_tall'), onclick: makeTall }));
  host.append(el('h3', { text: '·' }), el('div', { class: 'row-actions' },
    el('button', { text: T('new_pack'), onclick: () => confirmThen(T('confirm_new'), newPack) }),
    el('button', { text: T('open'), onclick: () => $('#file-pack').click() }),
    APP ? el('button', { text: T('from_installed'), onclick: pickInstalled }) : null));
  const r = checkPack(manifest(), new Set(S.images.keys()));
  messages(host, r);
}
function messages(host, r) {
  if (r.errors.length) host.append(el('div', { class: 'msg err' }, T('errors'), el('ul', {}, r.errors.map((e) => el('li', { text: e })))));
  if (r.warnings.length) host.append(el('div', { class: 'msg warn' }, T('warnings'), el('ul', {}, r.warnings.map((e) => el('li', { text: e })))));
}
function slug(s) { return (s.normalize('NFD').replace(/[̀-ͯ]/g, '').toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-+|-+$/g, '').slice(0, 40)) || 'design'; }
function setName(v) { S.meta.name = v; if (S.idAuto) S.meta.id = slug(v); $('#pack-name').value = v; setDirty(true); }
$('#pack-name').addEventListener('input', (e) => setName(e.target.value));
$('#pack-name').addEventListener('change', () => commit());

function makeDay() { const v = version(); v.day = clone(v.night); S.variant = 'day'; commit(false); }
function makeTall() { S.tall = { night: tallFrom(S.night), day: S.day ? tallFrom(S.day) : null }; DP.tall = true; commit(false); }
$('#btn-make-day').addEventListener('click', () => (version() ? makeDay() : makeTall()));
$('#shape').addEventListener('click', (e) => { const b = e.target.closest('button'); if (!b) return; DP.tall = b.dataset.s === 'tall'; S.sel = -1; refresh(); });
$('#variant').addEventListener('click', (e) => { const v = e.target.dataset.v; if (!v) return; S.variant = v; S.sel = -1; refresh(); });
$('#safe').addEventListener('change', (e) => { S.safe = e.target.checked; draw(); });
$('#btn-undo').addEventListener('click', () => { if (!undoStack.length) return; redoStack.push(snapshot()); restore(undoStack.pop()); lastSaved = snapshot(); S.sel = -1; setDirty(true); refresh(); });
$('#btn-redo').addEventListener('click', () => { if (!redoStack.length) return; undoStack.push(snapshot()); restore(redoStack.pop()); lastSaved = snapshot(); S.sel = -1; setDirty(true); refresh(); });

// ── dialogs ─────────────────────────────────────────────────────────────────────────────────────

function toast(t) { const e = $('#toast'); e.textContent = t; e.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => (e.hidden = true), 3200); }
function busy(on) { $('#busy').hidden = !on; }
function dialog(body, actions) {
  $('#dialog-body').textContent = ''; $('#dialog-body').append(body);
  const a = $('#dialog-actions'); a.textContent = '';
  const close = () => { $('#dialog').hidden = true; };
  for (const [label, fn, cls] of actions) a.append(el('button', { class: cls || '', text: label, onclick: () => { close(); fn && fn(); } }));
  $('#dialog').hidden = false;
}
function confirmThen(text, fn) {
  if (!S.dirty) { fn(); return; }
  dialog(el('p', { text }), [['✕', null], ['OK', fn, 'primary']]);
}

// ── pack in / out ───────────────────────────────────────────────────────────────────────────────

function manifest() {
  const m = { format: formatFor(...everyLayers()), id: S.meta.id, name: S.meta.name.trim() };
  if (S.meta.names && Object.keys(S.meta.names).length) m.names = S.meta.names;
  if (S.meta.author) m.author = S.meta.author;
  m.version = S.meta.version || 1;
  if (S.meta.available) m.available = S.meta.available;
  m.night = { layers: S.night };
  if (S.day) m.day = { layers: S.day };
  if (S.tall) { m.portrait = { night: { layers: S.tall.night } }; if (S.tall.day) m.portrait.day = { layers: S.tall.day }; }
  return m;
}

async function buildZip() {
  const m = manifest();
  const r = checkPack(m, new Set(S.images.keys()));
  if (r.errors.length) { const d = el('div'); messages(d, r); dialog(d, [['OK', null, 'primary']]); return null; }
  const json = new TextEncoder().encode(JSON.stringify(m));
  if (json.length > DP.MAX_JSON) { toast(T('err_big_file')); return null; }
  const files = [{ name: 'dash.json', data: json }, ...[...r.used].map((n) => ({ name: n, data: S.images.get(n).bytes }))];
  const zip = await writeZip(files);
  if (zip.length > DP.MAX_ZIP) { toast(T('err_big_file')); return null; }
  return { zip, warnings: r.warnings };
}

function b64(bytes) { let s = ''; for (let i = 0; i < bytes.length; i += 0x8000) s += String.fromCharCode.apply(null, bytes.subarray(i, i + 0x8000)); return btoa(s); }
function unb64(s) { const b = atob(s), out = new Uint8Array(b.length); for (let i = 0; i < b.length; i++) out[i] = b.charCodeAt(i); return out; }

/** [replace]: the rider already said yes to replacing the installed design that has this id. */
async function save(replace = false) {
  busy(true);
  try {
    const built = await buildZip();
    if (!built) return;
    if (APP) {
      if (!replace && S.meta.id !== S.savedId) {
        const other = JSON.parse(APP.listPacks()).find((p) => p.id === S.meta.id);
        if (other) {
          dialog(el('p', { text: T('confirm_replace').replace('%s', () => other.name) }), [['✕', null], ['OK', () => save(true), 'primary']]);
          return;
        }
      }
      const res = JSON.parse(APP.savePack(b64(built.zip)));
      if (res.ok) { S.savedId = S.meta.id; setDirty(false); Draft.clear(); toast(`${T('saved')}: ${res.name}`); } else dialog(el('p', { text: `${T('save_failed')}: ${res.error}` }), [['OK', null, 'primary']]);
    } else {
      const a = el('a', { href: URL.createObjectURL(new Blob([built.zip], { type: 'application/zip' })), download: `${S.meta.id}.rsdash` });
      document.body.append(a); a.click(); a.remove();
      setDirty(false); Draft.clear();
    }
    if (built.warnings.length) { const d = el('div'); messages(d, { errors: [], warnings: built.warnings }); dialog(d, [['OK', null, 'primary']]); }
  } catch (e) { dialog(el('p', { text: `${T('save_failed')}: ${e.message}` }), [['OK', null, 'primary']]); }
  finally { busy(false); }
}
$('#btn-save').addEventListener('click', () => save());

/** [installed]: the bytes come from a design already in the app (saving it again is no surprise), not from a file. */
async function openBytes(bytes, installed = false) {
  busy(true);
  try {
    const files = await readZip(bytes.buffer.slice(bytes.byteOffset, bytes.byteOffset + bytes.byteLength));
    if (!files['dash.json']) throw new Error(T('err_not_zip'));
    const m = JSON.parse(new TextDecoder().decode(files['dash.json']));
    if (m.format > DP.FORMAT_MAX) throw new Error(T('err_newer'));
    if (!(m.format >= DP.FORMAT) || !m.night || !Array.isArray(m.night.layers) || (m.day && !Array.isArray(m.day.layers))) throw new Error(T('err_not_zip'));
    const p = m.portrait;
    if (p != null && (!p.night || !Array.isArray(p.night.layers) || (p.day && !Array.isArray(p.day.layers)))) throw new Error(T('err_not_zip'));
    if (typeof m.id !== 'string' || !m.id || typeof m.name !== 'string') throw new Error(T('err_not_zip'));
    // Everything is read before the open design is touched: one picture that fails used to leave it without any.
    const images = new Map();
    for (const [n, b] of Object.entries(files)) if (n !== 'dash.json' && DP.IMAGE_NAME.test(n)) await addImageBytes(n, b, images);
    S.images.clear();
    for (const [n, v] of images) S.images.set(n, v);
    S.meta = { id: m.id, name: m.name, names: m.names, author: m.author || '', version: (m.version || 1) + 1, available: m.available };
    S.night = m.night.layers; S.day = m.day ? m.day.layers : null;
    S.tall = p ? { night: p.night.layers, day: p.day ? p.day.layers : null } : null; DP.tall = false;
    S.savedId = installed ? m.id : null;
    S.idAuto = false; S.sel = -1; S.variant = 'night';
    undoStack.length = 0; redoStack.length = 0; lastSaved = snapshot(); setDirty(false);
    refresh();
  } catch (e) { dialog(el('p', { text: e.message }), [['OK', null, 'primary']]); }
  finally { busy(false); }
}
$('#file-pack').addEventListener('change', async (e) => {
  const f = e.target.files[0]; e.target.value = '';
  if (f) confirmThen(T('confirm_new'), async () => openBytes(new Uint8Array(await f.arrayBuffer())));
});
function pickInstalled() {
  let list = [];
  try { list = JSON.parse(APP.listPacks()); } catch (e) { /* none */ }
  const box = el('div', { class: 'pick' }, list.map((p) => el('button', { text: p.name, onclick: () => { $('#dialog').hidden = true; confirmThen(T('confirm_new'), () => openBytes(unb64(APP.readPack(p.id)), true)); } })));
  dialog(box, [['✕', null]]);
}

async function newPack() {
  S.images.clear();
  S.meta = { id: slug(T('untitled')), name: T('untitled'), author: '', version: 1 };
  S.savedId = null; S.idAuto = true; S.day = null; S.tall = null; DP.tall = false; S.variant = 'night'; S.sel = -1;
  const bg = await defaultBackground();
  S.night = [{ type: 'image', src: bg, x: 0, y: 0, w: DP.W, h: DP.H }, PRESETS.arc(), PRESETS.speed(),
    { type: 'text', text: 'KM/H', x: 400, y: 236, size: 14, font: 'archivo-extrabold', align: 'center', spacing: 0.3, color: '#aebaa9' }];
  undoStack.length = 0; redoStack.length = 0; lastSaved = snapshot(); setDirty(false);
  refresh();
}

// ── start ───────────────────────────────────────────────────────────────────────────────────────

function translate() {
  document.documentElement.lang = LANG;
  document.title = 'RideScreen · ' + T('title');
  document.querySelectorAll('[data-t]').forEach((e) => (e.textContent = T(e.dataset.t)));
  document.querySelectorAll('[data-title]').forEach((e) => (e.title = T(e.dataset.title)));
  document.querySelector('#variant [data-v=night]').textContent = T('night');
  document.querySelector('#variant [data-v=day]').textContent = T('day');
  document.querySelectorAll('#shape button').forEach((b) => { b.title = T('shape_' + b.dataset.s); b.setAttribute('aria-label', b.title); });
  $('#btn-save').textContent = APP ? T('save_app') : T('download');
}
$('#btn-help').addEventListener('click', () => dialog(el('div', {}, el('h3', { text: T('help_title') }),
  el('ul', { class: 'help' }, ['help_tap', 'help_drag', 'help_bg', 'help_pinch', 'help_snap', 'help_precise', 'help_keys'].map((k) => el('li', { text: T(k) })))),
  [['OK', null, 'primary']]));
document.addEventListener('keydown', (e) => {
  if (/^(INPUT|SELECT|TEXTAREA)$/.test(document.activeElement?.tagName) || !$('#dialog').hidden) return;
  const L = editable(), mod = e.ctrlKey || e.metaKey;
  if (mod && e.key.toLowerCase() === 'z') { e.preventDefault(); $(e.shiftKey ? '#btn-redo' : '#btn-undo').click(); return; }
  if (mod && e.key.toLowerCase() === 'y') { e.preventDefault(); $('#btn-redo').click(); return; }
  if (!L || S.sel < 0) return;
  const step = e.shiftKey ? 10 : 1;
  const arrows = { ArrowLeft: [-step, 0], ArrowRight: [step, 0], ArrowUp: [0, -step], ArrowDown: [0, step] };
  if (arrows[e.key]) { e.preventDefault(); L[S.sel] = keepInside(moved(L[S.sel], ...arrows[e.key])); commit(); }
  else if (e.key === 'Delete' || e.key === 'Backspace') { e.preventDefault(); L.splice(S.sel, 1); S.sel = -1; commit(); }
  else if (mod && e.key.toLowerCase() === 'd') { e.preventDefault(); L.splice(S.sel + 1, 0, moved(L[S.sel], 12, 12)); S.sel++; commit(); }
  else if (e.key === 'Escape') { S.sel = -1; refresh(); }
});
// With the keyboard up (the Android app makes the page shorter) little room is left: the save button goes away and the field
// being written in is brought into view, clear of the preview pinned above it. See .typing in editor.css.
const tallest = {};
function fitKeyboard() {
  const w = innerWidth, h = innerHeight, f = document.activeElement;
  tallest[w] = Math.max(tallest[w] || 0, h);
  const writing = !!f && f.matches('textarea, input:not([type=checkbox]):not([type=range]):not([type=color]):not([type=file])');
  const up = writing && (h < tallest[w] - 120 || h < 260);
  document.body.classList.toggle('typing', up);
  if (up && f.closest('.panel')) f.scrollIntoView({ block: 'end' });
}
for (const n of ['resize', 'focusin', 'focusout']) window.addEventListener(n, () => setTimeout(fitKeyboard, 0));
fitKeyboard();

window.addEventListener('beforeunload', (e) => { if (S.dirty && !APP) { e.preventDefault(); e.returnValue = ''; } });
document.addEventListener('visibilitychange', () => { if (document.hidden) Draft.flush(); });
window.addEventListener('pagehide', () => Draft.flush());
/** Called by the app when the rider presses Back: true = may close now. */
window.editorCanLeave = () => !S.dirty;
/** Called by the app when the rider leaves without saving: the draft goes too. The promise ends when it is gone. */
window.editorDiscard = () => Draft.clear();
if (APP) { $('#btn-back').hidden = false; $('#btn-back').addEventListener('click', () => confirmThen(T('confirm_leave'), async () => {
  setDirty(false);
  await Promise.race([Draft.clear(), new Promise((ok) => setTimeout(ok, 700))]);   // storage that does not answer must not keep the page open
  APP.close();
})); }

(async () => {
  translate();
  busy(true);
  try { await Promise.all(Object.values(DP.FONTS).map((f) => document.fonts.load(`20px "${f}"`))); } catch (e) { /* drawn with a fallback */ }
  busy(false);
  const query = new URLSearchParams(location.search), want = query.get('pack');
  // Read before opening anything: the first change made afterwards replaces it.
  const d = await Draft.load();
  // resume=1: the system closed the page while there were changes and the app has opened it again. Back to them without
  // asking; the first setDirty the app gets says whether they were recovered (true) or not (false).
  if (d && d.json && query.get('resume') === '1') { try { await restoreDraft(d); return; } catch (e) { /* start as usual */ } }
  if (APP && want) { try { const b = APP.readPack(want); if (b) await openBytes(unb64(b), true); } catch (e) { /* start blank */ } }
  if (S.savedId == null) await newPack();   // nothing asked for, or it could not be opened
  if (d && d.json) {
    const name = (() => { try { return JSON.parse(d.json).meta.name; } catch (e) { return ''; } })();
    dialog(el('p', { text: T('draft_found').replace('%s', name) }), [[T('draft_discard'), () => Draft.clear()], [T('draft_restore'), () => restoreDraft(d), 'primary']]);
  }
})();
