#!/usr/bin/env python3
"""Writes the home page of ridescreen.app in its ten languages: site/index.html and site/<lang>/index.html.

Run:  py -3 -X utf8 docs/web-home/build.py   (standard library only)

Texts: <lang>.json in this folder (es.json is the reference). Titles and descriptions for search engines: head.json.
Look: site/estilo.css. Behaviour: site/portada.js. Never edit the generated pages by hand.
It lives in docs/ because a push that only touches docs/ and site/ builds no APK (see .github/workflows/build.yml).
"""
import html
import json
import pathlib
import re

HERE = pathlib.Path(__file__).resolve().parent
SITE = HERE.parent.parent / "site"
VERSION = "20270102b"        # changes the address of the css and js, so nobody mixes an old one with a new page
LANGS = ["es", "ca", "en", "it", "el", "ru", "de", "fr", "pt", "th"]
APK = "https://github.com/mgb1982/ridescreen-aa/releases/latest"
APP_STORE = "https://apps.apple.com/app/apple-store/id6837837867?pt=129846497&amp;ct=web&amp;mt=8"  # campaign "web" in App Store Connect; escaped for href
THANKS = ("Melo, Luis Gil, Ricky, <a href=\"https://youtube.com/@inkyenmoto\">Inky en Moto</a>, Francisco Javier S., José Antonio R., Raul, "
          "Juanma M., Alfonsomicra, Isra, Dionisios S., José Manuel, Karsten, Francesc Xavier M., Jon, Alberto, "
          "Oscar P., Enrique A., Víctor, Carlos C., José Luis Á., BillieJoeA, Manu, Edu, Estrucher n1, Miguel G., Manuel, "
          "Raúl T., Oscar M., Vicente, josejacjose, Jorge de O., Jose Luis C., Christophe R., Moisés, Vitigoose, Super Raul, "
          "Luisfer, Fran @frankiwind, Lello79, fernandovictor74, Nibelungo Alex, Pacoflay, Pitoche, Armando G., IVI-ZONTES, "
          "ang, Robert L., Francis R., Longa, Zontes 703 t narco, Rafael, Luis P., Takuma_RS, Cristóbal L., Jordi, Arturo O., "
          "José Antonio, Javier H., Rober, Wilfly Canalla, Zontes 368M 2025, Enrique L., Parejamotoriders, Juan C., "
          "Martin S., Josep Maria, Nelson D., David Z., Ale_Mtnz, Roberto C., Indio, DEP, Luis R., Rafa, Rieju Xplora, Bubu, "
          "PDdiamond, JesusF, Ricardo, Voro G., Enrique G.")
# Headline size against the Spanish one (wide screens, phones), so the longest line of each language fits.
SIZE = json.loads((HERE / "size.json").read_text(encoding="utf-8")) if (HERE / "size.json").exists() else {}
# Archivo has no Greek, Cyrillic or Thai.
FONTS = {"el": "Inter+Tight:wght@400..800", "ru": "Inter+Tight:wght@400..800", "th": "Noto+Sans+Thai:wght@400..800"}
# Section anchors kept from the previous page, so old links still land somewhere sensible.
IDS_ES = {"bike": "motos", "ride": "funciones", "designs": "capturas", "start": "empezar", "faq": "preguntas", "new": "novedades"}
IDS_EN = {"bike": "bikes", "ride": "features", "designs": "screenshots", "start": "start", "faq": "faq", "new": "new"}
DOWN = '<svg viewBox="0 0 24 24" aria-hidden="true"><path d="M11 3h2v10.2l3.6-3.6L18 11l-6 6-6-6 1.4-1.4 3.6 3.6zM4 19h16v2H4z"/></svg>'
REDIRECT = """<script>
/* Spanish/Galician/Basque browsers stay on the Spanish page; Catalan, Italian, Greek, Russian, German, French, Portuguese and Thai
   browsers go to their matching language page; other languages go to English. A saved language
   choice wins. Crawlers and link previews stay on this entry page. */
(function(){try{
  var L=["ca","en","it","el","ru","de","fr","pt","th"], t=null, pick=localStorage.getItem("rs_lang");
  if (pick) { if (L.indexOf(pick)<0) return; t=pick; }
  else {
    if (/bot|crawl|spider|slurp|facebookexternalhit|whatsapp|telegram/i.test(navigator.userAgent)) return;
    var l=((navigator.languages&&navigator.languages[0])||navigator.language||"").toLowerCase();
    if (!l || /^(es|gl|eu)\\b/.test(l)) return;
    t=l.slice(0,2); if (L.indexOf(t)<0 || !/^[a-z]{2}\\b/.test(l)) t="en";
  }
  location.replace(t+"/"+location.search+location.hash);
}catch(e){}})();
</script>
"""

