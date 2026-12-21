# AGENTS.md: colmi-ring-app (RingLab)

Reference for AI agents working in this repo. Dense on purpose. People should read [README.md](README.md).
Every path is relative to the repo root. When this file and the code disagree, the code wins.

Three rules come before everything else (all rules: section 4):

1. Do not add a write path to the ring and do not widen the allow-list without the owner's explicit review.
2. Do not connect to a ring or any Bluetooth device from automated work. Tests use fakes.
3. Do not commit real databases, captures, `local.properties`, keystores or APKs.

Path shorthand:

| Shorthand | Stands for |
|---|---|
| `core/.../` | `core/src/main/kotlin/dev/ringlab/core/` |
| `app/.../` | `app/src/main/kotlin/dev/ringlab/app/` |
| `core/src/test/.../` | `core/src/test/kotlin/dev/ringlab/core/` |
| `app/src/test/.../` | `app/src/test/kotlin/dev/ringlab/app/` |

Both modules have a `science/` package, so source paths always carry one of these prefixes. Two exceptions, each
stated where it applies: the two directory tables in section 2 list paths relative to the directory in their heading,
and test names in sections 2, 3 and 9 are relative to the test root named in their row, intro line or column heading.
A source file name without a folder matches one file only; `build.gradle.kts` without a folder is the root one.

## 1. Purpose, status, safety model

RingLab is a personal Android app (Kotlin, Jetpack Compose, Gradle) for the Colmi R09 and R12 smart rings. It talks
to the ring over Bluetooth LE, stores everything in a local SQLite database on the phone, and shows history as trends
with their uncertainty. Not a medical device. Not affiliated with Colmi.

| Fact | Value | Source |
|---|---|---|
| App id | `dev.ringlab.app` | `app/build.gradle.kts` |
| Version | versionName `0.14.2`, versionCode `17` | `app/build.gradle.kts` |
| SDK levels | minSdk 26, targetSdk 36, compileSdk 36 | `app/build.gradle.kts` |
| Network | No internet permission, no account, no cloud: the manifest has no `INTERNET` permission and sets `android:allowBackup="false"` | `app/src/main/AndroidManifest.xml` |
| License | GPL-3.0-or-later | `LICENSE`, `NOTICE` |
| Releases | On every push to main whose `versionName` has no `v<versionName>` tag yet, the workflow builds, signs and publishes `colmi-ring-app-<versionName>.apk` with `SHA256SUMS` | `.github/workflows/release.yml` (section 3) |

Status:

| State | What |
|---|---|
| Works (has tests with fakes, used on a phone) | History sync, live heart rate, raw sensor stream, on-demand measurements, local storage and schema migration, the science engine (baselines, gates, night metrics), the five-tab UI, ring gestures, keep-connected service |
| Experimental or locked | HRV, breathing rate and "activation" stay locked until a 25 Hz raw capture passes (`app/.../screens/health/ActivationTab.kt`, gate `raw_25hz` in `core/.../science/Gates.kt`). Live heart rate is grade B, never A (`app/.../screens/live/LiveScreen.kt`) |
| Untested on a ring | The big-data decoders for `bc 11`, `bc 12`, `bc 42`, `bc 44/45`, `bc 5a` follow documented layouts; none has been captured from a ring yet (`core/.../Bulk.kt`) |

Safety model in short: unknown commands can brick these rings. Every byte string sent to a ring must pass a
shape-aware allow-list (`Protocol.isPermittedV1` / `Protocol.isPermittedV2` in `core/.../Protocol.kt`). It is
checked three times:

1. The packet builders refuse anything else (`Protocol.makePacket`, `Protocol.makeBigData`).
2. The connection's two write functions check again (`writeV1`, `writeV2` in `app/.../ble/RingConnection.kt`).
3. The Android GATT link checks a third time (`app/.../ble/AndroidRingLink.kt`).

The app has no firmware update (OTA) path: OTA big-data commands are refused by the allow-list.

## 2. Repo map

### Top level

| Path | What it is |
|---|---|
| `README.md` | Human README: what the app is, screenshots, trust marks, install, safety summary, build steps |
| `AGENTS.md` | This file |
| `docs/development.md` | Build details, allow-list functions, module layout, tests |
| `docs/images/*.png` | Four screenshots (home, trends, night, resting-heart-rate) rendered by the screenshot harness from synthetic data |
| `settings.gradle.kts` | Root project `ringlab`, modules `:core` and `:app` |
| `build.gradle.kts` | Plugin versions only |
| `gradle/libs.versions.toml` | Version catalog (AGP 9.5.3, Kotlin 2.4.21, Compose BOM 2026.06.01, JUnit 6.1.3, Robolectric 4.18.1, sqlite-jdbc 3.54.1.0) with reasons for held versions |
| `gradle/wrapper/gradle-wrapper.properties` | Gradle 9.7.1, pinned sha256 |
| `gradlew`, `gradlew.bat` | Wrapper scripts. The wrapper jar is NOT committed (`.gitignore`) |
| `gradle.properties` | JVM args, parallel, caching, AndroidX |
| `.gitignore` | Ignores build output, `local.properties`, `*.apk`, keystores, the wrapper jar |
| `LICENSE`, `NOTICE` | GPL-3.0 text; copyright and GPL-3.0-or-later notice, third-party license note |
| `.github/workflows/release.yml` | On push to main: if `v<versionName>` is not tagged, test, build `assembleRelease` signed from 4 repo secrets, verify with apksigner, publish the release (APK + `SHA256SUMS`, cert SHA-256 in the notes) |
| `core/` | Pure Kotlin/JVM module `dev.ringlab.core` (no Android imports) |
| `app/` | Android app module `dev.ringlab.app` |

### Not in this repo

Comments and some tests cite files that are not here. Treat a citation like "spec 05 section 4.2" as a pointer into a
document you do not have.

