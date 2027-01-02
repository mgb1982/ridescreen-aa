# RideScreen for Android privacy policy

RideScreen is an Android app that shows Android Auto, a map of its own or your phone's screen on your motorcycle's dash, and records your rides. It is published by Manel García (GitHub: mgb1982), as an individual. Contact: hola@ridescreen.app

Last updated: 2 January 2027

This covers both the Google Play version and the one downloaded from ridescreen.app. Where they differ, we say so.

## In short

- **No accounts and no ads.** The app never asks you to sign up and does not use your data for advertising.
- **Your rides stay on your phone.** Rides, routes, settings and bike data are stored on the phone itself.
- **No data is sold.** Some features send your position to map services in order to work; they are all listed on this page.
- **Anonymous reports are on by default.** You can turn them off in Settings › Privacy.

## Why Google Play says the app may share your location

Because some features need to ask a map or weather service: working out a route, searching for a place, naming a ride, checking for rain or showing speed cameras. To do that, they send it the position or area needed and, if you search or ask for a route, what you type, the destination and the stops. They do not send it your name or any identifier of yours, although, like any website, it sees your IP address. Google uses the word “share” for any data that reaches another company, and that is why we declare it.

We do not sell your data, there are no ads and we do not use your location for advertising. Your rides are stored on your phone and do not pass through our servers; if Android backup is on, they may also be stored in your Google account. Your exact position only passes through our server if you share a ride live or join a group ride, with the name or nickname you enter. It is seen by anyone who has the link or is in the group, and it is deleted afterwards.

## Permissions and what they are for

| Permission | What it is used for |
|---|---|
| Location | Finding the bike's Wi‑Fi (Android requires it), recording rides, guiding you, showing the map and saving where you park. |
| Location all the time (optional) | The app starts by itself when the phone connects to the bike, with the phone in your pocket. With this permission it can record the ride, save where you park and watch for a crash without you opening it. |
| Bluetooth and nearby devices | Recognising the bike, reading and operating the keyless box, reading an OBD adapter and connecting to your passenger's phone. |
| Camera | Reading the dash's QR code and taking the photo of where you park. |
| Microphone | Passing your voice to Android Auto's assistant. The app does not record or store audio. |
| Calendar (optional) | Suggesting the place of your next appointment as a destination. It is read on the phone and never sent. |
| Notifications | Showing that the app is running, with the button to stop it, and its alerts. |
| Display over other apps (optional) | Resuming Android Auto after a long stop. |
| Full-screen alerts | Showing the crash alarm over the lock screen. |
| Screen capture | Android asks you each time you use mirror mode. |
| Heart rate (watch only, optional) | Adding your heart rate to the ride being recorded. |
| Videos (ridescreen.app version only) | Finding the clips of a ride to make its video. In the Google Play version you pick the clips yourself and no permission is needed. |
| Phone: make calls (optional) | Calling your first emergency contact, on speaker, if there is a crash and you do not respond. |
| SMS (ridescreen.app version only) | Alerting your contacts if there is a crash and you do not respond. The Google Play version sends no messages. |

You can remove any of them in Android's settings. Only what depends on it will stop working.

## Data stored on your phone

- The bikes you have added, with the name and password of their Wi‑Fi.
- Rides: track, distance, times, speeds and, if you use the watch, heart rate.
- Routes, saved places, parking spots with their photo, maintenance, settings and dash designs.
- The keyless box code, if you enter it.
- The emergency and arrival contacts you choose.
- A technical log of the last 7 days, without passwords or serial numbers.
- If the crash detector notices an impact, the seconds before and after it (at most, the last 10 impacts and the last 3 hard bumps).

The app does not upload any of this. It leaves the phone only if you share it, for example by sending a log, exporting a route or making a full backup. You delete it in the app or by uninstalling it.

**Android backups.** If Google's backup is on, Android may keep your rides, places and settings in your account. Wi‑Fi passwords, contacts, the passenger pairing, the keyless box code and crash recordings are left out.

## The bike's keyless box

If you enter your bike's code, the app connects to its box over Bluetooth. It reads the battery voltage and whether the bike is locked, and sends the commands you give: lock, unlock, open the seat or the fuel cap. Everything goes straight from the phone to the bike, without any server.

## Internet connections

These services receive the request and your IP address, like any website you visit. The app sends them no identifier of yours.

