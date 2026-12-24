# Step 0 — does the phone answer by itself?

Step 0 tests the riskiest part of Famruf before anything else is built: can
a stock Android phone (no device owner, no kiosk mode) join an audio call
**with nobody touching it**, with the screen locked, the app in the
background, in Doze, after a reboot?

The app in `android/` (package `net.famruf.main`, version `0.0.1-step0`) is
a test build, not the care app: the same APK runs on both phones, and a
switch on its screen makes one phone the **callee** (the care phone) and
the other the **caller**.

## How it works

```
caller phone                     Firebase (FCM)              callee phone
------------                     --------------              ------------
"Anrufen"
  ├─ FCM HTTP v1, HIGH priority ──► topic step0-<code> ──► CallMessagingService
  │                                                          └─ notification with
  │                                                             full-screen intent
  │                                                             (+ direct start if
  │                                                             overlay permission)
  └─ CallActivity ─┐                                         CallActivity (over the
                   └──────── LiveKit room step0-<random> ────── lock screen, no tap)
```

- **Wake-up:** a high-priority FCM data message to a topic named after the
  pairing code. No token exchange between the phones is needed.
- **Front:** a notification with a full-screen intent opens the call screen
  over the lock screen. If the overlay permission is granted, the app also
  starts the screen directly (needed when the phone is unlocked and in use).
- **Media:** both phones join the same LiveKit room, audio only, speaker on,
  call volume at maximum. The callee has no answer button, only „Auflegen".
- **No server.** For step 0 only, the debug build creates LiveKit tokens and
  sends FCM messages itself, with keys embedded at build time (below).
  **Never distribute a debug build:** whoever has it has the keys. Step 1
  moves both jobs to a server.

## Configuration (not in this repository)

The build reads credentials from a folder outside the repository: by
default `secrets/` in the repository root (a local, gitignored symlink), or
the folder in `FAMRUF_SECRETS_DIR`:

| File | Contents |
|---|---|
| `livekit.env` | `LIVEKIT_URL=wss://….livekit.cloud`, `LIVEKIT_API_KEY=…`, `LIVEKIT_API_SECRET=…` |
| `firebase/google-services.json` | Firebase config containing an Android app `net.famruf.main` |
| `firebase/service-account.json` | Firebase service-account key (FCM HTTP v1) |

Without them the app builds and starts, and its checklist shows what is
missing. Release builds embed nothing.

## Build

```bash
cd android
./gradlew :app:assembleDebug
# APK: ../build/android/app/outputs/apk/debug/app-debug.apk
```

All output goes to `build/` in the repository root (see the README). If
`~/.gradle` is not writable (sandboxed environments), set
`GRADLE_USER_HOME=$PWD/../build/gradle-home` first.

## Set up the two phones

On **both**: install the APK, open „Familie", enter the **same pairing
code** and press „Speichern".

**Caller:** choose „Familie"; allow the microphone.

