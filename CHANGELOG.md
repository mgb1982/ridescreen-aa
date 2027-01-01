# Changelog

Changes for the RideScreen AA fork. Version 2.4 is currently a preview line, not a stable release.

## 3.2 (release candidate)

- **Bike data over OBD:** tyre pressure and temperature, fuel, range, total and trip kilometres, next service and engine hours in Bike ▸ Bike data, and as dash pack readings (`"format": 3`). Checked on the Zontes 125X; still being checked on others. Revs and speed by listening to the bus: a switch, off by default.
- **Portrait dashes:** a dash pack can carry its own portrait layout (`"portrait"`), and the editor makes and edits it.
- **Own map:** fuel stations and places go straight to the dash, roundabout arrows show your exit, spoken directions in Chinese, miles on the dash.
- **Navigation:** exits are told with their number and where they go ("in 700 metres, take exit 21 toward Terrassa"), 2 km ahead on a motorway, some 25 seconds before and at the exit itself, and a turn that follows in less than 10 seconds is told with it, once. The map comes closer on the way to a turn, with the turn always in sight. New arrows for exits, forks and merges, the lanes drawn, and a picture for each kind of speed camera. Off the route a new one comes in a few seconds, in the direction of travel. The arrival time uses the time of each stretch and the pace of this ride, not the speed of the moment. Arriving is told, and connecting to the bike keeps the route already chosen.
- **Lanes (Spain for now):** the routes of Valhalla, ORS and the saved roads show the lanes of a turn too; until now only those of OSRM did. From a file inside the app (`assets/lanes/junctions.dat`), made from OpenStreetMap; where it is not sure, nothing is drawn. The arrows of one lane share their trunk, and exits on Valhalla routes have the arrow of an exit. Not tried on the road yet. Where people drive on the left, the arrow of a lane to turn round points to the right.
- **Stops:** routes to a destination take up to eight stops, added from Routes or on the way, with the next one to skip; numbered on the map and said when reached.
- **Links:** share a place or a route from Google Maps, Apple Maps or Waze with RideScreen, or paste the link in the search box. Short links are followed only to Google and Apple.
- **Closures and roadworks (Spain):** told when setting off and on getting near, drawn on the map, and another way is looked for around a closed road. From the public lists of DGT, Servei Català de Trànsit, Barcelona and Madrid, looked at on the phone. It needs the address of our server when building (`ROAD_EVENTS_URL`); without it nothing shows.
- **Sharp bends:** a notice on the map and by voice, with a destination set and depending on the speed. A switch, on at first.
- **Connection:** many fixes when connecting and reconnecting; the destination and its stops are kept when the bike's Wi-Fi drops and comes back; the picture has the right size from the first connection on dashes we know; a notice when the phone closes the app in the middle of a ride, with the way to go on. Zontes 703RR in the list of bikes.
- **Clock:** QJ and other bikes with the 37501 dash.
- **Group rides:** rules before joining, hide or report a rider.
- **Lift-off and welcome (trial):** a film on the dash before setting off, from space down to the bike and over the route, with the group; and a short welcome with the weather when the bike connects with our own map. Only with the bike stopped. Each has its switch in Dash ▸ Lift-off.
- **Menus:** put in order, the same as on the iPhone. A new Dash tab has what the bike shows: what is on it, its design, the map and the screen, and the connection. Routes has everything about going somewhere, with its options always at hand; Trips, what was ridden; Bike, the key, the engine and the handlebar; and the gear, only what is of the app and the phone. "Where to?" is on Home. Whoever prefers the tabs and settings of before has a switch: Settings ▸ Classic menus.
- **Search:** a magnifying glass on every tab, Settings and Help finds any option of the app by its name or by what people call it, says where it is and takes you there.
- **Lift-off and welcome, smooth:** made into video on the phone before it is shown; the dash used to get 5 to 9 pictures a second, now all it asks for. A GPX opened before connecting stays on the map.
- **Designs:** nine more come with the app, the same as on the iPhone (Stock, Sprint, Air mail, Chronograph, Carbon GT, Neon District, Arcade); "Dashboard style" is now one screen, laid out as on the iPhone, with the scale of the dials in it.
- **Languages and name:** Malay; the app is now called RideScreen.

## 3.1

- **Home and Routes:** simpler Home (big dash card, quick row, keyless controls in a sheet, swipe the preview to change the design); a Routes tab with place search, Home and Work, and the weather along the route; "twisty route" preference; mountain-pass passport.
- **Portrait dashes:** built-in designs, own map, group screen and notices use the full height. Not tried on every dash.
- **Designs:** gallery inside the app by theme and with search; 26 new fonts; designs with the group list; editor in Ukrainian and Chinese.
- **Dash:** lean angle; battery voltage from the keyless box when the OBD gives none; crash countdown on the dash, cancelled by pressing the same bike button 3 times in a row; a new route on the map keeps the link.
- **Voge (37504) clock:** nothing of ours is started on CAR_CTRL before the dash asks for the time, and Zontes session messages are left out. Found by hawak and migueloporto.
- **Wear OS:** new Compose interface; group with quick messages, cameras and limit, marked spots, trip summary.
- **Fixes:** mirror mode, OBD adapter found again after Android erases its pairing, needless decoder restarts after a still screen, falls, backup, reconnection, live sharing on Android 10 and 11, crash 4af33a73.
- **Languages:** Ukrainian and Simplified Chinese (20 in all); optional Tianditu map in mainland China with the rider's own key, not tried there.

## 3.0

