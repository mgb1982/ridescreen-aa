"""Vice Neon: an 80s ocean-drive dash (art-deco skyline with neon trims, striped sunset over the water, chrome speed,
a neon-tube tachometer, motel signs and VU meters). Night: neon after sunset; day: pastel Miami. Built by
../build.py; pack units are the 800×416 design space. No game names, logos or official art: the style only."""
import math, random

W, H = 800, 416
HZ = 236                       # horizon / waterline
CX, CY, R = 400, 236, 170      # tachometer tube
A0, A1, RPM_MAX, RED = 196, 344, 14000, 11000
SX, SY = 400, 178              # speed baseline
SIGNS = [(34, 104, 150, 70, "cyan", "COOLANT", "coolant", "°C", 0), (34, 196, 150, 70, "pink", "VOLTAGE", "volt", "V", 1)]
VUS = [(600, 108, 176, "THROTTLE", "throttle"), (600, 190, 176, "ENGINE LOAD", "load")]
SEGS = 20

PAL = {
    "night": dict(sky=[("0", "#0a0220"), (".35", "#2a0b52"), (".7", "#7a1a74"), (".92", "#e8417f"), ("1", "#ff8a4c")],
                  sun=["#fff38a", "#ffb14a", "#ff4d7e", "#ff2e93"], sunglow=.35, stars=90,
                  building="#12052b", windows=["#ffd88a", "#ffb0e6", "#9ff1ff"], win_p=.28,
                  trims=["#19e6ff", "#ff3fb4", "#ffd34a", "#9b5cff"], trim_neon=True,
                  water=["#3a0c4a", "#170634", "#07021a"], refl=.32, water_veil=.45, glitter="#ffb46a",
                  palm="#06010f", palm_line="#1d0b33", tube="#2a1440", tick="#ffd1f0", tick_neon=True,
                  kmh="#ffffff", kmh_neon=True, scan=.16, grain=.09, vig=.6),
    "day": dict(sky=[("0", "#3fb6ff"), (".45", "#9fdcff"), (".78", "#ffd3ea"), ("1", "#ffb88f")],
                sun=["#fffbe0", "#fff0a0", "#ffc27a", "#ff9ab8"], sunglow=.5, stars=0,
                building=None, windows=["#2d6f8f", "#3c5a8a", "#2f8a8a"], win_p=.45,
                trims=["#ffffff", "#ffffff", "#ffffff", "#ffffff"], trim_neon=False,
                water=["#5fd3e0", "#2296bf", "#0e5a82"], refl=.35, water_veil=.15, glitter="#ffffff",
                palm="#163b2a", palm_line="#2a5a40", tube="#3a1f5c", tick="#2b1250", tick_neon=False,
                kmh="#2b1250", kmh_neon=False, scan=.05, grain=.05, vig=.25),
}
PASTELS = ["#ffb3c7", "#9ff0d8", "#ffd59e", "#c7b3ff", "#ffe0f0", "#b3e5ff"]
NEON = {"cyan": "#19e6ff", "pink": "#ff3fb4"}


def P(r, a):
    return CX + r * math.cos(math.radians(a)), CY + r * math.sin(math.radians(a))


def arc(r, s, e):
    x0, y0 = P(r, s); x1, y1 = P(r, e)
    return f'M{x0:.1f} {y0:.1f} A{r} {r} 0 0 1 {x1:.1f} {y1:.1f}'


