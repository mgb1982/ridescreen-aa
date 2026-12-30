#!/usr/bin/env python3
"""Rebuilds index.json, the machine-readable catalogue of the dash packs in this folder.

Run:  py -3 -I -X utf8 make_index.py   (standard library only; run it from anywhere)

For every <id>.rsdash it reads dash.json inside the zip (id, version, name, names, author, and whether a design has a
"screen" layer = map inside), the file size and the sha256. Hand-written fields are kept from the existing
index.json and never overwritten: description, platforms, and any extra language of name. A pack seen for the first
time gets the texts in SEED below when it has them, else no description and platforms ["android"] (a pack is only
offered on iOS after somebody has checked it by hand). Running it twice changes nothing ("updated" only moves when
something else changed).

The gallery is arranged by themes: grupos.json lists them with their designs in order, and every design needs one (the
script stops otherwise). index.json carries the same: "groups" and "popular" at the root, and "group", "added" (the day
it arrived) and "versionOf" (another version of that design) in each pack. The apps read them too.

It also writes the gallery page in every language (index.html here for Spanish, ../<lang>/dashpacks/index.html for the
others) from the same catalogue. Page texts: textos.json, one block per language. Descriptions: index.json, one per
language, missing ones fall back to English and then Spanish. Never edit the pages by hand.
"""
import datetime
import hashlib
import html
import json
import os
import re
import sys
import zipfile

HERE = os.path.dirname(os.path.abspath(__file__))
INDEX = os.path.join(HERE, "index.json")

# Colours of each card: [day background, day ink, night background, night ink]. A pack without them gets the site's.
with open(os.path.join(HERE, "colores.json"), encoding="utf-8") as _f:
    COLOURS = json.load(_f)