**Callee:** choose „Omatelefon" and work through the
checklist until every line is green (each red line has an „Ändern" button):

- microphone, notifications, Bluetooth;
- full-screen notifications (Android 14+: may need to be switched on by
  hand for apps not from the Play Store);
- incoming-call channel at high importance;
- display over other apps (optional; test both with and without);
- battery optimisation off;
- by hand: the manufacturer's own background/autostart settings (Samsung:
  not under "Sleeping apps"; Xiaomi: Autostart on, battery saver "No
  restrictions"; Huawei: App launch "manage manually").

Then press „Selbsttest" on the caller: the callee's log should show
„Self-test ping received" within a few seconds.

## With only one phone

The phone is the callee (the side being tested); a computer plays the
caller with `tools/step0-caller.py` (python3 and openssl, same secrets
folder):

```bash
tools/step0-caller.py --ping            # self-test: the phone logs "Self-test ping received"
tools/step0-caller.py                   # prints a LiveKit Meet link; open it in a browser,
                                        # join, press Enter: the phone is woken and joins
tools/step0-caller.py --link-only       # just a link for a new room …
tools/step0-caller.py --room ROOM --no-wait   # … and the wake-up for it, later
```

Use the pairing code set on the phone (`--code`, default `test`). The
browser end runs on LiveKit's hosted Meet page; the link carries a room
token valid for one hour.

## Step 0b: fall detection prototype

From version 0.0.5. The callee is A's phone, the caller is B's phone; both
need the same pairing code and this version.

**On A's phone** (role „Omatelefon"), the switch „Sturzerkennung" starts a
foreground service (type `health`, permanent notification „Sturzerkennung
aktiv") that reads the accelerometer at 50 Hz and looks for three stages
(`FallDetector.kt`, unit tests in `app/src/test`):

1. free fall: below 0.6 g for at least 100 ms;
2. impact: above 2.5 g within 1 s;
3. (optional, off since 0.0.16) after 1.5 s settling, 5 s lying still.

Since 0.0.16 the fall check opens **at the impact**; moving the phone
afterwards does not cancel it. Only sliding „Mir geht es gut" all the way up
cancels; **any other touch on the screen calls the family at once**, as does
„Hilfe rufen" or the end of the countdown. Each stage gives immediate
feedback (tones on the alarm stream, vibration, notification text).

Then the screen comes on with „Alles in Ordnung?", a 30 s countdown, the
phone's ringtone, vibration and the spoken „Bist du okay?" on the alarm
stream (sounds in silent mode).
„Mir geht es gut" cancels. No answer, or „Hilfe rufen", sends an FCM
message of type `alarm` to the topic `step0-<code>-b` and joins a new call
room with the microphone open.

**On B's phone** (role „Familie", which now listens on `step0-<code>-b`):
the alarm screen comes up over the lock screen and plays the phone's own
ringtone (decided 20 Dec: no siren; `res/raw/siren.wav` from
`tools/make-siren.py` stays available but unused) alternating with the
spoken „Notfallanruf! <Name> ist gestürzt." (the name entered on the
fallen phone, „Jemand" if none; „Test." first for a simulated fall), at
full volume with vibration, also in silent
mode, until „Annehmen" (joins the call) or
„Stumm"; it stops by itself after 5 minutes.

The detector uses the wake-up accelerometer with batching where the phone
has one, otherwise a partial wake lock (more battery). Every 30 minutes the
log gets battery level, samples received and the longest gap between
samples; a gap over a second means samples were lost while the phone slept.
Fall detection restarts after a reboot or an app update.

Raw sensor data never leaves the phone; only the alarm does.

### Calls from the Omatelefon (from 0.0.17)

On the Omatelefon the big button is „Familie anrufen": the same path as the
alarm (FCM to `step0-<code>-b`, reason `call`), but the family phones show a
green „Anruf" screen and say „<Name> ruft an." with their own ringtone,
through silent mode, for up to 90 s. Whoever accepts joins the call.

### End-to-end encryption (from 0.0.18, testing)

Calls use LiveKit's end-to-end encryption (AES-GCM per audio frame) with one
shared key per build, read from `secrets/e2ee.env` (`E2EE_KEY`, 32 random
bytes in hex) into the debug build. LiveKit's server then forwards only
encrypted frames. The call screen shows „Verschlüsselung an“, then
„Ende-zu-Ende-verschlüsselt“ once the other side's audio decrypts, or a
warning if a key is missing or wrong. All phones need the same key and a
version from 0.0.18 on: an older phone in the same call hears nothing.

This is for testing only: the key is inside the APK, so anyone with the APK
can decrypt. Before real use the key must be made on the phones and never
shipped in the app.

### Check-ins (from 0.0.19)

The Omatelefon reports its state every 15 minutes (WorkManager, and the
fall-detection service, which is awake anyway), at start and after an
update: app version, battery and charging, fall detection, model, name. With
a key in the build the report is sealed (AES-256-GCM, key derived from the
call key), so the push service sees only that a message was sent.

Family phones show the last report and its age on the main screen. A
background check every 15 minutes warns (notification) when no report has
arrived for 60 minutes, when the battery is at 15 % or below and not
charging, or when fall detection is switched on but not running; each
warning once, with a quiet notice when it is resolved. Only the latest state
is kept.

### Tests

| # | Test | Expect |
|---|---|---|
| F1 | „Sturz simulieren (Test)" on A | Question, countdown, sound in silent mode; „Mir geht es gut" ends it; log „no alarm" |
| F2 | F1 without answering | After 30 s B's phone rings as alarm (silent mode too); „Annehmen" connects both |
| F3 | Drop A's phone from about 1 m onto a bed, leave it | Stages 1–3 in the log, then the question |
| F4 | As F3, pick it up within 5 s | „movement after impact: not a fall" |
| F5 | Phone in a trouser pocket: walk, sit down hard, climb stairs | No fall (stage lines in the log show how close it came) |
| F6 | Simulated fall onto a mattress with the phone in a pocket (carefully) | Question appears |
| F7 | Overnight with fall detection on, screen off | Battery use per hour; longest gap below 1 s |
| F8 | Reboot A's phone | „Restarting fall detection" in the log |

Known limits: it only works while the phone is carried; a dropped phone
looks like a fall (hence the question); thresholds are first guesses to be
tuned from F3–F6.

## Self-update (from 0.0.10)

The test app updates itself; no manual install after this version.

1. Build, then `tools/publish-update.py encrypt`: writes
   `build/update/famruf-update.bin`, the APK encrypted with AES-256-CTR and
   authenticated with HMAC-SHA256 (key `UPDATE_KEY` in the secrets folder,
   built into the debug app; format in `UpdateBlob.kt`, unit-tested).
2. Upload that file to any HTTPS location the phones can reach. It reveals
   nothing without the key, so a public link is acceptable.
3. `tools/publish-update.py announce --url URL`: an FCM message of type
   `update` (version, URL, authentication tag) to both topics of the pairing
   code.
4. Each phone with an older version downloads the file in the background
   (WorkManager, needs a network), verifies the tag against the announced
   one, checks package name and version of the APK inside, and installs it
   with PackageInstaller. Not while a call, fall check or alarm screen is
   open: it waits and retries.

Android asks once: the first self-update after an install by adb, Drive or
a file manager needs one tap on „Installieren" (a notification or the
installer screen); after that the app is its own installer of record and
updates without asking (Android 12+). The checklist line „Updates
installieren erlaubt" must be green (Settings → install unknown apps).

