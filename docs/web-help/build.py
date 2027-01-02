"""Help page of the website (site/ayuda/). Texts in es.json; run: python -X utf8 docs/web-help/build.py
Each question has an address of its own (ridescreen.app/ayuda/#dos-qr), to answer with a link."""
import html
import json
import re
from pathlib import Path

HERE = Path(__file__).resolve().parent
OUT = HERE.parent.parent / "site" / "ayuda" / "index.html"
t = json.loads((HERE / "es.json").read_text(encoding="utf-8"))
esc = lambda s: html.escape(s, quote=False)
plain = lambda s: html.unescape(re.sub(r"<[^>]+>", "", s.replace("</p><p>", " ").replace("<ul><li>", " ").replace("</li><li>", " ").replace("</li></ul><p>", " ")))
GROUP = "https://t.me/ridescreen"

ids = [s["id"] for s in t["sections"]] + [i[0] for s in t["sections"] for i in s["items"]] + ["preguntar", "contenido"]
assert len(ids) == len(set(ids)), "repeated id"
index = "".join('<li><a href="#%s">%s</a></li>' % (s["id"], esc(s["name"])) for s in t["sections"]) + '<li><a href="#preguntar">Preguntar</a></li>'
sections = "\n".join(
    '  <section id="%s">\n    <div class="cab"><h2>%s</h2>%s</div>\n    <div class="cont"><div class="faq">\n%s\n    </div></div>\n  </section>' % (
        s["id"], esc(s["name"]), '<p class="sub">%s</p>' % s["intro"] if "intro" in s else "",
        "\n".join('      <details id="%s"><summary>%s</summary>%s</details>' % (i, esc(q), a) for i, q, a in s["items"]))
    for s in t["sections"])
ld = {"@context": "https://schema.org", "@type": "FAQPage", "name": "Ayuda de RideScreen", "url": "https://ridescreen.app/ayuda/", "inLanguage": "es",
      "mainEntity": [{"@type": "Question", "name": q, "acceptedAnswer": {"@type": "Answer", "text": plain(a)}} for s in t["sections"] for _, q, a in s["items"]]}

page = f"""<!doctype html>
<html lang="es" class="p-compat" data-modo="dia">
<head>
<meta charset="utf-8">
<!-- Written by docs/web-help/build.py; do not edit by hand. -->
STYLE
<script>
/* Day or night by the visitor's clock, like the dash does. ?modo=dia|noche forces it. */
(function(){{var q=/[?&]modo=(dia|noche)/.exec(location.search),h=new Date().getHours();
document.documentElement.dataset.modo=q?q[1]:(h>=8&&h<19?"dia":"noche")}})();
</script>
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>{esc(t["title"])}</title>
<meta name="description" content="{html.escape(t["description"])}">
<link rel="canonical" href="https://ridescreen.app/ayuda/">
<link rel="icon" href="../img/icon.svg" type="image/svg+xml"><link rel="icon" href="../favicon.png" type="image/png"><link rel="apple-touch-icon" href="../img/icon.png">
<meta property="og:type" content="website"><meta property="og:url" content="https://ridescreen.app/ayuda/"><meta property="og:title" content="Ayuda de RideScreen"><meta property="og:description" content="{html.escape(t["description"])}"><meta property="og:locale" content="es_ES">
<meta name="twitter:card" content="summary">
<script type="application/ld+json">{json.dumps(ld, ensure_ascii=False).replace("</", "<\\/")}</script>
<meta name="theme-color" content="#161D18">
<link rel="stylesheet" href="../estilo.css?v=20261217">
<link rel="stylesheet" href="../pagina.css?v=20270102">
</head>
<body>
<a class="salto" href="#contenido">Ir al contenido</a>
<header class="entrada">
  <div class="top">
    <a class="marca" href="../"><img src="../img/icon.svg" alt="" width="34" height="34">RideScreen</a>
    <nav aria-label="Principal"><a href="../#apps">Android y iPhone</a><a href="../guia/">Guía</a><a href="../compatibilidad/">Compatibilidad</a><a class="op" href="../dashpacks/">Diseños</a></nav>
  </div>
  <div class="cuerpo">
    <div class="dicho">
<p class="eyebrow">Ayuda</p>
<h1>¿En qué te <span>ayudamos</span>?</h1>
<p class="lede">Las dudas que más nos llegan, con el botón exacto que hay que tocar. Si la tuya no está, pregunta en el grupo oficial de Telegram.</p>
<div class="cta"><a class="btn" href="{GROUP}">Grupo de Telegram</a><a class="btn borde" href="../guia/">Guía de instalación</a></div>
<nav aria-label="En esta página"><ul class="indice">{index}</ul></nav>
    </div>
  </div>
</header>

<main class="pagina" id="contenido">
{sections}
  <section id="preguntar">
    <div class="cab"><h2>¿No está aquí <span>tu duda</span>?</h2></div>
    <div class="cont"><p>Pregunta en el <a href="{GROUP}">grupo oficial de Telegram</a>, en español o en inglés, o escribe a <a href="mailto:hola@ridescreen.app">hola@ridescreen.app</a>. Dinos tu moto, tu móvil, la versión de la app y qué pasa.</p><p>En Android, la versión está en el engranaje de Inicio → «Ayuda» → «Acerca de y créditos», y el registro, en «Ayuda» → «Compartir registros». En iPhone, el informe está en Ajustes → «Enviar informe».</p><p class="note">No compartas nunca el QR de tu moto ni sus contraseñas. Si te pedimos un registro, mándalo por privado o por correo, no al grupo.</p></div>
  </section>
</main>

<footer class="pie"><div>
  <div class="enlaces"><a href="../">RideScreen</a><a href="../guia/">Guía</a><a href="../ios/">iPhone</a><a href="../compatibilidad/">Compatibilidad</a><a href="../reloj/">Reloj</a><a href="../dashpacks/">Diseños</a><a href="../editor/">Editor</a><a href="../privacidad/">Privacidad</a><a href="{GROUP}">Telegram</a><a href="mailto:hola@ridescreen.app">hola@ridescreen.app</a></div>
  <p>RideScreen es una app independiente: no es oficial ni está afiliada con ningún fabricante de motos. iPhone es una marca de Apple Inc. Android Auto y Google Maps son marcas de Google LLC. Úsala con responsabilidad: la vista, siempre en la carretera.</p>
</div></footer>
<script>
/* ridescreen.app/ayuda/#dos-qr opens that answer. */
(function(){{function f(){{var d=document.getElementById(location.hash.slice(1));if(d&&d.tagName==="DETAILS"){{d.open=true;d.scrollIntoView()}}}}
addEventListener("hashchange",f);f()}})();
</script>
</body>
</html>
"""
# The same colours and fonts as the compatibility page.
compat = (HERE.parent.parent / "site" / "compatibilidad" / "index.html").read_text(encoding="utf-8")
page = page.replace("STYLE", re.search(r"<style>.*?</style>", compat, re.S).group(0))
OUT.parent.mkdir(exist_ok=True)
OUT.write_text(page, encoding="utf-8", newline="\n")
print("wrote", OUT, sum(len(s["items"]) for s in t["sections"]), "questions")
