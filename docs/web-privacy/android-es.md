# Política de privacidad de RideScreen para Android

RideScreen es una app para Android que muestra en el cuadro de tu moto Android Auto, un mapa propio o la pantalla del móvil, y te deja grabar viajes. La publica Manel García (GitHub: mgb1982), a título individual. Contacto: hola@ridescreen.app

Última actualización: 2 de enero de 2027

Vale para la versión de Google Play y para la que se descarga de ridescreen.app. Donde se diferencian, se dice.

## En resumen

- **No hay cuentas ni anuncios.** La app no te pide registrarte y no usa tus datos para publicidad.
- **Tus viajes se quedan en tu móvil.** Los viajes, las rutas, los ajustes y los datos de la moto se guardan en el propio teléfono.
- **No se venden datos.** Algunas funciones envían tu posición a servicios de mapas para poder funcionar; están todas en esta página.
- **Los informes anónimos vienen activados** y se apagan en Ajustes › Privacidad.

## Por qué Google Play dice que la app puede compartir tu ubicación

Porque algunas funciones necesitan preguntar a un servicio de mapas o del tiempo: calcular una ruta, buscar un sitio, poner nombre a un viaje, ver la lluvia o mostrar radares. Para eso le envían la posición o la zona necesaria y, si buscas o pides una ruta, lo que escribes, el destino y las paradas. No le envían tu nombre ni ningún identificador tuyo, aunque, como cualquier web, ve tu dirección IP. Google llama «compartir» a cualquier dato que llega a otra empresa, y por eso lo declaramos.

No vendemos tus datos, no hay anuncios y no usamos tu ubicación para publicidad. Tus viajes se guardan en tu móvil y no pasan por nuestros servidores; si tienes activada la copia de seguridad de Android, también pueden guardarse en tu cuenta de Google. Tu posición exacta solo pasa por nuestro servidor si compartes un viaje en directo o entras en una salida en grupo, con el nombre o apodo que pongas. La ven quienes tengan el enlace o estén en el grupo, y se borra después.

## Qué permisos pide y para qué

| Permiso | Para qué se usa |
|---|---|
| Ubicación | Encontrar la Wi‑Fi de la moto (Android lo exige), grabar viajes, guiarte, mostrar el mapa y guardar dónde aparcas. |
| Ubicación en todo momento (opcional) | La app arranca sola cuando el móvil se conecta a la moto, con el teléfono en el bolsillo. Con este permiso puede grabar el viaje, guardar dónde aparcas y vigilar una caída sin que la abras. |
| Bluetooth y dispositivos cercanos | Reconocer la moto, leer y manejar la caja sin llave, leer un adaptador OBD y conectar con el móvil de tu pasajero. |
| Cámara | Leer el código QR del cuadro y hacer la foto de dónde aparcas. |
| Micrófono | Pasar tu voz al asistente de Android Auto. La app no graba ni guarda audio. |
| Calendario (opcional) | Proponerte como destino el lugar de tu próxima cita. Se lee en el móvil y no se envía. |
| Notificaciones | Enseñar que la app está funcionando, con el botón para pararla, y los avisos. |
| Mostrarse sobre otras apps (opcional) | Retomar Android Auto después de una parada larga. |
| Avisos a pantalla completa | Que la alarma de caída se vea con la pantalla bloqueada. |
| Captura de pantalla | Android te pregunta cada vez que usas el modo espejo. |
| Pulso (solo en el reloj, opcional) | Apuntar tus pulsaciones en el viaje que se está grabando. |
| Vídeos (solo en la versión de ridescreen.app) | Encontrar los clips de un viaje para hacer su vídeo. En la versión de Google Play eliges tú los clips y no hace falta permiso. |
| Teléfono: hacer llamadas (opcional) | Llamar a tu primer contacto de emergencia, con el altavoz puesto, si hay una caída y no respondes. |
| SMS (solo en la versión de ridescreen.app) | Avisar a tus contactos si hay una caída y no respondes. La versión de Google Play no manda mensajes. |

Puedes quitar cualquiera de ellos en los ajustes de Android. Solo dejará de funcionar lo que depende de él.

## Datos que se guardan en tu móvil