PLAIN = ["#CBD3C8", "#161D18", "#1A201C", "#D1A955"]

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
        "platforms": ["android", "ios"]},
    "cronografo": {
        "es": "Dos esferas de cronógrafo en acero con guilloché, subesferas para temperatura, voltaje, acelerador y carga, y una ventana central para Android Auto o el mapa. De día, esferas plateadas.",
        "platforms": ["android", "ios"]},
    "carbono-gt": {
        "es": "Fibra de carbono y rojo anodizado: cuentarrevoluciones en arco, luces de cambio, velocidad en grande y una ventana central para Android Auto o el mapa. De día, titanio cepillado.",
        "platforms": ["android", "ios"]},
    "cabina": {
        "es": "Cabina de avión: pantalla central para Android Auto o el mapa, columnas de velocidad y revoluciones, datos del motor en verde y rumbo, altitud y hora a la derecha. De día y de noche.",
        "platforms": ["android", "ios"]},
    "vatios": {
        "es": "Frontal de amplificador de los 70: dos vúmetros de aguja para revoluciones y acelerador, velocidad en un visor verde, aluminio cepillado y nogal. De día y de noche.",
        "platforms": ["android", "ios"]},
    "tinta": {
        "es": "Pintura a la aguada: montañas entre la niebla, sol rojo y las revoluciones en una pincelada que crece alrededor de la velocidad. De noche, tinta clara sobre papel añil.",
        "platforms": ["android", "ios"]},
    "rally-raid": {
        "es": "Torre de navegación en las dunas: libro de ruta con parcial, media y máxima, velocidad en grande y seis casillas de tripmaster. Casi todo sale del móvil, así que luce también sin OBD.",
        "platforms": ["android", "ios"]},
    "cartel": {
        "es": "Un cartel tipográfico: la velocidad ocupa toda la pantalla en negro, con una columna roja para revoluciones, temperatura, voltaje y acelerador. De noche, en negativo.",
        "platforms": ["android", "ios"]},
    "pulso": {
        "es": "El motor en un monitor: una onda que late más rápido y más fuerte según suben las revoluciones, y se pone roja cerca del corte. De día, papel milimetrado de registro.",
        "platforms": ["android", "ios"]},
    "orbita": {
        "es": "Un sistema solar: la velocidad es el sol, las revoluciones un cometa que recorre su órbita y cada dato un planeta. De día, un atlas de estrellas a tinta y oro.",
        "platforms": ["android", "ios"]},
    "vitral": {
        "es": "Una vidriera: los cristales del rosetón se encienden uno a uno con las revoluciones, del azul al rojo, con cuatro ventanas ojivales para los datos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "salidas": {
        "es": "El panel de palas de una estación: la velocidad en tres palas grandes y una fila para cada dato, con cabecera amarilla. De día, panel blanco con cifras negras.",
        "platforms": ["android", "ios"]},
    "ciudad": {
        "es": "Una ciudad isométrica que es un cuentarrevoluciones: catorce torres cuyas ventanas se encienden una tras otra, las tres últimas en rojo. De día y de noche.",
        "platforms": ["android", "ios"]},
    "comic": {
        "es": "Página de cómic: la velocidad estalla en un bocadillo sobre rayos y trama de puntos, con cuatro cartelas inclinadas para los datos. De día en amarillo, de noche en azul y magenta.",
        "platforms": ["android", "ios"]},
    "zt-alternativa": {
        "es": "De Francesc: paneles de cristal con una ventana grande para el mapa o Android Auto, la batería del móvil, el próximo giro y los kilómetros del viaje. De día y de noche.",
        "platforms": ["android", "ios"]},
    "cinta": {
        "es": "Salpicadero americano de los 60: una cinta roja avanza por una escala recta tras un marco cromado, con otra más fina para las revoluciones, sobre vinilo granate acolchado. De día, esfera crema con números negros.",
        "platforms": ["android", "ios"]},
    "lupa": {
        "es": "Francés de los 70: la velocidad gira en un tambor naranja tras una lupa de aluminio, entre dos torres de segmentos para revoluciones y acelerador. De día, tambor ámbar sobre salpicadero arena.",
        "platforms": ["android", "ios"]},
    "fluorescente": {
        "es": "Digital de los 80 tras cristal ahumado: las revoluciones dibujan una curva de 34 barras turquesa y la velocidad va en siete segmentos ámbar inclinados. De día, LCD verde grisáceo de alto contraste.",
        "platforms": ["android", "ios"]},
    "berlinetta": {
        "es": "Gran turismo italiano de los 70: capilla negra, dos esferas profundas con cifras verde pálido y agujas naranja, rodeadas de cuero cosido. De día, cuero gris y aluminio cepillado.",
        "platforms": ["android", "ios"]},
    "superbike-90": {
        "es": "Deportiva japonesa de los 90: cuentavueltas blanco enorme con zona roja, velocidad en un LCD de siete segmentos, espuma negra y luz de cambio. De noche, la esfera se retroilumina en ámbar.",
        "platforms": ["android", "ios"]},
    "linea": {
        "es": "Prototipo eléctrico: casi nada. Una cifra fina enorme y una sola línea de luz para las revoluciones, con un punto brillante en la punta. De día, papel marfil con tipografía grafito.",
        "platforms": ["android", "ios"]},
    "nixie": {
        "es": "Tubos de cátodo frío de laboratorio sobre una peana de nogal: velocidad, revoluciones y hora arden en cifras naranja dentro de ampollas de vidrio. De día, roble claro y taller luminoso.",
        "platforms": ["android", "ios"]},
    "vinilo": {
        "es": "Un tocadiscos visto desde arriba: el brazo barre el disco con las revoluciones, que se leen en un aro alrededor del plato, y la galleta naranja lleva la velocidad. De día, abedul claro.",
        "platforms": ["android", "ios"]},
    "neon": {
        "es": "Rótulo de tubos de neón sobre una pared de ladrillo: la velocidad en rosa, las revoluciones en un arco amarillo que se enciende por tramos hasta el rojo. De día, el mismo cartel al sol.",
        "platforms": ["android", "ios"]},
    "arcade": {
        "es": "Recreativa de carreras de 16 bits: carretera en perspectiva que avanza con tu velocidad, marcador arriba y cifras de píxel. De noche, luna y estrellas; de día, cielo azul.",
        "platforms": ["android", "ios"]},
    "magma": {
        "es": "Un volcán en corte: la lava sube por la chimenea con las revoluciones y cerca de la zona roja escupe brasas sobre el cráter; la velocidad va en una losa de obsidiana. De día, ceniza y ocre.",
        "platforms": ["android", "ios"]},
    "distrito-neon": {
        "es": "Megaciudad cyberpunk bajo la lluvia, con el mapa dentro del diseño: neón amarillo, cian y magenta, velocidad enorme con desdoblado cromático y revoluciones en segmentos inclinados. De día, la misma ciudad bajo el smog.",
        "platforms": ["android", "ios"]},
    "refugio": {
        "es": "Ordenador portátil de la era atómica, con el mapa dentro del diseño: carcasa oliva con remaches y una pantalla de fósforo verde con pestañas y barras de estado. De día, pantalla verde grisácea con tinta oscura.",
        "platforms": ["android", "ios"]},
    "carguero": {
        "es": "Puente de un carguero espacial de ciencia ficción setentera, con el mapa dentro del diseño: plástico crema, botones luminosos y monitores de tubo para velocidad, revoluciones y datos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "visor": {
        "es": "El interior de un casco de combate de ciencia ficción, con el mapa como radar táctico: barra de energía curva para las revoluciones, brújula y velocidad en una retícula. De día, un planeta desértico.",
        "platforms": ["android", "ios"]},
    "hornetverde": {
        "es": "De Luis Gil: cabina de caza con tres pantallas multifunción de fósforo verde, cuentarrevoluciones de aguja, velocidad en el centro y los datos del motor en barras. De día, pantallas claras con tinta verde oscura.",
        "platforms": ["android", "ios"]},
    "caza-1940": {
        "es": "De Luis Gil: panel de un caza de los años 40, con un gran anemómetro de aguja para la velocidad y relojes redondos para revoluciones, temperatura y voltaje. Un solo modo, oscuro.",
        "platforms": ["android", "ios"]},
    "caza-mfd": {
        "es": "De Luis Gil: pantalla multifunción de caza en verde, con revoluciones y velocidad en arcos concéntricos, datos del motor a la izquierda y navegación a la derecha. De día, fondo claro con tinta verde.",
        "platforms": ["android", "ios"]},
    "moto-basic-64": {
        "es": "De Luis Gil: la pantalla azul de un ordenador doméstico de 8 bits, con la velocidad y las revoluciones en barras de bloques, como un programa en BASIC. Un solo modo.",
        "platforms": ["android", "ios"]},
    "portada": {
        "es": "Portada de revista: la velocidad enorme con un piloto recortado delante, cabecera roja y las revoluciones en un sello de oferta que se llena. De día, portada amarilla.",
        "platforms": ["android", "ios"]},
    "riso": {
        "es": "Cartel de risografía a dos tintas, rosa y azul, mal registradas a propósito: cifras gigantes superpuestas y columnas de trama que se encienden con las revoluciones. De día, sobre papel crudo.",
        "platforms": ["android", "ios"]},
    "dorsal": {
        "es": "Dorsal de carreras: la velocidad es el número de una placa amarilla en diagonal, con franjas, cuadros y galones que suben con las revoluciones. De día y de noche.",
        "platforms": ["android", "ios"]},
    "rejilla": {
        "es": "Cartel suizo con el mapa dentro del diseño: retícula estricta, velocidad negra enorme y las revoluciones en una columna roja de abajo arriba. De noche, en negativo.",
        "platforms": ["android", "ios"]},
    "bitacora": {
        "es": "Cuaderno de viaje con el mapa dentro del diseño: el mapa es una foto pegada con celo, la velocidad va escrita a mano, las revoluciones a lápiz rojo y sellos de tinta. De noche, a la luz del flexo.",
        "platforms": ["android", "ios"]},
    "termo": {
        "es": "Cámara térmica: el calor sube desde abajo con las revoluciones, en paleta de hierro al rojo, con mira en el centro y escala de color. De día, en blanco y negro.",
        "platforms": ["android", "ios"]},
    "senal": {
        "es": "Señal de tráfico: la velocidad dentro del disco de límite, las revoluciones en un panel de flechas de curva y los datos en carteles azules. De día, al sol.",
        "platforms": ["android", "ios"]},
    "papel": {
        "es": "Papel recortado por capas con sombras: colinas en profundidad y un arcoíris de tiras que se colorea con las revoluciones. De noche en azules, de día en rosas.",
        "platforms": ["android", "ios"]},
    "estarcido": {
        "es": "Plantilla de spray sobre hormigón: la velocidad pintada con sus puentes de plantilla y chorretones, y las revoluciones en una cinta de peligro. De día y de noche.",
        "platforms": ["android", "ios"]},
    "vhs": {
        "es": "Cinta de vídeo de los 80: rótulos de pantalla con el borde rojo y azul, rejilla al atardecer y las revoluciones como barra de volumen. De día, la pantalla azul.",
        "platforms": ["android", "ios"]},
    "metro": {
        "es": "Plano de metro con el mapa dentro del diseño: las revoluciones son una línea roja con estaciones que se iluminan y la velocidad es el intercambiador. De día y de noche.",
        "platforms": ["android", "ios"]},
    "vanguardia": {
        "es": "Cartel de vanguardia de los años 20: círculo rojo, franja diagonal con la velocidad gigante y una cuña que gira con las revoluciones. De día y de noche.",
        "platforms": ["android", "ios"]},
    "sello": {
        "es": "Sello de correos con el mapa como estampa: la velocidad es el valor facial y las revoluciones entintan el anillo del matasellos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "pentagrama": {
        "es": "Partitura: la velocidad es el tempo y las revoluciones son notas que suben por el pentagrama, las últimas en rojo. De noche, tinta clara sobre negro.",
        "platforms": ["android", "ios"]},
    "punto-cruz": {
        "es": "Bordado en tela de punto de cruz: la velocidad en hilo, una cinta bordada que se llena con las revoluciones y un ribete de corazones. De día y de noche.",
        "platforms": ["android", "ios"]},
    "holo": {
        "es": "Pegatina holográfica de los 2000: lámina iridiscente, la velocidad en cromo gigante y las revoluciones en franjas que destellan. De día y de noche.",
        "platforms": ["android", "ios"]},
    "etiqueta": {
        "es": "Etiqueta antigua grabada, como de licor de reserva: la velocidad en el centro, cinta roja y las revoluciones en medallas que se doran. De día y de noche.",
        "platforms": ["android", "ios"]},
    "ticket": {
        "es": "Ticket de caja térmico: los datos son las líneas de la compra, la velocidad es el total y las revoluciones imprimen el código de barras. De día y de noche.",
        "platforms": ["android", "ios"]},
    "constelacion": {
        "es": "Carta celeste: las revoluciones encienden estrella a estrella una constelación inventada, Motocyclus, y la velocidad brilla a la izquierda. De día, atlas claro.",
        "platforms": ["android", "ios"]},
    "asfalto": {
        "es": "La calzada vista desde arriba: la velocidad pintada en el carril como una marca vial y las revoluciones pintan de amarillo la línea central. De noche, asfalto mojado.",
        "platforms": ["android", "ios"]},
    "digital-88-v10": {
        "es": "De Luis Gil: cuadro digital ámbar de los 80, con barras para la velocidad y las revoluciones y cifras con los segmentos apagados a la vista; temperatura, voltaje, hora, trayecto, media, máxima y batería del móvil. De día, panel crema.",
        "platforms": ["android", "ios"]},
    "neon-garage": {
        "es": "De Pol: un garaje de noche con un scooter y un reloj de velocidad en verde neón; media, máxima, altitud, rumbo y trayecto del móvil, así que funciona sin OBD.",
        "platforms": ["android", "ios"]},
    "neon-garage-obd": {
        "es": "De Pol: el mismo garaje de neón con datos del motor: temperatura, voltaje y una barra de revoluciones bajo la velocidad, además de altitud, rumbo y trayecto.",
        "platforms": ["android", "ios"]},
    "rider-garage-reference": {
        "es": "De Pol: piloto y moto en un garaje de neón, con reloj de velocidad verde, media, máxima, altitud, rumbo y trayecto del móvil; funciona sin OBD.",
        "platforms": ["android", "ios"]},
    "azulgrana": {
        "es": "De Javi: franjas azulgrana y un escudo dorado, velocímetro central con el arco de las revoluciones y una fila de luces; temperatura, voltaje, trayecto, carga, acelerador, máxima y batería del móvil.",
        "platforms": ["android", "ios"]},
    "azulgrana-mapa": {
        "es": "De Javi: el cuadro azulgrana con el mapa a la derecha, velocímetro con el arco de las revoluciones, temperatura, voltaje, trayecto, carga, acelerador, máxima y batería del móvil.",
        "platforms": ["android", "ios"]},
    "digital-88-v11": {
        "es": "De Luis Gil: el cuadro digital ámbar de los 80 con cifras en cursiva estrecha y los ochos apagados detrás; barras para la velocidad y las revoluciones, temperatura, voltaje, hora, trayecto, media, máxima y batería del móvil. De día, panel crema.",
        "platforms": ["android", "ios"]},
    "decimo-carretera": {
        "es": "De Luis Gil: un décimo de lotería en el que la velocidad es el número, con sus cinco cifras (00087), y las revoluciones son la serie; temperatura, voltaje, trayecto, media, máxima y batería del móvil. De día y de noche.",
        "platforms": ["android", "ios"]},
    "kintsugi": {
        "es": "Una bandeja de cerámica rota y reparada con oro: las revoluciones vierten el oro por las grietas desde el golpe hacia fuera y las últimas quedan en laca roja. De día y de noche.",
        "platforms": ["android", "ios"]},
    "estanque": {
        "es": "Un estanque visto desde arriba: la carpa roja nada alrededor de la velocidad con las revoluciones, la dorada es la brújula y los datos flotan en hojas de nenúfar. De día y de noche.",
        "platforms": ["android", "ios"]},
    "diafragma": {
        "es": "El objetivo de una cámara: las revoluciones abren el diafragma pala a pala, el anillo de enfoque gira con la velocidad y los datos salen en el visor. De día y de noche.",
        "platforms": ["android", "ios"]},
    "moire": {
        "es": "Dos tramas impresas, una quieta y otra que gira con las revoluciones: el dibujo que se mueve no existe, lo crea la interferencia entre las dos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "abisal": {
        "es": "Una medusa cruza el fondo del mar: las revoluciones bajan por sus tentáculos como luz fría y, si las apuras, aparece un rape a ver qué brilla. De día y de noche.",
        "platforms": ["android", "ios"]},
    "cosmonauta": {
        "es": "El casco de un cosmonauta con la velocidad en la visera dorada: las revoluciones encienden el aro de luces y el fuego del despegue sube por el reflejo. De día y de noche.",
        "platforms": ["android", "ios"]},
    "noria": {
        "es": "Una feria: la noria gira con la velocidad, sus bombillas se encienden con las revoluciones y, si las apuras, empiezan los fuegos artificiales. De día y de noche.",
        "platforms": ["android", "ios"]},
    "faro": {
        "es": "Un faro en su roca: el haz de luz es la aguja del cuentarrevoluciones, la luna cruza el cielo con la hora y la zona roja trae la tormenta. De día y de noche.",
        "platforms": ["android", "ios"]},
    "pasaporte": {
        "es": "Un pasaporte abierto: según suben las revoluciones se estampan los sellos de trece destinos míticos, y en la zona roja, el de entrada denegada. De noche se ve bajo luz ultravioleta.",
        "platforms": ["android", "ios"]},
    "eclipse": {
        "es": "Las revoluciones empujan la luna por delante del sol: la corona crece según se cierra y en la zona roja salta el anillo de diamante. De día y de noche.",
        "platforms": ["android", "ios"]},
    "ola": {
        "es": "Una estampa japonesa: la ola se levanta del mar con las revoluciones junto al monte Fuji y rompe en la zona roja; la velocidad va en el sol. De día y de noche.",
        "platforms": ["android", "ios"]},
    "sakura": {
        "es": "Un cerezo viejo delante de la luna: las revoluciones lo florecen rama a rama y en la zona roja se levanta una tormenta de pétalos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "dragon": {
        "es": "Un dragón enroscado en laca y oro (de día, en porcelana azul): las revoluciones le encienden las escamas de la cola a la cabeza y en la zona roja escupe fuego.",
        "platforms": ["android", "ios"]},
    "calavera": {
        "es": "Una calavera de azúcar del Día de Muertos: las revoluciones hacen florecer la corona de cempasúchil, la temperatura y el voltaje van en los ojos y en la zona roja se encienden. De día y de noche.",
        "platforms": ["android", "ios"]},
    "lobo": {
        "es": "Un lobo de papel plegado: las revoluciones lo colorean cara a cara desde el pecho y en la zona roja abre los ojos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "volcan": {
        "es": "Un volcán partido por la mitad: las revoluciones hacen subir el magma por la chimenea y en la zona roja entra en erupción, con un dinosaurio que ya se lo olía. De día y de noche.",
        "platforms": ["android", "ios"]},
    "tourbillon": {
        "es": "Un reloj esqueleto con los engranajes a la vista: las revoluciones mueven ruedas que engranan de verdad y el volante oscila con el gas. De día y de noche.",
        "platforms": ["android", "ios"]},
    "cara-a": {
        "es": "Un tocadiscos y su amplificador: el disco gira con la velocidad, el brazo avanza por los surcos con las revoluciones y el vúmetro se pone en rojo contigo. De día y de noche.",
        "platforms": ["android", "ios"]},
    "fin-de-trayecto": {
        "es": "El plano de metro de tu ruta: las revoluciones recorren la línea roja parada a parada, del ralentí al final de trayecto. De día y de noche.",
        "platforms": ["android", "ios"]},
    "barcelona": {
        "es": "El Eixample real en perspectiva, mirando por la Diagonal hacia la puesta de sol: la luz sube por la Sagrada Família con las revoluciones y el tráfico de la Diagonal se alarga con la velocidad. De día y de noche.",
        "platforms": ["android", "ios"]},
    "paris": {
        "es": "París al atardecer, con la Torre Eiffel, el Sena, Trocadéro y La Défense en su sitio: la luz sube por la torre con las revoluciones, los destellos saltan en la zona roja y el tráfico avanza con la velocidad. De día y de noche.",
        "platforms": ["android", "ios"]},
    "roma": {
        "es": "Roma desde el Celio, con el Foro, el Palatino, el Vittoriano y San Pedro en su sitio: los arcos del Coliseo se encienden uno a uno con las revoluciones y el tráfico pasa por delante con la velocidad. En la zona roja, fuegos artificiales de noche y humo tricolor de día.",
        "platforms": ["android", "ios"]},
    "nueva-york": {
        "es": "Nueva York desde Brooklyn, con el puente, Manhattan y la Estatua de la Libertad en su sitio: las bombillas de los cables del puente se encienden con las revoluciones, y los ferris y el tráfico alargan su estela con la velocidad. En la zona roja, un helicóptero con su foco de noche y una lluvia de confeti de día.",
        "platforms": ["android", "ios"]},
    "londres": {
        "es": "Londres sobre el Támesis, con el Big Ben, el Parlamento y el puente de Westminster en su sitio: las 32 cabinas del London Eye se encienden una a una con las revoluciones y el tráfico cruza el puente con la velocidad. En la zona roja, fuegos de Nochevieja, y de día aviones con humo rojo, blanco y azul.",
        "platforms": ["android", "ios"]},
    "tokio": {
        "es": "Tokio en un cruce, con la Torre de Tokio y el monte Fuji al fondo: 28 letreros de neón se encienden uno a uno con las revoluciones y el tráfico crece con la velocidad. En la zona roja, un gato de la suerte gigante, con monedas de noche y pétalos de cerezo de día.",
        "platforms": ["android", "ios"]},
    "berlin": {
        "es": "Berlín a pie de calle, junto al Muro y con la torre de la televisión al fondo: el Muro se va pintando, mural a mural, con las revoluciones, y el tráfico crece con la velocidad. En la zona roja, la torre se vuelve bola de discoteca, y de día vuelan 99 globos rojos.",
        "platforms": ["android", "ios"]},
    "madrid": {
        "es": "La Puerta del Sol, con Alcalá, Metrópolis y Cibeles en su sitio: la aguja del reloj gira con las revoluciones y las doce uvas se encienden una a una, mientras el tráfico de Alcalá crece con la velocidad. En la zona roja, la última campanada, con el oso y sus siete estrellas.",
        "platforms": ["android", "ios"]},
    "lisboa": {
        "es": "Lisboa al atardecer, con el castillo de San Jorge, el Tajo y el puente 25 de Abril en su sitio: las casas de la Mouraria se encienden cuesta arriba con las revoluciones, y la calle del tranvía 28 se llena de luz con la velocidad. En la zona roja, sardinas pintadas vuelan sobre la ciudad.",
        "platforms": ["android", "ios"]},
    "atenas": {
        "es": "Atenas a la hora azul, con la Acrópolis, el Licabeto y el teatro de Herodes Ático en su sitio: las columnas del Partenón se encienden una a una con las revoluciones y el tráfico crece con la velocidad. En la zona roja, la lechuza de Atenea, de estrellas de noche y en vuelo de día.",
        "platforms": ["android", "ios"]},
    "moscu": {
        "es": "Moscú nevado, con el Kremlin y el río helado en su sitio: San Basilio se va coloreando, cúpula a cúpula, con las revoluciones, y el tráfico del puente crece con la velocidad. En la zona roja, el pájaro de fuego.",
        "platforms": ["android", "ios"]},
    "shanghai": {
        "es": "Shanghái mirando río abajo por el Huangpu, con el Bund y los rascacielos de Pudong en su sitio: las cuatro torres se encienden por relevos con las revoluciones, y los barcos y el tráfico alargan su estela con la velocidad. En la zona roja, un dragón de drones de noche y una cometa de dragón de día.",
        "platforms": ["android", "ios"]},
    "bangkok": {
        "es": "Bangkok desde el Chao Phraya, con Wat Arun, Wat Pho y el Monte Dorado en su sitio: el templo se enciende terraza a terraza con las revoluciones y los barcos alargan su estela con la velocidad. En la zona roja, cientos de farolillos de noche y la barcaza real de día.",
        "platforms": ["android", "ios"]},
    "kuala-lumpur": {
        "es": "Kuala Lumpur, con las Petronas, la KL Tower y la Merdeka 118 en su sitio: una torre gemela sube planta a planta con las revoluciones y la otra con la velocidad. En la zona roja, tormenta de rayos de noche, y arcoíris y cálaos de día.",
        "platforms": ["android", "ios"]},
    "cien-velas": {
        "es": "Una tarta de cumpleaños de tres pisos con cien velas de verdad: las revoluciones las encienden una a una, de noche iluminan la tarta, y la velocidad va trayendo globos. En la zona roja, bengalas y confeti. De día y de noche.",
        "platforms": ["android", "ios"]},
    "ano-nuevo": {
        "es": "La Nochevieja de 2027, en estilo art déco: las revoluciones llenan de champán una torre de diez copas mientras el reloj cuenta los últimos diez segundos, y la velocidad avanza en la fila de flechas. En la zona roja, medianoche, fuegos artificiales y 2027 escrito con bengalas. De día y de noche.",
        "platforms": ["android", "ios"]},
    "noche-de-reyes": {
        "es": "La noche de Reyes en el desierto: la estrella cruza el cielo con las revoluciones y Melchor, Gaspar y Baltasar avanzan hacia Belén con la velocidad. En la zona roja, la estrella ilumina Belén y llueven caramelos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "abanico": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. Un abanico flamenco: las revoluciones lo abren varilla a varilla hasta enseñar toda la pintura, y la velocidad va en el país lacado. De día y de noche.",
        "platforms": ["android", "ios"]},
    "tesoro": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. Un mapa del tesoro: las revoluciones recorren el camino de puntos por la isla hasta la X, y la rosa de los vientos señala el norte de verdad. De día y de noche.",
        "platforms": ["android", "ios"]},
    "pinball": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. Una máquina de pinball: la velocidad sale en el marcador de puntos, la bola rueda con las revoluciones y va encendiendo las letras de RIDE THE REDLINE. De día y de noche.",
        "platforms": ["android", "ios"]},
    "laboratorio": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. Un laboratorio de química: las revoluciones llenan el vaso detrás de la velocidad, el termómetro marca de verdad y en la zona roja la mezcla se desborda. De día y de noche.",
        "platforms": ["android", "ios"]},
    "astrolabio": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. Un reloj astronómico: el sol da una vuelta al día sobre un cielo que cambia con la hora, las revoluciones encienden el zodiaco y en la zona roja cruza un cometa. De día y de noche.",
        "platforms": ["android", "ios"]},
    "vidriera": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. El rosetón de una catedral gótica: las revoluciones iluminan los cristales uno a uno y en la zona roja entran rayos de luz de colores. De día y de noche.",
        "platforms": ["android", "ios"]},
    "ultima-llamada": {
        "es": "Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. El panel de salidas de un aeropuerto, con sus letras de láminas: el destino cambia según suben las revoluciones, y el último vuelo sale cancelado. De día y de noche.",
        "platforms": ["android", "ios"]},
    "surtidor": {
        "es": "Un surtidor antiguo de carretera: la velocidad y los kilómetros del viaje van en sus rodillos, y las revoluciones encienden las bombillas. En la zona roja se ilumina FULL THROTTLE y el cactus se pone las gafas de sol. De día y de noche, con el neón encendido.",
        "platforms": ["android", "ios"]},
    "surtidor-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El surtidor antiguo de carretera, entero: la velocidad y los kilómetros del viaje van en sus rodillos y las revoluciones encienden las bombillas. De día y de noche.",
        "platforms": ["android", "ios"]},
    "pinball-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. La máquina de pinball, ahora de pie: la velocidad y la hora salen en el marcador de puntos y las revoluciones encienden las letras de RIDE THE REDLINE. De día y de noche.",
        "platforms": ["android", "ios"]},
    "cosmonauta-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El casco del cosmonauta con la velocidad en la visera y los datos en el pecho: las revoluciones encienden el aro de luces. De día y de noche.",
        "platforms": ["android", "ios"]},
    "calavera-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. La calavera de azúcar del Día de Muertos: las revoluciones hacen florecer la corona de cempasúchil; la temperatura y el voltaje van en los ojos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "astrolabio-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. El reloj astronómico: el sol da una vuelta al día sobre un cielo que cambia con la hora y las revoluciones encienden el zodiaco. De día y de noche.",
        "platforms": ["android", "ios"]},
    "faro-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El faro en su roca: el haz de luz es la aguja del cuentarrevoluciones y la zona roja trae la tormenta. De día y de noche.",
        "platforms": ["android", "ios"]},
    "estanque-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El estanque visto desde arriba: la carpa roja nada alrededor de la velocidad con las revoluciones, la dorada es la brújula y los datos flotan en hojas de nenúfar. De día y de noche.",
        "platforms": ["android", "ios"]},
    "sakura-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El cerezo viejo delante de la luna: las revoluciones lo florecen rama a rama y en la zona roja se levanta una tormenta de pétalos. De día y de noche.",
        "platforms": ["android", "ios"]},
    "cara-a-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El tocadiscos y su amplificador: el disco gira y el brazo avanza con la velocidad, y las revoluciones llenan el vúmetro. De día y de noche.",
        "platforms": ["android", "ios"]},
    "tokio-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. Una avenida de Tokio con la torre y el monte Fuji al fondo: 28 letreros se encienden uno a uno con las revoluciones y el tráfico crece con la velocidad. De día y de noche.",
        "platforms": ["android", "ios"]},
    "barcelona-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El Eixample en perspectiva, con Collserola al fondo: la luz sube por la Sagrada Família con las revoluciones y en la zona roja brilla la cruz. De día y de noche.",
        "platforms": ["android", "ios"]},
    "noria-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. La feria: la noria gira con la velocidad y sus bombillas se encienden con las revoluciones. De día y de noche.",
        "platforms": ["android", "ios"]},
    "taxi-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. Desde el asiento de atrás de un taxi, con el mapa en la pantalla: la velocidad corre en el taxímetro y los datos salen impresos en el recibo. De día y de noche.",
        "platforms": ["android", "ios"]},
    "nevera-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. La puerta de la nevera, con el mapa cogido con imanes: la velocidad va en números de colores y las revoluciones son una fila de frutas. De día y de noche.",
        "platforms": ["android", "ios"]},
    "mesa-del-capitan-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. Necesita RideScreen AA 3.1 o, en iPhone, la 1.5. La mesa de un capitán pirata: tu mapa va en el pergamino, la velocidad en oro y las revoluciones se pagan en doblones. De día y de noche.",
        "platforms": ["android", "ios"]},
    "escaner-vertical": {
        "es": "Solo para cuadros con pantalla vertical: en uno horizontal sale cortado. El puesto de un taller de carreras, con el mapa en el centro, dos neumáticos en el escáner y las revoluciones en una fila de luces. De día y de noche.",
        "platforms": ["android", "ios"]},
    "turno-rodillos": {
        "es": "El cuentakilómetros por dentro, para celebrar más de 50.000 descargas: una cuadrilla tira de la cuerda durante el primer kilómetro de cada viaje y, al llegar a 050000, hay fiesta. La velocidad va en tres rodillos gigantes y las revoluciones encienden la guirnalda. De día y de noche.",
        "platforms": ["android", "ios"]},
    "cincuenta-mil": {
        "es": "Un velocímetro clásico para celebrar que RideScreen ha pasado de 50.000 descargas: en el primer kilómetro de cada viaje, los rodillos giran de 049999 a 050000. Las revoluciones encienden las bombillas de la esfera. De día y de noche.",
        "platforms": ["android", "ios"]},
}
NEWEST = 12                   # designs in the "just arrived" row