| What for | Who | What they receive |
|---|---|---|
| Dash map and offline maps | OpenFreeMap | The area shown or downloaded |
| Dash map in mainland China, only if you add your own key | Tianditu (tianditu.gov.cn) | The area shown and your key |
| Map of a saved ride | OpenStreetMap | The area of the ride |
| Working out routes and arrival time | Valhalla (FOSSGIS), OSRM, or OpenRouteService if you add your own key | Start, destination and stops. Since version 3.2, if a road on your way is closed, also a few points of that closure |
| Closures and roadworks on your route, in Spain (since version 3.2) | RideScreen's server, hosted on Cloudflare | Only that you ask for the list, which is the same for everybody. Neither your position nor your route: the app looks on the phone for what affects you. It can be turned off in the map options |
| Opening a short link of Google Maps or Apple Maps (since version 3.2) | Google or Apple | The link you share with the app |
| Searching for a place | Photon (Komoot) and Nominatim (OpenStreetMap) | What you type and your position |
| Ride names | Nominatim | Start and end, rounded to about 100 m |
| Street names in “Your traffic lights” | Nominatim | The position of those junctions, only when you open the screen |
| Speed cameras and speed limits | ridescreen.app and, where we have no data of our own, Overpass (OpenStreetMap) | The area, about 5 km, and the country |
| Traffic lights, places and offline roads | Overpass | The map area |
| Weather and rain alert | Open‑Meteo | Your position or your parking spot and, when you see the weather of a route, between 2 and 8 points of it; all rounded to 1 km |
| Petrol stations with prices, in Spain and Italy | ridescreen.app | The area, about 25 km |
| Petrol stations without a price, in other countries (since version 3.2) | ridescreen.app and, where we have no data of our own, Overpass | The area, about 50 km, and the country; Overpass gets your position rounded to 1 km. Only when you open that screen |
| Design gallery | ridescreen.app | Which designs you view or download, nothing about you |
| Checking for a new version (ridescreen.app version only) | GitHub | Nothing else |

- **Speed cameras and limits** are on by default. You can turn them off in the map options.
- **Country.** To know whether speed cameras may be shown there, the app asks Android itself for the country. On most phones Google provides the answer.
- **Android Auto** and the apps you use in it belong to Google and their authors, under their own terms. RideScreen only carries their picture and sound to the dash.
- **Passenger mode.** The two phones talk directly to each other, with no server of ours.
- **Opening in another app.** If you open a place in Google Maps, Waze or another app, that app receives the place.

## Features that use our server

They use RideScreen's own service, hosted on Cloudflare. Its code is public, in the project's `telemetry` folder.

### Anonymous usage and crash reports

On by default. You can turn them off in Settings › Privacy.

- **What is sent:** a random number created on your phone, the app and Android versions, the language, the phone model and its memory, the dash's model and size (a number shared by many bikes), whether the picture reached the dash and, if something fails, a technical text. Before sending it, the app removes passwords, Wi‑Fi names and serial numbers, and rounds any position to about 10 km.
- **What is not sent:** your name, your email, your rides, your destinations, or anything that identifies your bike.
- **What the server keeps:** that, and the country you connect from. It does not keep your IP address.
- **Notice to the developer:** when a new fault appears, or repeats often, the server sends the technical text and the app and Android versions to the developer's private Telegram chat, without your identifier. That way it can be fixed soon.
- **How long:** on the server it is deleted after 180 days without activity. That deletion does not reach the Telegram notices.

### Share my ride live

It starts only when you turn it on. It sends your position, your speed and the name you enter, every few seconds. Anyone with the link sees you on a map. It ends when you stop it, shortly after the ride ends or after 12 hours at most. Positions are deleted 24 hours after it ends.

### Group rides

Nothing is sent until you create or join a group.

- **What is sent:** your position, speed, heading and the nickname you type. If you choose one, also a small photo of you or your bike; if the number plate is visible, the group will see it.
- **Quick messages:** if you send one from the watch (fuel, wait, stop, help or OK), the server passes it to the group and it expires 2 to 30 minutes later.
- **Who sees it:** only the members of the group. Anyone with the code can join, so share it only with people you ride with.
- **Shared route (optional):** only the person who creates the group can share one. Its name, line and stops are sent. If it is longer than 2 km, the first and last 300 metres are removed.
- **How long:** no position history is kept. Your nickname and photo are deleted when you leave. Everything about the group is deleted two minutes after its creator ends the ride, ten minutes after the last person leaves and, in any case, 12 hours after it was created.

Cloudflare, as the host, keeps its own request logs for up to 7 days. They may include the web address of the request (for groups, it contains the group's code) and connection details. RideScreen does not write positions, nicknames or photos to them.

## Asking for your data to be deleted

- **What is on your phone** you delete yourself.
- **Groups and live rides** are deleted automatically within the times above.
- **Anonymous reports:** write to hola@ridescreen.app with the identifier shown in Settings › Privacy, and we will delete them. Without that number we cannot tell which ones are yours. The Telegram notices do not carry it, so we cannot find yours there.

## Children

RideScreen is for people who ride a motorcycle. It is not aimed at anyone under 18.

## Changes

If anything changes, this page and its date are updated.
