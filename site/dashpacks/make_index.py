#!/usr/bin/env python3
"""Rebuilds index.json, the machine-readable catalogue of the dash packs in this folder.

Run:  py -3 -I -X utf8 make_index.py   (standard library only; run it from anywhere)

For every <id>.rsdash it reads dash.json inside the zip (id, version, name, names, author, and whether a design has a
"screen" layer = map inside), the file size and the sha256. Hand-written fields are kept from the existing
index.json and never overwritten: description, platforms, and any extra language of name. A pack seen for the first
time gets the texts in SEED below when it has them, else no description and platforms ["android"] (a pack is only
offered on iOS after somebody has checked it by hand). Running it twice changes nothing ("updated" only moves when
something else changed).
"""
import datetime
import hashlib
import json
import os
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
INDEX = os.path.join(HERE, "index.json")

# Texts of the web page (index.html, Spanish), used only the first time a pack appears.
SEED = {
    "corona": {
        "es": "Corona de abeto, guirnalda de bombillas que se encienden con las revoluciones y bolas de cristal. De día y de noche. Se puede elegir del 1 de diciembre al 6 de enero.",
        "platforms": ["android", "ios"]},
    "vice-neon": {
        "es": "Ciudad art déco con neones, atardecer sobre el agua y velocidad cromada. De día y de noche.",
        "platforms": ["android", "ios"]},
    "costa-sunset": {
        "es": "Ciudad costera al atardecer con palmeras y flamencos, minimapa con sus tres barras, estrellas que se encienden con las revoluciones y contador verde. De día y de noche.",
        "platforms": ["android", "ios"]},
    "escuela-magia": {
        "es": "Castillo de piedra bajo la luna, astrolabio de latón donde una varita marca las revoluciones, velas flotantes para el acelerador y frascos de poción. De día, un mapa de pergamino.",
        "platforms": ["android", "ios"]},
    "mundo-bloques": {
        "es": "Mundo de bloques en pixel art: corazones para el acelerador, barra de experiencia para las revoluciones e inventario que se llena con la velocidad. De día y de noche.",
        "platforms": ["android", "ios"]},
    "casita-gatuna": {
        "es": "Para los peques: un arcoíris que dibuja la cabeza de un gato marca las revoluciones, con huellitas y estrellas que se encienden. De día y de noche.",
        "platforms": ["android", "ios"]},
    "original": {
        "es": "De Pablo: banda de revoluciones curva que se pone en rojo a partir de 9.000 rpm, velocidad grande y franja de datos, también sin OBD. Escala fija de 0 a 10.000 rpm. De día y de noche.",
        "platforms": ["android"]},
    "cronografo": {
        "es": "Dos esferas de cronógrafo en acero con guilloché, subesferas para temperatura, voltaje, acelerador y carga, y una ventana central para Android Auto o el mapa. De día, esferas plateadas.",
        "platforms": ["android"]},
    "carbono-gt": {
        "es": "Fibra de carbono y rojo anodizado: cuentarrevoluciones en arco, luces de cambio, velocidad en grande y una ventana central para Android Auto o el mapa. De día, titanio cepillado.",
        "platforms": ["android"]},
    "cabina": {
        "es": "Cabina de avión: pantalla central para Android Auto o el mapa, columnas de velocidad y revoluciones, datos del motor en verde y rumbo, altitud y hora a la derecha. De día y de noche.",
        "platforms": ["android"]},
    "vatios": {
        "es": "Frontal de amplificador de los 70: dos vúmetros de aguja para revoluciones y acelerador, velocidad en un visor verde, aluminio cepillado y nogal. De día y de noche.",
        "platforms": ["android"]},
    "tinta": {
        "es": "Pintura a la aguada: montañas entre la niebla, sol rojo y las revoluciones en una pincelada que crece alrededor de la velocidad. De noche, tinta clara sobre papel añil.",
        "platforms": ["android"]},
    "rally-raid": {
        "es": "Torre de navegación en las dunas: libro de ruta con parcial, media y máxima, velocidad en grande y seis casillas de tripmaster. Casi todo sale del móvil, así que luce también sin OBD.",
        "platforms": ["android"]},
    "cartel": {
        "es": "Un cartel tipográfico: la velocidad ocupa toda la pantalla en negro, con una columna roja para revoluciones, temperatura, voltaje y acelerador. De noche, en negativo.",
        "platforms": ["android"]},
    "pulso": {
        "es": "El motor en un monitor: una onda que late más rápido y más fuerte según suben las revoluciones, y se pone roja cerca del corte. De día, papel milimetrado de registro.",
        "platforms": ["android"]},
    "orbita": {
        "es": "Un sistema solar: la velocidad es el sol, las revoluciones un cometa que recorre su órbita y cada dato un planeta. De día, un atlas de estrellas a tinta y oro.",
        "platforms": ["android"]},
    "vitral": {
        "es": "Una vidriera: los cristales del rosetón se encienden uno a uno con las revoluciones, del azul al rojo, con cuatro ventanas ojivales para los datos. De día y de noche.",
        "platforms": ["android"]},
    "salidas": {
        "es": "El panel de palas de una estación: la velocidad en tres palas grandes y una fila para cada dato, con cabecera amarilla. De día, panel blanco con cifras negras.",
        "platforms": ["android"]},
    "ciudad": {
        "es": "Una ciudad isométrica que es un cuentarrevoluciones: catorce torres cuyas ventanas se encienden una tras otra, las tres últimas en rojo. De día y de noche.",
        "platforms": ["android"]},
    "comic": {
        "es": "Página de cómic: la velocidad estalla en un bocadillo sobre rayos y trama de puntos, con cuatro cartelas inclinadas para los datos. De día en amarillo, de noche en azul y magenta.",
        "platforms": ["android"]},
}
ORDER = ["corona", "vice-neon", "costa-sunset", "escuela-magia", "mundo-bloques", "casita-gatuna", "original"]


