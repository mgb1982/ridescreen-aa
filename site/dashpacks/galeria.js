(() => {
  "use strict";
  const $ = (s, r = document) => r.querySelector(s), $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const quieto = matchMedia("(prefers-reduced-motion:reduce)").matches && !/[?&]anima=1/.test(location.search);

  /* Cabecera: encima de la escena de noche va una copia de día, cortada por el tirador del cuadro. */
  const cab = $("#cabecera"), noche = $("#noche"), bisel = $("#bisel"), corte = $("#corte"), tirador = $("#tirador");
  const dia = noche.cloneNode(true);
  dia.className = "escena dia"; dia.inert = true; dia.setAttribute("aria-hidden", "true");
  $("input", dia).remove(); $$("[id]", dia).forEach((e) => e.removeAttribute("id")); dia.removeAttribute("id");
  const foto = $(".bisel img", dia); foto.alt = ""; foto.src = foto.getAttribute("src").replace("-noche-", "-dia-");
  cab.insertBefore(dia, tirador);

  let p = 50, x = null, raf = 0;
  const medidas = () => {
    const c = cab.getBoundingClientRect(), b = $("img", bisel).getBoundingClientRect();
    return { ancho: c.width, izq: b.left - c.left, arr: b.top - c.top, w: b.width, h: b.height };
  };
  function coloca(m) {
    cab.style.setProperty("--x", x + "px");
    const t = Math.max(m.izq, Math.min(m.izq + m.w, x));
    tirador.style.cssText = `visibility:visible;transform:translateX(${t}px);top:${m.arr}px;height:${m.h}px`;
  }
  /* En los extremos el corte sale del cuadro y la página entera queda de noche o de día. */
  const meta = (m) => (p <= 1 ? 0 : p >= 99 ? m.ancho : m.izq + (m.w * p) / 100);
  function anda() {
    raf = 0; const m = medidas(), f = meta(m);
    if (x === null) x = m.ancho;
    x += (f - x) * (quieto ? 1 : 0.16);
    if (Math.abs(f - x) < 0.4) x = f;
    coloca(m);
    if (x !== f) raf = requestAnimationFrame(anda);
  }
  const pon = (v) => { p = Math.max(0, Math.min(100, v)); corte.value = p; if (!raf) raf = requestAnimationFrame(anda); };
  corte.addEventListener("input", () => pon(+corte.value));
  let coge = false;
  const en = (e) => { const r = $("img", bisel).getBoundingClientRect(); return ((e.clientX - r.left) / r.width) * 100; };
  bisel.addEventListener("pointerdown", (e) => { if (e.button) return; coge = true; try { bisel.setPointerCapture(e.pointerId); } catch (_) {} if (e.pointerType === "mouse") pon(en(e)); });
  bisel.addEventListener("pointermove", (e) => { if (coge) pon(en(e)); });
  for (const t of ["pointerup", "pointercancel"]) bisel.addEventListener(t, () => (coge = false));
  bisel.addEventListener("dragstart", (e) => e.preventDefault());
  if ("ResizeObserver" in window) new ResizeObserver(() => { if (x !== null) { x = meta(medidas()); coloca(medidas()); } }).observe(cab);
  (foto.decode ? foto.decode() : Promise.resolve()).catch(() => {}).then(() => pon(50));

  /* Todos de día o todos de noche, con el mismo mando que tiene cada tarjeta */
  $$("#modo button").forEach((b) => b.addEventListener("click", () => {
    const v = b.dataset.m === "dia" ? 100 : 0;
    $$("#modo button").forEach((o) => o.setAttribute("aria-pressed", o === b));
    $$(".pack .cmp input").forEach((i) => {
      const d = $("img.d", i.closest(".cmp"));
      i.value = v;
      if (v && d && !d.getAttribute("src")) {            // las lejanas se cargan al acercarse: solo se mueve el corte
        const c = i.closest(".cmp"); c.style.setProperty("--p", "100%"); c.classList.add("day", "medio", "full");
      } else i.dispatchEvent(new Event("input"));
    });
  }));
})();
