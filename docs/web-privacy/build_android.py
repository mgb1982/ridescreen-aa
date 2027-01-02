"""Builds the Android privacy pages from android-es.md and android-en.md, with the head and look of the iPhone ones.

    py -3 docs/web-privacy/build_android.py

https://ridescreen.app/privacidad/android/ is linked from the app and from the Google Play listing: never move it.
"""
import html, pathlib, re

HERE = pathlib.Path(__file__).resolve().parent
SITE = HERE.parents[1] / "site"
L = {
    "es": dict(src="privacidad", out="privacidad/android", other="../../en/privacy/android/",
        h1=("Política de privacidad", "de RideScreen para Android"),
        title="Política de privacidad de RideScreen para Android",
        desc="Qué permisos pide RideScreen para Android, qué datos se quedan en tu móvil y qué conexiones a internet hace. Sin cuentas ni anuncios.",
        ids=["resumen", "google-play", "permisos", "movil", "llave", "conexiones", "servidor", "borrar", "menores", "cambios"],
        idx=["En resumen", "Google Play", "Permisos", "En tu móvil", "Caja sin llave", "Conexiones", "Nuestro servidor", "Borrar tus datos", "Menores", "Cambios"],
        ios="Política de privacidad de RideScreen para iPhone",
        legal="RideScreen para Android es una app independiente: no es oficial ni está afiliada con ningún fabricante de motos ni con Google. Android y Android Auto son marcas de Google LLC. Úsala con responsabilidad: la vista, siempre en la carretera."),
    "en": dict(src="en/privacy", out="en/privacy/android", other="../../../privacidad/android/",
        h1=("RideScreen for Android", "privacy policy"),
        title="RideScreen for Android privacy policy",
        desc="Which permissions RideScreen for Android asks for, what data stays on your phone and which internet connections it makes. No accounts or ads.",
        ids=["summary", "google-play", "permissions", "phone", "keyless", "connections", "server", "deletion", "children", "changes"],
        idx=["In short", "Google Play", "Permissions", "On your phone", "Keyless box", "Connections", "Our server", "Deleting your data", "Children", "Changes"],
        ios="RideScreen for iPhone privacy policy",
        legal="RideScreen for Android is an independent app: it is not official and is not affiliated with any motorcycle maker or with Google. Android and Android Auto are trademarks of Google LLC. Use it responsibly: eyes always on the road."),
}
MAIL = "hola@ridescreen.app"


def inline(s):
    s = html.escape(s, quote=False)
    s = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", s)
    s = re.sub(r"`(.+?)`", r"<code>\1</code>", s)
    return s.replace(MAIL, f'<a href="mailto:{MAIL}">{MAIL}</a>')


def table(rows):
    cells = [[inline(c.strip()) for c in r.strip().strip("|").split("|")] for r in rows]
    head, body = cells[0], cells[2:]
    assert all(len(r) == len(head) for r in body), "a table row has the wrong number of cells"
    lab = (lambda i: f' data-app="{head[i]}"') if len(head) > 2 else (lambda i: "")   # on phones each cell says its column
    return ('<table class="cmp permisos"><thead><tr>' + "".join(f'<th scope="col">{h}</th>' for h in head) + "</tr></thead><tbody>"
            + "".join("<tr><td><strong>" + r[0] + "</strong></td>" + "".join(f"<td{lab(i)}>{c}</td>" for i, c in enumerate(r) if i) + "</tr>" for r in body)
            + "</tbody></table>")


def blocks(text, check=False):
    out = []
    for b in re.split(r"\n\s*\n", text.strip()):
        rows = b.split("\n")
        if rows[0].startswith("|"):
            out.append(table(rows))
        elif rows[0].startswith("- "):
            assert all(r.startswith("- ") for r in rows), rows
            ul = "<ul>" + "".join(f"<li>{inline(r[2:])}</li>" for r in rows) + "</ul>"
            out.append(f'<div class="check">{ul}</div>' if check else ul.replace("<ul>", '<ul class="puntos">'))
        else:
            assert not re.match(r"[#>*]\s|\d+\. ", b), "markdown this script does not know: " + b[:60]
            out.append(f"<p>{inline(' '.join(rows))}</p>")
    return "\n".join(out)


