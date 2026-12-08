# Changelog

Changes for the RideScreen AA fork. Version 2.4 is currently a preview line, not a stable release.

## Unreleased

- **Group rides (not released yet, needs the Worker's `/v2/grp` routes deployed):** create a group or join one with a code (`XXXX-XXXX`, typed, pasted or scanned from a QR), see the riders on a map and in a list (state, speed, distance, ahead or behind, "no signal for X"), share the code, leave, and end it for everybody when you created it. Free. Nothing is sent until you accept the consent text, every time. The group screen shows the code as a QR too (the bare code, made by a small encoder of our own: no new dependency). Your position keeps being sent with the screen off and no bike connected: a foreground service of type location with a fixed notification ("Riding as a group", action "Leave") runs while the group lasts; it is started with the app visible, so "while in use" location is enough. Standing still for 2 minutes relaxes the GPS from 5 s to 15 s. With no bike linked, Home shows a "Ride as a group" card. On the dash: a marker per rider on the app's own map (nearest 6, then "+N"), a text line on the dashboard design and, over Android Auto, a short text card only when something happens (a rider without signal for a minute, left more than 2 km behind or stopped for 2 minutes while you ride, somebody joined or left, the group ended), one a minute at most. iPhone and Android riders see each other (same protocol, same rider colours). The texts are machine translations in all 18 languages.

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