- Las motos que has añadido, con el nombre y la contraseña de su Wi‑Fi.
- Los viajes: recorrido, distancia, tiempos, velocidades y, si usas el reloj, el pulso.
- Rutas, sitios guardados, aparcamientos con su foto, mantenimiento, ajustes y diseños del cuadro.
- El código de la caja sin llave, si lo pones.
- Los contactos de emergencia y de llegada que elijas.
- Un registro técnico de los últimos 7 días, sin contraseñas ni números de serie.
- Si el detector de caídas nota un golpe, los segundos de antes y de después (como mucho, los 10 últimos golpes y los 3 últimos baches fuertes).

La app no sube nada de esto. Sale del móvil solo si tú lo compartes, por ejemplo al enviar un registro, exportar una ruta o hacer una copia completa. Lo borras desde la app o desinstalándola.

**Copias de Android.** Si tienes activada la copia de seguridad de Google, Android puede guardar en tu cuenta los viajes, los sitios y los ajustes. Quedan fuera las contraseñas de las Wi‑Fi, los contactos, el emparejamiento con el pasajero, el código de la caja sin llave y las grabaciones de caídas.

## La caja sin llave de la moto

Si pones el código de tu moto, la app se conecta a su caja por Bluetooth. Lee el voltaje de la batería y si está bloqueada, y envía las órdenes que tú das: bloquear, desbloquear, abrir el asiento o el depósito. Todo va directo del móvil a la moto, sin pasar por ningún servidor.

## Conexiones a internet

Estos servicios reciben la petición y tu dirección IP, como cualquier web que visitas. La app no les envía ningún identificador tuyo.

| Para qué | A quién | Qué recibe |
|---|---|---|
| Mapa del cuadro y mapas sin conexión | OpenFreeMap | La zona que se ve o que descargas |
| Mapa del cuadro en China continental, solo si pones tu clave | Tianditu (tianditu.gov.cn) | La zona que se ve y tu clave |
| Mapa de un viaje guardado | OpenStreetMap | La zona del viaje |
| Calcular rutas y la hora de llegada | Valhalla (FOSSGIS), OSRM u OpenRouteService si pones tu clave | Salida, destino y paradas. Desde la versión 3.2, si hay una carretera cortada en tu camino, también unos puntos de ese corte |
| Cortes y obras en tu ruta, en España (desde la versión 3.2) | Servidor de RideScreen, alojado en Cloudflare | Solo que pides la lista, que es la misma para todos. Ni tu posición ni tu ruta: la app busca en el móvil lo que te afecta. Se apaga en las opciones del mapa |
| Abrir un enlace corto de Google Maps o de Apple Maps (desde la versión 3.2) | Google o Apple | El enlace que compartes con la app |
| Buscar un sitio | Photon (Komoot) y Nominatim (OpenStreetMap) | Lo que escribes y tu posición |
| Nombre de los viajes | Nominatim | Inicio y final, redondeados a unos 100 m |
| Calles de «Tus semáforos» | Nominatim | La posición de esos cruces, solo al abrir la pantalla |
| Radares y límites de velocidad | ridescreen.app y, donde no hay datos nuestros, Overpass (OpenStreetMap) | La zona, de unos 5 km, y el país |
| Semáforos, sitios y carreteras sin conexión | Overpass | La zona del mapa |
| El tiempo y el aviso de lluvia | Open‑Meteo | Tu posición o la del aparcamiento y, si ves el tiempo de una ruta, entre 2 y 8 puntos de ella; todo redondeado a 1 km |
| Gasolineras con precio, en España e Italia | ridescreen.app | La zona, de unos 25 km |
| Gasolineras sin precio, en otros países (desde la versión 3.2) | ridescreen.app y, donde no hay datos nuestros, Overpass | La zona, de unos 50 km, y el país; a Overpass, tu posición redondeada a 1 km. Solo al abrir esa pantalla |
| Galería de diseños | ridescreen.app | Qué diseños miras o descargas, nada sobre ti |
| Saber si hay versión nueva (solo la versión de ridescreen.app) | GitHub | Nada más |

