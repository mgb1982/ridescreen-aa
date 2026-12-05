"""Corona: the Christmas dash pack (a fir wreath speedometer, a string of bulbs for the RPM, glass baubles and gift
tags). Available 1 December to 6 January. Built by ../build.py; pack units are the 800×416 design space."""
import math, random

W, H = 800, 416
CX, CY = 400, 196
A0, A1, SPEED_MAX = 135, 405, 240     # speed track
RPM_MAX = 14000
BULBS = 14
BULB_SCALE = 1.35
BULB_COLOURS = ["#ff2a2a", "#25d366", "#ffc021", "#2f8cff", "#ff7a1a"]
BAUBLES = [(92, 116, "bRed", "coolant", "COOLANT", "°C", 0), (176, 214, "bGreen", "volt", "VOLTAGE", "V", 1)]
TAGS = [(592, 112, "THROTTLE", "throttle", -4), (586, 214, "ENGINE LOAD", "load", 3)]
TAG_W, TAG_H = 176, 64

SKY = {
    "night": dict(sky=("#1d3358", "#0e1b36", "#060b1a"), bokeh=("#ffb347", "#ffcf7a", "#ff6b5e", "#7ad0ff", "#ffe1a8"),
                  bokeh_op=(.10, .28), flake="#ffffff", num="#cfe3ff", frost=.85, hole="#0e1b36"),
    "day": dict(sky=("#f4f9ff", "#cfe1f4", "#9dbbe0"), bokeh=("#ffd28a", "#ffe6b8", "#ff9e8a", "#ffffff"),
                bokeh_op=(.18, .38), flake="#ffffff", num="#27466e", frost=.6, hole="#9dbbe0"),
}


def P(r, a, cx=CX, cy=CY):
    return cx + r * math.cos(math.radians(a)), cy + r * math.sin(math.radians(a))


def arc(r, a0, a1):
    x0, y0 = P(r, a0); x1, y1 = P(r, a1)
    return f'M{x0:.1f} {y0:.1f} A{r} {r} 0 {1 if a1 - a0 > 180 else 0} 1 {x1:.1f} {y1:.1f}'


DEFS = '''<defs>
<style>@font-face{font-family:AB;src:url(fonts/archivo_black.ttf)}@font-face{font-family:AX;src:url(fonts/archivo_extrabold.ttf)}text{font-family:AX}</style>
<filter id="blur2" x="-100%" y="-100%" width="300%" height="300%"><feGaussianBlur stdDeviation="2"/></filter>
<filter id="blur6" x="-100%" y="-100%" width="300%" height="300%"><feGaussianBlur stdDeviation="6"/></filter>
<filter id="blur14" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="14"/></filter>
<filter id="soft" x="-20%" y="-20%" width="140%" height="140%"><feGaussianBlur stdDeviation="1.2" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="SourceGraphic"/></feMerge></filter>
<filter id="frost" x="0" y="0" width="100%" height="100%"><feTurbulence type="fractalNoise" baseFrequency=".9" numOctaves="3" seed="3"/><feColorMatrix values="0 0 0 0 .85  0 0 0 0 .93  0 0 0 0 1  0 0 0 1.6 -.75"/></filter>
<filter id="paper"><feTurbulence type="fractalNoise" baseFrequency="1.6" numOctaves="2" seed="9"/><feColorMatrix values="0 0 0 0 .45 0 0 0 0 .3 0 0 0 0 .15 0 0 0 .35 0"/><feComposite in2="SourceGraphic" operator="in"/></filter>
<radialGradient id="frostMask" cx="50%" cy="50%" r="72%"><stop offset=".62" stop-color="#000"/><stop offset="1" stop-color="#fff"/></radialGradient>
<mask id="fm"><rect width="800" height="416" fill="url(#frostMask)"/></mask>
<linearGradient id="goldRing" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="#fff0b8"/><stop offset=".3" stop-color="#c88a1c"/><stop offset=".55" stop-color="#ffe08a"/><stop offset=".8" stop-color="#8a5508"/><stop offset="1" stop-color="#e8b84a"/></linearGradient>
<radialGradient id="face" cx="45%" cy="35%" r="70%"><stop offset="0" stop-color="#1e2c22"/><stop offset=".7" stop-color="#0c140f"/><stop offset="1" stop-color="#050806"/></radialGradient>
<radialGradient id="velvet" cx="40%" cy="30%" r="80%"><stop offset="0" stop-color="#ff4b55"/><stop offset=".5" stop-color="#c3121f"/><stop offset="1" stop-color="#5e0710"/></radialGradient>
<radialGradient id="bRed" cx="36%" cy="30%" r="75%"><stop offset="0" stop-color="#ff8a8a"/><stop offset=".25" stop-color="#e3242f"/><stop offset=".75" stop-color="#7d0a12"/><stop offset="1" stop-color="#3a0307"/></radialGradient>
<radialGradient id="bGreen" cx="36%" cy="30%" r="75%"><stop offset="0" stop-color="#8af0b4"/><stop offset=".25" stop-color="#1a9a55"/><stop offset=".75" stop-color="#0a4a28"/><stop offset="1" stop-color="#03200f"/></radialGradient>
<linearGradient id="cap" x1="0" x2="1"><stop offset="0" stop-color="#7a5310"/><stop offset=".3" stop-color="#ffe7a0"/><stop offset=".55" stop-color="#c58a1c"/><stop offset="1" stop-color="#5c3d08"/></linearGradient>
<linearGradient id="kraft" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#e9d2a8"/><stop offset="1" stop-color="#c9a86e"/></linearGradient>
<pattern id="cane" width="14" height="14" patternUnits="userSpaceOnUse" patternTransform="rotate(-45)"><rect width="14" height="14" fill="#fff6ee"/><rect width="7" height="14" fill="#d61f2c"/></pattern>
<linearGradient id="shade" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#fff" stop-opacity=".55"/><stop offset=".45" stop-color="#fff" stop-opacity="0"/><stop offset="1" stop-color="#000" stop-opacity=".35"/></linearGradient>
<linearGradient id="drift" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#f4f9ff"/><stop offset=".5" stop-color="#c9dcf2"/><stop offset="1" stop-color="#8fa9cc"/></linearGradient>
</defs>'''


