# AAShot

Screenshots of the Android Auto car screen, straight from the car session.

AAShot is a plain Android app (no Android Auto registration, no server gate) that
captures the wired Android Auto car screen by reading Android Auto's phone-side
virtual displays through [Shizuku](https://shizuku.rikka.dev/). It finds the AA
session's main landscape display, stitches the AA bottom bar back beneath it,
and saves one composite PNG to `Pictures/AndroidAuto` on the phone.

## Why it exists

Photographing a car head unit looks bad, and a phone cannot screenshot the car
screen while Android Auto is running. AAShot solves exactly that: clean,
true-to-screen captures of your AA session, taken from the car itself.

## Features

- Capture the AA car screen via Shizuku (no root needed)
- Largest landscape virtual display = AA main content; bar-like strips are
  stitched back below it, width-normalized, on a black background
- One composite PNG saved to `Pictures/AndroidAuto`
- Quick Settings tile for one-tap capture
- PNG-safe binary streaming (stderr never corrupts the image)

## Setup

1. Install the APK (see Releases).
2. Start Shizuku on your phone: plug in USB, then run the one-line starter
   shown in the app's setup instructions (full guide in
   [HOW-TO-USE.md](HOW-TO-USE.md)).
3. Grant AAShot the Shizuku permission.
4. Connect the car over the wire, tap **Capture car screen**, and pick up your
   PNG from `Pictures/AndroidAuto`.

## Requirements

- Android 8.0+ phone with Shizuku installed and started over USB
- A car with wired Android Auto
- The Shizuku server must be running before the drive (USB start survives
  the car connection)

## Build

```
gradle.bat assembleDebug
```

APK output: `app/build/outputs/apk/debug/`.

## License

MIT