def read_groups(found):
    """grupos.json: the themes of the gallery with their designs in order, the designs that are a version of another one,
    and the most downloaded ones (refreshed by hand from the site's anonymous counters). Every design needs a theme."""
    with open(os.path.join(HERE, "grupos.json"), encoding="utf-8") as f:
        g = json.load(f)
    listed = [i for x in g["groups"] for i in x["packs"]]
    bad = sorted(set(listed) ^ set(found)) + [i for i in set(listed) if listed.count(i) > 1]
    if bad:
        sys.exit("grupos.json: these designs need exactly one theme: " + ", ".join(bad))
    for x in g["groups"]:
        if x["id"] in found or not set(LANGS) <= set(x["name"]):
            sys.exit("grupos.json, %s: the id of a theme cannot be that of a design, and it needs a name in every language of the site" % x["id"])
        for i in x["packs"]:
            if g["versions"].get(i, x["packs"][0]) not in x["packs"]:
                sys.exit("grupos.json: %s is in another theme than the design it is a version of" % i)
    for i in g["popular"] + list(g["versions"].values()):
        if i not in found or i in g["versions"]:
            sys.exit("grupos.json: %s cannot be there" % i)
    top = g.get("featured")   # optional: a first row with big cards, which the page takes away after its last day
    if top and (set(top["name"]) != set(LANGS) or not re.fullmatch(r"\d{4}-\d\d-\d\d", top["until"]) or not top["packs"]
                or any(i not in found or i in g["versions"] for i in top["packs"])):
        sys.exit("grupos.json: check the featured row")
    return g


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


