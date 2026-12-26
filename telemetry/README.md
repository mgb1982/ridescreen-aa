# RideScreen AA — telemetry receiver

Cloudflare Worker + D1 that receives the app's anonymous pings and crash/error reports
(`AnonymousTelemetry.kt` → `POST /v1/ping`) and notifies the maintainer on Telegram.

- Stores only what the app sends: random UUID, version, Android API level, UI language, phone model and RAM,
  redacted crash/error text, plus the connection's country as Cloudflare resolves it (`request.cf.country`,
  two-letter code). No IP, city or headers. 180-day retention (weekly cron).
- Same failure on different phones/builds is grouped by a fingerprint (exception + first app
  frames, numbers stripped). Telegram alert on the 1st occurrence, then at 5, 25, 100, 500.
- Rate limits: 30 events/hour per install, 20 Telegram alerts/hour.

Telegram commands (only answered in `TELEGRAM_CHAT_ID`): `/resumen [días]`, `/fallos [días]`,
`/ver_<id>`, `/versiones`, `/cuadros [días]` (dash models: how many installs connected, failed or never tried; default 30 days).
A weekly summary arrives on Mondays. Once a day (08:17 UTC) the hourly cron looks at the fuel prices published on the site
(`src/fuel.js`) and sends one line if they are over a day old or cannot be read.

`POST /v1/web` (`src/web.js`, migration `0006_web.sql`): anonymous daily counters for the website (page views, visits, dash-pack
downloads/sends/big views, clicks on the App Store link `appstore` and on the Android releases link `android`, both by page), only from `Origin: https://ridescreen.app`, always answers 204; `/web [días]` reports them in Telegram.
From the gallery inside the apps, once a design has been installed: `{"k":"dl-ios","id":"<pack id>"}` or `{"k":"dl-android","id":"<pack id>"}`,
with a User-Agent and **without** `Origin`. Only when the rider's anonymous reports are on; no UUID goes with it. An app must ignore the answer and never retry.
Stores `(day, kind, key, n)` only (no IP, no User-Agent, no id); 400-day retention (weekly cron).

`GET /apk/RideScreen-china.apk` (`src/apk.js`): the installer of the edition for China, always the latest release of
`mgb1982/ridescreen-china`, passed on as it comes because GitHub often does not answer from there. Downloads can be resumed; nothing is
stored.

## Dash model in the ping (compatibility list)

`POST /v1/ping` (any `type`) accepts five more **optional** fields, the same for Android and iPhone. Old app versions simply
do not send them. The server validates every field on its own; an invalid value is dropped (stored as null) and the rest of
the ping is still accepted, so a bug in an app never costs the ping.

| field | type | allowed | meaning |
|---|---|---|---|
| `platform` | string | `"android"` or `"ios"` | which app sends it |
| `dash` | string | 1 to 40 characters from `A-Z a-z 0-9 space . _ - / + ( )` | the dash model id the bike's pairing code gives (`modelid`, or `ProductID` on Morini-style codes), e.g. a number such as `37426`. Send it exactly as read, trimmed; leave the field out if the code has none |
| `dashRes` | string | `<width>x<height>`, each 100 to 8192, e.g. `1024x464` | the dash screen size the app learned from the dash. Leave it out if unknown (the iPhone app does not know it) |
| `link` | string | `"ok"`, `"fail"`, `"none"` | outcome since the last ping: `ok` = the picture was shown on the dash at least once; `fail` = the rider tried to connect to the paired dash but the picture never arrived; `none` = no connection attempt |
| `step` | string | `"none"`, `"qr"`, `"try"`, `"aa"`, `"wifi"`, `"dash"`, `"picture"` | how far the connection got since the last accepted ping, see below. Sent also when the code gives no usable `dash` |

`step`, first to last: `none` = no pairing code saved; `qr` = a code is saved, no attempt; `try` = an attempt that did not get
to the dash's Wi-Fi; `aa` = Android only: Android Auto's picture is ready, the Wi-Fi is not; `wifi` = the phone is on the dash's
Wi-Fi or Wi-Fi Direct; `dash` = the dash opened a connection to the phone; `picture` = the first frame went out (same moment as
`link` = `ok`). On Android, Android Auto and the Wi-Fi start side by side, so `wifi` means that both are ready: without Android
Auto it stays at `try` even on the dash's Wi-Fi. To compare the two apps, count `aa` as `try`.
Besides the daily ping each install sends one extra ping after its first attempt to connect, because many phones never send a
second daily one. It needs nothing on the server: the install's row is updated.

Rejected (field stored as null): wrong type, longer than 40, other characters, anything that looks like a MAC address
(`aa:bb:..`, `aa-bb-..`, 12 hex digits), a number of 9 or more digits, a 6 to 8 character token made only of hex digits that
mixes letters and digits (Wi-Fi name suffixes), a token of 9 or more characters mixing letters and digits (serials);
`dashRes` not matching the pattern; `link`, `step` or `platform` outside the lists (case-sensitive).

