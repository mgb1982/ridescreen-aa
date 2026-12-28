// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen dash pack editor · the .rsdash format in JavaScript: zip in/out and the same checks as DashPack.kt.
// The app's reader (DashPack.kt) is the authority; these checks are there so the editor says what is wrong first.
'use strict';

const DP = {
  FORMAT: 1, FORMAT_MAX: 3,
  /** The space of the version being edited: 800×416, or 400×508 for the one of portrait dashes ("portrait"). */
  tall: false, WIDE: [800, 416], TALL: [400, 508],
  get W() { return (this.tall ? this.TALL : this.WIDE)[0]; },
  get H() { return (this.tall ? this.TALL : this.WIDE)[1]; },
  /** On a portrait dash the app's own notices come out here. */
  TALL_TOP: 26,
  /** What a background has to cover so that no portrait dash we know shows its end. */
  TALL_BLEED: { w: 428, h: 658 },
  SAFE_BOTTOM: 326, SAFE_RIGHT_X: 676, SAFE_RIGHT_BOTTOM: 284,
  MAX_ZIP: 16 * 1024 * 1024, MAX_UNZIPPED: 32 * 1024 * 1024, MAX_JSON: 512 * 1024, MAX_IMAGE_BYTES: 6 * 1024 * 1024, MAX_SIDE: 2048,
  MAX_ENTRIES: 128, MAX_LAYERS: 200, MAX_LAMPS: 64, MAX_TEXT: 40,
  ID: /^[a-z0-9][a-z0-9-]{0,39}$/,
  IMAGE_NAME: /^[a-z0-9_-]{1,48}(\/[a-z0-9_-]{1,48})?\.(png|webp|jpg|jpeg)$/,
  BINDS: ['speed', 'rpm', 'coolant', 'throttle', 'volt', 'load', 'intake', 'baro', 'absolute_load', 'relative_throttle',
    'clock', 'trip_km', 'avg_kmh', 'max_kmh', 'phone_battery', 'altitude', 'heading', 'outside', 'next_turn_m',
    'group_count', 'group_last_km', 'group_first_km', 'group_stop_km',
    'tyre_front_bar', 'tyre_rear_bar', 'tyre_front_c', 'tyre_rear_c', 'odo_km', 'bike_trip_km', 'fuel_pct', 'range_km',
    'service_km', 'engine_min', 'engine_hours', 'live_l100', 'ride_l100', 'avg_l100', 'wheel_a', 'wheel_b',
    'bike_coolant_c', 'bike_engine_c', 'bike_module_c', 'bike_volt', 'bike_map_kpa'],
  /** What the bike says of itself through the OBD adapter: what makes a design format 3 (Android 3.2). */
  BIKE_BINDS: ['tyre_front_bar', 'tyre_rear_bar', 'tyre_front_c', 'tyre_rear_c', 'odo_km', 'bike_trip_km', 'fuel_pct', 'range_km',
    'service_km', 'engine_min', 'engine_hours', 'live_l100', 'ride_l100', 'avg_l100', 'wheel_a', 'wheel_b',
    'bike_coolant_c', 'bike_engine_c', 'bike_module_c', 'bike_volt', 'bike_map_kpa'],
  /** Readings of a group ride: with the "group_list" layer, what makes a design format 2. */
  GROUP_BINDS: ['group_count', 'group_last_km', 'group_first_km', 'group_stop_km'],
  FONTS: {
    'archivo-black': 'archivo_black', 'archivo-extrabold': 'archivo_extrabold', 'archivo-semibold': 'archivo_semibold',
    'archivo-medium': 'archivo_medium', 'archivo-regular': 'archivo_regular', 'barlow-bold': 'barlow_condensed_bold',
    'barlow-bold-italic': 'barlow_condensed_bold_italic', 'barlow-semibold-italic': 'barlow_condensed_semibold_italic',
    'barlow-medium': 'barlow_condensed_medium',
    // New in 3.1 (same ids as the iPhone app); variable fonts get their weight from the face rules in editor.css.
    'dseg7-classic-bold': 'dseg7_classic_bold',
    'dseg7-classic-bold-italic': 'dseg7_classic_bold_italic',
    'dseg14-classic-bold': 'dseg14_classic_bold',
    'doto-black': 'doto_black',
    'vt323': 'vt323',
    'press-start-2p': 'press_start_2p',
    'share-tech-mono': 'share_tech_mono',
    'caveat-bold': 'caveat_bold',
    'cabin-sketch-bold': 'cabin_sketch_bold',
    'permanent-marker': 'permanent_marker',
    'pacifico': 'pacifico',
    'bebas-neue': 'bebas_neue',
    'oswald-bold': 'oswald_bold',
    'big-shoulders-stencil-black': 'big_shoulders_stencil_black',
    'orbitron-black': 'orbitron_black',
    'russo-one': 'russo_one',
    'bangers': 'bangers',
    'playfair-display-black': 'playfair_display_black',
    'abril-fatface': 'abril_fatface',
    'cinzel-bold': 'cinzel_bold',
    'eb-garamond-bold': 'eb_garamond_bold',
    'courier-prime-bold': 'courier_prime_bold',
    'special-elite': 'special_elite',
    'limelight': 'limelight',
    'rye': 'rye',
    'unifrakturmaguntia': 'unifrakturmaguntia',
  },
  TYPES: ['image', 'text', 'arc', 'bar', 'needle', 'lamps', 'ticks', 'screen', 'group_list'],
  MIN_SCREEN: 60,
  MIN_GROUP_W: 160, MIN_GROUP_ROW: 24, MAX_GROUP_ROWS: 8, GROUP_GAP: 4,
  SCALES: ['speed', 'rpm'],
};