| Cited as | What it is |
|---|---|
| `spec 05`, `spec 08` | App spec, science spec |
| `docs/02`, `docs/07`, `docs/08`, `docs/09` | Project docs (`docs/09-app-v0.6-test-plan.md` is a test plan one test looks for) |
| `docs/10`, `docs/13` | Design spec, wording rules |
| `docs/firmware/*`, "firmware doc 03" | Firmware notes. They are published as `docs/` of the companion repo `danbiocchi/colmi-ring-firmware` (for example `docs/03-bulk-de5b.md`) |
| `handoff/v07..v13/*` | Build and review notes, screenshot output |
| `tools/ringlab/` (`protocol.py`, `history.py`, `ble.py`, `store.py`) | The Python reference tool the Kotlin code was ported from. It is published as the package `colmi_ring_tools/` of the companion repo `danbiocchi/colmi-ring-tools` |

### `core/src/main/kotlin/dev/ringlab/core/`

Paths in this table are relative to that directory.

| File | What it is |
|---|---|
| `Protocol.kt` | Packet codec, GATT UUIDs, opcodes, the allow-list (`isPermittedV1`, `isPermittedV2`), `makePacket`, `makeBigData`, CRC, BCD, request builders, model-from-name/hardware, `BigDataAssembler`. Port of `tools/ringlab/ringlab/protocol.py` |
| `History.kt` | Decoders for stored history (per-request collectors + big-data decoders). Port of `history.py` |
| `Bulk.kt` | Decoders for `bc 11/12/42/44/45/5a` (documented layouts, not yet captured) |
| `Pushes.kt` | Classifies unsolicited frames (`73 ..`, `02 02`, `2f`, `78`) and newer 16-byte replies |
| `Records.kt` | Shared record and push types |
| `Quality.kt` | `DataQuality`: flags stored values the stock firmware may have invented; metric -> source command |
| `FirmwareRules.kt` | Firmware "1.0" rules and `FirmwareTimeline` (era per sample time: OLD, V1, UNKNOWN) |
| `LocalTimes.kt` | Local wall-clock arithmetic (the ring stores local time) |
| `CoreInfo.kt` | Placeholder |
| `science/Types.kt` | `Provenance`, `Grade`, value tags, shared science types |
| `science/Stats.kt`, `Baseline.kt`, `Change.kt`, `UnusualNight.kt`, `TagEffect.kt`, `Agreement.kt` | Robust stats, personal baseline (median, 1.4826 x MAD), change tiers, unusual-night flags, tag effects (bootstrap 99% interval), agreement with reference devices |
| `science/Gates.kt` | Feature gates (what is locked until evidence exists) |
| `science/VendorScreen.kt` | Contextual screen for stored `hr` values |
| `science/ClaimsLint.kt` | Banned terms and never-say phrases for user-facing text |
| `science/night/*.kt` | Per-night metrics: `Wear` (gaps), `SleepWindow`, `SleepTiming`, `NightlyHr`, `NightTemperature`, `Steps`, `Energy` |
| `science/signal/*.kt` | Raw PPG pipeline: `Filters`, `Beats`, `ArtifactCorrection`, `Hrv`, `Breathing`, `Activation`, `CaptureCheck`, `SignalMath` |

### `app/src/main/kotlin/dev/ringlab/app/`

Paths in this table are relative to that directory, except the last row.

| Path | What it is |
|---|---|
| `MainActivity.kt` | The one Activity: `RingLabTheme { AppShell(controller) }`; forwards start/stop to the controller |
| `RingController.kt` | App-wide singleton (`RingController.get(context)`, ~2700 lines): connection lifecycle, sync, live, gestures wiring, screen state |
| `ble/RingConnection.kt` | One connection to one ring, no Android classes. Only write paths: `writeV1`, `writeV2`. Port of `ble.py` RingSession |
| `ble/AndroidRingLink.kt` | `BluetoothGatt` implementation of `RingLink`; re-checks the allow-list before each write |
| `ble/RingLink.kt`, `GattOpQueue.kt`, `HeldLinkCallbacks.kt` | Link interface, serial GATT op queue, callback holder |
| `ble/RingNames.kt`, `DeviceInfoText.kt` | Model label from scan name / DIS hardware string; DIS text decode |
| `sync/SyncEngine.kt` | History sync, strictly one request at a time, fixed order (see section 5) |
| `sync/SyncPlan.kt` | Pure sync planning: QUICK / REGULAR / FULL, day depth |
| `sync/PushHandler.kt`, `SportSession.kt` | Storage and refetch on ring pushes; app-started workouts (`77`/`78`) |
| `data/Schema.kt` | Schema and idempotent migration (runs on Android and on sqlite-jdbc in tests) |
| `data/SqliteStore.kt` | All queries and upserts over `SqlExec`; DB file name `ringlab.sqlite` |
| `data/RingStore.kt`, `ExtraStore.kt`, `ScienceStore.kt`, `SqlScienceStore.kt`, `StoreCall.kt` | Store interfaces, science tables, off-main-thread store calls |
| `data/Summary.kt`, `HomeSummary.kt`, `FirmwareEras.kt`, `RawPacketWriter.kt`, `RunPrune.kt` | Daily summary (port of `store.py`), home text, firmware boundary per device, raw packet rows, one-time prune of empty failed sync runs |
| `science/ScienceEngine.kt` | Reads the store, runs `:core` science, writes derived tables |
| `science/ScienceApi.kt`, `EngineSupport.kt`, `ReferenceCsv.kt` | Facade for the UI, helpers, CSV import of reference readings |
| `sensors/` | `RawSession` (raw stream), `MeasureSession` (on-demand), `RingActivities` (what the ring is doing; exclusive access), `SensorGraphs` |
| `live/LiveSession.kt` | Live heart rate session |
| `gesture/` | `GesturePorts.kt` (frozen contracts), `engine/` (Recognizer, Resolver, GestureEngine, settings codec), `actions/` (media keys, camera, swipes), `android/` (accessibility service, HID pairing, phone state), `camera/RingCameraActivity.kt`, `ui/` |
| `service/` | `RingService` (foreground, type `connectedDevice`), `ServicePolicy` (its pure start/stop decisions), `ReconnectLoop`, `SyncScheduler`, `SyncBackoff`, `BootReceiver`, `SyncAlarmReceiver`, `ReminderReceiver`, `Notifications`, `RingRelease`, `RingChoice`, gesture adapters (`GestureRingAdapter`, `GestureEventSinkImpl`, `IdleGateAdapter`) |
| `settings/AppSettings.kt` | SharedPreferences `ringlab_settings`: keep-connected, desired ring settings, fast link |
| `debug/ProbeReads.kt` | "Probe new reads" developer action: each new read once; writes no setting |
| `nav/` | `Dest` (routes, 5 tabs: Home, Health, Gestures, Live, Rings), `Nav`, `ConnectionGate` |
| `screens/` | Compose screens: `shell/` (AppShell, tab swipe), `home/`, `health/`, `live/`, `rings/`, `gestures/`, `calibration/`, `onboarding/`, `common/` |
| `ui/` | Pure screen models and text builders. `ScienceText.kt` is the only place user-facing science sentences are built |
| `design/` | Design system: palette, type, dimens, icons, components (`components/*.kt`) |
| `app/src/main/res/` (repo-root path) | Strings (`strings*.xml`), themes, launcher icon, `xml/file_paths.xml` (FileProvider), `xml/ring_accessibility.xml` |

