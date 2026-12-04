# BMW Motorrad TFT 10,25" — especificación (clean room)

> Sin información obtenida del software de terceros.

## Estado

**Hipótesis / sin moto confirmada.** Todo está a la espera de una captura o log de **nuestra** app con una moto real.

## Qué se sabe por fuentes permitidas

- NConnect afirma en sus **notas públicas** (solo como pista de *qué* es posible) que proyecta al TFT de 10,25" de BMW (R 1300 RT, R 1250 RT, K 1600, CE 04). `[fuente: notas públicas de NConnect, sin verificar]`
- **SmartDeviceLink (SDL)** es un protocolo abierto de proyección (Ford/Genivi). `[fuente: documentación pública de SmartDeviceLink — smartdevicelink.com]`
- **Hipótesis a confirmar:** que el cuadro BMW hable SDL (o qué protocolo usa). No hay todavía confirmación con una captura propia ni con documentación pública de BMW.

## Qué hay que confirmar con una moto real

- Transporte (Bluetooth clásico + Wi-Fi, USB, …).
- Protocolo de proyección (¿SDL?, ¿otro?).
- Resolución y códec de vídeo.
- Eventos de los mandos del manillar.

La sonda «Diagnóstico de marca» registra lo que anuncia la moto (Bluetooth, Wi-Fi, USB) sin escribir nada, para responder a esto.