// ── zip ───────────────────────────────────────────────────────────────────────────────────────────

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xEDB88320 ^ (c >>> 1) : c >>> 1; t[n] = c >>> 0; }
  return t;
})();
function crc32(bytes) {
  let c = 0xFFFFFFFF;
  for (let i = 0; i < bytes.length; i++) c = CRC_TABLE[(c ^ bytes[i]) & 0xFF] ^ (c >>> 8);
  return (c ^ 0xFFFFFFFF) >>> 0;
}

/** [max]: bytes it may take once unpacked; counted while reading, as the size written in the file can lie. */
async function inflateRaw(bytes, max) {
  const reader = new Blob([bytes]).stream().pipeThrough(new DecompressionStream('deflate-raw')).getReader();
  const parts = [];
  let total = 0;
  for (;;) {
    const { done, value } = await reader.read();
    if (done) break;
    total += value.length;
    if (total > max) { reader.cancel().catch(() => {}); throw new Error(T('err_big_file')); }
    parts.push(value);
  }
  const out = new Uint8Array(total);
  let at = 0;
  for (const x of parts) { out.set(x, at); at += x.length; }
  return out;
}
async function deflateRaw(bytes) {
  const cs = new CompressionStream('deflate-raw');
  const out = new Response(new Blob([bytes]).stream().pipeThrough(cs));
  return new Uint8Array(await out.arrayBuffer());
}

