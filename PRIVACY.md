# OpenCfMoto — Privacy & Permissions

_Last updated: 2027-01-02 (closures and roadworks, petrol stations without a price, short map links: version 3.2)_

> **RideScreen AA** is a fork of OpenCfMoto maintained by Manel (GitHub: mgb1982). Everything
> below applies to it; the only difference is **who receives the anonymous reports** — since
> v1.1 they go to a service run by the fork maintainer, not to the original OpenCfMoto project.

OpenCfMoto is a **local-first** app. It connects your phone to a CFMoto MotoPlay
dashboard (T-Box) over the bike's own Wi-Fi and projects Android Auto or your
screen to the dash. It has **no user accounts and no ads**. Bike profiles, trip
logs, and full diagnostic logs stay on your phone unless *you* choose to share
them.

This document explains what the app can access, why, and where data goes.

---

## Summary

- **No account, no sign-in.** The app never asks who you are.
- **Optional anonymous telemetry (default on).** A random UUID, app version, and
  (when something breaks) a redacted crash/error snippet may be sent to a
  Cloudflare Worker operated by the RideScreen AA maintainer — so we can see roughly how many
  phones use the app and fix crashes. Turn it off anytime under
  **Setup → Privacy → Anonymous usage & crash reports**.
- **Your ride data stays on the device** (bike profiles, trip GPS logs, black-box recordings, keyless-box
  readings, passenger pairing). The few features that do contact a server are listed in
  [Data that leaves the phone](#data-that-leaves-the-phone-other) and each one can be left unused.
- Other traffic that leaves the phone (not to us as “who you are”):
  - **Map tiles** for the trip map are fetched from **OpenStreetMap** servers.
  - **Android Auto** content (Maps/Waze/media) is handled by Google's Android
    Auto app under Google's own terms — OpenCfMoto only relays its video to the
    dash.

---

## Permissions

### Requested while using the app

| Permission | When | Why | What it does *not* mean |
| --- | --- | --- | --- |
| **Camera** | When you scan a bike's pairing QR code | Reads the T-Box QR shown on the dash | Not needed for normal streaming; frames are not recorded or uploaded |
| **Location (fine)** | With Wi-Fi actions, and while recording a trip | Android requires location permission for Wi-Fi scanning/join; **and** the trip computer reads GPS to record your ride | See "Trip logging" below — this is the one feature that *does* record location, locally and only when enabled |
| **Location (all the time)** *(optional)* | Asked once, after fine location; you can refuse | When the app starts by itself over Bluetooth with the phone in your pocket, Android only allows full GPS for the ride if this is granted | Still only read while a trip is being recorded; stays on the phone like the rest of trip logging |
| **Nearby Wi-Fi / network state** | When connecting to a saved or new bike | Finds and requests the bike's Wi-Fi access point and talks to the local T-Box | Not used to access unrelated networks or the internet on your behalf |
| **Bluetooth (scan/connect)** | On the Setup screen's Bluetooth helper, and when you set the bike's keyless-box code | Reports whether the phone is paired to the bike so the handlebar media/call buttons work; connects to the bike's keyless box to read its battery voltage and lock state (read only) | Declared `neverForLocation`; not used to derive your location. The app does not lock or unlock the bike |
| **Bluetooth (advertise) / Nearby** | Only with Passenger mode | Lets a rider's phone and a paired passenger's phone find each other | No internet and no server involved; see "Passenger mode" below |
| **Microphone** | When Android Auto is projected | Relays your helmet or phone microphone to Android Auto so “Ok Google” works | The app does not record or store audio |
| **Calendar (read)** *(optional)* | Only if you enable calendar destinations | Suggests the location of your next calendar event as a one-tap destination | Read on the phone only; nothing is uploaded |
| **Photos & videos (read)** *(optional)* | When you pick clips for the trip video | Lets the video editor read the clips you choose | Processed on the phone; shared only when you tap Share |
| **Phone (make calls)** *(optional)* | If you add emergency contacts for the fall detector | Calls your first emergency contact, on speaker, if a crash is detected and you do not respond | Never calls anybody else, nor the emergency services |
| **SMS (send)** *(GitHub build only)* | If you add emergency contacts for the fall detector | Sends the alert text if a crash is detected and you do not respond | Not in the Play Store build; never used otherwise |
| **Notifications** | When starting mirroring / Android Auto (Android 13+) | Shows the required foreground-service status with controls to stop the session | Not telemetry; notifications stay on the phone |

### System confirmations and optional access

| Access | When | Why |
| --- | --- | --- |
| **Screen-capture approval** | Every time you start mirroring | Android requires you to approve capturing the display or a chosen app; the app cannot approve this silently |
| **Display over other apps** *(optional)* | Only if you enable seamless auto-resume | Lets the foreground service relaunch Android Auto after a long stop with the screen off. If not granted, you get a tap-to-resume notification instead |

### Technical permissions granted by Android

Internet and network-state access, Wi-Fi state/change, Wi-Fi multicast (for
NSD/mDNS discovery of the dash), foreground-service types (media projection,
connected device, location), and a wake lock. These keep the local T-Box
connection and the active projection alive. The manifest also declares package
visibility for Android Auto / Google Play services so the app can detect and
launch the installed Android Auto component — this does not grant access to your
Google account.

---

## Data the app stores on your phone

| Data | Where | Notes |
| --- | --- | --- |
| **Bike profiles** — SSID, Wi-Fi password, QR metadata, display name | App-private storage (`SharedPreferences`) | Stored in the app's sandbox on the device. It is **not** transmitted anywhere by the app. It is currently stored in plaintext within app-private storage (encryption at rest is a planned improvement); anyone with a rooted device could read it. It is **excluded from Android backups and phone-to-phone transfers** (since v2.4). |
| **Trip logs** — GPS route points, distance, duration, max/avg speed, timestamps | App-private storage | Created only when *Log trips automatically* is on, or when you start a manual recording. Viewable under **Trip ▸ Saved trips**, shown on a map, and deletable by long-press. Never uploaded by the app. They are **not** excluded from Android's own backup, so if you have Google's device backup on, Android may keep a copy in your Google account (see "Android backups"). |
| **Diagnostic log** | In-memory / app-private storage | A rolling technical log for troubleshooting. Shared **only** when you tap **Logs ▸ Share** and pick a destination yourself. |

- **Local log (v2.5).** The app keeps its own log on the phone for up to 7 days and at most 20 MB, in
  app-private storage; it survives app updates. Passwords and serial numbers are redacted, and Bluetooth
  and Wi‑Fi (MAC) addresses keep only their last two bytes, before a line is written. It is shared only when
  you tap **Logs ▸ Share**, and the Clear button on the log screen deletes it. It stays on the device and is
  excluded from Android's own backup and from device-to-device transfer, like the black-box recordings.
- **Bike and dash values (v2.5).** Stored on the phone only: the odometer reading from the bike's ECU (OBD
  PID 31) for the maintenance logbook, the throttle calibration value, the lean-angle calibration, and the
  dashboard background picture you choose. The picture is also excluded from Android backups.