def variant(pid, lang):
    """The same design with its labels in another language: <lang>/<id>-<lang>.rsdash and its pictures, or None.
    It keeps the id, so importing one replaces the other: the rider has the design once, in the language they chose."""
    stem = "%s/%s-%s" % (lang, pid, lang)
    path = os.path.join(HERE, stem + ".rsdash")
    if not os.path.exists(path):
        return None
    m, size, digest = read_pack(path)
    if m["id"] != pid:
        sys.exit("%s: its id is %r, expected %r" % (stem, m["id"], pid))
    for v in ("noche", "noche-2x") + (("dia", "dia-2x") if "day" in m else ()):
        if not os.path.exists(os.path.join(HERE, "%s-%s.jpg" % (stem, v))):
            sys.exit("missing preview %s-%s.jpg" % (stem, v))
    return {"version": max(int(m.get("version", 1)), 1), "file": stem + ".rsdash", "size": size, "sha256": digest,
            "preview": stem + "-noche.jpg"}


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
        en = variant(pid, "en")
        if en:
            if en["version"] != found[pid]["version"]:
                sys.exit("%s: the English labels are version %d and the main file is %d" % (pid, en["version"], found[pid]["version"]))
            found[pid]["variants"] = {"en": en}
    themes = read_groups(found)
    ids = [i for x in themes["groups"] for i in x["packs"]]
    for x in themes["groups"]:
        for i in x["packs"]:
            found[i]["group"] = x["id"]
            if x["id"] != "vertical":             # few dashes are vertical: without a day, neither this page nor the apps put them among the new ones
                found[i]["added"] = old.get(i, {}).get("added") or datetime.date.today().isoformat()
            if i in themes["versions"]:
                found[i]["versionOf"] = themes["versions"][i]
    packs = [found[i] for i in ids]
    doc = {"version": 1, "updated": old_doc.get("updated", ""),
           "groups": [{"id": x["id"], "name": x["name"]} for x in themes["groups"]], "popular": themes["popular"], "packs": packs}
    if any(old_doc.get(k) != doc[k] for k in ("groups", "popular", "packs")) or not doc["updated"]:
        doc["updated"] = datetime.date.today().isoformat()
    return doc