/** {name: Uint8Array} from a zip (stored or deflated entries; no zip64, no encryption). */
async function readZip(buf) {
  const b = new Uint8Array(buf), v = new DataView(buf);
  if (b.length > DP.MAX_ZIP) throw new Error(T('err_big_file'));
  let eocd = -1;
  for (let i = b.length - 22; i >= Math.max(0, b.length - 65557); i--) if (v.getUint32(i, true) === 0x06054b50) { eocd = i; break; }
  if (eocd < 0) throw new Error(T('err_not_zip'));
  const count = v.getUint16(eocd + 10, true);
  let p = v.getUint32(eocd + 16, true);
  if (count > DP.MAX_ENTRIES + 8) throw new Error(T('err_too_many'));
  const files = Object.create(null);
  let left = DP.MAX_UNZIPPED;
  const dec = new TextDecoder();
  for (let i = 0; i < count; i++) {
    if (v.getUint32(p, true) !== 0x02014b50) throw new Error(T('err_not_zip'));
    const method = v.getUint16(p + 10, true), csize = v.getUint32(p + 20, true);
    const nlen = v.getUint16(p + 28, true), elen = v.getUint16(p + 30, true), clen = v.getUint16(p + 32, true);
    const off = v.getUint32(p + 42, true);
    const name = dec.decode(b.subarray(p + 46, p + 46 + nlen));
    p += 46 + nlen + elen + clen;
    if (name.endsWith('/') || name.startsWith('__MACOSX/') || name.endsWith('.DS_Store')) continue;
    const ln = v.getUint16(off + 26, true), le = v.getUint16(off + 28, true);
    const data = b.subarray(off + 30 + ln + le, off + 30 + ln + le + csize);
    if (files[name] || (method !== 0 && method !== 8)) throw new Error(T('err_not_zip'));
    const out = method === 0 ? data.slice() : await inflateRaw(data, left);
    left -= out.length;
    if (left < 0) throw new Error(T('err_big_file'));
    files[name] = out;
  }
  return files;
}

/** A zip from [{name, data: Uint8Array}]; text is deflated, pictures (already compressed) are stored. */
async function writeZip(entries) {
  const enc = new TextEncoder();
  const parts = [], central = [];
  let offset = 0;
  for (const e of entries) {
    const nameB = enc.encode(e.name);
    const crc = crc32(e.data);
    const deflate = /\.json$/.test(e.name);
    const body = deflate ? await deflateRaw(e.data) : e.data;
    const lh = new DataView(new ArrayBuffer(30));
    lh.setUint32(0, 0x04034b50, true); lh.setUint16(4, 20, true); lh.setUint16(6, 0x0800, true);
    lh.setUint16(8, deflate ? 8 : 0, true); lh.setUint32(14, crc, true);
    lh.setUint32(18, body.length, true); lh.setUint32(22, e.data.length, true); lh.setUint16(26, nameB.length, true);
    parts.push(new Uint8Array(lh.buffer), nameB, body);
    const ch = new DataView(new ArrayBuffer(46));
    ch.setUint32(0, 0x02014b50, true); ch.setUint16(4, 20, true); ch.setUint16(6, 20, true); ch.setUint16(8, 0x0800, true);
    ch.setUint16(10, deflate ? 8 : 0, true); ch.setUint32(16, crc, true); ch.setUint32(20, body.length, true);
    ch.setUint32(24, e.data.length, true); ch.setUint16(28, nameB.length, true); ch.setUint32(42, offset, true);
    central.push(new Uint8Array(ch.buffer), nameB);
    offset += 30 + nameB.length + body.length;
  }
  const csize = central.reduce((n, a) => n + a.length, 0);
  const end = new DataView(new ArrayBuffer(22));
  end.setUint32(0, 0x06054b50, true); end.setUint16(8, entries.length, true); end.setUint16(10, entries.length, true);
  end.setUint32(12, csize, true); end.setUint32(16, offset, true);
  const all = [...parts, ...central, new Uint8Array(end.buffer)];
  const out = new Uint8Array(all.reduce((n, a) => n + a.length, 0));
  let q = 0; for (const a of all) { out.set(a, q); q += a.length; }
  return out;
}

// ── checks (same rules as DashPack.kt) ───────────────────────────────────────────────────────────

const COLOUR = /^#([0-9a-fA-F]{6}|[0-9a-fA-F]{8})$/;

const usesBike = (l) => DP.BIKE_BINDS.includes(l.bind);
const usesGroup = (l) => l.type === 'group_list' || DP.GROUP_BINDS.includes(l.bind);
/** The fonts every version has; a design with any other one is refused by apps older than AA 3.1 / iPhone 1.5. */
const FIRST_FONTS = ['archivo-black', 'archivo-extrabold', 'archivo-semibold', 'archivo-medium', 'archivo-regular',
  'barlow-bold', 'barlow-bold-italic', 'barlow-semibold-italic', 'barlow-medium'];
