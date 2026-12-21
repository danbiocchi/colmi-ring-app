# Development notes

Build, code and test details for people working on the app. The overview is in the [README](../README.md).

## Build details

- Gradle runs on JDK 21. The modules compile for Java 17, so a JDK 17 must also be installed where
  Gradle's toolchain lookup can find it.
- Point Gradle at the Android SDK (platform 36) with `ANDROID_HOME`, or write `sdk.dir=...` into a
  `local.properties` file in the project folder. That file is git-ignored.

## The allow-list functions

The allow-list in `core/src/main/kotlin/dev/ringlab/core/Protocol.kt` has two checks:
`isPermittedV1` for 16-byte commands and `isPermittedV2` for big-data requests.

## Module layout

- `core` (`dev.ringlab.core`): pure Kotlin/JVM, no Android imports. The packet codec and
  allow-list (`Protocol.kt`), history decoders (`History.kt`, `Bulk.kt`), ring notifications
  (`Pushes.kt`), firmware rules, and the analysis code under `science/` (baselines, gates,
  night metrics, signal processing, the claims lint).
- `app` (`dev.ringlab.app`): the Android app, Jetpack Compose UI.
  - `ble/`: the Bluetooth LE link, the GATT operation queue and the guarded ring connection.
  - `sync/`: the sync engine and its plan, ring pushes, workout sessions.
  - `data/`: the SQLite stores and schema.
  - `science/`: the analysis engine on top of `core`.
  - `sensors/`, `live/`: live heart rate, raw stream and on-demand measurements.
  - `gesture/`: ring gestures and their actions.
  - `screens/`, `design/`, `nav/`, `ui/`: screens, design system, navigation and screen models.
  - `service/`: the keep-connected foreground service, reconnects, sync scheduling and
    notifications.

## Tests

- `:core:test` runs the core unit tests. `GoldenParityTest` and the golden part of
  `RawProtocolTest` replay the fixtures in `core/src/test/resources/golden/` and check that the
  Kotlin decoders give exactly what the Python reference decoders gave for the same packets.
  These fixtures are synthetic: they keep the shape of real syncs (empty replies, notifications
  between replies, multi-frame big data, a night of sleep, the raw stream kinds) but every value
  and date is made up.
- `:app:testDebugUnitTest` runs the app unit tests (JUnit 5; sync, storage, screen models,
  source guards). A few tests need files that are not in this repository (a copy of a real
  database, older hand-off folders, project docs) and skip themselves with a reason when those
  are missing.
- The Robolectric screenshot harness under `app/src/test/kotlin/dev/ringlab/app/shots/` is not
  part of the normal run; it runs only with `-Pringlab.shots=true`. The README screenshots come
  from this harness, fed with a test ring and generated history.