def defs(k):
    sky = ''.join(f'<stop offset="{o}" stop-color="{c}"/>' for o, c in k["sky"])
    sun = k["sun"]
    return f'''<defs><style>@font-face{{font-family:AB;src:url(fonts/archivo_black.ttf)}}@font-face{{font-family:AX;src:url(fonts/archivo_extrabold.ttf)}}text{{font-family:AX}}</style>
<linearGradient id="sky" x1="0" y1="0" x2="0" y2="1">{sky}</linearGradient>
<linearGradient id="sun" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{sun[0]}"/><stop offset=".45" stop-color="{sun[1]}"/><stop offset=".8" stop-color="{sun[2]}"/><stop offset="1" stop-color="{sun[3]}"/></linearGradient>
<linearGradient id="water" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="{k["water"][0]}"/><stop offset=".4" stop-color="{k["water"][1]}"/><stop offset="1" stop-color="{k["water"][2]}"/></linearGradient>
<linearGradient id="bezel" x1="0" y1="0" x2="0" y2="1"><stop offset="0" stop-color="#e9e3f7"/><stop offset=".5" stop-color="#5b5070"/><stop offset=".52" stop-color="#2a2238"/><stop offset="1" stop-color="#a99bc4"/></linearGradient>
<filter id="b1" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="1.5"/></filter>
<filter id="b3" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="3"/></filter>
<filter id="b8" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur stdDeviation="8"/></filter>
<filter id="neon" x="-50%" y="-50%" width="200%" height="200%"><feGaussianBlur in="SourceGraphic" stdDeviation="2.5" result="a"/><feGaussianBlur in="SourceGraphic" stdDeviation="7" result="b"/><feMerge><feMergeNode in="b"/><feMergeNode in="a"/><feMergeNode in="SourceGraphic"/></feMerge></filter>
<filter id="ripple" x="0" y="0" width="100%" height="100%"><feTurbulence type="fractalNoise" baseFrequency=".004 .09" numOctaves="2" seed="4" result="t"/><feDisplacementMap in="SourceGraphic" in2="t" scale="14" xChannelSelector="R" yChannelSelector="G"/><feGaussianBlur stdDeviation=".8 1.6"/></filter>
<filter id="grain"><feTurbulence type="fractalNoise" baseFrequency="1.4" numOctaves="2" seed="2"/><feColorMatrix values="0 0 0 0 1 0 0 0 0 1 0 0 0 0 1 0 0 0 {k["grain"]} 0"/></filter>
<pattern id="scan" width="4" height="4" patternUnits="userSpaceOnUse"><rect width="4" height="2" fill="#000" opacity="{k["scan"]}"/></pattern>
<radialGradient id="vig" cx="50%" cy="45%" r="75%"><stop offset=".6" stop-color="#000" stop-opacity="0"/><stop offset="1" stop-color="#000" stop-opacity="{k["vig"]}"/></radialGradient>
<clipPath id="sunclip"><rect x="0" y="0" width="{W}" height="{HZ}"/></clipPath>
<mask id="sunstripes"><rect width="{W}" height="{H}" fill="#fff"/>''' + ''.join(f'<rect x="0" y="{y}" width="{W}" height="{h}" fill="#000"/>' for y, h in [(168, 2), (180, 3), (193, 4), (207, 5), (222, 6)]) + '</mask></defs>'


def svg(k, body, w=W, h=H):
    return f'<svg xmlns="http://www.w3.org/2000/svg" width="{w}" height="{h}" viewBox="0 0 {w} {h}">{defs(k)}{body}</svg>'


def scene(k):
    random.seed(11)
    s = [f'<rect width="{W}" height="{HZ}" fill="url(#sky)"/>']
    for _ in range(k["stars"]):
        s.append(f'<circle cx="{random.uniform(0, W):.0f}" cy="{random.uniform(0, 120):.0f}" r="{random.uniform(.4, 1.2):.1f}" fill="#fff" opacity="{random.uniform(.3, .9):.2f}"/>')
    s.append(f'<circle cx="400" cy="{HZ - 6}" r="150" fill="{k["sun"][2]}" opacity="{k["sunglow"]}" filter="url(#b8)"/>')
    s.append(f'<g clip-path="url(#sunclip)" mask="url(#sunstripes)"><circle cx="400" cy="{HZ + 4}" r="104" fill="url(#sun)"/></g>')
    random.seed(3)
    specs = [(0, 58, 120), (58, 40, 96), (98, 64, 150), (162, 36, 110), (198, 50, 132), (248, 30, 84), (278, 30, 70), (308, 26, 38),
             (334, 22, 26), (444, 22, 28), (466, 26, 40), (492, 30, 72), (518, 58, 140), (576, 34, 92), (610, 62, 160),
             (672, 44, 118), (716, 40, 100), (756, 44, 136)]
    for i, (x, w, h) in enumerate(specs):
        top = HZ - h
        fill = k["building"] or PASTELS[i % len(PASTELS)]
        step = f'M{x} {HZ} V{top + 14} H{x + w * .15} V{top + 6} H{x + w * .3} V{top} H{x + w * .7} V{top + 6} H{x + w * .85} V{top + 14} H{x + w} V{HZ}Z'
        s.append(f'<path d="{step}" fill="{fill}"/>')
        if not k["building"]:   # day: soft shading on the right side of each tower
            s.append(f'<rect x="{x + w * .62:.1f}" y="{top + 14}" width="{w * .38:.1f}" height="{h - 14}" fill="#000" opacity=".08"/>')
        for wy in range(int(top + 22), HZ - 6, 9):
            for wx in range(int(x + 5), int(x + w - 6), 8):
                if random.random() < k["win_p"]:
                    s.append(f'<rect x="{wx}" y="{wy}" width="4" height="4" fill="{random.choice(k["windows"])}" opacity="{random.uniform(.4, .9):.2f}"/>')
        trim = f'M{x + 1} {top + 14} H{x + w * .15} V{top + 6} H{x + w * .3} V{top} H{x + w * .7} V{top + 6} H{x + w * .85} V{top + 14} H{x + w - 1}'
        s.append(f'<path d="{trim}" stroke="{k["trims"][i % 4]}" stroke-width="{1.6 if k["trim_neon"] else 1.2}" fill="none" {"filter=\"url(#neon)\"" if k["trim_neon"] else "opacity=\".85\""}/>')
        if i % 3 == 0:
            s.append(f'<line x1="{x + w / 2}" y1="{top}" x2="{x + w / 2}" y2="{top - 14}" stroke="#ddd" stroke-width="1"/><circle cx="{x + w / 2}" cy="{top - 15}" r="1.8" fill="#ff3355" filter="url(#neon)"/>')
    return '\n'.join(s)