/** The text that says which version these layers need ('need_bike', 'need_fonts', 'need_group'), or null when any will do. */
const needText = (...variants) => {
  const L = variants.flatMap((v) => v || []);
  if (L.some(usesBike)) return 'need_bike';
  if (L.some((l) => [l.font, l.numFont].some((f) => f && !FIRST_FONTS.includes(f)))) return 'need_fonts';
  return L.some(usesGroup) ? 'need_group' : null;
};
/** The oldest format that can hold these layers, so a design without the group still opens in older apps. */
const formatFor = (...variants) => {
  const any = (f) => variants.some((L) => (L || []).some(f));
  return any(usesBike) ? 3 : any(usesGroup) ? 2 : 1;
};
/** Height of a row of a group list. */
const groupRowH = (l) => (l.h - (l.gap ?? DP.GROUP_GAP) * (l.rows - 1)) / l.rows;
/** The same in 32-bit floats. Android checks it like this and iPhone apps up to 1.4 in 64 bits: a design must pass both. */
const groupRowH32 = (l) => { const f = Math.fround; return f(f(f(l.h) - f(f(l.gap ?? DP.GROUP_GAP) * (l.rows - 1))) / l.rows); };
/** Every picture a layer names (what has to be saved with it). */
const layerPictures = (l) => [l.src, ...(l.items || []).flatMap((it) => [it.on, it.off]),
  ...(l.type === 'group_list' ? [l.row, l.rowEmpty, l.empty].map((o) => o && o.src) : [])].filter(Boolean);

