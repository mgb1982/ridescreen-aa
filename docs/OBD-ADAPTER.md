# Proposal: support for a DIY OBD / CAN adapter (ESP32) — what it can do

*(Español abajo · English first)*

A home-made OBD2 adapter built around an **ESP32-C3** and a CAN transceiver, plugged into the bike's diagnostic socket and
linked to the phone over **Bluetooth Low Energy**. It has been used on a **Zontes 368G**. This page only lists what it does
for a rider; how it talks is not described here.

## What the app could show

From the bike itself, much faster than a normal ELM327 (25–50 readings a second):

- Engine: revs, throttle, coolant temperature, intake air, ignition values and the other standard OBD2 values.
- **Tyres**: front and rear pressure and temperature (from the bike's own tyre sensors).
- **Dash values**: odometer, trip, kilometres to the next service, fuel level, range, average consumption and speed.
- Battery voltage and ride mode.
- The outside temperature (taken from the front tyre).

The last values stay on screen when the bike is off, with how long ago they were heard.

## What the adapter does on its own

- **Heated grips**, with or without the phone: automatic by outside temperature (a curve of six points), or by time (power steps).
  It warms up quickly, then keeps a set power, and only works while the engine is running.
- Updates its own firmware **over Bluetooth** from the phone.
- A low-power sleep mode when no phone is linked, for a bike that stays parked with the socket always powered.

## What it needs from the app

- A Bluetooth LE connection to the adapter and a screen that shows the values above.
- Optionally a settings screen for the grips (curve, steps) and one to update the firmware.

The source of the adapter's firmware and the phone-side screens are public (AGPL-3.0); I am happy to adapt them to your app,
or to share the details privately if you decide to go ahead.

---

# Propuesta: compatibilidad con un adaptador OBD / CAN casero (ESP32) — qué puede hacer

Un adaptador OBD2 casero basado en un **ESP32-C3** y un transceptor CAN, que se enchufa al conector de diagnóstico de la
moto y habla con el móvil por **Bluetooth Low Energy**. Se ha usado en una **Zontes 368G**. Esta página solo enumera lo que
aporta al motorista; no describe el protocolo.

## Qué podría mostrar la app

Directamente de la moto, mucho más rápido que un ELM327 normal (25–50 lecturas por segundo):

- Motor: revoluciones, acelerador, temperatura del refrigerante, aire de admisión y demás valores OBD2 estándar.
- **Neumáticos**: presión y temperatura delantera y trasera (de los sensores de la propia moto).
- **Datos del cuadro**: cuentakilómetros, parcial, kilómetros hasta el próximo servicio, nivel de combustible, autonomía,
  consumo y velocidad medios.
- Tensión de la batería y modo de conducción.
- Temperatura exterior (tomada del neumático delantero).

Los últimos valores se quedan en pantalla con la moto apagada, indicando hace cuánto se oyeron.

## Qué hace el adaptador por sí solo

- **Puños calefactados**, con o sin móvil: automático según la temperatura exterior (una curva de seis puntos) o por tiempo
  (escalones de potencia). Calienta rápido, mantiene una potencia fijada y solo funciona con el motor en marcha.
- Actualiza su propio firmware **por Bluetooth** desde el móvil.
- Un modo de bajo consumo cuando no hay móvil conectado, para una moto aparcada con el conector siempre alimentado.

## Qué necesitaría de la app

- Una conexión Bluetooth LE con el adaptador y una pantalla que muestre los valores anteriores.
- Opcionalmente, una pantalla de ajustes de los puños (curva, escalones) y otra para actualizar el firmware.

El código del firmware del adaptador y las pantallas del móvil son públicos (AGPL-3.0). Estaré encantado de adaptarlos a tu app
o de compartir los detalles en privado si decides seguir adelante.
