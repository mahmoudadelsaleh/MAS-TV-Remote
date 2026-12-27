# Mas Mirror

Two Android apps in one repository:

| Module | App | Package |
| --- | --- | --- |
| `tv` | Mas Mirror TV (invisible, no launcher icon) | `com.mahmoudadel.masmirror.tv` |
| `phone` | Mas Mirror | `com.mahmoudadel.masmirror` |

The phone pairs with the TV once, then launches the TV app, starts screen capture, watches
the TV screen live and drives it with the D-pad, volume and media keys. The TV app draws
nothing except a thin border that flashes for half a second every 30 seconds.

## How it fits together

```
phone                                   TV
  |-- 6466 TLS, pairing code --------->  Google TV pairing (polo)
  |-- 6467 TLS, RemoteMessage -------->  Android TV Remote Service
  |      keys, app links, voice
  |-- 47810 TCP, framed H.264/AAC ---->  Mas Mirror TV (MediaProjection + MediaCodec)
  |<-- frames, stats, clock pong ------  |
  |-- 47811 TCP, control ------------->  Mas Mirror TV (APK upload, install status)
```

Both protocols are protobuf over a varint length prefix. The encoder is H.264 with
`COLOR_FormatSurface`, hardware, CBR, 1 s GOP.

## What works in this build

- Pairing with the code shown on the TV; the pairing key and certificate are kept forever.
- Remote: D-pad, OK, back, home, menu, volume, mute, power, play/pause, app links.
- Launching the TV app from the phone over the remote protocol (`masmirror://start`).
- Screen capture and live streaming to the phone, decoded into a 16:9 SurfaceView.
- Quality: 1080p / 720p / 480p with real bitrate, fps, GOP and profile differences, plus
  automatic mode that steps down when frames are being dropped and back up when calm.
- Live numbers on the phone: kbps, resolution, fps, end-to-end latency (clock ping) and
  dropped frames, TV-side and phone-side.
- Audio: playback capture where Android allows it, with a clean "no audio" fallback.
- Voice: push-to-talk into the TV's voice channel, with phone-side recognition as fallback.
- TV app update from the phone: pick the APK, upload, confirm on the TV, see the result.
- Hidden TV app: no launcher icon, no entry in the TV app list. Settings pages are reachable
  only from the phone (`masmirror://settings?screen=overlay|install|appinfo`).

## 0.1.1 fixes

- The TV activity no longer uses `noHistory`, which was finishing it while the screen-capture
  consent dialog was open and losing the result, so capture could silently never start.
- A bad or empty launch intent can no longer take the TV process down; the activity logs it
  and closes quietly.
- A failure while starting capture is caught and reported instead of crashing the service.
- Both apps keep the last uncaught stack trace in `filesDir/last-crash.txt`. The phone shows
  it on the next open with a clear button; the TV has no screen, so the phone reads the TV's
  log through the control port with "سجل أعطال التلفزيون".
- The phone's startup is wrapped: if anything fails before the first frame, it shows the
  trace on screen instead of closing.

## What needs the real hardware to confirm

- The pairing handshake and the remote handshake against the actual TV model.
- Whether the TV accepts a voice session from this client (`KEYCODE_SEARCH` then
  `remote_voice_begin`); the phone-side recognition fallback is the safe path.
- Whether playback capture yields audio on that device. Most players do not allow it.
- The overlay border flash needs "draw over other apps" for the TV app; grant it from the
  phone's "TV settings" screen.

## Known limits

- DRM-protected playback captures black. That is the platform, not a bug.
- Android requires the screen-capture consent dialog once per app session; the TV remote
  (or the phone's D-pad) has to accept it. It cannot be skipped without a system app.
- The TV app is hidden but still visible under Settings > Apps; hiding it from there needs
  a system app.
- The in-app update path uses `PackageInstaller`, not ADB: network ADB needs the wireless
  debugging SPAKE2 pairing handshake, which no maintained Kotlin ADB client implements.
  The TV shows Android's install confirmation and the phone presses it with the D-pad.
  `adb install` still works from a laptop if he ever wants that route.

## Build

```bash
./gradlew :tv:assembleDebug :phone:assembleDebug
```

APKs land in `tv/build/outputs/apk/debug/MasMirror-TV-<version>-debug.apk` and
`phone/build/outputs/apk/debug/MasMirror-<version>-debug.apk`.
`.github/workflows/android.yml` builds both on every push and uploads them as the
`masmirror-tv` and `masmirror-phone` artifacts.

Debug and release share one personal-use signing key (`keystore/mas-personal.jks`, password
in `gradle.properties`) on purpose: an update only installs over an app signed with the same
key. This is a personal app, not a published one.

## Install

```bash
adb connect <tv-ip>:5555
adb install -r MasMirror-TV-0.1.0-debug.apk
adb install -r MasMirror-0.1.0-debug.apk
```

Starting the TV app without the phone, for debugging:

```bash
adb shell am start -a android.intent.action.VIEW -d "masmirror://start"
adb shell am start -a android.intent.action.VIEW -d "masmirror://settings?screen=overlay"
```