# {designs} in the texts: how many the gallery has now. Run this script again after adding designs.
DESIGNS = len(json.loads((SITE / "dashpacks/index.json").read_text(encoding="utf-8"))["packs"])


def page(lang, names):
    t = json.loads((HERE / (lang + ".json")).read_text(encoding="utf-8").replace("{designs}", str(DESIGNS)))
    head = json.loads((HERE / "head.json").read_text(encoding="utf-8"))[lang]
    e = lambda k: html.escape(t[k], quote=False)
    a = lambda k: html.escape(t[k])
    root = "" if lang == "es" else "../"
    first = "Costa Sunset · Mapa" if lang in ("es", "ca") else "Costa Sunset · Map"  # same rule as site/portada.js
    url = "https://ridescreen.app/" + ("" if lang == "es" else lang + "/")
    guide = "guia/" if lang in ("es", "ca") else "guide/"
    watch = {"es": "reloj/", "ca": "rellotge/"}.get(lang, "watch/")
    ios = "ios/" if lang in ("es", "ca", "en") else "../en/ios/"
    privacy = {"es": "privacidad/", "ca": "../privacidad/", "en": "privacy/"}.get(lang, "../en/privacy/")
    compat = root + {"es": "compatibilidad/", "ca": "ca/compatibilitat/", "th": "th/compatibility/"}.get(lang, "en/compatibility/")  # page only in es, ca, en, th
    # The help page (docs/web-help) exists only in Spanish for now.
    more = 'Más respuestas, en la <a href="ayuda/">página de ayuda</a>. ' if lang == "es" else ""
    help_link = '<a href="ayuda/">Ayuda</a>' if lang == "es" else ""
    editor = root + "editor/" + ("" if lang == "es" else "?lang=" + lang)
    shot = lambda n: root + "img/" + ("" if lang == "es" else lang + "/") + n + ".webp"
    ids = IDS_ES if lang in ("es", "ca") else IDS_EN
    kd, km = SIZE.get(lang, [1, 1])
    style = ' style="--kd:%g;--km:%g"' % (kd, km) if (kd, km) != (1, 1) else ""
    badge = ('<a class="insignia" data-ios href="%s"><img src="%simg/appstore-badge-%s.svg" width="162" height="54" alt="%s"></a>'
             % (APP_STORE, root, lang if lang in ("es", "ca") else "en", a("badge_alt")))
    alternates = "\n".join('<link rel="alternate" hreflang="%s" href="https://ridescreen.app/%s">' % (l, "" if l == "es" else l + "/") for l in LANGS)
    menu = "\n".join('        <a href="%s%s" lang="%s" hreflang="%s" data-lang="%s">%s</a>' % (root, "" if l == "es" else l + "/", l, l, l, names[l])
                     for l in LANGS if l != lang)
    h1 = " ".join("<span>%s</span>" % ("" if lang == "th" else " ").join("<em>%s</em>" % html.escape(w, quote=False) for w in line) for line in t["h1"])
    faq = "\n".join("      <details><summary>%s</summary><p>%s</p></details>" % (html.escape(q, quote=False), r.replace("{privacy}", privacy).replace("{guide}", guide))
                    for q, r in t["faq"])
    steps = "\n".join("      <li><b>%s</b>%s</li>" % (html.escape(x, quote=False), html.escape(y, quote=False)) for x, y in t["steps"])
    js = {k: t[k] for k in ("pause", "resume", "dash_alt_day", "dash_alt_night", "design_alt", "a_btn_version", "bike_start", "bike_none", "bike_many",
                            "bike_generic", "bike_125x", "bike_350", "bike_t350x", "bike_368g", "bike_368m", "bike_qj", "bike_qj1", "bike_gpx", "bike_dz3", "bike_ios1", "bike_both", "bike_and", "bike_900", "bike_trk702")}
    js["bike_place"] = "Zontes"
    fonts = "https://fonts.googleapis.com/css2?family=Archivo:wght@400..800" + ("&family=" + FONTS[lang] if lang in FONTS else "") + "&display=swap"
    ld = {"@context": "https://schema.org", "@type": "SoftwareApplication", "name": "RideScreen AA", "operatingSystem": "Android 10+",
          "applicationCategory": "TravelApplication", "description": head["ld"], "url": url, "downloadUrl": APK,
          "offers": {"@type": "Offer", "price": "0", "priceCurrency": "EUR"}, "inLanguage": LANGS, "license": "https://www.gnu.org/licenses/agpl-3.0.html"}
    # Group ride screenshots (real Android 3.0 screens, simulated riders): Spanish for es/ca, the Thai phone for th, English for the rest.
    # The Thai dash still shows an untranslated "To", so Thai uses the English dash.
    new_dash = root + "img/nuevo/cuadro-grupo-%s.webp" % ("es" if lang in ("es", "ca") else "en")
    new_phone = root + "img/nuevo/movil-grupo-%s.webp" % ("es" if lang in ("es", "ca") else "th" if lang == "th" else "en")
    news = "\n".join('      <article><h3>%s</h3><p>%s</p></article>' % (html.escape(x, quote=False), html.escape(y, quote=False)) for x, y in t["new_items"])
    ride = []
    for n, media in enumerate(('<img src="%s" width="540" height="1199" loading="lazy" alt="%s">' % (shot("llave"), a("r1_alt")),
                               '<video id="clip" src="%simg/noche.mp4" poster="%simg/noche.webp" width="608" height="1080" muted loop playsinline preload="none" aria-label="%s"></video>' % (root, root, a("r2_alt")),
                               '<img src="%s" width="540" height="1199" loading="lazy" alt="%s">' % (shot("gasolineras"), a("r3_alt")),
                               '<img src="%s" width="540" height="1199" loading="lazy" alt="%s">' % (shot("viaje"), a("r4_alt"))), 1):
        ride.append('      <article><figure>%s</figure>\n        <h3>%s</h3><p>%s</p></article>' % (media, e("r%d_h" % n), e("r%d_p" % n)))
    return f"""<!doctype html>
<html lang="{lang}" data-modo="dia"{style}>
<head>
<meta charset="utf-8">
<!-- Written by docs/web-home/build.py; do not edit by hand. -->
<style>
html,body{{background:#4FC0EE}}
html[data-modo="noche"],html[data-modo="noche"] body{{background:#25103D}}
html[data-modo="noche"]{{--flood:#25103D;--ink:#FF8F6B}}
</style>
{REDIRECT if lang == "es" else ""}<script>
/* Day or night by the visitor's clock, like the dash does. ?modo=dia|noche forces it. A chosen language is remembered. */
(function(){{var q=/[?&]modo=(dia|noche)/.exec(location.search),h=new Date().getHours();
document.documentElement.dataset.modo=q?q[1]:(h>=8&&h<19?"dia":"noche")}})();
document.addEventListener("click",function(e){{var a=e.target.closest&&e.target.closest("a[data-lang]");if(a){{try{{localStorage.setItem("rs_lang",a.dataset.lang)}}catch(_){{}}}}}});
</script>
<meta name="viewport" content="width=device-width, initial-scale=1, viewport-fit=cover">
<title>{html.escape(head["title"], quote=False)}</title>
<meta name="description" content="{html.escape(head["description"])}">
<link rel="canonical" href="{url}">
{alternates}
<link rel="alternate" hreflang="x-default" href="https://ridescreen.app/">
<link rel="icon" href="{root}img/icon.svg" type="image/svg+xml">
<link rel="icon" href="{root}favicon.png" type="image/png">
<link rel="apple-touch-icon" href="{root}img/icon.png">
<meta property="og:type" content="website">
<meta property="og:url" content="{url}">
<meta property="og:title" content="{html.escape(head["og_title"])}">
<meta property="og:description" content="{html.escape(head["og_description"])}">
<meta property="og:image" content="https://ridescreen.app/img/og.jpg">
<meta property="og:locale" content="{head["locale"]}">
<meta name="twitter:card" content="summary_large_image">
<meta name="theme-color" content="#25103D">
<script type="application/ld+json">
{json.dumps(ld, ensure_ascii=False)}
</script>
<link rel="preconnect" href="https://fonts.googleapis.com">
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link rel="stylesheet" href="{html.escape(fonts)}">
<link rel="stylesheet" href="{root}estilo.css?v={VERSION}">
</head>
<body>
<a class="salto" href="#apps">{e("skip")}</a>

<header class="hero" id="hero">
  <div class="escena entra" id="escena">
    <div class="top">
      <a class="marca" href="#hero"><img src="{root}img/icon.svg" alt="" width="34" height="34">RideScreen</a>
      <nav aria-label="{a("nav_label")}">
        <a href="#apps">{e("nav_apps")}</a>
        <a href="#{ids["bike"]}">{e("nav_bike")}</a>
        <a class="op" href="#{ids["designs"]}">{e("nav_designs")}</a>
        <a class="op" href="{guide}">{e("nav_guide")}</a>
      </nav>
      <details class="idioma"><summary>{e("lang_name")}</summary><div>
{menu}
      </div></details>
    </div>

    <h1>{h1}</h1>

    <div class="mesa">
      <div>
        <p class="lede">{e("lede")}</p>
        <div class="cta" id="cta">
          <a class="btn" data-apk href="{APK}">{DOWN}<span><span class="largo">{e("cta_android_pre")}</span>{e("cta_android")}<small>{e("cta_android_sub")}</small></span></a>
          {badge}
        </div>
        <p class="cifra">{e("downloads")}</p>
      </div>
      <div class="cuadro">
        <div class="bisel"><img id="cara" src="{root}img/hero/costa-sunset-mapa-dia.webp" width="1600" height="832" decoding="sync" fetchpriority="high" alt="{html.escape(t["dash_alt_day"].replace("{name}", first))}"></div>
        <div class="mando">
          <button class="nombre" type="button" title="{a("design_next")}"><span id="nombre">{first}</span><svg viewBox="0 0 20 20" aria-hidden="true"><path d="M7 3l8 7-8 7-1.6-1.8L11.6 10 5.4 4.8z"/></svg></button>
          <div class="fichas" id="fichas" role="group" aria-label="{a("design_group")}"></div>
          <button class="icono" id="pausa" type="button" aria-label="{a("pause")}"><svg viewBox="0 0 20 20" aria-hidden="true"><path d=""/></svg></button>
          <div class="modo" id="modo" role="group" aria-label="{a("light_group")}"><button type="button" data-m="dia">{e("day")}</button><button type="button" data-m="noche">{e("night")}</button></div>
        </div>
      </div>
    </div>
  </div>
</header>

<main>
  <section class="sec nuevo" id="{ids["new"]}">
    <p class="eyebrow">{e("new_eyebrow")}</p>
    <h2>{e("new_h")}</h2>
    <p class="sub">{e("new_p")}</p>
    <figure class="escaparate">
      <div class="pantalla"><img src="{new_dash}" width="1600" height="660" loading="lazy" alt="{a("new_dash_alt")}"></div>
      <div class="tel"><img src="{new_phone}" width="600" height="1050" loading="lazy" alt="{a("new_phone_alt")}"></div>
      <figcaption>{e("new_caption")}</figcaption>
    </figure>
    <div class="novedades">
{news}
    </div>
    <p class="pruebas"><b>{e("new_testing")}</b><span>{e("new_price")}</span></p>
  </section>

  <section class="sec" id="apps">
    <h2>{e("apps_h")}</h2>
    <p class="sub">{e("apps_p")}</p>
    <div class="apps">
      <article class="app">
        <div class="foto"><img src="{root}img/moto-703rr-cuadro.webp" width="900" height="1200" loading="lazy" style="object-position:50% 62%" alt="{a("a_photo_alt")}"></div>
        <div class="txt">
          <h3>{e("a_h")}</h3>
          <dl>
            <dt>{e("row_see")}</dt><dd>{e("a_see")}</dd>
            <dt>{e("row_price")}</dt><dd>{e("a_price")}</dd>
            <dt>{e("row_need")}</dt><dd>{e("a_need")}</dd>
          </dl>
          <div class="acc"><a class="btn" data-apk href="{APK}"><span>{e("a_btn")}<small class="apk-meta">{e("a_btn_sub")}</small></span></a><a href="{guide}">{e("a_link")}</a></div>
        </div>
      </article>
      <article class="app">
        <div class="foto movil"><img src="{root}img/ios/{lang if lang in ("es", "ca") else "en"}-14-home.webp" width="390" height="844" loading="lazy" alt="{a("i_photo_alt")}"></div>
        <div class="txt">
          <h3>{e("i_h")}</h3>
          <dl>
            <dt>{e("row_see")}</dt><dd>{e("i_see")}</dd>
            <dt>{e("row_price")}</dt><dd>{e("i_price")}</dd>
            <dt>{e("row_need")}</dt><dd>{e("i_need")}</dd>
          </dl>
          <div class="acc">{badge}<a href="{ios}">{e("i_link")}</a></div>
        </div>
      </article>
    </div>
  </section>

  <section class="sec" id="{ids["bike"]}">
    <h2>{e("bike_h")}</h2>
    <p class="sub">{e("bike_p")}</p>
    <label class="busca"><span class="oculto">{e("bike_label")}</span><input id="q" type="search" placeholder="{a("bike_placeholder")}" autocomplete="off" spellcheck="false" aria-describedby="dice"></label>
    <p class="dice" id="dice" role="status"></p>
    <ul class="lista" id="lista"></ul>
    <p class="todas"><a href="{compat}">{e("bike_all")} →</a></p>
  </section>

  <section class="sec" id="{ids["ride"]}">
    <h2>{e("ride_h")}</h2>
    <p class="sub">{e("ride_p")}</p>
    <div class="ruta" tabindex="0" role="group" aria-label="{a("ride_label")}">
{chr(10).join(ride)}
    </div>
  </section>

  <section id="{ids["designs"]}">
    <div class="sec">
      <h2>{e("designs_h")}</h2>
      <p class="sub">{e("designs_p")}</p>
      <div class="fila"><a class="btn" href="dashpacks/">{e("designs_btn")}</a><a class="btn borde" href="{editor}">{e("designs_make")}</a></div>
    </div>
    <div class="muro" id="muro"></div>
  </section>

  <div class="sec citas">
    <figure><blockquote>{e("quote1")}</blockquote><figcaption>{e("quote1_by")}</figcaption></figure>
    <figure><blockquote>{e("quote2")}</blockquote><figcaption>{e("quote2_by")}</figcaption></figure>
  </div>

  <section class="sec faq" id="{ids["faq"]}">
    <h2>{e("faq_h")}</h2>
    <div>
{faq}
      <p class="todas">{more}{t["group_line"]}</p>
    </div>
  </section>

  <section class="cierre" id="{ids["start"]}"><div>
    <h2>{e("start_h")}</h2>
    <ol class="pasos">
{steps}
    </ol>
    <div class="cta"><a class="btn" data-apk href="{APK}"><span>{e("cta_android_pre")}{e("cta_android")}</span></a>{badge}</div>
  </div></section>
</main>

<footer class="pie"><div>
  <div class="enlaces"><a href="{guide}">{e("f_guide")}</a>{help_link}<a href="{ios}">iPhone</a><a href="{watch}">{e("f_watch")}</a><a href="dashpacks/">{e("f_designs")}</a><a href="{editor}">{e("f_editor")}</a><a href="https://github.com/mgb1982/ridescreen-aa">{e("f_code")}</a><a href="{privacy}">{e("f_privacy")}</a><a href="https://t.me/ridescreen">Telegram</a><a href="https://ko-fi.com/mgb1982">{e("f_coffee")}</a></div>
  <p>{t["thanks"].replace("{names}", THANKS)}</p>
  <p>{t["based"]}</p>
  <p>{e("legal")}</p>
</div></footer>
<script type="application/json" id="textos">{json.dumps(js, ensure_ascii=False).replace("</", "<\\/")}</script>
<script src="{root}portada.js?v={VERSION}"></script>
</body>
</html>
"""


def check(lang):
    """Same keys, same shapes and same {placeholders} as the Spanish file."""
    ref, t = (json.loads((HERE / (l + ".json")).read_text(encoding="utf-8")) for l in ("es", lang))
    holes = lambda v: sorted(re.findall(r"\{\w+\}|<[^>]+>", json.dumps(v, ensure_ascii=False).replace('\\"', '"')))
    bad = sorted(set(ref) ^ set(t)) + [k for k in ref if k in t and (type(ref[k]) is not type(t[k]) or (isinstance(ref[k], list) and len(ref[k]) != len(t[k])) or holes(ref[k]) != holes(t[k]) or not t[k])]
    if bad:
        raise SystemExit("%s.json: check %s" % (lang, ", ".join(bad)))
    return t["lang_name"]


def main():
    names = {l: check(l) for l in LANGS}
    for l in LANGS:
        out = SITE / ("index.html" if l == "es" else l + "/index.html")
        out.write_text(page(l, names), encoding="utf-8", newline="\n")
        print("wrote", out.relative_to(SITE.parent))


if __name__ == "__main__":
    main()