def svg(body, w=W, h=H):
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}">{DEFS}{body}</svg>'


def bulb_anchor(i):
    """Centre and angle of bulb i hanging from the scalloped wire (shared by the picture and the manifest)."""
    anchors = [P(166, 195 + x * (150 / BULBS)) for x in range(BULBS + 1)]
    (x0, y0), (x1, y1) = anchors[i], anchors[i + 1]
    mx, my = (x0 + x1) / 2, (y0 + y1) / 2
    nx, ny = CX - mx, CY - my; n = math.hypot(nx, ny); nx, ny = nx / n, ny / n
    return anchors, mx, my, nx, ny, math.degrees(math.atan2(ny, nx)) - 90


SAG = 14
# Bulb sprite: local box x -22..22, y -8..48 (before BULB_SCALE); the socket is at the origin.
BX0, BY0, BW, BH = -22, -8, 44, 56


def bulb_shape(colour, lit):
    if lit:
        return (f'<ellipse cx="0" cy="16" rx="13" ry="16" fill="{colour}" opacity=".6" filter="url(#blur6)"/>'
                f'<rect x="-4" y="-2" width="8" height="7" rx="1.5" fill="#1f3a22"/><path d="M-5.5 6 C-7 13 -5 21 0 24 C5 21 7 13 5.5 6Z" fill="{colour}"/>'
                f'<path d="M-3 8 C-4 13 -3 18 -1 20" stroke="#fff" stroke-width="1.6" fill="none" opacity=".8" stroke-linecap="round"/><circle cx="0" cy="14" r="2.2" fill="#fff" opacity=".9"/>')
    return (f'<rect x="-4" y="-2" width="8" height="7" rx="1.5" fill="#1f3a22"/><path d="M-5.5 6 C-7 13 -5 21 0 24 C5 21 7 13 5.5 6Z" fill="{colour}" opacity=".22"/>'
            f'<path d="M-5.5 6 C-7 13 -5 21 0 24 C5 21 7 13 5.5 6Z" fill="none" stroke="#fff" stroke-opacity=".25"/><path d="M-3 8 C-4 13 -3 18 -1 20" stroke="#fff" stroke-width="1.2" fill="none" opacity=".35"/>')


