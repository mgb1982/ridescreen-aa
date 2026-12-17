/* Tarjetas de la galería: comparador, vista grande, envío a la app y filtros. Textos: los pone make_index.py en #textos. */
(() => {
  const T = JSON.parse(document.getElementById('textos').textContent);
  const $ = (s, r = document) => r.querySelector(s), $$ = (s, r = document) => [...r.querySelectorAll(s)];
  // anonymous daily counters (site/s.js; no-op when it is not loaded): id = file name without .rsdash
  const stat = (k, file) => { try { window.rsStat && window.rsStat(k, String(file).replace(/^.*\//, '').replace(/\.rsdash$/, '')); } catch (_) {} };
  const toast = (text) => { const t = $('#toast'); t.textContent = text; t.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => (t.hidden = true), 6000); };

  // ── night/day comparison ──
  function wire(cmp) {
    const input = $('input', cmp);
    if (!input) {                                               // a design with one mode only: a tap opens the big view
      if (!cmp.closest('dialog')) cmp.addEventListener('click', () => open(cmp.closest('.pack')));
      return;
    }
    const day = $('img.d', cmp);
    const need = () => { if (day && !day.getAttribute('src') && day.dataset.src) day.src = day.dataset.src; };
    const set = (v) => { v = Math.max(0, Math.min(100, v)); input.value = v; cmp.style.setProperty('--p', v + '%'); cmp.classList.toggle('day', v > 12); cmp.classList.toggle('medio', v > 50); cmp.classList.toggle('full', v > 88); };
    input.addEventListener('input', () => { need(); set(+input.value); $('.hint', cmp)?.remove(); });   // keyboard
    // The picture itself is the handle: a sideways drag moves the divider, a tap opens the big view,
    // an up/down drag scrolls the page (touch-action: pan-y leaves that one to the browser).
    let down = null;
    const at = (e) => { const r = cmp.getBoundingClientRect(); return (e.clientX - r.left) / r.width * 100; };
    cmp.addEventListener('pointerdown', (e) => { need(); down = { x: e.clientX, y: e.clientY, t: Date.now(), drag: false }; });
    cmp.addEventListener('pointermove', (e) => {
      if (!down) return;
      const dx = e.clientX - down.x, dy = e.clientY - down.y;
      if (!down.drag && Math.abs(dx) > 6 && Math.abs(dx) > Math.abs(dy)) { down.drag = true; try { cmp.setPointerCapture(e.pointerId); } catch (_) {} $('.hint', cmp)?.remove(); }
      if (down.drag) { set(at(e)); e.preventDefault(); }
    });
    const end = (e) => {
      const d = down; down = null;
      if (!d || d.drag || e.type !== 'pointerup' || cmp.closest('dialog')) return;
      if (Math.hypot(e.clientX - d.x, e.clientY - d.y) < 7 && Date.now() - d.t < 600) open(cmp.closest('.pack'));
    };
    cmp.addEventListener('pointerup', end); cmp.addEventListener('pointercancel', end);
    set(+input.value);
  }
  // The day pictures are fetched a little before their card scrolls into view (a picture that is wholly clipped is
  // not something every browser loads on its own).
  const days = $$('.cmp img.d[data-src]');
  if ('IntersectionObserver' in window) {
    const io = new IntersectionObserver((es) => es.forEach((en) => { if (en.isIntersecting) { en.target.src = en.target.dataset.src; io.unobserve(en.target); } }), { rootMargin: '800px 0px' });
    days.forEach((d) => io.observe(d));
  } else days.forEach((d) => (d.src = d.dataset.src));
  $$('.cmp').forEach(wire);

  // ── big view ──
  const dlg = $('#big');
  function open(card) {
    const c = $('.cmp', card).cloneNode(true);
    $('.hint', c)?.remove(); $$('img', c).forEach((i) => { i.removeAttribute('loading'); if (!i.getAttribute('src') && i.dataset.src) i.src = i.dataset.src; });
    if ($('input', c)) $('input', c).value = 0; c.style.setProperty('--p', '0%'); c.className = 'cmp';
    for (const i of $$('img', c)) {                                 // the sharp picture, once it has arrived
      const big = new Image(); big.onload = () => (i.src = big.src); big.src = i.getAttribute('src').replace('.jpg', '-2x.jpg');
    }
    $('#bigcmp').replaceChildren(c); wire(c);
    const b = $('.body', card).cloneNode(true); $('#bigbody').replaceChildren(...b.childNodes);
    $$('#bigbody .send').forEach(bindSend);
    dlg.style.cssText = card.style.cssText;   // the big view wears the colours of its design
    dlg.showModal();
    const sb = $('.send', card); if (sb) stat('big', sb.dataset.file);
  }
  $('.close', dlg).addEventListener('click', () => dlg.close());
  dlg.addEventListener('click', (e) => { if (e.target === dlg) dlg.close(); });

  // ── send to the app: the system share sheet with the file, else a plain download ──
  const cache = new Map();
  const load = (file) => { if (!cache.has(file)) cache.set(file, fetch(file).then((r) => { if (!r.ok) throw new Error(r.status); return r.blob(); })); return cache.get(file); };
  const ios = /iPhone|iPad|iPod/.test(navigator.userAgent), android = /Android/.test(navigator.userAgent);
  function download(file) { const a = document.createElement('a'); a.href = file; a.download = file.replace(/^.*\//, ''); document.body.append(a); a.click(); a.remove(); }
  async function send(btn) {
    const file = btn.dataset.file, name = btn.dataset.name;
    btn.disabled = true;
    try {
      const blob = await load(file);
      const f = new File([blob], file.replace(/^.*\//, ''), { type: 'application/octet-stream' });
      if (navigator.canShare && navigator.canShare({ files: [f] })) {
        await navigator.share({ files: [f], title: name });
        stat('send', file);
        toast(T.t_share.replace('{name}', name));
        return;
      }
      throw new Error('no-share');
    } catch (e) {
      if (e && e.name === 'AbortError') return;                 // the rider closed the share sheet
      download(file);
      toast(android ? T.t_android
        : ios ? T.t_ios
        : T.t_pc);
    } finally { btn.disabled = false; }
  }
  // plain download links and the fallback download() above: one delegated listener (the click of download() bubbles here too)
  document.addEventListener('click', (e) => { const a = e.target.closest && e.target.closest('a[download]'); if (a) stat('dl', a.getAttribute('href')); });
  function bindSend(btn) {
    btn.addEventListener('pointerdown', () => load(btn.dataset.file).catch(() => {}), { once: true });   // start fetching before the click lands
    btn.addEventListener('click', () => send(btn));
  }
  $$('.send').forEach(bindSend);

  // ── filters ──
  const cards = $$('.pack');
  function filter(kind) {
    let n = 0;
    for (const c of cards) { const ok = kind === 'all' || (kind === 'map' && c.dataset.map === '1') || (kind === 'ios' && c.dataset.ios === '1'); c.hidden = !ok; if (ok) n++; }
    $('#count').textContent = (n === 1 ? T.count_one : T.count_many).replace('{n}', n);
    $$('.chip').forEach((b) => b.setAttribute('aria-pressed', String(b.dataset.filter === kind)));
  }
  $$('.chip').forEach((b) => b.addEventListener('click', () => filter(b.dataset.filter)));
  filter('all');
})();