## Test matrix

Run each test at least three times. Record on the callee: did the call
connect untouched (yes/no), and the delay from „Anrufen" to „CONNECTED"
(both are in the log).

| # | Callee state | How to get there |
|---|---|---|
| T1 | App open, screen on | Leave the app in front |
| T2 | Screen off, locked | Press power; wait 1 min |
| T3 | Another app in front, unlocked | Open e.g. the browser |
| T4 | App swiped away from recents | Recents → swipe „Familie" away; lock |
| T5 | Doze | Screen off, then `adb shell dumpsys deviceidle force-idle` (test shortcut only); or leave it still and unplugged for 1–2 h |
| T6 | After a reboot, not opened since | Reboot, unlock once, lock |
| T7 | Silent / Do Not Disturb on | Ring mode silent; DND on |
| T8 | Battery saver on | Quick settings → battery saver |
| T9 | Overlay permission off vs on | Repeat T2 and T3 with each |
| T10 | Mobile data only, Wi-Fi off | Network switch |

Leave `adb shell dumpsys deviceidle unforce` after T5.

**Exit test for step 0:** T1–T8 connect untouched on the target phone model
(or the same make). T3 is expected to need the overlay permission.

**If a state fails**, try in order: the overlay permission; a permanent
foreground service; a self-managed `ConnectionService` (Telecom). These are
the next changes to the app.

## Reading the log

The main screen shows the newest log lines first; they can be selected and
copied. Over USB: `adb logcat -s Famruf`. Useful lines:

- `FCM received … (N ms after sending)` — wake-up arrived, and how fast
  (phone clocks must be roughly in sync);
- `Incoming call: notifications=… fullScreenIntent=… overlay=…` — what the
  phone allowed;
- `Call screen opened` — the screen came to the front;
- `CONNECTED N ms after the call screen opened` — the call works.

### Crash recorder (from 0.0.20)

0.0.18 and 0.0.19 crashed when a call started: the end-to-end encryption
options create a native key provider before LiveKit had loaded WebRTC's
library (`UnsatisfiedLinkError … FrameCryptorKeyProvider`). The call screen
now calls `LiveKit.init()` first; if encryption still cannot be set up, the
call goes ahead without it and the screen says „Nicht
Ende-zu-Ende-verschlüsselt“.