SITE = os.path.dirname(HERE)
VERSION = "20261223b"        # changes the address of the css and js
LANGS = ["es", "ca", "en", "it", "el", "ru", "de", "fr", "pt", "th"]
NAMES = {"es": "Español", "ca": "Català", "en": "English", "it": "Italiano", "el": "Ελληνικά", "ru": "Русский", "de": "Deutsch",
         "fr": "Français", "pt": "Português", "th": "ไทย"}
# Headline size against the Spanish one (wide screens, phones), so each language fits.
SIZE = {"en": (0.95, 1), "it": (0.93, 1), "el": (0.96, 1), "ru": (0.96, 1), "de": (0.8, 0.86), "fr": (0.68, 0.72)}
# Archivo has no Greek, Cyrillic or Thai.
FONTS = {"el": "&family=Inter+Tight:wght@400..800", "ru": "&family=Inter+Tight:wght@400..800", "th": "&family=Noto+Sans+Thai:wght@400..800"}
ARROWS = ('<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" '
          'stroke-linejoin="round" aria-hidden="true"><path d="M9 6l-5 6 5 6M15 6l5 6-5 6"/></svg>')
SEND = ('<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.2" stroke-linecap="round" '
        'stroke-linejoin="round" aria-hidden="true"><path d="M12 15V4M7.5 8.5L12 4l4.5 4.5M5 14v4a2 2 0 002 2h10a2 2 0 002-2v-4"/></svg>')