- **Radares y límites** vienen activados. Se apagan en las opciones del mapa.
- **País.** Para saber si allí se pueden mostrar los radares, la app pregunta el país al propio Android. En la mayoría de los móviles responde Google.
- **Android Auto** y las apps que uses en él son de Google y de sus autores, con sus propias condiciones. RideScreen solo lleva su imagen y su sonido al cuadro.
- **Modo pasajero.** Los dos móviles hablan directamente entre ellos, sin servidor nuestro.
- **Abrir en otra app.** Si abres un sitio en Google Maps, Waze u otra app, esa app recibe el sitio.

## Funciones que usan nuestro servidor

Usan un servicio propio de RideScreen alojado en Cloudflare. Su código es público, en la carpeta `telemetry` del proyecto.

### Informes anónimos de uso y fallos

Vienen activados. Se apagan en Ajustes › Privacidad.

- **Qué se envía:** un número al azar creado en tu móvil, la versión de la app y de Android, el idioma, el modelo de móvil y su memoria, el modelo y el tamaño del cuadro (un número que comparten muchas motos), si la imagen llegó al cuadro y, si algo falla, un texto técnico. Antes de enviarlo, la app quita contraseñas, nombres de Wi‑Fi y números de serie, y si hay una posición la redondea a unos 10 km.
- **Qué no se envía:** tu nombre, tu correo, tus viajes, tus destinos, ni nada que identifique a tu moto.
- **Qué guarda el servidor:** eso y el país desde el que te conectas. No guarda tu dirección IP.
- **Aviso al desarrollador:** cuando aparece un fallo nuevo, o se repite mucho, el servidor manda a un chat privado de Telegram del desarrollador el texto técnico y las versiones de la app y de Android, sin tu identificador. Así se puede arreglar pronto.
- **Cuánto dura:** en el servidor se borra tras 180 días sin actividad. Ese borrado no alcanza a los avisos de Telegram.

### Compartir mi viaje en directo

Empieza solo cuando tú lo activas. Envía tu posición, tu velocidad y el nombre que pongas, cada pocos segundos. Quien tenga el enlace te ve en un mapa. Acaba cuando la paras, poco después de terminar el viaje o, como mucho, a las 12 horas. Las posiciones se borran 24 horas después de acabar.

### Salidas en grupo

No se envía nada hasta que creas un grupo o te unes a uno.

- **Qué se envía:** tu posición, velocidad, rumbo y el apodo que escribas. Si tú eliges una, también una foto pequeña tuya o de tu moto; si se ve la matrícula, el grupo la verá.
- **Mensajes rápidos:** si mandas uno desde el reloj (gasolina, espera, parada, ayuda o de acuerdo), el servidor lo pasa al grupo y caduca entre 2 y 30 minutos después.
- **Quién lo ve:** solo los miembros del grupo. Cualquiera con el código puede unirse, así que compártelo solo con quien sales.
- **Ruta compartida (opcional):** solo quien crea el grupo puede compartir una. Se envían su nombre, el trazado y las paradas. Si mide más de 2 km, se quitan los primeros y los últimos 300 metros.
- **Cuánto dura:** no se guarda ningún historial de posiciones. Tu apodo y tu foto se borran cuando sales. Todo lo del grupo se borra dos minutos después de que quien lo creó termine la salida, diez minutos después de salir el último y, en cualquier caso, a las 12 horas de crearlo.

Cloudflare, como alojamiento, guarda sus propios registros de peticiones hasta 7 días. Pueden incluir la dirección web de la petición (en los grupos, lleva el código del grupo) y datos de la conexión. RideScreen no escribe en ellos posiciones, apodos ni fotos.

## Pedir que se borren tus datos

- **Lo que hay en tu móvil** lo borras tú.
- **Los grupos y el viaje en directo** se borran solos en los plazos de arriba.
- **Los informes anónimos:** escribe a hola@ridescreen.app con el identificador que aparece en Ajustes › Privacidad, y los borramos. Sin ese número no podemos saber cuáles son los tuyos. Los avisos de Telegram no llevan ese número, así que no podemos localizar los tuyos.

## Menores

RideScreen es para quien conduce una moto. No está dirigida a menores de 18 años.

## Cambios

Si cambia algo, se actualiza esta página y su fecha.