def background(variant):
    k = SKY[variant]
    random.seed(7)
    o = [f'<radialGradient id="sky" cx="50%" cy="45%" r="75%"><stop offset="0" stop-color="{k["sky"][0]}"/><stop offset=".55" stop-color="{k["sky"][1]}"/><stop offset="1" stop-color="{k["sky"][2]}"/></radialGradient>',
         '<rect width="800" height="416" fill="url(#sky)"/>']
    for _ in range(38):
        x = random.uniform(0, W); y = random.uniform(150, 330); r = random.uniform(6, 22)
        o.append(f'<circle cx="{x:.0f}" cy="{y:.0f}" r="{r:.0f}" fill="{random.choice(k["bokeh"])}" opacity="{random.uniform(*k["bokeh_op"]):.2f}" filter="url(#blur6)"/>')
    for _ in range(140):
        o.append(f'<circle cx="{random.uniform(0, W):.0f}" cy="{random.uniform(0, H):.0f}" r="{random.uniform(.6, 1.3):.1f}" fill="{k["flake"]}" opacity="{random.uniform(.35, .7):.2f}"/>')
    o.append(f'<circle cx="{CX}" cy="{CY + 6}" r="150" fill="#000" opacity="{.55 if variant == "night" else .3}" filter="url(#blur14)"/>')
    # wreath: needles, frost, cones, berries, small baubles
    greens = ["#0b3d22", "#0f4a2a", "#145c33", "#1b6e3d", "#0a3320", "#22804a", "#2f9a58"]
    needles = []
    for _ in range(2600):
        a = random.uniform(0, 360); r = random.uniform(110, 146); x, y = P(r, a)
        t = math.radians(a + 90 + random.uniform(-55, 55)); L = random.uniform(7, 15)
        depth = (r - 110) / 36
        c = greens[min(6, int(random.random() * 4 + (1 - abs(depth - .45)) * 3))]
        needles.append(f'<line x1="{x:.1f}" y1="{y:.1f}" x2="{x + L * math.cos(t):.1f}" y2="{y + L * math.sin(t):.1f}" stroke="{c}" stroke-width="{random.uniform(1.1, 2):.1f}" stroke-linecap="round"/>')
    o.append('<g>' + ''.join(needles) + '</g>')
    for _ in range(260):
        a = random.uniform(180, 360); x, y = P(random.uniform(118, 146), a)
        o.append(f'<circle cx="{x:.1f}" cy="{y - 1:.1f}" r="{random.uniform(.7, 1.8):.1f}" fill="#eef6ff" opacity="{random.uniform(.5, .95):.2f}"/>')
    for a in [150, 212, 268, 322, 28, 92]:
        x, y = P(140, a)
        o.append(f'<g transform="translate({x:.0f},{y:.0f}) rotate({a + 90})"><ellipse rx="7" ry="11" fill="#5a3418"/>' +
                 ''.join(f'<path d="M{-6 + j % 3 * 4} {-8 + j // 3 * 5} q2 3 4 0" stroke="#2c170a" stroke-width="1.2" fill="none"/>' for j in range(9)) +
                 '<ellipse rx="7" ry="11" fill="url(#shade)" opacity=".5"/></g>')
    for a in range(0, 360, 23):
        x, y = P(random.uniform(122, 140), a + random.uniform(-6, 6))
        for _ in range(3):
            bx, by = x + random.uniform(-5, 5), y + random.uniform(-5, 5)
            o.append(f'<circle cx="{bx:.1f}" cy="{by:.1f}" r="3.2" fill="#c8121c"/><circle cx="{bx - 1:.1f}" cy="{by - 1.1:.1f}" r="1" fill="#ffd0d0"/>')
    for a, c in [(195, "#d6a020"), (245, "#c3121f"), (300, "#d6a020"), (345, "#1a7ac9"), (118, "#c3121f"), (62, "#d6a020")]:
        x, y = P(133, a)
        o.append(f'<circle cx="{x:.0f}" cy="{y:.0f}" r="7.5" fill="{c}"/><circle cx="{x:.0f}" cy="{y:.0f}" r="7.5" fill="url(#shade)"/><circle cx="{x - 2.5:.0f}" cy="{y - 2.8:.0f}" r="2" fill="#fff" opacity=".85"/>')
    # dial: gold bezel, dark glass face, speed track, ticks, numbers, fixed labels
    o.append(f'<circle cx="{CX}" cy="{CY}" r="108" fill="url(#goldRing)"/><circle cx="{CX}" cy="{CY}" r="102" fill="url(#face)"/>'
             f'<circle cx="{CX}" cy="{CY}" r="102" fill="none" stroke="#000" stroke-opacity=".6" stroke-width="3"/>')
    o.append(f'<path d="{arc(92, A0, A1)}" stroke="#2a2410" stroke-width="7" fill="none" stroke-linecap="round"/>')
    for v in range(0, SPEED_MAX + 1, 10):
        a = A0 + (A1 - A0) * v / SPEED_MAX; major = v % 40 == 0
        x1, y1 = P(84 if major else 87, a); x2, y2 = P(78 if major else 83, a)
        o.append(f'<line x1="{x1:.1f}" y1="{y1:.1f}" x2="{x2:.1f}" y2="{y2:.1f}" stroke="#e8c370" stroke-width="{2 if major else 1}" opacity="{1 if major else .6}"/>')
        if major:
            tx, ty = P(66, a)
            o.append(f'<text x="{tx:.1f}" y="{ty + 3.5:.1f}" font-size="10" fill="#e8c370" text-anchor="middle">{v}</text>')
    o.append(f'<text x="{CX}" y="{CY + 40}" font-size="11" letter-spacing="4" text-anchor="middle" fill="#e8c370">KM/H</text>')
    o.append(f'<text x="{CX - 12}" y="{CY + 76}" font-size="10" letter-spacing="2" fill="#cfe3ff">×1000 RPM</text>')
    o.append(f'<path d="M{CX - 88} {CY - 30} A100 100 0 0 1 {CX + 70} {CY - 72} Q{CX} {CY - 60} {CX - 88} {CY - 30}Z" fill="#fff" opacity=".07"/>')
    # string of bulbs: wire + unlit bulbs (the lit ones are lamps in the manifest)
    anchors, *_ = bulb_anchor(0)
    wire = f'M{anchors[0][0]:.1f} {anchors[0][1]:.1f}'
    for i in range(BULBS):
        _, mx, my, nx, ny, ang = bulb_anchor(i)
        wire += f' Q{mx + nx * SAG * 2:.1f} {my + ny * SAG * 2:.1f} {anchors[i + 1][0]:.1f} {anchors[i + 1][1]:.1f}'
    o.append(f'<path d="{wire}" stroke="#0a120c" stroke-width="2.2" fill="none"/>')
    for i in range(BULBS):
        _, mx, my, nx, ny, ang = bulb_anchor(i)
        o.append(f'<g transform="translate({mx + nx * SAG:.1f},{my + ny * SAG:.1f}) rotate({ang:.1f}) scale({BULB_SCALE})">{bulb_shape(BULB_COLOURS[i % 5], False)}</g>')
    for k2 in range(0, BULBS + 1, 2):
        tx, ty = P(180, 195 + k2 * (150 / BULBS))
        o.append(f'<text x="{tx:.1f}" y="{ty + 3:.1f}" font-size="10" text-anchor="middle" fill="{k["num"]}" opacity=".8">{k2}</text>')
    # velvet bow
    o.append(f'''<g transform="translate({CX},{CY + 138})" filter="url(#soft)">
<path d="M-6 6 L-26 46 L-12 42 L-4 52 L2 10Z" fill="#8e0b16"/><path d="M6 6 L28 44 L14 41 L8 52 L-1 10Z" fill="#a50f1b"/>
<path d="M0 0 C-20 -26 -58 -24 -54 -2 C-50 18 -16 12 0 0Z" fill="url(#velvet)"/><path d="M0 0 C20 -26 58 -24 54 -2 C50 18 16 12 0 0Z" fill="url(#velvet)"/>
<ellipse rx="11" ry="9" fill="#b80f1c"/><ellipse rx="11" ry="9" fill="url(#shade)"/></g>''')
    # hanging glass baubles (values are live text)
    for x, y, grad, _, label, _, _ in BAUBLES:
        o.append(f'''<line x1="{x}" y1="0" x2="{x}" y2="{y - 50}" stroke="#d9b24c" stroke-width="1.2"/>
<ellipse cx="{x + 6}" cy="{y + 8}" rx="46" ry="44" fill="#000" opacity=".45" filter="url(#blur6)"/>
<rect x="{x - 9}" y="{y - 54}" width="18" height="12" rx="2" fill="url(#cap)"/>{''.join(f'<line x1="{x - 9 + q * 3}" y1="{y - 54}" x2="{x - 9 + q * 3}" y2="{y - 42}" stroke="#5c3d08" stroke-width=".7"/>' for q in range(1, 6))}
<circle cx="{x}" cy="{y}" r="44" fill="url(#{grad})"/>
<path d="M{x - 40} {y - 6} Q{x} {y + 10} {x + 40} {y - 6}" stroke="#ffe7a0" stroke-width="1.5" fill="none" opacity=".55"/>
<ellipse cx="{x - 15}" cy="{y - 20}" rx="13" ry="8" fill="#fff" opacity=".38" transform="rotate(-35 {x - 15} {y - 20})"/>
<rect x="{x + 14}" y="{y - 26}" width="7" height="9" fill="#fff" opacity=".22" transform="rotate(-20 {x + 17} {y - 22})"/>
<path d="M{x + 30} {y + 22} A40 40 0 0 1 {x + 8} {y + 40}" stroke="#fff" stroke-width="2" fill="none" opacity=".25"/>
<text x="{x}" y="{y + 17}" font-size="8.5" letter-spacing="2" text-anchor="middle" fill="#fff" opacity=".85">{label}</text>''')
    # kraft gift tags (value and candy-cane bar are live)
    for x, y, label, _, rot in TAGS:
        w, h = TAG_W, TAG_H
        shape = f'M{x} {y} l12 -16 h{w - 12} a6 6 0 0 1 6 6 v{h - 12} a6 6 0 0 1 -6 6 h-{w - 12} l-12 -16 z'
        o.append(f'''<g transform="rotate({rot} {x} {y})">
<path d="{shape}" fill="#000" opacity=".45" filter="url(#blur6)" transform="translate(4 6)"/>
<path d="{shape}" fill="url(#kraft)"/><path d="{shape}" fill="#fff" filter="url(#paper)"/>
<circle cx="{x + 14}" cy="{y}" r="4.5" fill="{k["hole"]}" stroke="#b08a4a" stroke-width="2"/>
<path d="M{x + 14} {y} C{x + 4} {y - 10} {x + 2} {y - 30} {x + 8} {y - 60}" stroke="#d8c7a0" stroke-width="1.4" fill="none"/>
<text x="{x + 30}" y="{y - 1}" font-size="8.5" letter-spacing="1.5" fill="#6a4a1e">{label}</text>
<rect x="{x + 30}" y="{y + 10}" width="{w - 30}" height="10" rx="5" fill="#6a4a1e" opacity=".25"/></g>''')
    random.seed(17)
    for _ in range(26):
        o.append(f'<circle cx="{random.uniform(0, W):.0f}" cy="{random.uniform(0, 330):.0f}" r="{random.uniform(1.8, 3.6):.1f}" fill="#fff" opacity="{random.uniform(.5, .9):.2f}" filter="url(#soft)"/>')
    o.append('<path d="M0 296 C60 284 120 300 170 304 C230 310 280 318 330 324 C380 330 420 330 470 324 C530 318 600 304 660 298 C720 292 760 286 800 290 L800 416 L0 416Z" fill="url(#drift)"/>')
    for _ in range(70):
        o.append(f'<circle cx="{random.uniform(0, W):.0f}" cy="{random.uniform(300, 330):.0f}" r="{random.uniform(.5, 1.4):.1f}" fill="#fff"/>')
    o.append(f'<rect width="800" height="416" filter="url(#frost)" mask="url(#fm)" opacity="{k["frost"]}"/>')
    return svg(''.join(o))