### Tests

| Path | What it is |
|---|---|
| `core/src/test/kotlin/dev/ringlab/core/` | Core unit tests: `ProtocolTest` (port of `test_protocol.py`), `HistoryTest`, `BulkTest`, `PushTest`, `QualityTest`, `RawProtocolTest`, `FirmwareRulesTest`, `GoldenParityTest`, `science/**` |
| `core/src/test/resources/golden/*.json` | Synthetic sync captures plus the Python decoders' output, for Kotlin/Python parity |
| `core/src/test/resources/v05-snapshot/` | Frozen copies of older sources used by guard tests |
| `app/src/test/kotlin/dev/ringlab/app/` | App unit tests (JUnit 5) with fake rings: `BulkFakeRing`, `SensorRing`, `GestureFakes`, `MemoryExtraStore`, `data/MemoryScienceStore` |
| `app/src/test/kotlin/dev/ringlab/app/ui/` | Screen-model tests and source guards (`ImportGuardTest`, `ClaimsLintScanTest`, `WiringGuardTest`, `ReleaseWiringTest`, `RingChoiceWiringTest`, `ControllerFixesGuardTest`) |
| `app/src/test/kotlin/dev/ringlab/app/shots/` | Robolectric screenshot and text-dump harness; excluded from the normal run |
| `app/src/test/resources/` | `claims-allow.txt` (lint exceptions with reasons), `never-connect-seed-example.xml`, `word-ceiling-v08.tsv`, `v05-snapshot/RingController.kt.txt` |

## 3. Commands

### Setup

Requirements (`docs/development.md`, `gradle/libs.versions.toml`):

- JDK 21 runs Gradle.
- A JDK 17 must also be findable by Gradle's toolchain lookup (`core` uses `jvmToolchain(17)`).
- Android SDK platform 36, via `ANDROID_HOME` or `sdk.dir=...` in `local.properties` (git-ignored).

The wrapper jar is missing from git. Create it once with a local Gradle:

```
gradle wrapper --gradle-version 9.7.1 --distribution-type bin --gradle-distribution-sha256-sum acd53f1edaf02f1a8ff99879f8a34b302661a057d9b063ae9e35b552f804d20a
```

### Build and test

| Task | Command (Windows: `gradlew.bat`) |
|---|---|
| Core tests (pure JVM) | `./gradlew :core:test` |
| App unit tests (JVM, fakes, no device) | `./gradlew :app:testDebugUnitTest` |
| Debug APK | `./gradlew :app:assembleDebug` -> `app/build/outputs/apk/debug/app-debug.apk` |
| All three | `./gradlew :core:test :app:testDebugUnitTest :app:assembleDebug` |
| One test class | `./gradlew :core:test --tests dev.ringlab.core.ProtocolTest` |
| Screenshot harness | `./gradlew :app:testDebugUnitTest -Pringlab.shots=true -Pringlab.shots.phase=after` (optional `-Pringlab.shots.dir=v09`, `-Pringlab.shots.only=<state>`). Writes to `handoff/<dir>/`, which is not in this repo |

Without the wrapper jar, a Gradle 9.7.1 binary with a warm cache works the same:
`gradle --offline :core:test :app:testDebugUnitTest :app:assembleDebug`.

Debug builds and the release APK share the id `dev.ringlab.app` but are signed with different keys, so Android refuses
to install one over the other. Never uninstall RingLab or clear its data to get past
`INSTALL_FAILED_UPDATE_INCOMPATIBLE`. That deletes the app's database: `allowBackup` is off and the app cannot import a
copy. Stop and ask the user.

Never run the app against a ring as part of automated work. All unit tests use fakes; nothing in
`./gradlew test` tasks opens Bluetooth.

### Expected results

Verified on 2026-12-21 in a Windows checkout with
`gradle --offline :core:test :app:testDebugUnitTest :app:assembleDebug` (no device, no Bluetooth):

| Task | Result |
|---|---|
| `:core:test` | 438 tests, all pass |
| `:app:testDebugUnitTest` | 1165 tests, 1 fails, 5 skipped |
| `:app:assembleDebug` | Builds `app-debug.apk` |

The one failure is `ReviewFixesV10Test.findings10And17And12TheSyncButtonAndBattery`
(`app/src/test/.../design/ReviewFixesV10Test.kt`): it searches source text for `"else -> c.accent\n"` and fails when
git checks files out with CRLF (`core.autocrlf=true`; the repo has no `.gitattributes`). Passes with LF checkouts.