def has_screen(manifest, key):
    variant = manifest.get(key)
    layers = variant.get("layers") if isinstance(variant, dict) else variant
    return any(isinstance(l, dict) and l.get("type") == "screen" for l in (layers or []))


def read_pack(path):
    with zipfile.ZipFile(path) as z:
        m = json.loads(z.read("dash.json").decode("utf-8"))
    with open(path, "rb") as f:
        data = f.read()
    return m, len(data), hashlib.sha256(data).hexdigest()


def build():
    old = {}
    if os.path.exists(INDEX):
        with open(INDEX, encoding="utf-8") as f:
            old_doc = json.load(f)
        old = {p["id"]: p for p in old_doc.get("packs", [])}
    else:
        old_doc = {}
    found = {}
    for fn in sorted(os.listdir(HERE)):
        if not fn.endswith(".rsdash"):
            continue
        m, size, digest = read_pack(os.path.join(HERE, fn))
        pid = m["id"]
        if fn != pid + ".rsdash":
            sys.exit("%s: the file name must be <id>.rsdash (id is %r)" % (fn, pid))
        preview = pid + "-noche.jpg"
        if not os.path.exists(os.path.join(HERE, preview)):
            sys.exit("missing preview " + preview)
        prev = old.get(pid, {})
        seed = SEED.get(pid, {})
        name = {}
        name["es"] = (m.get("names") or {}).get("es") or m.get("name")
        for lang, text in (m.get("names") or {}).items():
            name[lang] = text
        for lang, text in (prev.get("name") or {}).items():
            name.setdefault(lang, text)
        desc = dict(prev.get("description") or {})
        if not desc and seed.get("es"):
            desc["es"] = seed["es"]
        found[pid] = {
            "id": pid,
            "version": max(int(m.get("version", 1)), 1),
            "name": name,
            "description": desc,
            "author": m.get("author", ""),
            "file": fn,
            "size": size,
            "sha256": digest,
            "preview": preview,
            "hasMap": has_screen(m, "night") or has_screen(m, "day"),
            "platforms": prev.get("platforms") or seed.get("platforms") or ["android"],
        }
    ids = [i for i in (list(old) if old else ORDER) if i in found]
    ids += [i for i in ORDER if i in found and i not in ids]
    ids += [i for i in sorted(found) if i not in ids]
    packs = [found[i] for i in ids]
    doc = {"version": 1, "updated": old_doc.get("updated", ""), "packs": packs}
    if old_doc.get("packs") != packs or not doc["updated"]:
        doc["updated"] = datetime.date.today().isoformat()
    return doc


def main():
    text = json.dumps(build(), ensure_ascii=False, indent=2) + "\n"
    with open(INDEX, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    print("wrote index.json")


if __name__ == "__main__":
    main()