### Trip logging (location history)

Unlike a pure connection app, OpenCfMoto includes a GPS **trip computer** that
**does record a location history** — your route and speed — while a trip is
being logged. This is a deliberate feature, it is **on-device only**, and you
control it:

- It records when *Log trips automatically* is enabled (Setup ▸ Startup &
  recovery) during a projection session, or when you press Start on the Trip
  screen.
- Trips are stored locally and can be deleted individually.
- The route data is never sent to the project or any analytics service.

---

## Anonymous telemetry (optional)

When **Anonymous usage & crash reports** is on (Setup → Privacy):

| Sent | Not sent |
| --- | --- |
| Random UUID generated on the phone | Name, email, Google account |
| App version / Android API level / UI locale | Bike SSID, Wi‑Fi password, QR secrets |
| Phone model (e.g. “samsung SM-S918B”) and installed RAM, rounded | Serial numbers, IMEI, advertising ID |
| Occasional “still installed” heartbeat | GPS trip routes or destinations |
| The bike's dash **model number** from its pairing code (a number shared by many bikes), the dash's **screen size** (Android only) and whether the picture **reached the dash** (worked / did not / not tried) and, if not, how far the connection got: no pairing code saved, code saved, attempt, Android Auto ready, bike Wi‑Fi or dash answered *(only after the notice that says so)* | The bike's Wi‑Fi name, MAC address, serial numbers, name or any other identifier of the bike |
| Redacted crash stack / short error text | Dash video, camera frames, contacts |

