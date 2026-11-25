# AAShot: screenshots of the wired Android Auto car screen

A plain phone app (no Android Auto registration, no server gate). It finds the
AA virtual display on the phone, captures it with shell privileges through
Shizuku, and saves the PNG to Photos.

## What you need (one time)

1. **Shizuku** installed on the S23 Ultra (it already is).
2. **AAShot** APK installed (normal sideload, no KingInstaller needed).

## One-time setup

1. Open **AAShot** > tap **Grant Shizuku permission** > **Allow all the time** (one time only).

## Starting Shizuku the reliable way (USB, before a drive)

Shizuku servers started over wireless debugging DIE when the car connection tears
down ADB-over-Wi-Fi (confirmed twice). Start it over USB instead; that server
survives unplugging until the next phone reboot.

With the phone cabled to the PC (adb on PATH):

```
adb shell "$(adb shell pm path moe.shizuku.privileged.api | sed 's/package://;s|base.apk||' | tr -d '\r')lib/arm64/libshizuku.so"
```

The command prints `shizuku_server pid is ...` and exits; the server keeps running.
Shizuku started over wireless debugging still works at home, but do the USB start
before driving.

## Taking a screenshot in the car

1. Plug the phone into the Civic. Android Auto starts as usual.
2. Wait until the car screen shows the AA home screen (any AA screen works).
3. Two ways to capture:
   - Open **AAShot** > tap **Capture car screen**, or
   - Pull down the Quick Settings panel once and tap the **AAShot capture** tile.
4. The shot lands in **Google Photos > Pictures/AndroidAuto**. It is a phone-only
   capture: what the car screen shows from AA, without the car's own bezels or
   climate chrome.
5. The app prints a verdict line for every display it tried, e.g.
   `[Virtual display] SAVED 1280x480 to Pictures/AndroidAuto`.

No PC is needed in the car.

## If something fails

| Symptom | Fix |
|---|---|
| "Shizuku not running" (double red) | The server died (reboot or wireless teardown). Redo the USB start above, or at home: open Shizuku > Start via Wireless debugging. |
| App shows red but Shizuku app says running | Reopen AAShot (stale binder after a crash; the server is fine). |
| "Permission not granted" | Open AAShot, tap Grant. |
| "ALL BLACK (secure display?)" | AA's display is content-protected on this build; send the verdict screenshot for the next approach. |
| Any other verdict line | Photograph the screen and send it; the line names the exact failure. |

## Notes

- Version history lives in `app/build.gradle.kts` (versionCode/versionName).
- Capture works from the lock screen via the QS tile.
- Phone-reboot workflow: Shizuku dies on reboot; start it again (needs Developer
  options only, no PC, no Wi-Fi network, once wireless debugging is re-enabled).

## Building

Local: JDK 17 + SDK at `C:/Users/Cyril/tools/android-sdk` + Gradle at
`C:/Users/Cyril/tools/gradle/gradle-8.10.2`.

```
export JAVA_HOME="C:/Program Files/Microsoft/jdk-17.0.21.102-hotspot"
C:/Users/Cyril/tools/gradle/gradle-8.10.2/bin/gradle.bat assembleDebug
# APK: app/build/outputs/apk/debug/app-debug.apk
adb install -r app/build/outputs/apk/debug/app-debug.apk
```