REDIRECT = """<script>
/* Same rule as the home page: the saved language wins, then the browser's; Spanish, Galician and Basque stay here. */
(function(){try{
  if (window.__rsStatTest) return;
  var L=["ca","en","it","el","ru","de","fr","pt","th"], t=null, pick=localStorage.getItem("rs_lang");
  if (pick) { if (L.indexOf(pick)<0) return; t=pick; }
  else {
    if (/bot|crawl|spider|slurp|facebookexternalhit|whatsapp|telegram/i.test(navigator.userAgent)) return;
    var l=((navigator.languages&&navigator.languages[0])||navigator.language||"").toLowerCase();
    if (!l || /^(es|gl|eu)\\b/.test(l)) return;
    t=l.slice(0,2); if (L.indexOf(t)<0 || !/^[a-z]{2}\\b/.test(l)) t="en";
  }
  location.replace("../"+t+"/dashpacks/"+location.search+location.hash);
}catch(e){}})();
</script>
"""


def pick(texts, lang):
    """The text for [lang]; Catalan falls back to Spanish, the others to English and then Spanish (as the iPhone app does)."""
    return texts.get(lang) or (texts.get("en") if lang != "ca" else None) or texts.get("es", "")


SPANISH_LABELS = ("es", "ca")


def card(p, lang, t, base, kids=(), row="", place=0, new=""):
    """One design of the page: a small card with its picture and its name. The card of its theme also carries, hidden, what
    the big view shows (texts and the two buttons); the ones of the first two [row]s only point to it."""
    esc = html.escape
    pid, name = p["id"], pick(p["name"], lang)
    say = lambda k: esc(t[k].replace("{name}", name).replace("{author}", p.get("author", "")))
    has_day = os.path.exists(os.path.join(HERE, pid + "-dia.jpg"))

    def megas(n):
        mb = "%.1f MB" % (n / 1e6)
        return mb if lang in ("en", "th") else mb.replace(".", ",")
    # Labels drawn in the design: Spanish on the Spanish and Catalan pages, English (when the design has it) on the rest.
    stem, size, both = pid, p["size"], ""
    en = (p.get("variants") or {}).get("en")
    if en:
        en_stem = en["file"][:-len(".rsdash")]
        both = (' data-es="%s" data-es-size="%s" data-en="%s" data-en-size="%s"'
                % (base + pid, megas(size), base + en_stem, megas(en["size"])))
        if lang not in SPANISH_LABELS:
            stem, size = en_stem, en["size"]
    day = stem + "-dia.jpg"
    say_n = lambda k, n: esc(t[k].replace("{n}", str(n)))
    colours = "--df:%s;--di:%s;--nf:%s;--ni:%s" % tuple(COLOURS.get(pid, PLAIN))
    has_map = p["hasMap"] or any(k["hasMap"] for k in kids)
    if row:
        out = ['<article class="pack eco"%s style="%s">' % (both, colours)]
    else:
        words = esc(" ".join([pid, p.get("author", "")] + sorted(set(p["name"].values()))))
        out = ['<article class="pack" data-id="%s" data-map="%d" data-k="%s"%s%s style="%s"%s>'
               % (pid, p["hasMap"], words, ' data-de="%s"' % p["versionOf"] if "versionOf" in p else "", both, colours,
                  " hidden" if "versionOf" in p else "")]
    out.append('<div class="cmp">')
    # The day pictures wait in data-src: the page's script fetches them when they are wanted.
    out.append('<img class="n" src="%s" alt="%s" width="800" height="416" loading="lazy">' % (base + stem + "-noche.jpg", say("alt_night")))
    if has_day:
        out.append('<img class="d" data-src="%s" alt="%s" width="800" height="416">' % (base + day, say("alt_day")))
        if not row:
            out.append('<span class="bar"></span><span class="knob">%s</span><input type="range" min="0" max="100" value="0" aria-label="%s">'
                       % (ARROWS, say("range")))
    if place:
        out.append('<b class="puesto" aria-hidden="true">%d</b>' % place)
    if new:
        out.append('<i class="estreno" data-a="%s">%s</i>' % (new, say("new")))
    out.append('</div>')
    small = ([say("by")] if p.get("author") and p["author"] != "RideScreen" else []) + ([say("badge_map")] if has_map else [])
    if kids:
        small.append(say_n("versions", 1 + len(kids)))
    out.append('<div class="nom"><h3><a href="#%s">%s</a></h3><small>%s</small></div>' % (pid, esc(name), " · ".join(small)))
    if row:
        return "\n".join(out + ["</article>"])
    out.append('<div class="body">')
    badges = ['<span class="badge">%s</span>' % ("Android · iPhone" if "ios" in p["platforms"] else "Android")]
    if p["hasMap"]:
        badges.append('<span class="badge map">%s</span>' % say("badge_map"))
    if p.get("author") and p["author"] != "RideScreen":
        badges.append('<span class="badge">%s</span>' % say("by"))
    out.append('<div class="badges">%s</div>' % "".join(badges))
    out.append('<h2>%s</h2>' % esc(name))
    out.append('<p>%s</p>' % esc(pick(p["description"], lang)))
    out.append('<div class="actions"><button class="btn primary send" data-file="%s" data-name="%s">%s%s</button>'
               '<a class="btn ghost" href="%s" download>%s <span class="size">%s</span></a></div>'
               % (base + stem + ".rsdash", esc(name), SEND, say("send"), base + stem + ".rsdash", say("download"), megas(size)))
    out.append('</div></article>')
    return "\n".join(out)


