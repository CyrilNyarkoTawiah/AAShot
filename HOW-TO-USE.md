# AAShot: screenshots of the wired Android Auto car screen

A plain phone app (no Android Auto registration, no server gate). It finds the
AA virtual display on the phone, captures it with shell privileges through
Shizuku, and saves the PNG to Photos.

## What you need (one time)

1. **Shizuku** installed on the S23 Ultra (it already is).
2. **AAShot** APK installed (normal sideload, no KingInstaller needed).

## One-time setup

1. On the phone: Settings > Developer options > enable **Wireless debugging**.
2. Open **Shizuku** > **Start** (via wireless debugging). It stays running until the phone reboots.
3. Open **AAShot** > tap **Grant Shizuku permission** > **Allow all the time**.

## Taking a screenshot in the car

1. Plug the phone into the Civic. Android Auto starts as usual.
2. Wait until the car screen shows the AA home screen (any AA screen works).
3. Two ways to capture:
   - Open **AAShot** > tap **Capture car screen**, or
   - Pull down the Quick Settings panel once and tap the **AAShot capture** tile.
4. The shot lands in **Google Photos > Pictures/AndroidAuto** (file name
   `AAShot_<date>_<time>_d<displayId>.png`). It is a phone-only capture: what the
   car screen shows from AA, without the car's own bezels or climate chrome.

No PC is needed in the car. adb is only used once, to install the APK.

## If something fails

| Symptom | Fix |
|---|---|
| "Shizuku not running" | Phone rebooted? Re-enable Wireless debugging in Developer options and start Shizuku again. |
| "Permission not granted" | Open AAShot, tap Grant. |
| "No usable display found" | AA is not connected. Check the car screen shows Android Auto, then retry. |
| Wrong display captured (your phone's own screen) | Tap **Scan displays 0-6**, find the row that shows the car screen, and remember its number; AAShot remembers good ids automatically after the first capture. |
| Capture black/blank | Let the AA screen fully load, then capture again. |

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