When the app crashes, the stack trace is saved before the process ends. The
next time the main screen opens it shows „Famruf ist abgestürzt“ once, with
„Kopieren“ for the full trace. The Omatelefon also reports the crash to the
family phones (sealed like the check-ins) at its next start or check-in;
they show „<Name>: App abgestürzt“. Only the trace, version and time are
sent.

To test: long-press „Leeren“ (next to the log) and confirm „Abstürzen“.

### Update status on screen (from 0.0.21)

Until 0.0.20 an update ran silently: „Nach Updates suchen“ said „wird
geladen“, and if Android wanted a confirmation (the first self-update after
an install by adb, Drive or a file manager) it was asked in a quiet
notification that was easy to miss. Now the main screen shows a line under
the version while an update is under way (waiting for a network, loading
with MB, checking, installing, waiting for a call to end, failed), and a
„Jetzt installieren“ button when Android needs the one tap. The
confirmation notification is on its own channel („Updates“) at high
importance, and the installer opens directly when the main screen is open.

### Locating the Omatelefon, and when it last moved (from 0.0.22)

Family phones have „Omatelefon orten“. The Omatelefon answers with its
location only if „Standort für die Familie freigeben“ is switched on there
(off by default; it then needs „Immer zulassen“ for location). It always
answers with when it was last moved. Every request shows on the Omatelefon
as a notification: „<Name> hat Standort und Aktivität abgefragt.“ Nothing is
sent unasked: the location is never part of the check-ins.

„Zuletzt bewegt“ comes from the fall-detection service's accelerometer
stream (the magnitude of acceleration departs from its running average by
more than 1 m/s²), so it is known only while fall detection runs. Only the
latest time is kept, and it is also part of the 15-minute check-in.
Request and answer are sealed like the check-ins. „Auf Karte zeigen“ opens
the location in a map app of the family member's choice (`geo:` link).

The check-in line on family phones now reads „Stand dieser Angaben: vor 3
Minuten (14:32)“: everything in the line is as of that report. It also shows
the Omatelefon's update state („wird geladen: 23 von 63 MB“, „wartet auf
Bestätigung“); the Omatelefon reports at once when it needs the tap.

From 0.0.24 the answer also shows the position as text: an 11-digit Plus
Code (Open Location Code, about 3 × 3 m; `PlusCode.kt`, checked against the
reference test vectors) and the coordinates, selectable, with „Kopieren“.
Google Maps and most map apps accept either when pasted into the search.

### Events from the Omatelefon (from 0.0.25/0.0.26)

When an automatic update is refused, the screen says „Automatische
Installation nicht möglich. Bitte unten auf „Jetzt installieren“ tippen.“
(the technical reason goes to the log only), and a notification opens the
screen with the button.

The Omatelefon never keeps such things to itself: it sends an event,
sealed like the check-ins, to the family phones: update refused, update
waiting for a tap, download failed after retries, file rejected, and (as a
quiet notice) update installed. If it has no network, the event waits and
goes out with the next check-in. Family phones notify (loud for problems),
write it to their log, and show the last three under the Omatelefon's
status as „Letzte Ereignisse“; crash reports appear there too.

## Activity (0.0.27)