/** Errors (the app would refuse the pack) and warnings (it works, but…) for a manifest and its picture names. */
function checkPack(m, pictureNames) {
  const err = [], warn = [];
  const has = (o, k) => o && Object.prototype.hasOwnProperty.call(o, k);
  if (!(m.format >= DP.FORMAT && m.format <= DP.FORMAT_MAX)) err.push('format');
  if (!DP.ID.test(m.id || '')) err.push(T('err_id'));
  if (!m.name || !m.name.trim() || m.name.length > DP.MAX_TEXT) err.push(T('err_name'));
  if (m.available) {
    const md = /^(\d{2})-(\d{2})$/;
    if (!md.test(m.available.from || '') || !md.test(m.available.until || '')) err.push(T('err_dates'));
  }
  if (!m.night || !Array.isArray(m.night.layers)) err.push(T('err_no_night'));
  const used = new Set();
  if (m.portrait && (!m.portrait.night || !Array.isArray(m.portrait.night.layers))) err.push(`${T('shape_tall')}: ${T('err_no_night')}`);
  const versions = [['night', m.night], ['day', m.day], ['night', m.portrait && m.portrait.night, true], ['day', m.portrait && m.portrait.day, true]];
  for (const [variant, v, tall] of versions) {
    if (!v) continue;
    const label = tall ? `${T('shape_tall')} · ${T(variant)}` : T(variant);
    const L = v.layers || [];
    if (!L.length) err.push(`${label}: ${T('err_no_layers')}`);
    if (L.length > DP.MAX_LAYERS) err.push(`${label}: > ${DP.MAX_LAYERS}`);
    if (L.filter((l) => l.type === 'screen').length > 1) err.push(`${label}: ${T('err_one_screen')}`);
    if (L.filter((l) => l.type === 'group_list').length > 1) err.push(`${label}: ${T('err_one_group')}`);
    L.forEach((l, i) => {
      const where = `${label} · ${i + 1} (${T('type_' + l.type) || l.type})`;
      const bad = (what) => err.push(`${where}: ${what}`);
      if (!DP.TYPES.includes(l.type)) return bad(T('err_type'));
      if (m.format < 2 && usesGroup(l)) bad('format 2');
      if (m.format < 3 && usesBike(l)) bad('format 3');
      if (tall && l.type === 'group_list') bad(T('err_type'));
      const num = (k, req = true) => { if (!has(l, k)) { if (req) bad(`"${k}"`); return; } if (typeof l[k] !== 'number' || !isFinite(l[k]) || Math.abs(l[k]) > 1e5) bad(`"${k}"`); };
      const posn = (k) => { num(k); if (has(l, k) && !(l[k] > 0)) bad(`"${k}" > 0`); };
      const col = (c, k) => { if (!COLOUR.test(c || '')) bad(`${T('err_colour')} ${k}`); };
      const img = (n) => { if (!DP.IMAGE_NAME.test(n || '')) bad(T('err_picture')); else { used.add(n); if (!pictureNames.has(n)) bad(`${T('err_missing_picture')} ${n}`); } };
      const bind = () => { if (!DP.BINDS.includes(l.bind)) bad(T('err_bind')); };
      const glow = (g) => { if (g) { col(g.color, 'glow'); if (!(g.radius > 0)) bad('glow radius'); } };
      if (has(l, 'scale') && !DP.SCALES.includes(l.scale)) bad('scale');
      const maxOk = () => { if (!has(l, 'scale')) num('max'); else num('max', false); };
      switch (l.type) {
        case 'image': img(l.src); num('x'); num('y'); posn('w'); posn('h'); break;
        case 'text':
          if (has(l, 'bind')) bind(); else if (!l.text) bad(T('err_text'));
          if ((l.text || '').length > DP.MAX_TEXT) bad(T('err_text_long'));
          if (!DP.FONTS[l.font || 'archivo-black']) bad(T('err_font'));
          if (!l.color && !l.gradient && !l.stroke) bad(T('err_text_paint'));
          if (l.color) col(l.color, 'color');
          (l.gradient || []).forEach((c) => col(c, 'gradient'));
          if (l.stops && (!l.gradient || l.stops.length !== l.gradient.length)) bad('stops');
          if (l.stroke) { col(l.stroke.color, 'stroke'); if (!(l.stroke.width > 0)) bad('stroke width'); }
          glow(l.glow); num('x'); num('y'); posn('size'); break;
        case 'arc':
          bind(); num('cx'); num('cy'); posn('r'); posn('width'); num('start'); num('sweep'); maxOk();
          if (!l.sweep || Math.abs(l.sweep) > 360) bad('sweep');
          if (l.colors) l.colors.forEach((c) => col(c, 'colors')); else col(l.color, 'color');
          if (l.track) col(l.track, 'track'); glow(l.glow);
          if (l.core) col(l.core.color, 'core'); if (l.dot) { col(l.dot.color, 'dot'); glow(l.dot.glow); } break;
        case 'bar':
          bind(); num('x'); num('y'); posn('w'); posn('h'); maxOk();
          if (l.src) img(l.src); else if (l.color) col(l.color, 'color'); else bad(T('err_bar_paint'));
          if (l.track) col(l.track, 'track'); glow(l.glow); break;
        case 'needle':
          bind(); num('cx'); num('cy'); num('start'); num('sweep'); maxOk();
          if (l.src) { img(l.src); posn('w'); posn('h'); } else { posn('length'); posn('width'); col(l.color, 'color'); }
          glow(l.glow); break;
        case 'lamps':
          bind(); maxOk();
          if (!Array.isArray(l.items) || !l.items.length || l.items.length > DP.MAX_LAMPS) bad(`1–${DP.MAX_LAMPS}`);
          (l.items || []).forEach((it) => { img(it.on); if (it.off) img(it.off); });
          break;
        case 'screen':
          num('x'); num('y'); posn('w'); posn('h');
          if (l.w < DP.MIN_SCREEN || l.h < DP.MIN_SCREEN) bad(`≥ ${DP.MIN_SCREEN}`);
          if (has(l, 'fit') && !['contain', 'cover'].includes(l.fit)) bad('fit');
          if (has(l, 'color')) col(l.color, 'color');
          break;
        case 'group_list':
          num('x'); num('y'); posn('w'); posn('h'); num('gap', false);
          if (!Number.isInteger(l.rows) || l.rows < 1 || l.rows > DP.MAX_GROUP_ROWS) bad(`${T('f_rows')}: 1–${DP.MAX_GROUP_ROWS}`);
          else if (Math.min(groupRowH(l), groupRowH32(l)) < DP.MIN_GROUP_ROW) bad(T('err_group_row'));
          if (l.gap < 0) bad('"gap" ≥ 0');
          if (l.w < DP.MIN_GROUP_W) bad(`"w" ≥ ${DP.MIN_GROUP_W}`);
          for (const k of ['font', 'numFont']) if (has(l, k) && !DP.FONTS[l[k]]) bad(T('err_font'));
          for (const k of ['color', 'numColor', 'aheadColor', 'behindColor', 'dim']) if (has(l, k)) col(l[k], k);
          for (const k of ['row', 'rowEmpty', 'empty']) if (l[k]) img(l[k].src);
          break;
        case 'ticks':
          if (!DP.SCALES.includes(l.scale)) bad('scale');
          num('cx'); num('cy'); posn('r'); num('start'); num('sweep'); posn('size'); col(l.color, 'color');
          if (!DP.FONTS[l.font || 'archivo-extrabold']) bad(T('err_font'));
          if (l.tick) col(l.tick.color, 'tick'); if (l.minor) col(l.minor.color, 'minor'); glow(l.glow);
          break;
      }
      // Readable things under the dash's own strip.
      const box = layerBox(l);
      if (tall) { if (box && l.type !== 'image' && l.type !== 'screen' && box.y < DP.TALL_TOP - 2) warn.push(`${where}: ${T('warn_top')}`); }
      else if (box && l.type !== 'image' && (box.y + box.h > DP.SAFE_BOTTOM + 2 ||
          (box.x + box.w > DP.SAFE_RIGHT_X && box.y + box.h > DP.SAFE_RIGHT_BOTTOM + 2))) {
        warn.push(`${where}: ${T('warn_hidden')}`);
      }
    });
  }
  return { errors: err, warnings: warn, used };
}

