// SPDX-License-Identifier: AGPL-3.0-or-later
// RideScreen dash pack editor · the JavaScript twin of DashPackRenderer.kt. Same order, same maths, so what the
// editor shows is what the bike shows. Any change here goes to the Kotlin renderer too (and the reverse).
'use strict';

const PR = (() => {
  const rad = (d) => (d * Math.PI) / 180;
  /** Android's BlurMaskFilter radius → a CSS blur standard deviation (Skia's ConvertRadiusToSigma). */
  const sigma = (r) => r * 0.57735 + 0.5;

  /** '#RRGGBB' / '#AARRGGBB' → 'rgba()', with an extra alpha factor. */
  function css(c, alpha = 1) {
    if (!c) return 'transparent';
    const h = c.slice(1);
    let a = 1, rgb = h;
    if (h.length === 8) { a = parseInt(h.slice(0, 2), 16) / 255; rgb = h.slice(2); }
    const n = parseInt(rgb, 16);
    return `rgba(${(n >> 16) & 255},${(n >> 8) & 255},${n & 255},${(a * alpha).toFixed(4)})`;
  }

  function fraction(v, min, max) {
    if (v == null || Number.isNaN(v) || max === min) return null;
    return Math.min(1, Math.max(0, (v - min) / (max - min)));
  }
  const litCount = (f, n) => (f == null ? 0 : Math.min(n, Math.max(0, Math.floor(f * n + 1e-4))));
  const stepped = (f, steps) => (steps > 0 ? Math.floor(f * steps) / steps : f);

  function format(bind, v, decimals, div, missing) {
    if (v == null || Number.isNaN(v)) return missing;
    if (bind === 'clock') {
      const m = Math.min(1439, Math.max(0, Math.floor(v)));
      return String(Math.floor(m / 60)).padStart(2, '0') + ':' + String(m % 60).padStart(2, '0');
    }
    return (v / div).toFixed(Math.min(3, Math.max(0, decimals)));
  }

  /** The bike's full scale used for gauges that follow it (the editor's Test tab sets it). */
  const scale = { speed: 240, rpm: 14000 };
  const top = (l) => (l.scale ? scale[l.scale] : l.max);
  function labelStep(t) { return [1, 2, 5, 10, 20, 40, 50, 100, 200, 500, 1000].find((s) => t / s <= 7) ?? t / 7; }

  function fontCss(name, size) { return `${size}px "${(DP.FONTS[name] || 'archivo_black')}", "archivo_extrabold"`; }

  // ── layers ──────────────────────────────────────────────────────────────────────────────────────

  function image(c, l, img) {
    if (!img) return;
    c.save(); c.globalAlpha = l.alpha ?? 1;
    c.drawImage(img, l.x, l.y, l.w, l.h);
    c.restore();
  }

  function text(c, l, data) {
    const v = l.bind ? data[l.bind] : null;
    const main = l.bind ? format(l.bind, v, l.decimals || 0, l.div || 1, l.missing ?? '—') : (l.text || '');
    const unit = l.bind && v != null ? (l.unit || '') : '';
    if (!main) return;
    const skew = l.skew || 0, spacing = l.spacing || 0, alpha = l.alpha ?? 1;
    let size = l.size, uSize = l.unitSize || l.size;
    const setup = (s) => { c.font = fontCss(l.font || 'archivo-black', s); c.letterSpacing = `${spacing * s}px`; };
    setup(size); let wMain = c.measureText(main).width;
    setup(uSize); let wUnit = unit ? c.measureText(unit).width : 0;
    if (l.maxWidth && wMain + wUnit > l.maxWidth) {
      const k = l.maxWidth / (wMain + wUnit); size *= k; uSize *= k; wMain *= k; wUnit *= k;
    }
    const total = wMain + wUnit;
    const x0 = l.align === 'center' ? l.x - total / 2 : l.align === 'right' ? l.x - total : l.x;
    const run = (prep) => {
      for (const [s, str, dx] of [[size, main, 0], [uSize, unit, wMain]]) {
        if (!str) continue;
        c.save();
        c.translate(x0 + dx, l.y); c.transform(1, 0, skew, 1, 0, 0);   // Android's textSkewX: x += skew·y
        setup(s); prep(s);
        if (c._stroke) c.strokeText(str, 0, 0); else c.fillText(str, 0, 0);
        c._stroke = false;
        c.restore();
      }
    };
    const hasFill = !!(l.color || l.gradient);
    if (l.glow) run(() => {
      c.filter = `blur(${sigma(l.glow.radius)}px)`;
      if (!hasFill && l.stroke) { c._stroke = true; c.lineWidth = l.stroke.width + 2; c.lineJoin = 'round'; c.strokeStyle = css(l.glow.color, alpha); }
      else c.fillStyle = css(l.glow.color, alpha);
    });
    if (hasFill) run((s) => {
      const g = l.gradient;
      if (g && g.length > 1) {
        const gr = c.createLinearGradient(0, -s * 0.74, 0, 0);
        g.forEach((col, i) => gr.addColorStop(l.stops ? l.stops[i] : i / (g.length - 1), css(col, alpha)));
        c.fillStyle = gr;
      } else c.fillStyle = css(g ? g[0] : l.color, alpha);
    });
    if (l.stroke) run(() => { c._stroke = true; c.lineWidth = l.stroke.width; c.lineJoin = 'round'; c.strokeStyle = css(l.stroke.color, alpha); });
  }

  function arcPath(c, l, sweep) {
    c.beginPath();
    c.arc(l.cx, l.cy, l.r, rad(l.start), rad(l.start + sweep), sweep < 0);
  }

  function arc(c, l, data, still) {
    const cap = l.cap === 'butt' ? 'butt' : 'round';
    if (still) {
      if (l.track) { arcPath(c, l, l.sweep); c.lineWidth = l.width; c.lineCap = cap; c.strokeStyle = css(l.track); c.stroke(); }
      return;
    }
    const f = fraction(data[l.bind], l.min || 0, top(l));
    if (f == null || f <= 0) return;
    const sw = l.sweep * f;
    if (l.glow) {
      c.save(); c.filter = `blur(${sigma(l.glow.radius)}px)`;
      arcPath(c, l, sw); c.lineWidth = l.width + l.glow.radius * 0.8; c.lineCap = cap; c.strokeStyle = css(l.glow.color); c.stroke();
      c.restore();
    }
    arcPath(c, l, sw); c.lineWidth = l.width; c.lineCap = cap;
    const cols = l.colors || [l.color];
    if (cols.length === 1) c.strokeStyle = css(cols[0]);
    else {
      const span = Math.min(1, Math.max(0.01, Math.abs(l.sweep) / 360));
      const list = l.sweep >= 0 ? cols : [...cols].reverse();
      const from = l.sweep >= 0 ? l.start : l.start + l.sweep;
      const g = c.createConicGradient(rad(from), l.cx, l.cy);
      list.forEach((col, i) => g.addColorStop((span * i) / (list.length - 1), css(col)));
      if (span < 1) g.addColorStop(1, css(list[list.length - 1]));
      c.strokeStyle = g;
    }
    c.stroke();
    if (l.core) { arcPath(c, l, sw); c.lineWidth = l.core.width; c.lineCap = cap; c.strokeStyle = css(l.core.color); c.stroke(); }
    if (l.dot) {
      const a = rad(l.start + sw), x = l.cx + l.r * Math.cos(a), y = l.cy + l.r * Math.sin(a);
      if (l.dot.glow) {
        c.save(); c.filter = `blur(${sigma(l.dot.glow.radius)}px)`; c.fillStyle = css(l.dot.glow.color);
        c.beginPath(); c.arc(x, y, l.dot.r + l.dot.glow.radius * 0.5, 0, 2 * Math.PI); c.fill(); c.restore();
      }
      c.fillStyle = css(l.dot.color); c.beginPath(); c.arc(x, y, l.dot.r, 0, 2 * Math.PI); c.fill();
    }
  }

  function roundRect(c, x, y, w, h, r) { c.beginPath(); c.roundRect(x, y, w, h, Math.min(r || 0, w / 2, h / 2)); }

  function bar(c, l, data, still, img) {
    if (still) { if (l.track) { c.fillStyle = css(l.track); roundRect(c, l.x, l.y, l.w, l.h, l.radius); c.fill(); } return; }
    const f0 = fraction(data[l.bind], l.min || 0, top(l));
    if (f0 == null) return;
    const f = stepped(f0, l.steps || 0);
    if (f <= 0) return;
    const r = l.dir === 'up' ? [l.x, l.y + l.h * (1 - f), l.w, l.h * f] : [l.x, l.y, l.w * f, l.h];
    if (l.src) {
      if (!img) return;
      c.save(); c.beginPath(); c.rect(...r); c.clip(); c.drawImage(img, l.x, l.y, l.w, l.h); c.restore();
      return;
    }
    if (l.glow) {
      c.save(); c.filter = `blur(${sigma(l.glow.radius)}px)`; c.fillStyle = css(l.glow.color);
      roundRect(c, ...r, l.radius); c.fill(); c.restore();
    }
    c.fillStyle = css(l.color); roundRect(c, ...r, l.radius); c.fill();
  }

  function needle(c, l, data, img) {
    const f = fraction(data[l.bind], l.min || 0, top(l));
    if (f == null) return;
    const deg = l.start + l.sweep * f;
    if (l.src) {
      if (!img) return;
      c.save(); c.translate(l.cx, l.cy); c.rotate(rad(deg));
      c.drawImage(img, -(l.pivotX || 0), -(l.pivotY || 0), l.w, l.h); c.restore();
      return;
    }
    const a = rad(deg), ca = Math.cos(a), sa = Math.sin(a), tail = l.tail || 0;
    const line = () => { c.beginPath(); c.moveTo(l.cx - tail * ca, l.cy - tail * sa); c.lineTo(l.cx + l.length * ca, l.cy + l.length * sa); };
    c.lineCap = 'round';
    if (l.glow) {
      c.save(); c.filter = `blur(${sigma(l.glow.radius)}px)`; line();
      c.lineWidth = l.width + l.glow.radius * 0.6; c.strokeStyle = css(l.glow.color); c.stroke(); c.restore();
    }
    line(); c.lineWidth = l.width; c.strokeStyle = css(l.color); c.stroke();
  }

  function lamp(c, it, img) {
    if (!img) return;
    c.save();
    if (it.rot) { c.translate(it.x + it.w / 2, it.y + it.h / 2); c.rotate(rad(it.rot)); c.translate(-(it.x + it.w / 2), -(it.y + it.h / 2)); }
    c.drawImage(img, it.x, it.y, it.w, it.h);
    c.restore();
  }

  function lamps(c, l, data, still, imgs) {
    if (still) { for (const it of l.items) if (it.off) lamp(c, it, imgs(it.off)); return; }
    const n = litCount(fraction(data[l.bind], l.min || 0, top(l)), l.items.length);
    for (let i = 0; i < n; i++) lamp(c, l.items[i], imgs(l.items[i].on));
  }

  /**
   * Where the projected screen goes. In the app the live picture is laid over this rectangle after the whole design
   * is drawn, so here it is drawn last too (see draw): its ground colour and a stand-in so the place can be judged.
   */
  function screen(c, l) {
    c.fillStyle = css(l.color || '#000000'); c.fillRect(l.x, l.y, l.w, l.h);
    c.save(); c.beginPath(); c.rect(l.x, l.y, l.w, l.h); c.clip();
    const u = Math.min(l.w, l.h);
    c.fillStyle = 'rgba(46,58,72,1)'; c.fillRect(l.x, l.y, l.w, l.h);
    c.strokeStyle = 'rgba(120,136,152,.9)'; c.lineWidth = Math.max(2, u * 0.05);
    c.beginPath(); c.moveTo(l.x - 4, l.y + l.h * 0.72); c.lineTo(l.x + l.w * 0.45, l.y + l.h * 0.5); c.lineTo(l.x + l.w + 4, l.y + l.h * 0.18); c.stroke();
    c.beginPath(); c.moveTo(l.x + l.w * 0.3, l.y - 4); c.lineTo(l.x + l.w * 0.45, l.y + l.h * 0.5); c.lineTo(l.x + l.w * 0.7, l.y + l.h + 4); c.stroke();
    c.fillStyle = 'rgba(66,133,244,1)'; c.beginPath(); c.arc(l.x + l.w * 0.45, l.y + l.h * 0.5, Math.max(3, u * 0.05), 0, Math.PI * 2); c.fill();
    c.fillStyle = 'rgba(255,255,255,.85)'; c.font = `${Math.max(8, Math.min(14, u * 0.11))}px "archivo_extrabold"`; c.textAlign = 'left'; c.textBaseline = 'top';
    c.fillText('ANDROID AUTO', l.x + 6, l.y + 6);
    c.restore();
  }

  function ticks(c, l) {
    const max = scale[l.scale] / (l.div || 1), step = l.every > 0 ? l.every : labelStep(max), n = Math.floor(max / step + 1e-6);
    const ang = (v) => rad(l.start + l.sweep * (v / max));
    const mark = (m, v) => { const a = ang(v); c.beginPath(); c.moveTo(l.cx + m.r1 * Math.cos(a), l.cy + m.r1 * Math.sin(a)); c.lineTo(l.cx + m.r2 * Math.cos(a), l.cy + m.r2 * Math.sin(a)); c.lineWidth = m.width; c.lineCap = 'round'; c.strokeStyle = css(m.color); c.stroke(); };
    c.font = fontCss(l.font || 'archivo-extrabold', l.size); c.textAlign = 'center'; c.letterSpacing = '0px';
    for (let i = 0; i <= n; i++) {
      const v = i * step;
      if (l.tick) mark(l.tick, v);
      if (l.minor && l.minorPer > 0 && i < n) for (let k = 1; k <= l.minorPer; k++) mark(l.minor, v + (step * k) / (l.minorPer + 1));
      const a = ang(v), label = step % 1 === 0 ? String(Math.round(v)) : v.toFixed(1);
      const x = l.cx + l.r * Math.cos(a), y = l.cy + l.r * Math.sin(a) + l.size * 0.36;
      if (l.glow) { c.save(); c.filter = `blur(${sigma(l.glow.radius)}px)`; c.fillStyle = css(l.glow.color); c.fillText(label, x, y); c.restore(); }
      c.fillStyle = css(l.color); c.fillText(label, x, y);
    }
    c.textAlign = 'start';
  }

  const isLive = (l) => (l.type === 'text' ? !!l.bind : l.type !== 'image' && l.type !== 'ticks');

  /** Draws [layers] into [c] (already scaled to 800×416 units), static pass then live pass, like the app. */
  function draw(c, layers, data, imgs) {
    for (const still of [true, false]) {
      for (const l of layers) {
        c.save();
        if (l.rot && (l.type === 'text' || l.type === 'bar')) { c.translate(l.rx || 0, l.ry || 0); c.rotate(rad(l.rot)); c.translate(-(l.rx || 0), -(l.ry || 0)); }
        try {
          switch (l.type) {
            case 'image': if (still) image(c, l, imgs(l.src)); break;
            case 'text': if (still !== isLive(l)) text(c, l, data); break;
            case 'arc': arc(c, l, data, still); break;
            case 'bar': bar(c, l, data, still, l.src ? imgs(l.src) : null); break;
            case 'needle': if (!still) needle(c, l, data, l.src ? imgs(l.src) : null); break;
            case 'lamps': lamps(c, l, data, still, imgs); break;
            case 'ticks': if (still) ticks(c, l); break;
          }
        } catch (e) { /* one bad layer must not take the whole dash down */ }
        c.restore();
      }
    }
    for (const l of layers) if (l.type === 'screen') { try { screen(c, l); } catch (e) { /* as above */ } }
  }

  return { draw, css, fraction, litCount, stepped, format, fontCss, scale };
})();