Server side, per install: `dash`, `platform` and `dashRes` keep the last valid value; `link` keeps the best outcome seen for
the same dash (`ok` over `fail` over `none`) and `step` the furthest; when the dash changes (another bike) it starts again from the new ping.
Stored in `installs` (migrations `0005_dash_model.sql` and `0007_step.sql`), deleted with the install after 180 days. `/cuadros` and the
`installs.byDash` list of `GET /v1/export` group the installs seen in the last 30 days by `dash`:
`{dash, installs, ok, fail, none, android, ios}`. `/cuadros` ends with the count of each `step` per platform, and the export
has it as `installs.byStep`; those also count installs without a `dash`.

**Privacy rule (hard).** The pairing QR also carries secrets: Wi-Fi name and password, MAC address, serial numbers
(`sn`, `MachineID`), the bike's name and pairing codes. **Only the model id, the screen size and the outcome may be sent.**
Never put the Wi-Fi name, password, MAC, serial, bike name or any other QR field into `dash`, and never log them in the
report. The model id is a number shared by thousands of bikes.

Where each app reads the values (names only, no values):

- Android: `platform` constant `"android"`; `dash` = `QrData.modelId` of the saved bike (`BikeMemory.lastQr(ctx)`; Morini codes
  put `ProductID` there); `dashRes` = `DashMemory.get(ctx, ssid)` formatted `WxH` (the SSID is only the lookup key here, it is
  not sent); `link`: `ok` if `ConnectionState.phase` reached `Phase.STREAMING` since the last ping (not `MIRRORING`, which the map and mirroring modes set before connecting), `fail` if a
  connection was started (`Phase.JOINING_WIFI` or later) and never got there, else `none`. Add them in
  `AnonymousTelemetry.postOne` next to `device`/`ramMb`.
- iPhone: `platform` constant `"ios"`; `dash` = `MirrorQR.modelID` of the saved code (`MirrorQR.parse` of the value under
  `DashConnection.qrKey`); `dashRes` omitted; `link`: `ok` if `DashImageTest.streaming` was true since the last ping, `fail` if
  a connection was started (`DashConnectionLogic.Phase.connecting`) and never streamed, else `none`. Add them in
  `TelemetryLogic.body` (and the sample JSON the rider can read).

Not sent on purpose: Wi-Fi name, password, MAC, serial, bike name, transport used, the reason of a failure
(only the step it got to), firmware, addresses.

## Deploy

Automatic from `.github/workflows/telemetry.yml` on every push touching `telemetry/`
(or run it by hand). Repo secrets: `CLOUDFLARE_API_TOKEN`, `CLOUDFLARE_ACCOUNT_ID`,
`TELEGRAM_BOT_TOKEN`, `TELEGRAM_CHAT_ID`. The workflow creates the D1 database, applies
`migrations/`, deploys, stores the Telegram secrets and sets the bot webhook.

Then set the printed `https://ridescreen-telemetry.<subdomain>.workers.dev` as the
`TELEMETRY_URL` **repo variable** (Settings → Secrets and variables → Actions → Variables) so
app builds report there. Without it, builds send nothing.

App Store purchases (`src/apple.js`, RideScreen iOS): `POST /v1/apple` receives App Store Server Notifications v2
and sends one Telegram line per purchase or refund (amount, product, storefront; no personal data, nothing stored).
Set it in App Store Connect › App › App Information › App Store Server Notifications (Production and Sandbox URL,
Version 2). The signature is checked against Apple Root CA - G3; a failed check still alerts, tagged "firma sin verificar".

Live-location links (`src/live.js`): `POST /v1/live` → temporary link, positions every ~10 s,
viewer page at `/l/<id>` polls `/v1/live/<id>/pos?since=<ts>` (only new points; paused while the
tab is hidden). Ended links are deleted 24 h later by the hourly cron. The page speaks the viewer's language (`TEXTS`; English
for any other) and draws MapLibre with OpenFreeMap, which open from China too; without a map it still says who rides and how fast.
Test: `py -3 -I -X utf8 telemetry/test/run_live_page.py`.

Group rides (`src/grp/`, Durable Objects, `POST /v2/grp...`): protocol and free-plan arithmetic in
[`docs/GROUP-RIDES.md`](../docs/GROUP-RIDES.md). Tests without Node: `py -3 -I -X utf8 telemetry/test/run_playwright.py`
(Chromium via Playwright; set `PLAYWRIGHT_CHROMIUM` to a chrome.exe if the bundled build differs). After a test
deployment: `telemetry/tools/sim_group.py <url> --yes-test-url`.