The Omatelefon can recognise what it is doing: still, on foot, running,
cycling or in a vehicle (Google's activity recognition, transition
updates; low battery use, since the phone's motion chip does the work).

- Off by default: switch „Aktivität für die Familie freigeben“ on the
  Omatelefon. It needs the permission „Körperliche Aktivität“ (in the
  checklist when the switch is on). While it is off nothing is recorded,
  and switching it off deletes what was kept.
- Only the current and the previous activity are kept, each with its start
  time: a state, not a trace. The Omatelefon shows it under the switch
  („Jetzt erkannt: …“), so the person sees what would be shared.
- It leaves the phone only sealed, in the regular check-in and in the
  answer to „Omatelefon orten“ (fields `act`, `actSince`, `actPrev`,
  `actPrevSince`; `act` is `off` or `permission` when there is nothing to
  report). Each request is shown on the Omatelefon as a notification.
- Family phones show „Aktivität: zu Fuß seit … · davor still seit …“.
  Older Omatelefon versions send no `act`; then the line is left out.
- Recognition is a guess: a bumpy bus ride can look like walking, short
  trips may be missed, changes arrive with a delay of up to a few minutes,
  and it describes the phone, not the person.

## Family phones in the list (0.0.28)

Family phones now report themselves to each other, so each one lists every
phone in the network, not only the Omatelefon.

- A family phone sends a sealed `member` message to the family topic only
  after it has been updated (once per version; retried at the next start
  if it was offline) and when any family phone taps „Nach Updates
  suchen“. No regular reports, no battery (0.0.29). That request now goes to
  the family topic too (with a random `from` id, so a phone ignores its own
  request coming back).
- Fields: `id` (random per install, `Config.deviceId`), `name`, `model`,
  `versionName`, `versionCode`, `update`, `sent`.
- Each family phone keeps the latest report per id and drops phones not
  heard from for 30 days. The list („Familie-Telefone“) shows this phone
  first, then the others with the time of their last report.
- The Omatelefon does not receive these reports: it listens only on its
  own topic.

## Home screens (0.0.30)

The app now opens on a home screen per role (design: one main action, one
status line, everything else behind „…“). The former single screen is
„Einrichtung & Tests“ (`SetupActivity`). The launcher entry keeps the name
`.MainActivity` (an alias), so existing home-screen icons still work.

- **Family phone**: the Omatelefon's name, its status as one sentence with
  a coloured dot (`Traffic`: grey no report yet; red silent ≥ 60 min;
  amber low battery, fall detection off or not running, update waiting for
  a tap, older version; green otherwise), the age of the report, and a
  large „<Name> anrufen“. Tap on the status: details and recent events.
  „…“: Wo ist …?, Letzte Ereignisse, Familie-Telefone, Nach Updates suchen,
  Einrichtung & Tests.
- **Omatelefon**: date and time, „Familie anrufen“, and a red „HILFE“
  (five seconds to cancel, then the alarm to all family phones, reason
  `help`). A notice for a day after a family phone asked for the location.
  „…“ (plain tap): Was sieht die Familie?, Neue Version installieren (when
  one waits), Einstellungen. „Einstellungen“ opens only with a long drag:
  the knob must reach the end of the track; a tap on the track does not
  move it; let go early and it snaps back.
- Both: a banner at the top while this phone's update is under way, and
  „Neue Version – hier tippen zum Installieren“ when Android needs a tap.
- Family phones report their version to each other once a day (and after
  an update, and on „Nach Updates suchen“); a phone silent for 48 h is
  marked in the list and the others notify once, so an app uninstalled or
  disabled by accident is noticed.
- Fix: the status request's id field was called `from`, which FCM reserves,
  so „Nach Updates suchen“ failed („Omatelefon nicht erreichbar“) in
  0.0.28–0.0.29; it is now `asker`.

## Pills and tabs (0.0.32)

- **Family home**: under the status, three pills — „Details“, „Wo ist …?“,
  „Ereignisse“. A tap folds the pill's content out in place (one at a
  time; tap again to fold it in); a tap on the status opens „Details“.
  „Wo ist …?“ asks only on „Jetzt fragen“ (the Omatelefon shows a notice).
- **„…“** opens the tabbed screens. The bar across the top: back (always to
  the home screen), then Familie-Telefone, Updates, Einrichtung & Tests;
  the open tab is highlighted, and each screen has its name as a heading.
  On the Omatelefon, „Einrichtung & Tests“ (after the long drag) has only
  the back arrow.

## Tabs and status (0.0.36–0.0.37)

- The status on the family home lists every problem, one per line (no
  „und 1 weiteres“).
- „…“ has five tabs: Ereignisse (what the Omatelefon reported; opens
  first), Protokoll (this phone's technical log, with „Kopieren“ and
  „Leeren“; long-press „Leeren“ for the crash test), Familie-Telefone,
  Updates (asks only on „Nach Updates suchen“), Einrichtung & Tests.
  On the home screen only „Details“ and „Wo ist …?“ remain as pills.
- On the Omatelefon the log stays in „Einrichtung & Tests“ (no tabs there).
- Colours follow the phone's light or dark mode (`values-night/colors.xml`),
  including the status and navigation bars.

## Map screen (0.0.39–0.0.40)