- **Group rides (in testing):** create a group or join one with a code (`XXXX-XXXX`, typed, pasted, or scanned from a QR; a whole pasted invitation gives its code). See the riders on a map and in a list (state, speed, distance, ahead or behind, "no signal"), leave, and end it for everybody if you created it. Free, no accounts. Nothing is sent until you accept the consent text. Each rider picks a nickname and, optionally, a photo (none by default); colours are the same on every phone. Android and iPhone riders share the same group. Tested with simulated riders and two phones, not yet with several bikes on the road.
- **Shared route:** the creator can share one of their routes with its stops; riders see the card and follow it only by asking, and can take a newer revision when the creator changes it. A route of the creator's own is sent without its first and last 300 m. The next stop of the group is shown.
- **Group notices:** a short card only when something happens (no signal for a minute, left behind, stopped for 2 minutes while you ride, someone joined or left, the group ended), one summary instead of one notice per rider, with the last rider measured along the shared route. They also show over a dashboard.
- **Group on the dash and in the pocket:** a marker per rider on the app's own map (nearest 6, then "+N"); a "group" dashboard design (format 2 readings `group_count`, `group_last_km`, `group_first_km`, `group_stop_km` and layer `group_list`) that is used while a group ride is on. A foreground service keeps your position going with the screen off while the app stays open; GPS relaxes after 2 minutes still, and the network position fills in when the GPS is quiet.
- **Own map and navigator on the dash, without Android Auto:** choose it above the Connect button. Type the destination on the phone (search with suggestions); route with a casing, spoken turns only at real manoeuvres in the app's language (music ducks), arrival time, rerouting, offline areas, and a phone view that shows the picture the dash receives. Own day/night dash style (the classic one stays as an option). Position follows the road when GPS is lost if an OBD adapter gives the speed.
- **Speed cameras, average-speed sections and speed limits** on the dash map: warning card and voice for cameras on your route, live average inside a section, limit sign, red speed over the limit with tolerance and margin settings. Camera catalogues for ES, PT and AD; cameras are hidden in FR, DE and CH. Speed limits come first from our own cells (Spain), then from OpenStreetMap through Overpass.
- **GPX routes with stops:** open a `.gpx` from another app, "next stop" with distance and a notice at each stop, my routes kept in the app (up to 50) with the way round chosen per route, stops ahead kept when the route is opened away from its start.
- **Your usual route:** the preview adds the rider's own usual way, with the time really taken and the times ridden; the rider's traffic lights reorder the alternatives. Learned on the phone, nothing uploaded; the route request still sends origin and destination.
- **Dashboards over the own map** (the map goes in the design's screen rectangle), and a full-screen map dashboard.
- **App colours:** 5 body paints and 5 detail colours, with six ready-made pairs.
- **Connection and fixes:** the bike's Wi-Fi link is kept and refused requests are spaced out; Connect no longer needs the notifications permission; Android Auto's server is not cut off mid-greeting and only accepts this phone; QR scanner reads the dash's dense pairing code; QJ SRV600 V4 pairing by Wi-Fi Direct; fixes for a crash with a dead system and for out-of-memory crashes while downloading large offline areas; crash reports round coordinates and drop hardware addresses.
- 18 languages for all new texts.

## 2.4.1

- **Keyless box Bluetooth password (optional):** some bikes only accept lock, unlock, seat and fuel-cap commands when the key includes the 6-digit Bluetooth password set when the bike was bound in the official Zontes app. A new optional field under the McuID takes it. Left empty, nothing changes. The password is never written to the log, and it is stored with the McuID (so it is included in the full backup).
- The new field is English-only for now; translations arrive in 2.5.

## 2.4 preview · build 368

- **PKE battery/status card:** read the keyless box battery voltage and reported lock state over Bluetooth; live voltage is available while projecting.
- **PKE controls:** explicitly lock or unlock the bike and release the seat or fuel cap. Seat and fuel-cap actions ask for confirmation.
- **Home controls:** a bike-controls card and a home-screen widget with Connect, Unlock, Lock, Seat and Fuel cap actions. The widget adapts to a compact icon-only layout when space is limited.
- **Unlock on Connect:** optional and off by default. It only runs when the rider taps Connect, never during automatic connection.
- **Faster PKE actions:** open the Bluetooth LE link while the rider chooses an action and record timings for the connection, challenge and command reply.
- **McuID setup:** scan the bike's information QR to find the McuID. The stored McuID is excluded from Android backup and device transfer.
- **Visual refresh:** line icons for the home tiles and PKE controls, plus road/seat icons and a garage photo in the widget.
- **Language coverage:** the 2.4 texts are also available in French, Italian, German and Portuguese.

### Compatibility and limitations

- The PKE controls require a compatible keyless box, the PKE code and the McuID from the bike's information QR. The feature has been validated on a Zontes 125X; compatibility with other bikes is not guaranteed.
- PKE provides battery voltage and lock information, not full vehicle telemetry. RideScreen AA does not currently read engine RPM or ECU data.
- The widget does not display the actual lock state. Check the battery/status card instead.
- Sending a command is not confirmation that the bike acted on it. Check the bike after each command.
- The keyless box accepts one Bluetooth client at a time. If another app is connected to it, RideScreen AA cannot connect.
- Known issue in build 368: while projecting, the live voltage reading holds the keyless box, so commands fail with "box not found" until you stop projecting. Fixed in the next preview build.

## 2.4 preview · builds 363–367

- Re-established the clean 2.4 line with PKE control while retaining the existing Android Auto connection and trip functionality.
- Restored the lock/unlock dialog flow validated on the earlier test line.
- Added the PKE home widget and home-screen actions, including the garage photo.
- Added optional Unlock on Connect and refreshed the home-screen tiles with line icons.
- Opened the Bluetooth LE link ahead of the action to reduce tap-to-command delay and added per-phase timing to the log.

## Earlier versions

For previous release notes and downloadable builds, see [GitHub Releases](https://github.com/mgb1982/ridescreen-aa/releases).