Tests that skip themselves (JUnit `assumeTrue`) because they need files that are not in this repo. All are app
tests, named relative to `app/src/test/.../`:

| Test | Needs |
|---|---|
| `SchemaMigrationTest."migrate a copy of the real database"` | `../data/ringlab.sqlite` or `../../data/ringlab.sqlite` relative to the test working dir (copied, never written) |
| `data/RunPruneRealCopyTest` | env `RINGLAB_PRUNE_SRC`, `RINGLAB_PRUNE_WORK` |
| `ui/home/RealDbNightCardTest` | env `RINGLAB_REALDB_SRC`, `RINGLAB_REALDB_WORK` (optional `_NOW`, `_ZONE`, `_DAY`) |
| `ui/CardFaceDumpsTest` | `handoff/v08..v10/text/after` dumps |
| `ui/HealthInputTest.theTestPlanSaysTheSameAsTheCsvLabel` | `docs/09-app-v0.6-test-plan.md` |

### Release workflow

All facts from `.github/workflows/release.yml` and the signing block of `app/build.gradle.kts`.

| Item | Fact |
|---|---|
| Trigger | Push to `main`, or `workflow_dispatch` |
| Version | Read with `sed` from the `versionName = "..."` and `versionCode = ...` lines of `app/build.gradle.kts`. `versionName` must match `^[0-9]+(\.[0-9]+){1,3}$`. Keep those two lines in that form |
| Skip rule | If tag `v<versionName>` exists, nothing is built |
| Toolchain | JDK 21 (Temurin), Gradle 9.7.1 without the wrapper, Gradle cache disabled |
| Build | `gradle --no-daemon --stacktrace :core:test :app:testDebugUnitTest :app:assembleRelease` |
| Signing | Secrets `RELEASE_KEYSTORE_BASE64`, `RELEASE_KEYSTORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`. The build signs only when env `RELEASE_KEYSTORE_PATH` is set; without it a release build stays unsigned and debug builds are unchanged |
| Check | `apksigner verify`; the certificate SHA-256 digest goes into the release notes |
| Output | GitHub Release `v<versionName>` with `colmi-ring-app-<versionName>.apk` and `SHA256SUMS`. A build provenance attestation is added only while the repository is not private |

So a release is a push to `main` with a new `versionName`. Raise `versionCode` in the same change.

## 4. Invariants and hard rules

### Rules for agents

- Do not add a write path to the ring and do not widen the allow-list without the owner's explicit review.
- Do not connect to a ring or Bluetooth device from automated work; tests use fakes.
- Do not commit real databases, captures, `local.properties`, keystores or APKs (`.gitignore`).
- Keep `:core` free of Android imports.

### What may be sent to a ring

| Rule | Source |
|---|---|
| Only `Protocol.isPermittedV1` (16-byte commands) and `Protocol.isPermittedV2` (big-data requests) decide which bytes may reach a ring. They are the single source of truth | `core/.../Protocol.kt` header comment |
| `makePacket` throws `UnsafeOpcodeException` for any opcode not in `ALLOWED_OPCODES` or any packet `isPermittedV1` rejects | `core/.../Protocol.kt` `makePacket` |
| Bytes reach a ring through exactly `RingConnection.writeV1` and `writeV2`. "Do not add another write path." Every packet comes from a `Protocol` builder | `app/.../ble/RingConnection.kt` header |
| `AndroidRingLink` checks `isPermittedV1` / `isPermittedV2` again before each GATT write | `app/.../ble/AndroidRingLink.kt` lines ~347, ~377 |
| Never permitted, whatever follows: `9c` (power off / wipe), `a1 01` (wipe), `fe` (fake sleep), `18` (rename), `0c`, `0d`, `bf`, `c0`, `cd`, `ce`, `c7`, `81` (MAC), `ff 66 66` (factory reset), `c6 6c`, `08` (reboot / power off), `7c`, `5b`, `10`, `3b` sub 0, `77 05`. Comment also names `0x7f` (rewrites MAC) and `0x80` (bricked a ring) | `core/.../Protocol.kt` comments above `isPermittedV1` and in the header |
| Big-data refusals: `5a 02` / `5a 04` (identity write/erase), `60-63` (raw flash), `01-07` (OTA), `30-34` (touch panel), `5b`, any request over 12 bytes. The code is stricter than that comment: a frame longer than 11 bytes (6 header + `BIGDATA_MAX_REQUEST_PAYLOAD` 5) is refused | `core/.../Protocol.kt` comment above `isPermittedV2`, and its first lines |
| Measurement types: only `01` HR, `03` SpO2, `08` stress, `0a` HRV, `0b` temperature. Blood pressure (`02`), ECG, blood sugar never | `core/.../Protocol.kt` `PERMITTED_MEASURE_TYPES` |
| Raw stream: only `a1 04 04`, `a1 04`, `a1 05`, `a1 02`. Stop with `a1 05` (only it releases the PPG sensor) | `core/.../Protocol.kt` `isPermittedV1` comment |
| Tap modes written: only `00, 01, 05, 06, 07, 0a`; the engine refuses others before the adapter, the builder refuses them again | `Protocol.TAP_MODES`, `app/.../gesture/engine/Resolver.kt` |
| Commands known only from the RT09CR2 firmware analysis go only to rings whose DIS hardware string starts with `RT09CR2`: `a0`, `93`, `9e`, `3c`, `48`, `77`, `c3`, the profile (`0a`), the goals write (`21 02`), tap mode and shake (`3b`, `02`), `bc 5a`, `bc 11`, `bc 12`, `bc 41`, `bc 43` and the naps form of `bc 27`. One exception: "Stop and save" on the Developer screen sends `77 04` to any connected ring. The allow-list does not check the ring model, so every new caller must | `Protocol.isVerifiedFirmwareFamily`; uses in `app/.../RingController.kt`, `app/.../sync/SyncEngine.kt`. Gestures: `GestureEngine.hardwareSupported` in `app/.../gesture/engine/GestureEngine.kt`, checked again in `app/.../service/GestureRingAdapter.kt` |
| The temperature measurement (`69 0b`) goes only to a ring whose hardware string maps to R09. Nightly finger temperature is computed for R09 only | `app/.../sensors/MeasureSession.kt` `temperatureAllowed`, `core/.../science/night/NightTemperature.kt`, `app/.../science/ScienceEngine.kt` `hasTemperatureSensor` |
| Sync sends one request at a time; a refused request is never sent again in that sync | `app/.../sync/SyncEngine.kt` header |
| `desired` ring settings null = a sync writes no setting | `app/.../settings/AppSettings.kt` |