def shelf(sid, title, cards, see_all="", theme=False, until=""):
    """A row of the gallery: its title and its cards, which scroll sideways. With a last day, the featured one."""
    return ('<section class="estante%s" id="%s"%s aria-labelledby="t-%s"><header><h2 id="t-%s">%s</h2>%s'
            '<span class="flechas" aria-hidden="true"><button type="button" tabindex="-1" data-v="-1">‹</button>'
            '<button type="button" tabindex="-1" data-v="1">›</button></span></header>\n<div class="riel">\n%s\n</div></section>'
            % (" destacada" if until else "", sid, ' data-g="%s"' % sid if theme else ' data-hasta="%s"' % until if until else "", sid, sid, html.escape(title, quote=False),
               '<a class="ver" href="#%s">%s</a>' % (sid, html.escape(see_all)) if see_all else "", "\n".join(cards)))


def page(lang, t, doc):
    packs = doc["packs"]
    main = [p for p in packs if "versionOf" not in p]
    kids = {p["id"]: [k for k in packs if k.get("versionOf") == p["id"]] for p in main}
    by_id = {p["id"]: p for p in packs}
    n = str(len(main))
    e = lambda k: html.escape(t[k].replace("{n}", n), quote=False)
    a = lambda k: html.escape(t[k].replace("{n}", n))
    raw = lambda k: t[k]                                    # texts with <b> or <a> inside
    root = "../" if lang == "es" else "../../"
    home = "../"
    base = "" if lang == "es" else "../../dashpacks/"
    guide = home + ("guia/" if lang in ("es", "ca") else "guide/")
    editor = root + "editor/" + ("" if lang == "es" else "?lang=" + lang)
    url = lambda l: "https://ridescreen.app/" + ("" if l == "es" else l + "/") + "dashpacks/"
    alternates = "\n".join('<link rel="alternate" hreflang="%s" href="%s">' % (l, url(l)) for l in LANGS)
    menu = "".join('<a href="%s%sdashpacks/" lang="%s" hreflang="%s" data-lang="%s">%s</a>' % (root, "" if l == "es" else l + "/", l, l, l, NAMES[l])
                   for l in LANGS if l != lang)
    kd, km = SIZE.get(lang, (1, 1))
    style = ' style="--kd:%g;--km:%g"' % (kd, km) if (kd, km) != (1, 1) else ""
    js = {k: t[k] for k in ("count_one", "count_many", "none", "none_map", "hint", "versions_label", "t_share", "t_android", "t_ios", "t_pc")}
    order = list(SEED)                                       # the same day: the last one published goes first
    fresh = sorted((p for p in main if "added" in p), key=lambda p: (p["added"], order.index(p["id"]) if p["id"] in SEED else -1), reverse=True)[:NEWEST]
    mark = lambda p: p["added"] if p.get("added", "") >= fresh[-1]["added"] else ""
    rows = [shelf("new", t["r_new"], [card(p, lang, t, base, kids[p["id"]], "new") for p in fresh]),
            shelf("top", t["r_top"], [card(by_id[i], lang, t, base, kids[i], "top", k + 1) for k, i in enumerate(doc["popular"])])]
    with open(os.path.join(HERE, "grupos.json"), encoding="utf-8") as f:
        star = json.load(f).get("featured")
    if star:
        rows.insert(0, shelf("featured", star["name"][lang], [card(by_id[i], lang, t, base, kids[i], "featured") for i in star["packs"]], until=star["until"]))
    chips = []
    for g in doc["groups"]:
        mine = [p for p in packs if p["group"] == g["id"]]
        many = str(sum("versionOf" not in p for p in mine))
        rows.append(shelf(g["id"], g["name"][lang], [card(p, lang, t, base, kids.get(p["id"], ()), new=mark(p)) for p in mine],
                          t["see_all"].replace("{n}", many), True))
        chips.append('<a class="chip" href="#%s" data-g="%s">%s <small>%s</small></a>' % (g["id"], g["id"], html.escape(g["name"][lang]), many))
    rows, chips = "\n".join(rows), "".join(chips)
    foot = raw("foot").replace("<a>", '<a href="%s">' % editor)
    return f"""<!doctype html>
<html lang="{lang}"{style}>
<head>
<meta charset="utf-8">
<!-- Written by site/dashpacks/make_index.py; do not edit by hand. -->
<style>html,body{{background:#101411}}</style>
{REDIRECT if lang == "es" else ""}<script>
document.addEventListener("click",function(e){{var a=e.target.closest&&e.target.closest("a[data-lang]");if(a){{try{{localStorage.setItem("rs_lang",a.dataset.lang)}}catch(_){{}}}}}});
</script>
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>{e("title")}</title>
<meta name="description" content="{a("meta")}">
<link rel="canonical" href="{url(lang)}">
{alternates}
<link rel="alternate" hreflang="x-default" href="{url("es")}">
<meta name="theme-color" content="#25103D">
<link rel="icon" href="{root}img/icon.svg" type="image/svg+xml">
<link rel="preconnect" href="https://fonts.googleapis.com">
<link rel="preconnect" href="https://fonts.gstatic.com" crossorigin>
<link rel="stylesheet" href="https://fonts.googleapis.com/css2?family=Archivo:wght@400..800{FONTS.get(lang, "").replace("&", "&amp;")}&amp;display=swap">
<link rel="stylesheet" href="{root}estilo.css?v=20261216">
<link rel="stylesheet" href="{root}dashpacks/galeria.css?v={VERSION}">
<noscript><style>.pack .body{{display:flex}}.barra{{display:none}}</style></noscript>
</head>
<body>
<a class="salto" href="#grid">{e("skip")}</a>
<header class="hero g-hero" id="cabecera">
  <div class="escena noche" id="noche">
    <div class="top">
      <a class="marca" href="{home}"><img src="{root}img/icon.svg" alt="" width="34" height="34">RideScreen</a>
      <nav aria-label="{a("nav_label")}"><a href="{home}#apps">{e("nav_apps")}</a><a href="{editor}">{e("nav_editor")}</a><a class="op" href="{guide}">{e("nav_guide")}</a></nav>
      <details class="idioma"><summary>{NAMES[lang]}</summary><div>{menu}</div></details>
    </div>
    <h1><span>{e("h1_a")}</span> <span>{e("h1_b")}</span></h1>
    <div class="mesa">
      <div>
        <p class="lede">{e("lede")}</p>
        <div class="cta"><a class="btn" href="#grid">{e("see_all")}</a><a class="btn borde" href="{editor}">{e("make_mine")}</a></div>
      </div>
      <div class="cuadro"><div class="bisel" id="bisel"><img src="{base}costa-sunset-mapa-noche-2x.jpg" width="1600" height="832" fetchpriority="high" alt="{a("hero_alt")}"><input type="range" id="corte" min="0" max="100" value="50" aria-label="{a("hero_range")}"></div></div>
    </div>
  </div>
  <span class="tirador" id="tirador" aria-hidden="true"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" stroke-linejoin="round"><path d="M9 6l-5 6 5 6M15 6l5 6-5 6"/></svg></span>
</header>

<div class="cuerpo">
  <details class="howto"><summary>{e("how")}</summary>
    <ol>
      <li>{raw("how1")}</li>
      <li>{raw("how2")}</li>
      <li>{raw("how3")}</li>
    </ol>
  </details>

  <div class="barra" id="barra">
    <label class="lupa"><svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="2.4" stroke-linecap="round" aria-hidden="true"><circle cx="11" cy="11" r="6.5"/><path d="M16 16l4.5 4.5"/></svg><input type="search" id="busca" placeholder="{a("search")}" aria-label="{a("search")}" autocomplete="off" enterkeyhint="search"></label>
    <span class="count" id="count" aria-live="polite"></span>
    <div class="modo" id="modo" role="group" aria-label="{a("mode_label")}"><button type="button" data-m="dia" aria-pressed="false">{e("day")}</button><button type="button" data-m="noche" aria-pressed="true">{e("night")}</button></div>
    <nav class="temas" id="temas" aria-label="{a("themes")}"><a class="chip" href="#grid" data-g="" aria-current="true">{e("f_all")}</a><button type="button" class="chip" id="mapa" aria-pressed="false">{e("f_map")}</button>{chips}</nav>
  </div>

  <main id="grid">
{rows}
  <p class="nada" id="nada" hidden></p>
  </main>

  <footer class="foot"><p>{foot}</p></footer>
</div>

<dialog id="big" aria-label="{a("big_label")}">
  <button class="close" aria-label="{a("close")}">×</button>
  <div id="bigcmp"></div>
  <div class="body" id="bigbody"></div>
</dialog>
<div class="toast" id="toast" role="status" hidden></div>
<template id="rot"><div class="modo rot" role="group" aria-label="{a("labels_label")}"><span aria-hidden="true">{e("labels")}</span><button type="button" data-l="es" aria-label="Español" title="Español">ES</button><button type="button" data-l="en" aria-label="English" title="English">EN</button></div></template>

<script type="application/json" id="textos">{json.dumps(js, ensure_ascii=False).replace("</", "<\\/")}</script>
<script src="{root}dashpacks/tarjetas.js?v={VERSION}"></script>
<script src="{root}dashpacks/galeria.js?v={VERSION}"></script>
</body>
</html>
"""


def write_pages(doc):
    with open(os.path.join(HERE, "textos.json"), encoding="utf-8") as f:
        texts = json.load(f)
    holes = lambda v: sorted(re.findall(r"\{\w+\}|<[^>]+>", v))
    for lang in LANGS:
        t = texts[lang]
        bad = sorted(set(t) ^ set(texts["es"])) + [k for k in t if k in texts["es"] and (not t[k] or holes(t[k]) != holes(texts["es"][k]))]
        if bad:
            sys.exit("textos.json, %s: check %s" % (lang, ", ".join(bad)))
        folder = HERE if lang == "es" else os.path.join(SITE, lang, "dashpacks")
        os.makedirs(folder, exist_ok=True)
        with open(os.path.join(folder, "index.html"), "w", encoding="utf-8", newline="\n") as f:
            f.write(page(lang, t, doc))


def main():
    doc = build()
    text = json.dumps(doc, ensure_ascii=False, indent=2) + "\n"
    with open(INDEX, "w", encoding="utf-8", newline="\n") as f:
        f.write(text)
    write_pages(doc)
    print("wrote index.json and the gallery in %d languages" % len(LANGS))


if __name__ == "__main__":
    main()