def palm(k, x, base, height, lean, flip):
    tx, ty = x + lean, base - height
    c = k["palm"]
    p = [f'<path d="M{x - 5} {base} Q{x + lean * .3} {base - height * .5} {tx - 2} {ty} L{tx + 3} {ty} Q{x + lean * .3 + 7} {base - height * .5} {x + 6} {base}Z" fill="{c}"/>']
    for kk in range(0, int(height), 9):
        yy = base - kk; xx = x + lean * (kk / height) ** 1.3
        p.append(f'<path d="M{xx - 5} {yy} q5 -3 10 0" stroke="{k["palm_line"]}" stroke-width="1.2" fill="none"/>')
    for a, L, curl in [(-170, 70, 18), (-140, 82, 22), (-110, 66, 16), (-75, 60, 14), (-40, 80, 22), (-12, 72, 20), (20, 58, 16), (-200, 56, 14)]:
        a = math.radians(a if flip > 0 else 180 - a)
        ex, ey = tx + L * math.cos(a), ty + L * math.sin(a) + curl
        mx, my = tx + L * .55 * math.cos(a), ty + L * .55 * math.sin(a) - curl * .6
        p.append(f'<path d="M{tx} {ty} Q{mx:.0f} {my:.0f} {ex:.0f} {ey:.0f} Q{mx:.0f} {my + 9:.0f} {tx} {ty + 4}Z" fill="{c}"/>')
        for j in range(1, 9):
            t = j / 9; px = (1 - t) ** 2 * tx + 2 * (1 - t) * t * mx + t * t * ex; py = (1 - t) ** 2 * ty + 2 * (1 - t) * t * my + t * t * ey
            p.append(f'<line x1="{px:.0f}" y1="{py:.0f}" x2="{px + (4 if flip > 0 else -4) * math.sin(a):.0f}" y2="{py + 9:.0f}" stroke="{c}" stroke-width="2"/>')
    return ''.join(p)


def seg_colour(i):
    return "#19e6ff" if i < 12 else "#ffd34a" if i < 16 else "#ff2e5e"


