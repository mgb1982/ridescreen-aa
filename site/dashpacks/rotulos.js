/* Idioma de los rótulos dibujados en los diseños. Los que tienen las dos versiones (data-es y data-en, de make_index.py)
   cambian de miniaturas, de archivo y de tamaño. La página ya sale con los suyos; no se guarda nada. */
(() => {
  "use strict";
  const $ = (s, r = document) => r.querySelector(s), $$ = (s, r = document) => [...r.querySelectorAll(s)];
  const mando = $("#rotulos");
  if (!mando) return;
  function pon(l) {
    for (const c of $$(".pack[data-en]")) {
      const raiz = c.dataset[l], d = $("img.d", c);
      $("img.n", c).src = raiz + "-noche.jpg";
      if (d) { d.dataset.src = raiz + "-dia.jpg"; if (d.getAttribute("src")) d.src = d.dataset.src; }
      $(".send", c).dataset.file = raiz + ".rsdash"; $("a[download]", c).setAttribute("href", raiz + ".rsdash");
      $(".size", c).textContent = c.dataset[l + "Size"];
    }
    $$("button", mando).forEach((o) => o.setAttribute("aria-pressed", String(o.dataset.l === l)));
  }
  $$("button", mando).forEach((o) => o.addEventListener("click", () => pon(o.dataset.l)));
})();
