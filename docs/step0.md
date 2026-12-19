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

**Caller:** choose „Anrufer"; allow the microphone.

**Callee:** choose „Empfänger (Pflegetelefon)" and work through the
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