/** Rough bounds of a layer in pack units (for selection, dragging and the hidden-strip warning). */
function layerBox(l, measure) {
  switch (l.type) {
    case 'image': case 'bar': case 'screen': case 'group_list': return { x: l.x, y: l.y, w: l.w, h: l.h };
    case 'text': {
      const w = measure ? measure(l) : (l.size || 20) * 0.6 * ((l.text || '888').length + (l.unit || '').length * 0.5);
      const x = l.align === 'center' ? l.x - w / 2 : l.align === 'right' ? l.x - w : l.x;
      return { x, y: l.y - l.size * 0.78, w, h: l.size * 0.92 };
    }
    case 'ticks': { const r = l.r + (l.size || 10); return { x: l.cx - r, y: l.cy - r, w: 2 * r, h: 2 * r }; }
    case 'arc': return { x: l.cx - l.r - l.width / 2, y: l.cy - l.r - l.width / 2, w: 2 * l.r + l.width, h: 2 * l.r + l.width };
    case 'needle': { const r = l.src ? Math.max(l.w, l.h) : Math.max(l.length, l.tail || 0); return { x: l.cx - r, y: l.cy - r, w: 2 * r, h: 2 * r }; }
    case 'lamps': {
      if (!l.items || !l.items.length) return null;
      const xs = l.items.map((i) => i.x), ys = l.items.map((i) => i.y);
      const x2 = l.items.map((i) => i.x + i.w), y2 = l.items.map((i) => i.y + i.h);
      return { x: Math.min(...xs), y: Math.min(...ys), w: Math.max(...x2) - Math.min(...xs), h: Math.max(...y2) - Math.min(...ys) };
    }
  }
  return null;
}