### Which ring the app connects to

| Rule | Source |
|---|---|
| `Protocol.ringModelFromName` / `ringModelFromHardware` are frozen; label fixes go in `app/.../ble/RingNames.kt`. Names are display only; reconnects match by address | `app/.../ble/RingNames.kt`, `app/.../service/RingChoice.kt` |
| Every automatic connect path asks the "released" gate and this phone's never-connect list; a failed pick holds the old ring until the user acts. No hard-coded addresses | `app/.../service/RingRelease.kt`, `app/.../service/RingChoice.kt`, tests `ReleaseWiringTest`, `RingChoiceWiringTest` |

### Code structure

| Rule | Source |
|---|---|
| `:core` has no Android imports (stdlib + kotlinx only); it is meant to become Kotlin Multiplatform | `core/build.gradle.kts`, `core/.../Protocol.kt` header |
| `app/.../science/` and `app/.../ui/` must not import `ble`, `sync`, `sensors`, `live`, `settings` or `core.Protocol` (one listed exception in `app/.../ui/VendorReadingText.kt`) | `app/src/test/.../ui/ImportGuardTest.kt` |
| `app/.../gesture/GesturePorts.kt` holds frozen contracts. Gesture action ids are stored in settings: never rename one | `app/.../gesture/GesturePorts.kt` header, `ActionIds` in `app/.../gesture/engine/Resolver.kt` |
| `schema_version` stays 1 (the Python tool refuses other values). Migration steps are idempotent and delete no rows; app additions tracked in `app_meta` (`ext_schema`, `fix_*`) | `app/.../data/Schema.kt` header |

### Science and user-facing text

| Rule | Source |
|---|---|
| Every Kotlin string literal in `app` and `core` main sources and every `res/values` string passes the claims lint. Exceptions only in `claims-allow.txt`, each with a reason, never user-facing. `ClaimsLint.kt` is the one excluded file | `app/src/test/.../ui/ClaimsLintScanTest.kt`, `core/.../science/ClaimsLint.kt` |
| User-facing science sentences are built only in `app/.../ui/ScienceText.kt` | `app/.../ui/ScienceText.kt` header |
| Only `APP_COMPUTED` and `RING_REPORTED` values may enter nightly metrics, baselines, trends and messages | `core/.../science/Types.kt` `Provenance.usable` |
| A gate passes on a result, never on the existence of a comparison and never by typing a value | `core/.../science/Gates.kt` |

### Real data and test output

| Rule | Source |
|---|---|
| Real data never enters the normal build: real-database tests run only on copies and only when env vars or the private file exist | `RealDbNightCardTest`, `RunPruneRealCopyTest`, `SchemaMigrationTest` |
| Screenshot harness uses synthetic data only and needs an explicit `-Pringlab.shots.phase` (no default, so it cannot overwrite the "before" baseline) | `app/build.gradle.kts` (`ringlab.shots.phase` check), `app/src/test/.../shots/SyntheticWorld.kt` |

## 5. Key facts and constants

### GATT

Source: `core/.../Protocol.kt`.

| Name | UUID |
|---|---|
| V1 service (16-byte commands) | `6e40fff0-b5a3-f393-e0a9-e50e24dcca9e` |
| V1 write / notify | `6e400002-b5a3-f393-e0a9-e50e24dcca9e` / `6e400003-b5a3-f393-e0a9-e50e24dcca9e` |
| V2 service (big data, "DE5B") | `de5bf728-d711-4e47-af26-65e3012a5dc7` |
| V2 write / notify | `de5bf72a-d711-4e47-af26-65e3012a5dc7` / `de5bf729-d711-4e47-af26-65e3012a5dc7` |
| DIS hardware / firmware revision | `2a27` / `2a26` (standard 16-bit UUIDs) |

### Framing

- V1 packet: 16 bytes = opcode + 14 payload bytes (zero padded) + checksum (sum of bytes 0..14, low 8 bits).
- V2 frame: `bc <type> <len LE16> <crc LE16> <payload>`, CRC-16/MODBUS (init 0xFFFF, poly 0xA001), header 6 bytes,
  sanity max length 8192. Request payload at most 5 bytes.
- Big-data requests are sent only after the ring reported a packet size `2f n` with n >= `0xb6` (182)
  (`Protocol.PAYLOAD_SIZE_BULK_MIN`, `RingConnection.bulkOk`). This is the "`2f` big-data gate" of the sync order.
- Times from the ring are local wall-clock. Set time is BCD: `01 YY MM DD hh mm ss`.

### V1 commands (`ALLOWED_OPCODES`)

Being in `ALLOWED_OPCODES` is not enough: the whole packet must pass `isPermittedV1`, and every unused byte must be
zero. Shapes are from the `isPermittedV1` comment and code in `core/.../Protocol.kt`.

