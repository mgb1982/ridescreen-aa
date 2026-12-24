/* Solo para la web: la cabecera y los botones toman el color que domina en el diseño que se está editando.
   No toca nada del editor; lee el lienzo de vez en cuando y cambia tres variables de color. */
(() => {
  "use strict";
  const raiz = document.documentElement, cv = document.getElementById("cv"), variante = document.getElementById("variant");
  const GAL = { ca: "Galeria", en: "Gallery", it: "Galleria", el: "Γκαλερί", ru: "Галерея", de: "Galerie", fr: "Galerie", pt: "Galeria", th: "แกลเลอรี" }, lang = raiz.lang.slice(0, 2);
  const gal = document.getElementById("w-galeria");
  const SIN = { uk: "Галерея", zh: "设计库" };                // sin galería propia todavía: van a la inglesa
  if (SIN[lang]) { gal.textContent = SIN[lang]; gal.href = "../en/dashpacks/"; document.querySelector(".w-marca").href = "../en/"; }
  if (GAL[lang]) { gal.textContent = GAL[lang]; gal.href = "../" + lang + "/dashpacks/"; document.querySelector(".w-marca").href = "../" + lang + "/"; }

  const W = 64, H = 26, VISIBLE = 326 / 416;               // la franja de abajo la tapa la moto
  const mini = document.createElement("canvas"); mini.width = W; mini.height = H;
  const cx = mini.getContext("2d", { willReadFrequently: true });
  const lin = (v) => ((v /= 255) <= 0.04045 ? v / 12.92 : ((v + 0.055) / 1.055) ** 2.4);
  function oklab(r, g, b) {
    r = lin(r); g = lin(g); b = lin(b);
    const l = Math.cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b), m = Math.cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b),
      s = Math.cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b);
    return [1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s, 0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s];
  }
  /** Matiz dominante (grados) y cuánto color hay, o null si el diseño es casi gris. */
  function matiz() {
    cx.drawImage(cv, 0, 0, cv.width, cv.height * VISIBLE, 0, 0, W, H);
    const d = cx.getImageData(0, 0, W, H).data, cubos = Array.from({ length: 18 }, () => [0, 0, 0]);
    for (let i = 0; i < d.length; i += 4) {
      const [a, b] = oklab(d[i], d[i + 1], d[i + 2]), c = Math.hypot(a, b);
      if (c < 0.045) continue;
      const q = cubos[Math.floor(((Math.atan2(b, a) / (2 * Math.PI) + 1) % 1) * 18)], w = c ** 1.5;
      q[0] += w; q[1] += (a / c) * w; q[2] += (b / c) * w;
    }
    const q = cubos.reduce((x, y) => (y[0] > x[0] ? y : x));
    return q[0] < 0.25 ? null : (Math.atan2(q[2], q[1]) * 180 / Math.PI + 360) % 360;
  }
  let puesto = "", antes = null;
  function pinta() {
    if (document.hidden) return;
    const dia = variante.querySelector(".on")?.dataset.v === "day";
    let h; try { h = matiz(); } catch (e) { return; }
    const gris = h === null, n = gris ? 150 : Math.round(h / 8) * 8, clave = n + (dia ? "d" : "n") + gris;
    if (clave === puesto) return;
    if (puesto && clave.slice(-5) === puesto.slice(-5) && clave !== antes) { antes = clave; return; }   // dos lecturas iguales antes de cambiar
    puesto = clave; antes = null;
    const c = (x) => (gris ? x * 0.25 : x);
    const p = dia ? [`oklch(.8 ${c(0.15)} ${n})`, `oklch(.23 ${c(0.04)} ${n})`] : [`oklch(.235 ${c(0.06)} ${n})`, `oklch(.82 ${c(0.16)} ${n})`];
    raiz.style.setProperty("--flood", p[0]); raiz.style.setProperty("--ink", p[1]);
    raiz.style.setProperty("--glow", `oklch(.82 ${c(0.15)} ${n})`);
  }
  new MutationObserver(() => requestAnimationFrame(() => { puesto = ""; pinta(); })).observe(variante, { attributes: true, subtree: true, attributeFilter: ["class"] });
  setInterval(pinta, 900);
})();