The map icon in the family home's top row opens „Wo ist …?“ as a screen
of its own: an OpenStreetMap map (osmdroid, no API key) with the
Omatelefon's last known position and its accuracy circle; ← at the top
left (back to the home screen), a round button at the bottom left that
asks again (the Omatelefon shows a notice), and a round call button at the
bottom right. Map tiles come from OpenStreetMap's servers, which therefore
see which area is viewed; the position itself stays on the phone. The
„Wo ist …?“ pill on the home screen stays as well.

## Shared map (0.0.41)

- The map shows the Omatelefon's latest known position (green), this phone
  („Ich“, blue) and every other family phone that has the map open
  (orange), each with its accuracy circle.
- **Being on the map screen is the consent.** While it is open, the phone
  sends its position every 30 s, sealed, to the family topic (`position`:
  `id`, `name`, `lat`, `lon`, `acc`, `at`); the others show it without a
  notice. It stops when the screen is left. Positions older than 15 min
  are not shown; only the latest per phone is kept.
- „Omatelefon fragen“ asks the Omatelefon for a fresh position; it shows a
  notice there, as before (the Omatelefon has no map screen).
- The location button (bottom left) only zooms so that all known positions
  are in view; it asks nobody.

## Outing mode, labels, zoom (0.0.42–0.0.43)

- On the map screen the Omatelefon is asked with „Ausflug: Omatelefon
  verfolgen“ (`locate-request` with `outing=1`). The first such request
  shows one notice there: „<Name> verfolgt den Standort für einen Ausflug.
  Bis HH:MM (4 Stunden) wird er ohne weitere Hinweise geteilt.“ For those
  4 hours, outing requests get no notice; a family phone with the map open
  asks every 2 min. The Omatelefon's home screen shows „Ausflug: … bis
  HH:MM“, and „…“ → „Ausflug beenden“ ends it early (an event goes to the
  family). Requests from elsewhere („Wo ist …?“) still show a notice.
- Location button: zooms to fit the accuracy circles, each counted as at
  least 20 m, so the map never zooms in closer than that.
- Names are always shown above the markers. Tapping a pin zooms to its accuracy circle (at least 20 m), like the location button for all (0.0.44).
- One-finger zoom: tap, then tap again, hold and slide (down zooms in, up
  zooms out); a second tap without sliding zooms in one step.

## Outing service (0.0.45)

The outing now runs in a foreground service (`OutingService`, type
`location`) on the family phone that started it, so it continues when
the app is in the background or the screen is off. While it runs: this
phone's position every 30 s to the other family phones, and an automatic
request to the Omatelefon every 2 min (`auto=1`, silent there). A
persistent notification „Ausflug läuft bis HH:MM“ has „Beenden“.

It ends by „Beenden“, by ← (or back) on the map screen, after the 4 hours,
or when the Omatelefon ends it. Ending on a family phone sends
`outing-end` to the Omatelefon; ending on the Omatelefon sends
`outing-end` to the family phones, whose services stop. An automatic
request that arrives when no outing is running is ignored and answered
with `outing-left`, so it can never start a new outing by itself. A toast
says when the outing starts and stops.

## Tracks, arrows, leaving, recording (0.0.46–0.0.51)

- **Tracks**: the map draws the last 30 minutes of every phone it shows,
  in that phone's colour. The points are kept only on this phone and
  dropped after 30 min.
- **Direction**: positions carry `bearing` and `speed` when Android knows
  them and the phone moves (> 0.5 m/s); the map draws an arrow pointing the
  way, and the speed next to the name.
- **Leaving** affects only the one who leaves. A family phone that leaves
  (← on the map, or „Beenden“ in the notification) sends `position-leave`
  and disappears from the others' maps; the outing goes on for them. The
  Omatelefon's „Ausflug verlassen“ sends `outing-left`: the family phones
  stop asking her and take her off the map until someone asks her again
  by hand (with a notice).
- **Recording**: on the Gruppe tab (formerly Familie-Telefone), the switch
  „Gruppen-GPS-Spuren aufzeichnen“ (off by default) records every position
  this phone sees to a file on this phone; „Herunterladen“ saves it as GPX
  (one track per phone), „Löschen“ deletes it.
- **Gruppe tab** lists every Omatelefon heard from (status now carries the
  Omatelefon's random `id`), then the family phones. Home screen and map
  still show one Omatelefon (the latest).
- The map uses the name entered on the Omatelefon.