def background(variant):
    k = PAL[variant]
    S = scene(k)
    o = [f'<g>{S}</g>', f'<rect x="0" y="{HZ}" width="{W}" height="{H - HZ}" fill="url(#water)"/>',
         f'<g transform="translate(0 {2 * HZ}) scale(1 -1)" opacity="{k["refl"]}" filter="url(#ripple)">{S}</g>',
         f'<rect x="0" y="{HZ}" width="{W}" height="{H - HZ}" fill="{k["water"][2]}" opacity="{k["water_veil"]}"/>']
    random.seed(5)
    for i in range(26):
        y = HZ + 4 + i * i * .17; w = random.uniform(20, 90) * (1 + i * .04)
        o.append(f'<rect x="{400 - w / 2 + random.uniform(-30, 30):.0f}" y="{y:.0f}" width="{w:.0f}" height="1.6" fill="{k["glitter"]}" opacity="{max(.1, .8 - i * .028):.2f}" filter="url(#b1)"/>')
    o.append(f'<line x1="0" y1="{HZ}" x2="{W}" y2="{HZ}" stroke="#ff8fd1" stroke-width="1" opacity=".7" filter="url(#neon)"/>')
    o += [palm(k, 28, H, 300, 40, 1), palm(k, 778, H, 320, -48, -1), palm(k, 700, H, 230, -20, -1)]
    # tachometer: unlit glass tube, red zone, ticks, numbers (the lit tube is a live arc)
    o.append(f'<path d="{arc(R, A0, A1)}" stroke="{k["tube"]}" stroke-width="9" fill="none" stroke-linecap="round" opacity="{1 if variant == "night" else .55}"/>')
    o.append(f'<path d="{arc(R, A0, A1)}" stroke="#7a5a9a" stroke-width="1" fill="none" opacity=".6" stroke-linecap="round"/>')
    red0 = A0 + (A1 - A0) * RED / RPM_MAX
    o.append(f'<path d="{arc(R + 12, red0, A1)}" stroke="#ff2e5e" stroke-width="2.5" fill="none" filter="url(#neon)" opacity=".9"/>')
    # tachometer marks and numbers: a live "ticks" layer (they follow the bike's scale)
    o.append(f'<text x="400" y="{SY + 26}" font-size="15" letter-spacing="10" text-anchor="middle" fill="{k["kmh"]}" font-style="italic" {"filter=\"url(#neon)\"" if k["kmh_neon"] else ""}>KM/H</text>')
    o.append(f'<rect x="318" y="{SY + 36}" width="164" height="20" rx="10" fill="#0d0420" opacity=".85"/><rect x="318" y="{SY + 36}" width="164" height="20" rx="10" fill="none" stroke="#ffd34a" stroke-width="1" opacity=".7"/>')
    o.append(f'<text x="386" y="{SY + 50}" font-size="11" letter-spacing="3" fill="#ffd34a" filter="url(#neon)">×1000 RPM</text>')
    # motel signs (values are live)
    for x, y, w, h, col, label, *_ in SIGNS:
        c = NEON[col]
        o.append(f'''<rect x="{x + 4}" y="{y + 6}" width="{w}" height="{h}" rx="10" fill="#000" opacity=".55" filter="url(#b3)"/>
<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="10" fill="#14062c" opacity=".9"/>
<rect x="{x + 4}" y="{y + 4}" width="{w - 8}" height="{h - 8}" rx="7" fill="none" stroke="{c}" stroke-width="2" filter="url(#neon)"/>
<rect x="{x + 9}" y="{y + 9}" width="{w - 18}" height="{h - 18}" rx="4" fill="none" stroke="{c}" stroke-width="1" opacity=".5"/>
<text x="{x + 16}" y="{y + 24}" font-size="9" letter-spacing="3" fill="{c}" filter="url(#neon)">{label}</text>''' +
                 ''.join(f'<circle cx="{x + 10 + i * (w - 20) / 9:.0f}" cy="{y - 5}" r="2.2" fill="#ffe9a0" filter="url(#neon)"/>' for i in range(10)))
    # VU meters: chrome bezel, labels, unlit segments (lit ones are revealed live from vu_on.png)
    for x, y, w, label, _ in VUS:
        h = 58
        o.append(f'''<rect x="{x + 4}" y="{y + 6}" width="{w}" height="{h}" rx="8" fill="#000" opacity=".55" filter="url(#b3)"/>
<rect x="{x}" y="{y}" width="{w}" height="{h}" rx="8" fill="url(#bezel)"/><rect x="{x + 3}" y="{y + 3}" width="{w - 6}" height="{h - 6}" rx="6" fill="#0d0420"/>
<text x="{x + 12}" y="{y + 20}" font-size="9" letter-spacing="3" fill="#ffd1f0">{label}</text>''' +
                 ''.join(f'<rect x="{x + 12 + i * ((w - 24) / SEGS):.1f}" y="{y + 30}" width="{(w - 24) / SEGS - 2:.1f}" height="14" rx="1.5" fill="#2a1440"/>' for i in range(SEGS)) +
                 f'<rect x="{x + 3}" y="{y + 3}" width="{w - 6}" height="{(h - 6) / 2:.0f}" rx="6" fill="#fff" opacity=".05"/>')
    o.append(f'<rect width="{W}" height="{H}" fill="url(#scan)"/><rect width="{W}" height="{H}" filter="url(#grain)"/><rect width="{W}" height="{H}" fill="url(#vig)"/>')
    return svg(k, '\n'.join(o))


