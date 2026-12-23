/* Galería: filas por tema, buscador, filtro de mapa, vista grande (noche y día, versiones, idioma de los rótulos) y envío a la app.
   Las tarjetas y los textos (#textos) los escribe make_index.py. La dirección manda: #cities abre un tema y #tokio, un diseño. */
(() => {
  const T = JSON.parse(document.getElementById('textos').textContent);
  const $ = (s, r = document) => r.querySelector(s), $$ = (s, r = document) => [...r.querySelectorAll(s)];
  // anonymous daily counters (site/s.js; no-op when it is not loaded): id = file name without .rsdash
  const stat = (k, file) => { try { window.rsStat && window.rsStat(k, String(file).replace(/^.*\//, '').replace(/\.rsdash$/, '')); } catch (_) {} };
  const toast = (text) => { const t = $('#toast'); t.textContent = text; t.hidden = false; clearTimeout(toast.t); toast.t = setTimeout(() => (t.hidden = true), 6000); };

  const grid = $('#grid'), barra = $('#barra'), dlg = $('#big'), busca = $('#busca'), mapa = $('#mapa');
  const cards = new Map($$('.pack[data-id]').map((c) => [c.dataset.id, c]));
  // the featured row (Christmas, New Year...) hides by itself after its last day
  const pasada = (f) => f.dataset.hasta && Date.now() > new Date(f.dataset.hasta + 'T23:59:59');
  const temas = $$('.estante[data-g]'), sueltas = $$('.estante:not([data-g])');
  // a design and its other versions, the main one first
  const familia = (c) => { const m = cards.get(c.dataset.de) || c; return [m, ...[...cards.values()].filter((o) => o.dataset.de === m.dataset.id)]; };

  // "New" stops being true by itself, without publishing the page again
  $$('.estreno').forEach((n) => { if (Date.now() - Date.parse(n.dataset.a) > 21 * 864e5) n.remove(); });

  // ── themes, search and map filter ──
  const limpio = (s) => s.toLowerCase().normalize('NFD').replace(/[\u0300-\u036f]/g, '');
  const texto = new Map();
  for (const f of temas) for (const c of $$('.pack', f)) texto.set(c, limpio([c.dataset.k, $('h2', f).textContent, c.dataset.map === '1' ? mapa.textContent : ''].join(' ')));
  let tema = '';
  const pide = () => ({ q: limpio(busca.value).split(/\s+/).filter(Boolean), m: mapa.getAttribute('aria-pressed') === 'true' });
  const casa = (c, { q, m }) => (!m || c.dataset.map === '1') && q.every((w) => texto.get(c).includes(w));
  function filtra() {
    const p = pide(), plano = !!(tema || p.q.length || p.m);
    let n = 0;
    for (const f of temas) {
      let aqui = 0;
      for (const c of $$('.pack:not([data-de])', f)) { const si = (!tema || f.id === tema) && familia(c).some((v) => casa(v, p)); c.hidden = !si; if (si) aqui++; }
      f.hidden = !aqui; n += aqui;
    }
    sueltas.forEach((f) => (f.hidden = plano || !!pasada(f)));
    grid.classList.toggle('plano', plano);
    $('#count').textContent = (n === 1 ? T.count_one : T.count_many).replace('{n}', n);
    const nada = $('#nada'); nada.hidden = n > 0;
    if (!n) nada.textContent = p.q.length ? T.none.replace('{q}', busca.value.trim()) : T.none_map;
    $$('#temas a').forEach((a) => { if (a.dataset.g === tema) a.setAttribute('aria-current', 'true'); else a.removeAttribute('aria-current'); });
  }
  // the results start right under the bar, also when the page was scrolled further down
  const arriba = () => { const y = grid.getBoundingClientRect().top + scrollY - barra.offsetHeight; if (scrollY > y) scrollTo({ top: y, behavior: 'instant' }); };
  const aqui = () => location.pathname + location.search + (tema ? '#' + tema : '');
  busca.addEventListener('input', () => {
    if (tema && busca.value.trim()) { tema = ''; history.replaceState(null, '', aqui()); }      // a search looks everywhere
    filtra(); arriba();
  });
  busca.addEventListener('keydown', (e) => { if (e.key === 'Enter') busca.blur(); });            // puts the phone's keyboard away
  mapa.addEventListener('click', () => { mapa.setAttribute('aria-pressed', String(!pide().m)); filtra(); arriba(); });

  // ── night/day comparison (big view) ──
  function wire(cmp, v) {
    const input = $('input', cmp);
    if (!input) return;                                         // a design with one mode only
    const day = $('img.d', cmp);
    const need = () => { if (day && !day.getAttribute('src') && day.dataset.src) day.src = day.dataset.src; };
    const set = (v) => { v = Math.max(0, Math.min(100, v)); input.value = v; cmp.style.setProperty('--p', v + '%'); cmp.classList.toggle('medio', v > 50); };
    input.addEventListener('input', () => { need(); set(+input.value); $('.hint', cmp)?.remove(); });   // keyboard
    // The picture itself is the handle: a sideways drag moves the divider, an up/down drag scrolls (touch-action: pan-y).
    let down = null;
    const at = (e) => { const r = cmp.getBoundingClientRect(); return (e.clientX - r.left) / r.width * 100; };
    cmp.addEventListener('pointerdown', (e) => { down = { x: e.clientX, y: e.clientY, drag: false }; });
    cmp.addEventListener('pointermove', (e) => {
      if (!down) return;
      const dx = e.clientX - down.x, dy = e.clientY - down.y;
      if (!down.drag && Math.abs(dx) > 6 && Math.abs(dx) > Math.abs(dy)) { down.drag = true; try { cmp.setPointerCapture(e.pointerId); } catch (_) {} $('.hint', cmp)?.remove(); }
      if (down.drag) { set(at(e)); e.preventDefault(); }
    });
    for (const t of ['pointerup', 'pointercancel']) cmp.addEventListener(t, () => (down = null));
    need(); set(v);
  }

  // ── big view ──
  let abierta = null, avisado = false;
  const boton = (texto, pulsado, hace) => { const b = document.createElement('button'); b.type = 'button'; b.textContent = texto; b.setAttribute('aria-pressed', String(pulsado)); b.addEventListener('click', hace); return b; };
  function muestra(card, v) {
    abierta = card;
    const c = $('.cmp', card).cloneNode(true);
    $$('.estreno,.puesto', c).forEach((e) => e.remove());
    for (const i of $$('img', c)) {
      i.removeAttribute('loading');
      const src = i.dataset.src || i.getAttribute('src'); i.src = src;
      const big = new Image(); big.onload = () => (i.src = big.src); big.src = src.replace('.jpg', '-2x.jpg');      // the sharp picture, once it has arrived
    }
    if (!avisado && !v && $('input', c)) { const h = document.createElement('span'); h.className = 'hint'; h.textContent = T.hint; c.append(h); avisado = true; }
    $('#bigcmp').replaceChildren(c); wire(c, v);
    const cuerpo = $('#bigbody'); cuerpo.replaceChildren(...$('.body', card).cloneNode(true).childNodes);
    $$('.send', cuerpo).forEach(bindSend);
    const mandos = document.createElement('div'), todas = familia(card); mandos.className = 'mandos';
    if (todas.length > 1) {
      const g = document.createElement('div'); g.className = 'modo versiones'; g.setAttribute('role', 'group'); g.setAttribute('aria-label', T.versions_label);
      g.append(...todas.map((o) => boton($('h3', o).textContent, o === card, () => { history.replaceState(history.state, '', '#' + o.dataset.id); muestra(o, sitio()); stat('big', o.dataset.id); })));
      mandos.append(g);
    }
    if (card.dataset.en) {
      const r = $('#rot').content.firstElementChild.cloneNode(true);
      $$('button', r).forEach((b) => { b.setAttribute('aria-pressed', String(b.dataset.l === idioma)); b.addEventListener('click', () => { rotulos(b.dataset.l); muestra(card, sitio()); }); });
      mandos.append(r);
    }
    if (mandos.firstChild) cuerpo.append(mandos);
    dlg.style.cssText = card.style.cssText;                      // the big view wears the colours of its design
  }
  const sitio = () => +($('#bigcmp input')?.value || 0);
  function abre(card) {
    muestra(card, grid.classList.contains('dia') ? 100 : 0);
    if (!dlg.open) dlg.showModal();
    dlg.scrollTop = 0; stat('big', card.dataset.id);
  }
  $('.close', dlg).addEventListener('click', () => dlg.close());
  dlg.addEventListener('click', (e) => { if (e.target === dlg) dlg.close(); });
  dlg.addEventListener('close', () => {
    if (dlg.open || !abierta) return;
    const id = abierta.dataset.id; abierta = null; $('#bigcmp').replaceChildren(); $('#bigbody').replaceChildren();
    if (location.hash.slice(1) !== id) return;                   // closed with the back button: the address is already right
    if (history.state && history.state.rs) history.back(); else history.replaceState(null, '', aqui());
  });

  // ── the address ──
  function ruta() {
    let id = ''; try { id = decodeURIComponent(location.hash.slice(1)); } catch (_) {}
    if (cards.has(id)) { if (!abierta || abierta.dataset.id !== id) abre(cards.get(id)); return; }
    if (dlg.open) dlg.close();
    const t = temas.some((f) => f.id === id) ? id : '';
    if (t !== tema) { tema = t; if (t) busca.value = ''; filtra(); }
  }
  addEventListener('popstate', ruta); addEventListener('hashchange', ruta);
  document.addEventListener('click', (e) => {
    const f = e.target.closest('.flechas button');
    if (f) { const r = $('.riel', f.closest('.estante')); r.scrollBy({ left: +f.dataset.v * r.clientWidth * 0.85, behavior: 'smooth' }); return; }
    const a = e.target.closest('.barra a, .estante a');
    if (!a || e.button || e.ctrlKey || e.metaKey || e.shiftKey || e.altKey) return;
    e.preventDefault();
    const id = a.hash.slice(1), c = cards.get(id);
    if (c) {                                                    // with a filter on, the version that matches it
      const p = pide(), v = familia(c).find((o) => casa(o, p)) || c;
      history.pushState({ rs: 1 }, '', '#' + v.dataset.id); abre(v);
      return;
    }
    tema = temas.some((s) => s.id === id) ? id : ''; busca.value = '';
    history.pushState(null, '', aqui()); filtra(); arriba();
    if (a.closest('.barra')) a.scrollIntoView({ block: 'nearest', inline: 'center' });
    else $('#temas [aria-current]')?.scrollIntoView({ block: 'nearest', inline: 'center' });
  });

  // ── language of the labels drawn in the designs: the ones with both versions (data-es, data-en) change picture, file and size ──
  let idioma = ['es', 'ca'].includes(document.documentElement.lang) ? 'es' : 'en';
  function rotulos(l) {
    idioma = l;
    for (const c of $$('.pack[data-en]')) {
      const raiz = c.dataset[l], d = $('img.d', c), s = $('.send', c);
      $('img.n', c).src = raiz + '-noche.jpg';
      if (d) { d.dataset.src = raiz + '-dia.jpg'; if (d.getAttribute('src')) d.src = d.dataset.src; }
      if (!s) continue;                                         // the cards of the first two rows only have the picture
      s.dataset.file = raiz + '.rsdash'; $('a[download]', c).setAttribute('href', raiz + '.rsdash');
      $('.size', c).textContent = c.dataset[l + 'Size'];
    }
  }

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

  // titles stop right under the bar, whatever its height
  const alto = () => document.documentElement.style.setProperty('--barra', barra.offsetHeight + 'px');
  alto(); if ('ResizeObserver' in window) new ResizeObserver(alto).observe(barra);
  filtra(); ruta();
})();