| Opcode | Command | Permitted shapes |
|---|---|---|
| `01` | Set time | `01 YY MM DD hh mm ss`, BCD, a valid date and time |
| `03` | Battery | No arguments |
| `04` | Phone name | `04 02 0a 47 42` only |
| `50` | Find device | `50 55 aa` |
| `15` | HR history | `15 <ts LE32>`, ts > 946684800 and ts < ffffffff |
| `16` | Auto-HR setting | `16 01` read. `16 02 <01 or 02> <minutes>` write: on or off, minutes 5..60 in steps of 5 |
| `21` | Goals | `21 01` read. `21 02 <steps LE24 100..100000> <cal LE24 10000..5000000> <metres LE24 100..100000> <sport min LE16 5..1440> <sleep min LE16 5..1440>` write |
| `2c`, `36`, `38` | SpO2, stress, HRV setting | `<op> 01` read. `<op> 02 <00 or 01>` write |
| `3a` | Temperature setting | `3a 03 01` read. `3a 03 02 <00 or 01>` write |
| `37`, `39` | Stress history, HRV history | `<op> <daysAgo 0..15>` |
| `43` | Activity history | `43 <daysAgo 0..15> 0f 00 5f 01` |
| `1e` | Live HR | `1e 01` start, `1e 02` stop, `1e 03` continue |
| `69` | Measurement start | `69 <t> 01` start, `69 <t> 03` continue; t = `01`, `03`, `08`, `0a` or `0b` |
| `6a` | Measurement stop | `6a <t> 00 00`, same t |
| `a1` | Raw stream | `a1 04 04` or `a1 04` on, `a1 05` stop, `a1 02` off (older firmware) |
| `02` | Shake | `02 04` on, `02 06` off |
| `0a` | Profile | `0a 01` read. `0a 02 <TF 0 or 1> <units 0 or 1> <sex 0 or 1> <age 1..120> <cm 80..250> <kg 20..220>` write |
| `3b` | Tap mode | `3b 01 01` read. `3b 02 01 <mode> 00` write, mode = `00` off, `01` HID next, `05` HID volume down, `06` HID play/pause, `07` app events 7, `0a` app events 10 |
| `3c`, `48`, `93`, `9e`, `a0` | Features, today totals, firmware version, model, hardware status | No arguments |
| `77` | Sport | `77 01 <04, 07 or 08>` start a step-counting workout. `77 02`, `77 03`, `77 04`, `77 06`: pause, resume, stop and save, query |
| `c3` | Link speed | `c3 01 00` fast, `c3 02 00` normal (`c3 xx 01` disconnects) |

Receive only: `2f` packet size, `73` notification, `78` sport status. History requests reach back at most 15 days
(`MAX_HISTORY_DAYS`).

### V2 (big-data) request types

Allowed by `isPermittedV2`. Each is sent as `bc <type> ...`.

| Type | Request | Payload |
|---|---|---|
| `11` | Raw sleep record | days 0..15 |
| `12` | Hourly activity | days 0..15 |
| `25` | Temperature | days 0..6 |
| `27` | Sleep | days 0..6 or `ff`, optional `01` for naps (reply type `3e`) |
| `2a` | SpO2 | days 0..2 or `ff` |
| `41` | Workout list | since LE32 |
| `43` | Workout HR | type 1..238, start LE32 |
| `5a` | Identity read | `01` or `03` |

### Pushes

Source: `core/.../Pushes.kt`.

| Frame | Meaning |
|---|---|
| `73 0c` | Battery |
| `73 12` | Live activity |
| `73 01`, `73 03`, `73 04`, `73 07` | Stored data ready |
| `73 27`, `73 2b`, `73 2c` | Stored value |
| `73 29`, `73 30 01` | Gesture taps |
| `02 02` | Shake |
| `2f n` | Packet size |
| `78` | Sport status |

A classifiable frame with a bad checksum becomes `Unknown` (never triggers an action).

### Sync order

Source: `app/.../sync/SyncEngine.kt`. One request at a time, in this order:

1. Set time (+ `2f` big-data gate, optional `c3 01`).
2. Identity: `93`, `9e`, `3c`, `bc 5a 01`, `bc 5a 03`.
3. Settings read: `16 2c 36 38 3a 21 0a 3b`.
4. Settings write, if desired differs.
5. `48`.
6. `bc 2a`.
7. `bc 27`.
8. `bc 11`.
9. `bc 25`.
10. `bc 41` / `bc 43`.
11. `bc 12` (or `43`).
12. `15`, `37`, `39`.
13. Midnight check.
14. `c3 02`, finish.

On a ring that is not `RT09CR2*` the sync skips identity (step 2), the `0a` and `3b` reads, the goals and profile
writes, `48`, `bc 11`, `bc 41` / `bc 43` and `c3`. It asks `bc 27` without naps and uses `43` instead of `bc 12`.

Modes QUICK / REGULAR / FULL (`app/.../sync/SyncPlan.kt`; FULL depth 15 days; FULL again after 7 days).

### Ring models and identifying strings

| Source | Rule | File |
|---|---|---|
| Scan name | `R09_` -> R09; `COLMI R12_`, `R12_`, `R11_`, `R11C_` -> R12; `COLMI Ring...` -> COLMI (model from hardware) | `Protocol.ringModelFromName` |
| Scan name | ends with ` R09` -> COLMI (custom firmware 1.0 images advertise a personal name) | `app/.../ble/RingNames.kt` |
| DIS hardware | `RT09`/`R09` -> R09; `RT12CR2` -> "Ring 2"; `RT11CR`/`R12` -> R12 | `app/.../ble/RingNames.kt` `modelFromHardware` |
| Verified family | DIS hardware starts with `RT09CR2` | `Protocol.isVerifiedFirmwareFamily` |
| Firmware 1.0 marker | `RL1.` plus a digit, at the start of the string or after `_` (regex below), e.g. DIS `RT09CR2_3.00.03_RL1.00`, `93` reply `3.00.03_RL1.00` | `core/.../FirmwareRules.kt` |

The firmware 1.0 marker regex, exactly:

```
(^|_)RL1\.\d
```

Firmware strings used in test fixtures (`app/src/test/.../Firmware10SyncTest.kt`, `PhoneTestFixesTest.kt`):