def section(text, sid, check):
    title, _, rest = text.partition("\n")
    first, *subs = re.split(r"^### ", rest, flags=re.M)
    body = blocks(first, check) if first.strip() else ""
    for s in subs:
        h, _, t = s.partition("\n")
        body += f'\n<article class="apartado"><h3>{inline(h.strip())}</h3>{blocks(t)}</article>'
    return f'  <section id="{sid}">\n    <div class="cab"><h2>{inline(title.strip())}</h2></div>\n    <div class="cont">{body}</div>\n  </section>\n'


def build(lang):
    c = L[lang]
    md = (HERE / f"android-{lang}.md").read_text(encoding="utf-8").replace("\r\n", "\n")
    intro, *secs = re.split(r"^## ", md, flags=re.M)
    title, lede, date, *more = [p for p in re.split(r"\n\s*\n", intro.strip())]
    assert title == "# " + " ".join(c["h1"]), title
    assert len(secs) == len(c["ids"]), "sections changed: update ids and idx"
    page = (SITE / c["src"] / "index.html").read_text(encoding="utf-8").replace("\r\n", "\n")
    here, there = f'https://ridescreen.app/{c["src"]}/', f'https://ridescreen.app/{c["out"]}/'
    top, rest = page.split("<h1>", 1)
    foot = rest[rest.index('<footer class="pie">'):]
    # one folder deeper than the iPhone page
    deeper = lambda s: re.sub(r'(href="|src="|url\()\.\./', r"\1../../", s)
    top, foot = deeper(top), deeper(foot)
    top = re.sub(r"<title>.*?</title>", f'<title>{c["title"]}</title>', top)
    top = re.sub(r'(<meta name="description" content=")[^"]*', lambda m: m[1] + c["desc"], top)
    top = re.sub(r'<link rel="canonical"[^>]*>', f'<link rel="canonical" href="{there}">', top)
    top = re.sub(r'<link rel="alternate" hreflang="es"[^\n]*', '<link rel="alternate" hreflang="es" href="https://ridescreen.app/privacidad/android/"><link rel="alternate" hreflang="en" href="https://ridescreen.app/en/privacy/android/">', top)
    top, n = re.subn(r'(<details class="idioma">.*?<a href=")[^"]*', lambda m: m[1] + c["other"], top)
    assert n == 1 and f'"{here}"' not in top
    foot = re.sub(r"<p>.*?</p>", f'<p>{c["legal"]}</p>', foot, count=1)
    foot, n = re.subn(r'href="[^"]*(?:privacidad|en/privacy)/"', 'href="./"', foot)
    assert n == 1
    idx = "".join(f'<li><a href="#{i}">{t}</a></li>' for i, t in zip(c["ids"], c["idx"]))
    label = re.search(r'<nav aria-label="([^"]*)"><ul class="indice">', page)[1]
    out = (top + f'<h1>{c["h1"][0]} <span>{c["h1"][1]}</span></h1>\n<p class="lede">{inline(lede)}</p>\n<p class="facts">{inline(date)}</p>\n'
           + "".join(f'<p class="facts">{inline(p)}</p>\n' for p in more)
           + f'<p class="facts"><a href="../">{c["ios"]}</a></p>\n<nav aria-label="{label}"><ul class="indice">{idx}</ul></nav>\n    </div>\n  </div>\n</header>\n\n<main class="pagina" id="contenido">\n'
           + "".join(section(s, i, k == 0) for k, (s, i) in enumerate(zip(secs, c["ids"]))) + "</main>\n\n" + foot)
    p = SITE / c["out"] / "index.html"
    p.parent.mkdir(parents=True, exist_ok=True)
    p.write_text(out, encoding="utf-8", newline="\n")
    print("wrote", p.relative_to(SITE))


for lang in L:
    build(lang)