def bulb_sprite(colour):
    w, h = BW * BULB_SCALE, BH * BULB_SCALE
    return svg(f'<g transform="scale({BULB_SCALE}) translate({-BX0},{-BY0})">{bulb_shape(colour, True)}</g>', w, h), w, h


def cane_sprite():
    w = TAG_W - 30
    return svg(f'<rect width="{w}" height="10" rx="5" fill="url(#cane)"/><rect width="{w}" height="10" rx="5" fill="url(#shade)"/>', w, 10), w, 10


def assets():
    a = {"bg_night.png": (background("night"), W, H), "bg_day.png": (background("day"), W, H), "cane.png": cane_sprite()}
    for c in sorted(set(BULB_COLOURS)):
        a[f"bulbs/{c[1:]}.png"] = bulb_sprite(c)
    return a


def layers(variant):
    L = [{"type": "image", "src": f"bg_{variant}.png", "x": 0, "y": 0, "w": W, "h": H}]
    # lit bulbs: lamp i is drawn rotated round its own centre, so place that centre where the picture had it
    items = []
    bw, bh = BW * BULB_SCALE, BH * BULB_SCALE
    for i in range(BULBS):
        _, mx, my, nx, ny, ang = bulb_anchor(i)
        sx, sy = mx + nx * SAG, my + ny * SAG                 # socket
        lx, ly = (BX0 + BW / 2) * BULB_SCALE, (BY0 + BH / 2) * BULB_SCALE   # sprite centre in local units
        t = math.radians(ang)
        cx = sx + lx * math.cos(t) - ly * math.sin(t); cy = sy + lx * math.sin(t) + ly * math.cos(t)
        items.append({"x": round(cx - bw / 2, 2), "y": round(cy - bh / 2, 2), "w": round(bw, 2), "h": round(bh, 2),
                      "rot": round(ang, 2), "on": f"bulbs/{BULB_COLOURS[i % 5][1:]}.png"})
    L.append({"type": "lamps", "bind": "rpm", "min": 0, "max": RPM_MAX, "items": items})
    L.append({"type": "arc", "bind": "speed", "cx": CX, "cy": CY, "r": 92, "width": 7, "start": A0, "sweep": A1 - A0,
              "min": 0, "max": SPEED_MAX, "color": "#ffcf5a", "glow": {"color": "#c0ffcf5a", "radius": 8},
              "dot": {"color": "#fff6d6", "r": 5, "glow": {"color": "#ffffe08a", "radius": 6}}})
    L.append({"type": "text", "bind": "speed", "x": CX, "y": CY + 22, "size": 70, "font": "archivo-black", "align": "center",
              "maxWidth": 112, "color": "#99000000", "glow": {"color": "#80000000", "radius": 3}})
    L.append({"type": "text", "bind": "speed", "x": CX, "y": CY + 20, "size": 70, "font": "archivo-black", "align": "center",
              "maxWidth": 112,
              "gradient": ["#fff6d6", "#ffd56a", "#d79a24", "#ffe9a8", "#a8680e"], "stops": [0, .38, .55, .62, 1],
              "stroke": {"color": "#5a3a06", "width": 1}})
    L.append({"type": "text", "bind": "rpm", "div": 1000, "decimals": 1, "x": CX - 18, "y": CY + 76, "size": 13,
              "font": "archivo-black", "align": "right", "color": "#ffffff"})
    for x, y, _, bind, _, unit, _ in BAUBLES:
        L.append({"type": "text", "bind": bind, "decimals": 1 if bind == "volt" else 0, "unit": unit, "unitSize": 12,
                  "x": x, "y": y + 2, "size": 24, "font": "archivo-black", "align": "center", "color": "#ffffff",
                  "glow": {"color": "#a0000000", "radius": 3}})
    for x, y, _, bind, rot in TAGS:
        L.append({"type": "bar", "bind": bind, "min": 0, "max": 100, "x": x + 30, "y": y + 10, "w": TAG_W - 30, "h": 10,
                  "src": "cane.png", "rot": rot, "rx": x, "ry": y})
        L.append({"type": "text", "bind": bind, "unit": "%", "unitSize": 11, "x": x + TAG_W, "y": y + 2, "size": 22,
                  "font": "archivo-black", "align": "right", "color": "#8e0b16", "rot": rot, "rx": x, "ry": y})
    return L


def manifest():
    return {"format": 1, "id": "corona", "name": "Corona", "names": {"es": "Corona navideña", "ca": "Corona de Nadal", "en": "Christmas wreath"},
            "author": "RideScreen", "version": 1, "available": {"from": "12-01", "until": "01-06"},
            "night": {"layers": layers("night")}, "day": {"layers": layers("day")}}