| Ring | String |
|---|---|
| R09 stock | `RT09CR2_3.00.03_260929` |
| R09 1.0 | `RT09CR2_3.00.03_RL1.00` |
| R12 | `RT11CR_1.00.08_250514` |

The repo publishes no firmware image hashes. The only sha256 is the Gradle 9.7.1 distribution:
`acd53f1edaf02f1a8ff99879f8a34b302661a057d9b063ae9e35b552f804d20a` (`gradle/wrapper/gradle-wrapper.properties`).

Firmware eras (`core/.../FirmwareRules.kt`). Rules switch per device by sample time.

| Era | When | Rules |
|---|---|---|
| OLD | Stock and anything without the marker | Old rules |
| V1 | Firmware 1.0 | Reports failures as "no value", stores raw skin temperature, no random sleep-stage split, HRV and stress derived from heart rate |
| UNKNOWN | Between the last known OLD moment and the first sync that saw 1.0 | Old rules, temperature not used |

### Database

Source: `app/.../data/Schema.kt`. File `ringlab.sqlite`, shared format with the Python tool.

| Group | Tables or columns |
|---|---|
| Base tables (schema_version 1) | `schema_version`, `devices`, `sync_runs`, `raw_packets`, `samples` (PK device_id, metric, start_utc), `sleep_sessions`, `sleep_stages`, `settings_log` |
| App tables | `app_meta`, `device_status`, `device_info`, `today_totals`, `workouts`, `workout_hr`, `sport_sessions`, `sport_ticks`, `gesture_events`, `sync_state`, `raw_samples` (the decoded raw sensor stream; SQL in `app/.../data/RingStore.kt`) |
| Science tables (`ext_schema` 3) | `nightly_metrics`, `baselines`, `baseline_epochs`, `calibrations`, `tags`, `imports`, `feature_gates`, `data_gaps` |
| Added columns on `samples` | `quality`, `quality_reason`, `source`, `provenance`, `prov_reason`, `grade`, `prov_algo` |
| One-time fixes, in order | `fix_activity_3600`, `fix_spo2_order`, `fix_quality_backfill`, `fix_sleep_wake_date`, `fix_provenance_v1` |
| Sleep kinds | `main`, `nap`, `superseded` |

Exports. Both write a file to `cacheDir/share/` and share it through the FileProvider `${applicationId}.files`
(`app/src/main/res/xml/file_paths.xml`):

| Export | File | Source |
|---|---|---|
| "Share database" | `ringlab-<yyyyMMdd-HHmmss>.sqlite` | `shareDatabaseIntent` in `app/.../RingController.kt` |
| Raw session CSV | `ringlab-raw-<yyyyMMdd-HHmmss>.csv` | `shareRawCsvIntent` in `app/.../RingController.kt` |

### Sample metrics and their source command

Source: `core/.../Quality.kt`. The value in backticks after the colon is the literal `samples.source` string.

- `hr`: `15`
- `hr_live`: `1e|69`
- `stress`: `37|73`
- `hrv`: `39|73`
- `spo2_min`, `spo2_max`: `2a`
- `skin_temp_c`, `skin_temp_est_c`: `25|73`
- `steps`, `calories`, `distance_m`: `12|43`
- `active_min`, `movement`: `12`
- `spo2_spot`, `stress_spot`, `hrv_spot`, `skin_temp_spot_c`: `69`

### Provenance, grades, gates

| Item | Values | Source |
|---|---|---|
| Provenance keys | `app_computed`, `ring_reported_unverified`, `likely_substituted`, `vendor_synthetic`, `external_import`, `user_entered`, `no_data`, `ring_not_validated` | `core/.../science/Types.kt` |
| Grades | A, B, C, X | `core/.../science/Types.kt` |
| Gates | `raw_25hz`, `hrv_absolute_ms`, `trends_14_nights`, `unusual_night_flags`, `temperature_deviation`, `temperature_validated`, `steps_calibrated`, `sleep_regularity`, `social_jetlag` | `core/.../science/Gates.kt` |

### Gestures

- Action ids (`ActionIds` in `app/.../gesture/engine/Resolver.kt`): `media.next`, `media.previous`,
  `media.play_pause`, `camera.phone`, `camera.ringlab`, `feed.next`, `feed.previous`, `page.next`.
- Default binding: TAP -> `media.next`.
- Settings: SharedPreferences `gestures` (next table).

### Preferences, notifications, fonts

| Item | Fact | Source |
|---|---|---|
| SharedPreferences `ringlab_settings` | App settings: keep-connected (off by default), desired ring settings, fast link for a FULL sync (off by default) | `app/.../settings/AppSettings.kt` |
| SharedPreferences `gestures` | Gesture settings: key `v1`, JSON (`app/.../gesture/engine/GestureSettingsCodec.kt`) | `app/.../gesture/android/SharedPrefsGestureSettingsStore.kt` |
| SharedPreferences `ringlab` | The remembered-ring file (`RingRelease.PREFS`); keys include `never_connect_rings`, `pick_failed_hold` | `app/.../service/RingRelease.kt`, `app/.../service/RingChoice.kt` |
| SharedPreferences `ringlab_ui` | UI only: key `onboarding_done` | `app/.../screens/onboarding/OnboardingFlow.kt` |
| Notification channels `ring`, `reminders` | Ring connection, sync reminders | `app/.../service/Notifications.kt` |
| Notification channel `gestures` | Ring gestures | `app/.../gesture/android/AndroidGesturePlatform.kt` |
| Reminder | Daily 20:00 sync reminder | `app/.../service/ReminderReceiver.kt` |
| Fonts | Hanken Grotesk and IBM Plex Mono are downloadable fonts loaded through the Google Play services font provider; no font file ships in the app, and a device font shows while one loads or where the provider is missing | `app/.../design/Type.kt`, `app/src/main/res/values/font_certs.xml` |

## 6. Doc index