def vu_sprite():
    w = VUS[0][2] - 24
    k = PAL["night"]
    body = ''.join(f'<rect x="{i * (w / SEGS):.1f}" y="2" width="{w / SEGS - 2:.1f}" height="14" rx="1.5" fill="{seg_colour(i)}"/>' for i in range(SEGS))
    return svg(k, f'<g filter="url(#b3)" opacity=".8">{body}</g><g>{body}</g><rect x="0" y="2" width="{w}" height="6" fill="#fff" opacity=".18"/>', w, 18), w, 18


def assets():
    return {"bg_night.png": (background("night"), W, H), "bg_day.png": (background("day"), W, H), "vu_on.png": vu_sprite()}


def layers(variant):
    night = variant == "night"
    L = [{"type": "image", "src": f"bg_{variant}.png", "x": 0, "y": 0, "w": W, "h": H}]
    L.append({"type": "arc", "bind": "rpm", "cx": CX, "cy": CY, "r": R, "width": 6, "start": A0, "sweep": A1 - A0, "min": 0,
              "max": RPM_MAX, "scale": "rpm", "colors": ["#19e6ff", "#8f8fea", "#ff3fb4"], "glow": {"color": "#c0ff4fd8" if night else "#80ff4fd8", "radius": 7},
              "core": {"color": "#d9ffffff", "width": 1.8}})
    tick = PAL[variant]["tick"]
    L.append({"type": "ticks", "scale": "rpm", "div": 1000, "cx": CX, "cy": CY, "r": R + 26, "start": A0, "sweep": A1 - A0, "size": 13,
              "font": "barlow-bold-italic", "color": "#ee" + tick[1:], "glow": {"color": "#aaff3fb4", "radius": 5} if night else None,
              "tick": {"r1": R + 7, "r2": R + 14, "width": 1.6, "color": "#dd" + tick[1:]},
              "minor": {"r1": R + 7, "r2": R + 10, "width": 1, "color": "#aa" + tick[1:]}, "minorPer": 1})
    if not night: del L[-1]["glow"]
    common = {"type": "text", "bind": "speed", "x": SX, "y": SY, "size": 112, "font": "archivo-black", "align": "center", "skew": -0.22, "maxWidth": 250}
    L.append(dict(common, x=SX + 6, y=SY + 8, color="#e6ff2e93"))
    L.append(dict(common, stroke={"color": "#19e6ff", "width": 6}, glow={"color": "#ff19e6ff" if night else "#9919e6ff", "radius": 9}))
    L.append(dict(common, gradient=["#f4fbff", "#9fd2ff", "#ffffff", "#2b1250", "#b04aa8", "#ffd1f0"], stops=[0, .3, .49, .51, .7, 1],
                  stroke={"color": "#1a0533", "width": 2 if night else 2.6}))
    L.append({"type": "text", "bind": "rpm", "div": 1000, "decimals": 1, "x": 380, "y": SY + 50, "size": 14, "font": "archivo-black",
              "align": "right", "color": "#ffd34a", "glow": {"color": "#ffd34a", "radius": 4}})
    for x, y, w, h, col, _, bind, unit, dec in SIGNS:
        L.append({"type": "text", "bind": bind, "decimals": dec, "unit": unit, "unitSize": 14, "x": x + w - 14, "y": y + h - 14,
                  "size": 30, "font": "archivo-black", "align": "right", "skew": -0.2, "color": "#ffffff",
                  "stroke": {"color": NEON[col], "width": 1}, "glow": {"color": NEON[col], "radius": 6}, "maxWidth": w - 30})
    for x, y, w, _, bind in VUS:
        L.append({"type": "bar", "bind": bind, "min": 0, "max": 100, "x": x + 12, "y": y + 28, "w": w - 24, "h": 18,
                  "src": "vu_on.png", "steps": SEGS})
        L.append({"type": "text", "bind": bind, "unit": "%", "unitSize": 10, "x": x + w - 12, "y": y + 21, "size": 16,
                  "font": "archivo-black", "align": "right", "skew": -0.2, "color": "#ffffff", "glow": {"color": "#ff3fb4", "radius": 4}})
    return L


def manifest():
    return {"format": 1, "id": "vice-neon", "name": "Vice Neon", "names": {"es": "Vice Neon", "ca": "Vice Neon"},
            "author": "RideScreen", "version": 2,
            "night": {"layers": layers("night")}, "day": {"layers": layers("day")}}
