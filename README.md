<p><sub>You're reading the README for people. AI agents: read <a href="AGENTS.md">AGENTS.md</a>.</sub></p>

# RingLab

RingLab is a personal Android app for the Colmi R09 and R12 smart rings. It runs on the phone alone: it reads the
ring over Bluetooth LE, stores the data on the phone, and compares each night with your own usual.

Why it exists: the ring's stock firmware invents some of its numbers. It fills a failed heart-rate reading with a
random value, draws the light, deep and REM sleep split at random, and makes up its stress and HRV figures. RingLab
marks each number with how far to trust it and keeps the doubtful ones out of your trends.

**[Download the APK](https://github.com/danbiocchi/colmi-ring-app/releases)** ·
[Trust marks](#how-far-to-trust-a-number) ·
[What it does with each number](#what-the-app-does-with-each-number) ·
[Install](#install) ·
[Build](#build)

> [!IMPORTANT]
> RingLab is a hobby project, not a medical device. It does not diagnose anything, and its numbers should not be
> used for health decisions. It is not affiliated with Colmi.

<p align="center">
  <img src="docs/images/home.png" width="200" alt="Home: last night's sleep window, resting heart rate and steps">
  <img src="docs/images/trends.png" width="200" alt="Health, Trends: each metric compared with your own usual">
  <img src="docs/images/night.png" width="200" alt="One night in detail: sleep window, bedtime and wake with their error">
  <img src="docs/images/resting-heart-rate.png" width="200" alt="Resting heart rate over four weeks against your usual band">
</p>

<p align="center"><sub>Home, Trends, one night, resting heart rate. Rendered by the app's screenshot tests from
made-up data, not from a real person.</sub></p>

## At a glance

| Topic | In short |
|---|---|
| **Rings** | Colmi R09 and R12. Finger temperature and gestures on the R09 only |
| **Phone** | Android 8.0 or newer with Bluetooth LE |
| **Your data** | One SQLite file on the phone. No internet permission, no account. The fonts load through Google Play services, which may download them |
| **Ring safety** | The app sends only commands from a fixed allow-list, because unknown commands can damage these rings. It sets the ring's clock, and changes other ring settings only after you switch on all measurements or gestures. It has no firmware update function |
| **License** | GPL-3.0-or-later |

## How far to trust a number

Numbers in the app carry a mark. This is the app's own legend:

| Mark | Grade | Meaning |
|---|---|---|
| Solid | A | Computed by the app. No number has this grade yet |
| Half | B | Ring estimate, for example resting heart rate on a good night |
| Hollow | C | Rough estimate with a wider ±, for example time asleep or energy |
| Dashed, struck through | X | May be filled in by the ring's software. Not used in trends |

`~` marks an estimate from the ring. `±` says how far off it may be, or how much your usual varies. "Not validated
on this ring" means the value has not yet been compared with another device. You can add reference readings from
another device to compare.

## What the app does with each number

| Number | What RingLab does |
|---|---|
| **Heart rate** | Uses it after screening. A stored value of 40-49 or 95-104 bpm counts only when something independent supports it, such as a matching live reading. The stock firmware writes random values in those two ranges |
| **Sleep** | Shows when you were asleep: bedtime and wake time, each with its error, and time in bed. It shows no light, deep and REM sleep, because the stock firmware draws that split at random |
| **Finger temperature** | R09 only. Uses it after screening. A rough estimate (grade C) until a comparison with a temperature logger passes |
| **Steps, calories, distance** | Rough estimates. Steps reach grade B after counted walks of at least 200 steps at 3 paces agree within ±3%. Calories and distance come from a formula on steps and your profile |
| **SpO2, stress, HRV** | Does not use the ring's values. On stock firmware the stress and HRV numbers are made up, the ring cannot report an SpO2 below 93%, and background SpO2 readings are filled with 96-99% |
| **Blood pressure, blood glucose** | Never asks the ring for them. The ring cannot measure them, and the allow-list refuses the commands |

- **Where the rules come from.** An analysis of the stock R09 firmware, published in
  [colmi-ring-firmware](https://github.com/danbiocchi/colmi-ring-firmware). The app applies the same rules to the R12.
- **Custom R09 firmware 1.0** (any build marked `RL1.xx`). A ring that runs it stores "no value" instead of a
  made-up number. The app detects that firmware and switches rules from that moment on. It still does not use its
  SpO2, stress and HRV values, which are not validated.
- **Locked until proven.** The app's own HRV, breathing rate and "activation" from the raw sensor stream stay locked
  until 3 raw captures at 25 samples per second, 30 minutes in all, pass with no dropped samples.

## What else it does

- **Your own usual.** Trends start at 14 usable nights and calendar colours at 30. Your usual is provisional until
  28 nights. A yellow or red night means your resting heart rate was above your own usual.
- **Tags.** Tag a night (alcohol, illness, travel, a late meal and others). Some tags keep the night out of your
  usual, and the app checks each tag for an effect on your numbers.
- **History.** Syncs what the ring still holds: heart rate, SpO2, stress, HRV, skin temperature, steps, calories,
  distance and sleep. Gaps are not filled.
- **Live.** Live heart rate and the raw sensor stream (PPG and accelerometer) while connected.
- **Gestures (optional, R09 only).** Taps on the ring can skip or pause music, scroll a feed, turn a page or take a
  photo.
- **Checked wording.** A unit test scans every text in the app for claims it must not make, such as "sleep score",
  "readiness score" or "clinically validated".
- **Export.** "Share database" sends a copy of the SQLite file through the Android share sheet. A raw sensor
  session can be shared as CSV.

## Install

1. On the phone, open the [Releases](https://github.com/danbiocchi/colmi-ring-app/releases) page and download
   `colmi-ring-app-<version>.apk` from the newest release.
2. Open the file. Android asks once to allow installs from your browser or file manager.
3. Close other ring apps (QRing, Gadgetbridge) and put the ring on its charger to wake it. The ring only shows up
   while nothing else is connected to it.
4. Open RingLab, allow the permission it asks for, tap "Scan" and tap your ring. An R09 can be listed as
   `COLMI Ring 2`. On Android 8 to 11, Location must be switched on for the scan.
5. Run the first sync. It stores what the ring still holds.
6. To have the ring measure day and night, open Rings, tap your ring and choose "Switch on all measurements". The app
   shows what it will send and asks first. Later syncs keep these settings on the ring. "Stop writing settings" (Rings,
   Settings) ends that, but the measurements stay on: the app has no button to switch them off. More measurements use
   more battery.

Uninstalling RingLab deletes its database. "Share database" can send a copy to a place you choose first, but the app
cannot load one back.

Each version has one signed APK, a `SHA256SUMS` file, and the signing certificate's SHA-256 in the release notes. The
release workflow ([release.yml](.github/workflows/release.yml)) runs the unit tests before it builds and signs. For
automatic updates, add this repository to [Obtainium](https://github.com/ImranR98/Obtainium).

## Safety: the command allow-list

> [!CAUTION]
> Unknown commands can damage these rings.

The app checks every byte string it may send against an allow-list of exact command shapes in
`core/src/main/kotlin/dev/ringlab/core/Protocol.kt`. The check runs three times:

1. The packet builders refuse anything the list rejects.
2. The ring connection checks each write again.
3. The Android Bluetooth link checks once more before sending.

Review changes to that file carefully.

## Build

You need JDK 21 and JDK 17 (Gradle runs on 21, the modules compile for 17) and the Android SDK with platform 36.
Set `ANDROID_HOME` to the SDK folder, or write `sdk.dir=...` into a `local.properties` file in the project folder.

The Gradle wrapper jar is not in the repository. If `gradle/wrapper/gradle-wrapper.jar` is missing, create it once
with a locally installed Gradle 9.6 or newer:

```
gradle wrapper --gradle-version 9.7.1 --distribution-type bin --gradle-distribution-sha256-sum acd53f1edaf02f1a8ff99879f8a34b302661a057d9b063ae9e35b552f804d20a
```

Then build and test (Windows: `gradlew.bat`, elsewhere `./gradlew`):

```
gradlew :core:test :app:testDebugUnitTest :app:assembleDebug
```

The debug APK lands in `app/build/outputs/apk/debug/`. It cannot be installed over the release APK, because the two
are signed with different keys. Uninstalling RingLab to get around that deletes its database.

> [!NOTE]
> One app test (`ReviewFixesV10Test`) fails when git checks files out with CRLF line endings
> (`core.autocrlf=true`). It passes with LF checkouts.

## Code and tests

| Module | What it is |
|---|---|
| `core` | Pure Kotlin: protocol, allow-list, decoders, analysis. 438 tests |
| `app` | The Android app (Jetpack Compose). 1165 tests |

Test counts are from 2026-12-21. The tests run on a PC with fake rings and synthetic data: no ring, no phone, no
Bluetooth. The core tests check the Kotlin decoders against Python reference decoders. Module layout, test details
and SDK setup: [docs/development.md](docs/development.md).

## Related projects

- [colmi-ring-firmware](https://github.com/danbiocchi/colmi-ring-firmware): the firmware analysis and the custom
  firmware for these rings.
- [colmi-ring-tools](https://github.com/danbiocchi/colmi-ring-tools): the PC command-line tool. Its Python decoders
  are the reference the Kotlin decoders are tested against.

## License

GPL-3.0-or-later. See [LICENSE](LICENSE) and [NOTICE](NOTICE).