When a design is installed from the gallery inside the app, the app also reports which design it was *(only after the
notice that says so)*. It is sent without the random UUID, and only a daily total per design and platform is kept, for 400 days.

If the phone has no internet (or is only on the bike SoftAP), events stay in a
small local queue and upload later over cellular/home Wi‑Fi. Turning the toggle
**Off** stops uploads and clears the outbound queue.

The ingest service is a Cloudflare Worker + D1 database run by the RideScreen AA
maintainer; its full source is in this repository under [`telemetry/`](telemetry/).
It stores only what the app sends (the random UUID, version info, Android API
level, UI language, the phone model and RAM, whether the app is the Android or the iPhone one, the dash model
number, its screen size and whether the connection to the dash worked, and the redacted crash/error text), plus the country your
connection comes from (a two-letter code such as ES or TH, as Cloudflare resolves it; since 27 Nov 2026). It does
**not** store your IP address, city or any request headers (Cloudflare, as the host, keeps its own request logs for a few days:
see [Group rides](#group-rides)). Records are deleted automatically
after 180 days without activity. New crashes and errors trigger a private
Telegram notification to the maintainer so they can be fixed quickly; the data is
not shared with anyone else and is used for maintenance only.

Builds of RideScreen AA up to v1 sent these reports to the original OpenCfMoto
project's service ([opencfmoto-telemetry](https://github.com/zanderp/opencfmoto-telemetry)).

## Website

The website (ridescreen.app) counts page views, dash-pack downloads and clicks on the App Store and Android download buttons
as **daily totals** (for example "page /guia/ seen 12 times today", "pack X downloaded 3 times today", "App Store button
clicked 5 times today on page /ios/"). It sets no cookies and stores no identifier and no IP address; a
visit is told apart from a page view only by a flag that lives in the open tab (session storage) and disappears when it is
closed. Nothing is sent if your browser sends Do Not Track or Global Privacy Control. The counters are received by the same
open-source Worker as the anonymous reports (source under [`telemetry/`](telemetry/), see `src/web.js`) and rows are deleted
after 400 days. (Cloudflare and GitHub, as hosts, keep their own request logs, as described under [Group rides](#group-rides).)

## Ride extras (v1.2)

- **Where did I park?** The bike's last GPS position when you disconnect from the dash is stored
  **on the phone** and sent to **your own watch** over Bluetooth. Nothing leaves your devices. Turn
  it off in Setup → Ride extras; turning it off deletes the saved spot.
- **Rain alert.** When a ride starts, the app asks [Open-Meteo](https://open-meteo.com) for the
  forecast at your position **rounded to about 1 km** (two decimals). No ID, no history; Open-Meteo
  receives the request like any website would (including your IP address). Off in Setup → Ride extras.
  The same forecast, with the position rounded the same way, feeds the weather card on the dash and the
  warning when rain is expected over your parked bike (asked for the parking spot).
- **Turn vibrations on the watch.** Uses the navigation instructions Android Auto sends to the dash
  (next manoeuvre and distance). They only travel from your phone to your watch.
- **Share my ride live** (off unless you start it each time). While active, your position and speed
  are sent every ~10 s to the RideScreen AA server (the same Cloudflare Worker as the anonymous
  reports, code in [`telemetry/src/live.js`](telemetry/src/live.js)) under a random link, and anyone
  with the link can see them on a map. It stops when you tap stop, a few minutes after the ride ends,
  or after 12 hours at most. The positions and the link are **deleted 24 hours after it ends**. The
  name shown is the one you type (optional).

## v2 additions

- **Trip names** ("Sants → Zona Franca"). For each saved trip the app asks OpenStreetMap's
  [Nominatim](https://nominatim.org) for the neighbourhood of its start and end points, **rounded to
  about 100 m** (three decimals), at most one request per second. The name is stored on the phone;
  nothing else about the trip is sent.
- **Maintenance logbook, records, heat map, year in review.** Computed and stored **only on the
  phone**. Share images are created only when you tap *Share* and go where you send them.
- **Head unit server check.** A connection attempt to `127.0.0.1:5277` on the phone itself; nothing
  leaves the device.
- **Heart rate on trips.** While the phone records a trip, the watch keeps its heart-rate sensor on (an
  ongoing notification shows it) and sends the readings to your phone over Bluetooth. The phone stores
  them with that trip, and a trip video you make can show them (it leaves your phone only if you share
  that video). Nothing else leaves your devices; GPX files and shared trip images do not include them. Without the heart-rate permission on the watch, none of this happens.
- **Watch compass.** The watch asks for location permission to point at the parked bike; the position
  stays on the watch.

## v2.1 – v2.4 additions

- **Passenger mode (v2.3).** Two RideScreen phones talk directly through Google's Nearby Connections
  (Bluetooth, no internet, no server of ours). You pair once: both phones show the same 4-digit code and
  both confirm, and a shared secret is stored on both phones. Afterwards your phone is only visible to
  passengers it knows, and every connection must prove the secret before any command (destination,
  Android Auto navigation keys, music) is accepted. You can delete a passenger in the app. The pairing is
  excluded from Android backups.
- **Keyless-box reading (v2.3/v2.4).** If you enter the code of your bike's keyless (PKE) box, the app
  connects to it over Bluetooth and **only reads** the battery voltage and the lock state, to show the
  battery card and to tell whether the engine is running (above ~13.2 V on, below ~12.8 V off). It does not
  lock, unlock or write anything. The box's code and Bluetooth address are stored on the phone only, are
  never uploaded and are excluded from Android backups.
- **Fall detector and black box (v2.3, experimental).** While armed during a ride, the detector keeps the
  last ~65 s of motion (acceleration, lean, GPS speed/heading/position) **in memory only**; nothing is written
  during a normal ride. If it detects an impact, the 60 s before and 30 s after are saved to a small file
  on the phone (the last 10 are kept) so you can read or share a summary. If you do not respond, the app
  calls the first of the emergency contacts you chose, on speaker. The GitHub build also sends an SMS with
  a map link to up to 3 of them, and a second one later with a fresh position. It never calls
  emergency services by itself. The detector can be wrong: it is not a certified safety device. The
  contacts and the recordings stay on the phone and are excluded from Android backups.
- **Traffic lights and road data.** The app downloads traffic-signal positions from OpenStreetMap through
  the public Overpass service (`overpass-api.de`, with `overpass.private.coffee` and `overpass.kumi.systems`
  as fallbacks), one request per ~5 km map cell you ride through, and caches them on the phone. The roads of
  offline map areas, points of interest and the speed cameras and limits (see
  [v3.0 additions](#v30-additions)) use the same service. The requests contain the map area (or a position),
  no ID and no history; Overpass sees them like any website would, including your IP address. The street
  name of each junction shown in *Your traffic lights* is looked up on Nominatim from the junction's
  coordinates (about 1 m precision, only for the few junctions shown, then cached on the phone); the
  request carries no ID, but those junctions are places where you stop. These name lookups happen only
  when you open the *Your traffic lights* screen.
- **Fuel prices (Spain and Italy).** The app downloads petrol prices from `ridescreen.app/fuel/`, a set of ~25 km
  tiles generated from open data of Spain's Ministry for the Ecological Transition (every hour) and of Italy's
  [Ministero delle Imprese e del Made in Italy](https://www.mimit.gov.it/it/open-data/elenco-dataset/carburanti-prezzi-praticati-e-anagrafica-degli-impianti)
  (once a day, [IODL 2.0](https://www.dati.gov.it/iodl/2.0/)). It asks only for the tile(s) around you, so
  the server can see roughly which area you are in (and your IP address, like any website), but no ID
  and no exact position.
- **Closures and roadworks (Spain).** With a route in Spain, the app downloads one list of closed roads, works, accidents and
  queues from the RideScreen server (a Cloudflare Worker, source under [`road-events/`](https://github.com/mgb1982/ridescreen-aa/tree/fix/road-events/road-events)) and looks on the phone for
  the ones on your route. The list is the same for everybody: neither your position nor your route is sent, and the server keeps
  nothing of who asks. If a road on your way is closed, a few points of it go to the public routing service with your request.
  It can be switched off in the map settings.
- **Short map links.** When you share a short link of Google Maps or Apple Maps with the app, it opens that link to learn which
  place or route it is, so Google or Apple receive the request like from any browser. Full links are read on the phone.
- **Routes and place search.** When you plan a route or navigate to a place from the map, the start and
  destination coordinates go to a public routing service: Valhalla (`valhalla1.openstreetmap.de`) or the
  OSRM demo server, or OpenRouteService if you add your own free API key; the stops you add on the way go
  too. The estimated arrival time of the arrival notice is computed with the same routing service from your
  position and the saved destination. Place search sends the text you type, with your position to rank
  nearby results, to Photon (`photon.komoot.io`) and Nominatim. The dash map style and tiles come from
  OpenFreeMap (`tiles.openfreemap.org`).
- **Trip video, maintenance, records, trophies, year in review.** Created and stored only on the phone.
- **Updates.** The app and the watch app ask GitHub's public API (`api.github.com`) for the latest
  RideScreen AA release. GitHub receives the request like any website would, including your IP address.
  Nothing about you is sent.

## v2.5 additions

- **Parking widget.** A home-screen widget shows your saved parking spot. Tapping it opens walking directions
  in a maps app. It reads the spot from the phone and makes no network request of its own.
- **Trip video fields.** The data fields you choose for a trip video are saved on the phone. The video is
  made and stored on the phone, and shared only when you tap Share.

## v3.0 additions

- **Petrol stations without a price.** Where we publish no prices, *Nearby petrol stations* shows the nearest ones of
  OpenStreetMap: from files of ours on `ridescreen.app/data/stations/` where there are (the server sees which area of about
  50 km and which country you ask for, and your IP address), or else from the public Overpass service, which receives your
  position rounded to about 1 km. Neither receives an ID. Only when you open that screen. The country comes from the phone's
  own geocoder (see *Country* below).
- **Speed cameras, average-speed sections and speed limits.** On by default; you can turn it off in the map
  options (*Cameras and speed limit*). While it is on and the phone knows where you are, the app downloads the
  speed cameras, average-speed sections and road speed limits around you, and asks again as you move. It asks,
  in this order: (1) RideScreen's own files on `ridescreen.app`: `/data/limits/` (roads with their speed limit,
  in cells of about 5 km) and `/data/cameras/` (one file per country, checked at most once a day). The server
  sees which cells or which country you ask for, so roughly where you are, and your IP address, like any
  website, but no ID and no exact position. (2) Where there is no file of ours, the public OpenStreetMap
  service Overpass (`overpass-api.de`, with `overpass.private.coffee` and `overpass.kumi.systems` as
  fallbacks), which receives a square of about 4 km around you (moved up to 1 km ahead when you ride faster
  than 30 km/h), with no ID and no history, and sees your IP address like any website. The results are cached
  on the phone. With the switch off, none of this is downloaded.
- **Country.** To know which country you are in, and so whether cameras are shown there, the app asks the
  phone's own geocoder (an Android system service) for the country of your position. On most Android phones
  that service is provided by Google, under Google's terms.
- **Offline maps.** The map tiles of an area you download come from OpenFreeMap (`tiles.openfreemap.org`);
  the roads for routing without coverage come from Overpass. Both receive the area you chose, nothing else.
- **Your usual route and the dash designs editor.** Your usual route is worked out from the trips saved on
  the phone, and the editor runs inside the app; neither sends anything.

## Group rides

An optional feature: you create a group, or join one with an 8-character code, and the riders of the group see each
other on a map. It needs no account and nothing is sent unless you create or join a group.

- **What is sent.** While you are in a group, the app sends to the RideScreen server (the same Cloudflare Worker as the
  anonymous reports; code in [`telemetry/src/grp/`](telemetry/src/grp/)) your **position, speed, heading and the nickname
  you type** (at most 12 characters), about every 10 seconds (every 30 seconds when you are stopped), and receives the same
  data from the other riders. During the ride you can change your nickname and, if you want, set a **small photo**
  (a square picture of 96 × 96 pixels, about 6 KB): one of you, or of your bike, whichever you choose (for example
  the photo of your bike from the garage). The photo is sent only when you choose one; if it shows the bike's number
  plate, the group will see it too. If you create the group and choose to share a route, the app also sends the route's name, its line and its stops (a name and a position for each); see *Shared route* below.
- **Who sees it.** Only the other riders of that group, on their phones. Anyone who has the group's code can join, so share
  it only with people you ride with. Your phone holds a secret that proves to the server that you are a member; the server
  keeps only a hash of it. There is no public page, search or export for groups.
- **How long it is kept.** Positions are held only in the server's memory (no track history is written). The member list
  (nicknames, the hash of each secret), the photos and the shared route are stored while the group lives and are **deleted when you leave
  (your entry and your photo at once; the route stays for the others), two minutes after the creator ends the ride, ten minutes after the last rider has
  left, and in any case 12 hours after the group was created**. Nothing about a group is kept after that. The other riders'
  phones keep your photo only while the group lasts.
- **Shared route (optional).** Only the person who created the group can share a route, and only when they decide to, after a notice that says who will see it. The route's name, its line and its stops (at most 200, a name and a position each) are sent to the other riders of the group, who are the only ones who can see it. The line is simplified (to about 20 m) before it is sent. When the route is longer than 2 km, it is sent without its first and last 300 metres and without the stops inside them, so the place where it starts or ends (often someone's home) is not shared. It is kept only while the group lives and is deleted when whoever shared it removes it, two minutes after the creator ends the ride, ten minutes after the last rider has left and in any case 12 hours after the group was created; it is not deleted when a rider leaves. Nobody starts it for you: each rider chooses whether to follow it. A rider's phone keeps a received route only while the group lasts, unless that rider saves it to their own routes (with no sender and no group).
- **Group notices.** The notices (someone stops, falls behind, loses signal, joins or leaves, the ride ends) are worked out on each phone from the data already shared in the group; they send nothing more to the server.
- **How to leave.** Tap *Leave group*: your entry is removed and the app stops sending. If you only close the app or lose
  coverage, the others see you as "lost" and your entry stays until the group is deleted as described above.
- **What is not stored.** No account, no phone number and no IP address in the group data, and no per-rider log written by
  RideScreen's code. To limit abuse the server keeps, in memory and for minutes, a counter per client under a name derived
  from a salted hash of the connection that changes every day (not the address itself), and a number with the count of
  groups created per hour.
- **Host.** The service runs on Cloudflare, which as the host sees every request to the server, including the connection
  address. Cloudflare's own Worker logs are switched on for this service and may record the web address of each request
  (for groups it contains the group's code), request headers and connection details, for up to 7 days.
  RideScreen's code writes no positions, nicknames or photos to them. This applies to every request to this server,
  including the anonymous reports above.

## Android backups

RideScreen AA allows Android's own backup. These are **excluded** from cloud backups and phone-to-phone
transfers: the bike's Wi‑Fi password (inside the saved QR), the phone-hotspot password, emergency and
arrival contacts, the passenger pairing, the keyless-box code and the black-box recordings. Everything
else (for example saved trips, saved places, the maintenance log and your settings) may be included if
backups are switched on for your phone; in that case Android stores them in your Google account under
Google's terms, not on any server of this project. After a restore you scan the bike's QR again.

## Data that leaves the phone (other)

- **OpenStreetMap tiles:** Opening a trip's map downloads map imagery from
  OpenStreetMap tile servers for the area of your route. Those requests reach
  OSM's infrastructure and are subject to OpenStreetMap's own policies. Map data
  is © OpenStreetMap contributors (ODbL).
- **Android Auto:** Navigation and media run inside Google's Android Auto app;
  OpenCfMoto only receives and relays its video/audio to the dash. Anything
  Android Auto or its apps send is governed by Google's and those apps' terms.
- **Group rides:** nickname, position, optional photo and, if the creator shares it, the route (name, line and stops) go to the other riders of your group through the RideScreen server;
  see [Group rides](#group-rides).
- **Speed cameras and limits** (on by default): the area around you goes to `ridescreen.app` and to Overpass;
  see [v3.0 additions](#v30-additions).
- The **bike's Wi-Fi** is a local display transport and may have no internet.
  The app keeps it separate from your normal connectivity where Android allows.

---

## If a permission is denied

The app still opens. Only the related feature is unavailable: without **Camera**,
import a QR from a saved bike; without **Nearby Wi-Fi/Location**, the dash can't
be discovered or joined; without **Notifications**, projection can't run as a
managed foreground session; without **screen-capture approval**, mirroring can't
start; without **Location while logging**, trips won't record a route. Optional
overlay dimming/seamless-resume simply stays off unless granted.

---

## Contact

RideScreen AA questions: open an issue at <https://github.com/mgb1982/ridescreen-aa/issues>.
OpenCfMoto (the original project) is an independent, unofficial project by
Alexandru: <https://alexandru.rocks>.

CFMOTO, MotoPlay, EasyConn, Android Auto, and Google are trademarks of their
respective owners; this project is not affiliated with or endorsed by them.