| File | Answers |
|---|---|
| `README.md` | What the app is, what it does with each number, how to install and build, where the safety check lives (human version) |
| `docs/development.md` | Build requirements, the two allow-list functions, module layout, test notes |
| `docs/images/home.png`, `trends.png`, `night.png`, `resting-heart-rate.png` | What the main screens look like (synthetic data) |
| `gradle/libs.versions.toml` (comments) | Why each dependency is held at its version (compileSdk 36 limits) |
| `.github/workflows/release.yml` (header comment) | How a release is built, signed and published |

Most design reasoning lives in KDoc headers of the source files, which cite external specs. Start with
the header comment of the file you change.

## 7. Glossary

| Term | Meaning |
|---|---|
| R09, R12, Ring 2 | Colmi ring models; "Ring 2" = hardware `RT12CR2_...` |
| DIS | Bluetooth Device Information Service (hardware `2a27`, firmware `2a26` strings) |
| V1 / 6E40 | The 16-byte command channel |
| V2 / DE5B / big data | The framed `bc ...` channel for bulk history |
| Push | A frame the ring sends unasked (`73 ..`, `02 02`, `78 ..`) |
| Allow-list | `isPermittedV1` / `isPermittedV2`: exact command shapes allowed out |
| Verified family | Rings with DIS hardware `RT09CR2*`; extra commands go only to them |
| Firmware 1.0 / RL1 | Custom R09 firmware marked `RL1.xx`; era V1 in `FirmwareRules.kt` |
| Era | OLD, V1, UNKNOWN: which firmware wrote a value at a given time |
| Provenance, grade | Where a value came from, and how far to trust it (A best, X likely fabricated) |
| Usual | The personal baseline (rolling median and robust SD) |
| Gate | A feature lock that opens only on stored evidence |
| Claims lint | Test-enforced list of words the app must never show |
| Trust mark | The UI fill mark next to a number showing its grade |
| Keep-connected | Foreground service that holds the ring link (`RingService`) |
| Release ring | Ends the connection and keeps the ring released so PC firmware tools can connect |
| Never-connect list | Per-install list of ring addresses the app never opens |
| QUICK / REGULAR / FULL | Sync depth modes |
| Golden fixtures | Synthetic sync captures checked against the Python decoders |
| Shots harness | Robolectric screenshot and text-dump tests, run only with `-Pringlab.shots=true` |
| spec 05, spec 08, docs/10, docs/13 | External app, science, design and wording specs cited in comments; not in this repo |
| WP1..WP5, R14, S0-S5, C1.., H1.. | Work-package, rule and screen ids from those external specs |

## 8. Known limits and open questions

- Big-data layouts for `bc 11/12/42/44/45/5a` are uncaptured (`core/.../Bulk.kt`).
- HRV, breathing rate and activation stay locked until the 25 Hz capture works
  (`app/.../screens/health/ActivationTab.kt`).
- Stock firmware substitutes values in several cases; `DataQuality` only flags the known patterns
  (`core/.../Quality.kt` reasons).
- Vendor apps (`com.qcwireless.qcwatch`, `com.qcwireless.qring`) can fight over the ring; detection is best effort
  without `QUERY_ALL_PACKAGES` (`app/src/main/AndroidManifest.xml`, `app/.../gesture/ui/GesturesScreen.kt`).
- AndroidX is held at versions that allow compileSdk 36 (`gradle/libs.versions.toml`).
- One app test fails on CRLF checkouts (section 3).
- Several tests and comments refer to files that are not in this repo (section 2 "Not in this repo", section 3 skip
  table).
- `Protocol.ringModelFromHardware` still maps `RT12*` to R12; the app label is corrected in
  `app/.../ble/RingNames.kt` only.

## 9. Changing things safely

Run `:core:test` and `:app:testDebugUnitTest` before and after any change. The rules for agents are in section 4.
Any allow-list change needs a careful human review.

Area-specific tests to run at least. Names are classes under the test root in the column heading, with their
subfolder where they have one. "no specific test" means the full `:core:test` run is enough.

| Area | Core tests (`core/src/test/.../`) | App tests (`app/src/test/.../`) |
|---|---|---|
| `Protocol.kt`, allow-list, builders | `ProtocolTest`, `RawProtocolTest`, `GoldenParityTest`, `PushTest` | `RingConnectionTest`, `SensorsTransportTest`, `Firmware10TransportTest` |
| Decoders (`History.kt`, `Bulk.kt`, `Pushes.kt`) | `HistoryTest`, `BulkTest`, `PushTest`, `GoldenParityTest` | `SyncTest` |
| `FirmwareRules.kt`, eras | `FirmwareRulesTest`, `science/night/NightTemperatureV1Test` | `Firmware10SyncTest`, `data/Firmware10StoreTest` |
| Sync, scheduler, service | no specific test | `SyncTest`, `SyncPlanTest`, `SyncStormTest`, `SchedulerTest`, `PushRoutingTest`, `ControllerWiringTest`, `StoreOffMainTest` |
| Connect paths, release, ring choice | no specific test | `ReleaseRingTest`, `ui/ReleaseWiringTest`, `RingChoiceTest`, `ui/RingChoiceWiringTest`, `ble/RingNamesTest` |
| Schema, stores | no specific test | `SchemaMigrationTest`, `ExtraStoreContractTest`, `data/ScienceStoreContractTest`, `data/ScienceMigrationTest`, `data/RunPruneTest` |
| Science (`core/.../science/`, `app/.../science/`) | `science/**` | `science/**`, `ui/ImportGuardTest` |
| Any user-facing text | no specific test | `ui/ClaimsLintScanTest`, `ui/StringsScienceTest`, the model test of that screen |
| Gestures | no specific test | `GestureEngineTest`, `RecognizerTest`, `ResolverTest`, `GestureChainModelTest`, `HidNameTest` |
| `RingController.kt` | no specific test | `ui/WiringGuardTest`, `ui/ControllerFixesGuardTest`, `ui/ReleaseWiringTest` |
| Design tokens, components | no specific test | `design/*Test` |
