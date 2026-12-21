package dev.ringlab.app.shots

import android.bluetooth.BluetoothManager
import android.os.Looper
import androidx.compose.ui.test.junit4.createEmptyComposeRule
import androidx.compose.ui.test.performClick
import dev.ringlab.app.FoundRing
import dev.ringlab.app.RingController
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.live.LivePhase
import dev.ringlab.app.live.LiveState
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.sensors.AccelPoint
import dev.ringlab.app.sensors.GraphPoint
import dev.ringlab.app.sensors.GraphSnapshot
import dev.ringlab.app.sensors.RawPhase
import dev.ringlab.app.sensors.RawState
import dev.ringlab.app.sync.SyncMode
import dev.ringlab.app.sync.stateKind
import dev.ringlab.core.BatteryInfo
import dev.ringlab.core.science.Metrics
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.FixMethodOrder
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.junit.runners.MethodSorters
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.sin

/**
 * The v0.8 screenshot and text-dump harness (docs/development.md). Not part of the normal suite: Gradle runs it
 * only with -Pringlab.shots=true. Each test method is one "world" (a fresh controller on a fresh app database with
 * SYNTHETIC data, see [SyntheticWorld]); the last one writes INDEX.md and WORDS.md from the records of all shots.
 *
 * Nothing here talks to a phone, a ring or Bluetooth: Robolectric runs the Android framework on the JVM, the
 * controller never gets a connection, and every "connected", "syncing" or error state is a plain UI flag set here.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [36], qualifiers = "w411dp-h900dp-notnight-420dpi")
@FixMethodOrder(MethodSorters.NAME_ASCENDING)
class ScreenShotsTest {
    @get:Rule
    val rule = createEmptyComposeRule()

    private lateinit var c: RingController
    private val camera by lazy { ShotCamera(rule) { c } }
    private val today: LocalDate get() = LocalDate.now()

    private fun world(prepare: (android.content.Context) -> Unit) {
        val app = RuntimeEnvironment.getApplication()
        prepare(app)
        c = Controllers.fresh(app)
        camera.settle()
    }

    private fun shell(id: String, screen: String, reached: String, state: String, dest: Dest, gate: ConnectionGate? = null, prepare: (ShotRun) -> Unit = {}) =
        camera.shoot(Shot(id, screen, reached, state, prepare = prepare) { ShellFrame(it, dest, gate) })

    private fun onboarding(id: String, reached: String, state: String, gate: ConnectionGate? = null, prepare: (ShotRun) -> Unit = {}) =
        camera.shoot(Shot(id, "First run (OnboardingFlow)", reached, state, prepare = prepare) { OnboardingFrame(it, gate) })

    /** Taps the first node showing [text]; it is scrolled into the window first (a tap outside the window is lost). */
    private fun click(text: String, substring: Boolean = false): (ShotRun) -> Unit = { run ->
        val node = run.rule.onAllNodes(androidx.compose.ui.test.hasText(text, substring = substring))[0]
        run.bringIntoView(node.fetchSemanticsNode())
        node.performClick()
        run.settle()
    }

    // ================================================================== world A: a fresh install, no ring

    @Test
    fun a_noRing() {
        world { }
        val noRing = "fresh install: no ring remembered, empty database"
        onboarding("onboarding-1-permission", "AppShell shows the first run when no ring is remembered; step 1", "$noRing; Bluetooth permission missing (gate card)", gateOf(ConnectionGate.Kind.PERMISSION))
        onboarding("onboarding-1-bluetooth-off", "first run, step 1", "$noRing; Bluetooth is off (gate card)", gateOf(ConnectionGate.Kind.BLUETOOTH_OFF))
        onboarding("onboarding-1-scan", "first run, step 1", "$noRing; permission granted, Bluetooth on, nothing scanned yet")
        addFoundRings()
        onboarding("onboarding-1-found", "first run, step 1 after a scan", "$noRing; two synthetic rings found by a scan (fake scan results, no Bluetooth)")
        c.ringStatus = "Scan failed (Android error 2). Wait half a minute and try again."
        onboarding("onboarding-1-error", "first run, step 1", "$noRing; error line: the scan failed (status text set by the test)")
        c.ringStatus = ""
        c.found.clear()
        onboarding("onboarding-3-legend", "first run, step 1 then 'Continue without a ring' (taps step 3)", "$noRing; step 3, the legend of the marks", prepare = click("Skip for now →"))

        shell("home-noring", "Home (Dest.Home)", "bottom tab Home", "$noRing; permission granted, Bluetooth on", Dest.Home)
        shell("home-noring-permission", "Home (Dest.Home)", "bottom tab Home", "$noRing; permission missing: the gate card", Dest.Home, gateOf(ConnectionGate.Kind.PERMISSION))
        shell("home-noring-bluetooth-off", "Home (Dest.Home)", "bottom tab Home", "$noRing; Bluetooth off: the gate card", Dest.Home, gateOf(ConnectionGate.Kind.BLUETOOTH_OFF))
        for (s in HealthSection.entries) {
            shell("health-${s.key}-noring", "Health, chip ${s.label} (Dest.Health(${s.name}))", "bottom tab Health, chip ${s.label}", "$noRing: empty data", Dest.Health(s))
        }
        shell("day-detail-noring", "Day detail (Dest.DayDetail)", "Home last-night card, or a Calendar day", "$noRing: today's night", Dest.DayDetail(today))
        shell("metric-rhr-noring", "Metric trend, resting heart rate (Dest.MetricTrend(rhr_night))", "Home resting-heart-rate card, or a Trends row", noRing, Dest.MetricTrend(Metrics.RHR))
        shell("limits-noring", "What the ring cannot do (Dest.Limits)", "Health → Activation / Trends links", noRing, Dest.Limits)
        shell("gestures-noring", "Gestures (Dest.Gestures)", "bottom tab Gestures", "$noRing; gestures off", Dest.Gestures)
        shell("live-noring", "Live (Dest.Live)", "bottom tab Live", noRing, Dest.Live)
        shell("live-noring-bluetooth-off", "Live (Dest.Live)", "bottom tab Live", "$noRing; Bluetooth off: the gate card", Dest.Live, gateOf(ConnectionGate.Kind.BLUETOOTH_OFF))
        shell("raw-signal-noring", "Raw signal (Dest.RawSignal)", "Live → raw signal card", noRing, Dest.RawSignal)
        shell("rings-noring", "Rings (Dest.Rings)", "bottom tab Rings (where the app opens without a ring)", noRing, Dest.Rings)
        shell("rings-noring-permission", "Rings (Dest.Rings)", "bottom tab Rings", "$noRing; permission missing: the gate card", Dest.Rings, gateOf(ConnectionGate.Kind.PERMISSION))
        shell("ring-detail-noring", "Ring details and log (Dest.RingDetail)", "Rings → Ring details and log", noRing, Dest.RingDetail)
        shell("pick-ring-noring", "Pick a ring (Dest.PickRing)", "Rings → Pick a ring", "$noRing; nothing scanned yet", Dest.PickRing)
        addFoundRings()
        shell("pick-ring-found", "Pick a ring (Dest.PickRing)", "Rings → Pick a ring, after a scan", "$noRing; two synthetic rings found (fake scan results)", Dest.PickRing)
        c.found.clear()
        shell("pick-ring-permission", "Pick a ring (Dest.PickRing)", "Rings → Pick a ring", "$noRing; permission missing: the gate card", Dest.PickRing, gateOf(ConnectionGate.Kind.PERMISSION))
        shell("settings-noring", "Settings (Dest.Settings)", "Rings → Settings", noRing, Dest.Settings)
        shell("data-noring", "Data and history (Dest.Data)", "Rings → Data and history", noRing, Dest.Data)
        shell("developer-noring", "Developer (Dest.Developer)", "Rings → Developer", noRing, Dest.Developer)
        shell("walk-noring", "Counted walks (Dest.CountedWalk)", "Rings → Counted walks", noRing, Dest.CountedWalk)
        shell("references-noring", "Reference readings (Dest.References)", "Rings → Reference readings", noRing, Dest.References)
        shell("profile-noring", "Profile and free days (Dest.Profile)", "Rings → Profile and free days", noRing, Dest.Profile)
        shell("reset-noring", "Reset your usual (Dest.ResetUsual)", "Rings → Reset your usual", noRing, Dest.ResetUsual)
        shell("legend", "How to read the marks (Dest.TrustLegend)", "Home or Rings → How to read the marks", "static legend (no data)", Dest.TrustLegend)
    }

    // ================================================================== world B: ring connected, synthetic history

    @Test
    fun b_ringWithData() {
        world { app ->
            SyntheticWorld.rememberRing(app)
            SyntheticWorld.onboardingDone(app)
            SyntheticWorld.seed(app)
        }
        connectedFlags()
        camera.settle()
        val data = "synthetic ring $NAME connected (UI flag), ${SyntheticWorld.DAYS} days of synthetic history"

        shell("home", "Home (Dest.Home)", "bottom tab Home (where the app opens with a ring)", data, Dest.Home)
        shell("home-expanded", "Home (Dest.Home)", "bottom tab Home, tap 'Show' on Today's readings", "$data; Today's readings opened", Dest.Home, prepare = click("Show"))
        c.syncing = true
        c.homeNote = "Sync: today: totals"
        shell("home-syncing", "Home (Dest.Home)", "bottom tab Home", "$data; a sync running (flag and progress line set by the test)", Dest.Home)
        c.syncing = false
        c.homeNote = "Sync failed: the ring did not answer in time."
        shell("home-sync-error", "Home (Dest.Home)", "bottom tab Home", "$data; error line: the last sync failed (text set by the test)", Dest.Home)
        c.homeNote = ""

        onboarding("onboarding-2-first-sync", "first run, step 2 (shown once a ring is connected)", "$data; the first-sync day list")
        c.syncing = true
        c.homeNote = "Sync: today: totals"
        onboarding("onboarding-2-syncing", "first run, step 2", "$data; the first sync running (flag and progress line set by the test)")
        c.syncing = false
        c.homeNote = ""

        for (s in HealthSection.entries) {
            shell("health-${s.key}", "Health, chip ${s.label} (Dest.Health(${s.name}))", "bottom tab Health, chip ${s.label}", data, Dest.Health(s))
        }
        c.healthNote = "Tag saved: late meal on $today."
        shell("health-tags-note", "Health, chip Tags (Dest.Health(TAGS))", "bottom tab Health, chip Tags, after saving a tag", "$data; the result line of an owner action", Dest.Health(HealthSection.TAGS))
        c.healthNote = ""

        shell("day-detail-lastnight", "Day detail (Dest.DayDetail(today))", "Home last-night card", "$data; last night: above the usual, tagged late meal and alcohol", Dest.DayDetail(today))
        shell("day-detail-usual", "Day detail (Dest.DayDetail(today-2))", "Health → Calendar, a day", "$data; a night within the usual (2 days back, tagged hard training)", Dest.DayDetail(today.minusDays(2)))
        shell("day-detail-partial", "Day detail (Dest.DayDetail(today-${SyntheticWorld.PARTIAL_NIGHT}))", "Health → Calendar, a day", "$data; a partial night (ring off at 02:00)", Dest.DayDetail(today.minusDays(SyntheticWorld.PARTIAL_NIGHT.toLong())))
        shell("day-detail-gap", "Day detail (Dest.DayDetail(today-9))", "Health → Calendar, a gap day", "$data; a gap night (ring not worn)", Dest.DayDetail(today.minusDays(9)))
        for ((key, metric) in TREND_METRICS) {
            shell("metric-$key", "Metric trend (Dest.MetricTrend($metric))", "Health → Trends row (rhr and steps also from the Home cards)", data, Dest.MetricTrend(metric))
        }
        // v0.10: the longer ranges, where a gap column is narrower than one glyph.
        shell("metric-rhr-3m", "Metric trend (Dest.MetricTrend(${Metrics.RHR}))", "Health → Trends → resting heart rate, tap '3 months'", "$data; the 3-month range (91 columns, narrow gap columns)", Dest.MetricTrend(Metrics.RHR), prepare = click("3 months"))
        shell("metric-rhr-1y", "Metric trend (Dest.MetricTrend(${Metrics.RHR}))", "Health → Trends → resting heart rate, tap '1 year'", "$data; the 1-year range (365 columns, gap columns under 1 dp)", Dest.MetricTrend(Metrics.RHR), prepare = click("1 year"))
        shell("limits", "What the ring cannot do (Dest.Limits)", "Health → Activation / Trends links", data, Dest.Limits)

        shell("gestures", "Gestures (Dest.Gestures)", "bottom tab Gestures", "$data; gestures off; three synthetic gesture events stored", Dest.Gestures)
        c.serviceNote = "The background connection could not start: notifications are blocked."
        shell("gestures-note", "Gestures (Dest.Gestures)", "bottom tab Gestures", "$data; error line: the service note (text set by the test)", Dest.Gestures)
        c.serviceNote = ""

        shell("live", "Live (Dest.Live)", "bottom tab Live", "$data; live heart rate not started", Dest.Live)
        shell("live-measuring", "Live (Dest.Live)", "bottom tab Live", "$data; live heart rate measuring: 20 synthetic readings fed into the screen's state", Dest.Live, prepare = ::feedLive)
        setLive(LiveState(phase = LivePhase.PAUSED, method = "1e", reason = dev.ringlab.app.live.LiveSession.PAUSED_TEXT))
        shell("live-paused", "Live (Dest.Live)", "bottom tab Live", "$data; live heart rate paused by itself after 10 minutes (state set by the test)", Dest.Live)
        setLive(LiveState())
        shell("raw-signal", "Raw signal (Dest.RawSignal)", "Live → raw signal card", "$data; stream off", Dest.RawSignal)
        shell("raw-signal-expanded", "Raw signal (Dest.RawSignal)", "Live → raw signal card, tap 'Vendor values (debug)'", "$data; the vendor's on-demand readings opened", Dest.RawSignal, prepare = click("Vendor values (debug)"))
        setRaw(syntheticRaw())
        shell("raw-signal-streaming", "Raw signal (Dest.RawSignal)", "Live → raw signal card → Start", "$data; a raw stream running: synthetic accelerometer / PPG / SpO2 graphs fed into the screen's state", Dest.RawSignal)
        shell("live-raw-streaming", "Live (Dest.Live)", "bottom tab Live", "$data; a raw stream running (synthetic graphs), shown in the raw summary card", Dest.Live)
        setRaw(RawState())
        c.sensorsStatus = "The ring is busy (Sync: today: totals). Try again when it is done."
        shell("raw-signal-error", "Raw signal (Dest.RawSignal)", "Live → raw signal card → Start while busy", "$data; error line (text as the controller words it)", Dest.RawSignal)
        c.sensorsStatus = ""

        shell("rings", "Rings (Dest.Rings)", "bottom tab Rings", "$data; a second stored ring without data", Dest.Rings)
        c.ringStatus = "Sync was cut short."
        shell("rings-error", "Rings (Dest.Rings)", "bottom tab Rings", "$data; error line: the last sync was cut short (text as the controller words it)", Dest.Rings)
        c.ringStatus = ""
        shell("ring-detail", "Ring details and log (Dest.RingDetail)", "Rings → ring card", "$data; synthetic sync report, settings text and log lines", Dest.RingDetail)
        c.pendingPlan = listOf("Heart rate every 5 min" to byteArrayOf(0x16, 0x02, 0x01, 0x05), "HRV on" to byteArrayOf(0x38, 0x02, 0x01))
        c.pendingPlanNote = ""
        shell("ring-detail-plan", "Ring details and log (Dest.RingDetail)", "Rings → ring card → Switch on all measurements", "$data; the plan of packets waiting for a yes (synthetic plan set by the test; nothing is sent)", Dest.RingDetail)
        c.pendingPlan = null
        shell("settings", "Settings (Dest.Settings)", "Rings → Settings", data, Dest.Settings)
        shell("data", "Data and history (Dest.Data)", "Rings → Data and history", data, Dest.Data)
        shell("data-expanded", "Data and history (Dest.Data)", "Rings → Data and history, tap 'Vendor values (debug)'", "$data; vendor section opened", Dest.Data, prepare = click("Vendor values (debug)"))
        shell("developer", "Developer (Dest.Developer)", "Rings → Developer", data, Dest.Developer)
        shell("walk", "Counted walks (Dest.CountedWalk)", "Rings → Counted walks, or Home 'Do the counted walks'", "$data; one counted walk stored", Dest.CountedWalk)
        shell("references", "Reference readings (Dest.References)", "Rings → Reference readings", "$data; two synthetic chest-strap entries", Dest.References)
        shell("profile", "Profile and free days (Dest.Profile)", "Rings → Profile and free days", "$data; synthetic profile", Dest.Profile)
        shell("reset", "Reset your usual (Dest.ResetUsual)", "Rings → Reset your usual", data, Dest.ResetUsual)
        shell("reset-confirm", "Reset your usual (Dest.ResetUsual)", "Rings → Reset your usual → the reset button", "$data; the confirm dialog (not confirmed)", Dest.ResetUsual, prepare = clickButton())
        // Last in this world: opening the value field of a tag writes nothing, but keep it after every other shot.
        shell("day-detail-tag-editor", "Day detail (Dest.DayDetail(today-2))", "Health → Calendar, a day → tap the alcohol chip", "$data; the value field of a tag open (nothing saved)", Dest.DayDetail(today.minusDays(2)), prepare = click("lcohol", substring = true))
    }

    // ================================================================== world C: ring known, not connected, not synced today

    @Test
    fun c_ringDisconnected() {
        world { app ->
            SyntheticWorld.rememberRing(app)
            SyntheticWorld.onboardingDone(app)
            SyntheticWorld.seed(app)
        }
        // The last sync 30 hours ago: nothing synced today.
        val old = UtcTime.format(LocalDateTime.ofInstant(Instant.now().minusSeconds(30 * 3600), ZoneOffset.UTC))
        val id = c.store.devices().first { it.address == SyntheticWorld.ADDRESS }.id
        c.store.setSyncState(id, SyncMode.REGULAR.stateKind(), old, null)
        c.store.setSyncState(id, SyncMode.FULL.stateKind(), old, null)
        c.refreshHome()
        camera.settle()
        val data = "synthetic ring $NAME remembered but not connected, history as in world B, last sync 30 h ago"
        c.homeStage = "Could not find $NAME."
        c.findHint = true
        shell("home-disconnected", "Home (Dest.Home)", "bottom tab Home", "$data; the reconnect gave up (stage line and find hint set by the test)", Dest.Home)
        shell("live-disconnected", "Live (Dest.Live)", "bottom tab Live", "$data; not connected", Dest.Live)
        shell("rings-disconnected", "Rings (Dest.Rings)", "bottom tab Rings", "$data; not connected", Dest.Rings)
        c.homeStage = "Looking for $NAME…"
        c.findHint = false
        c.connecting = true
        shell("home-connecting", "Home (Dest.Home)", "bottom tab Home", "$data; the reconnect is running (connecting flag and stage line set by the test)", Dest.Home)
        c.connecting = false
        c.homeStage = ""
        shell("home-bluetooth-off", "Home (Dest.Home)", "bottom tab Home", "$data; Bluetooth off: the gate card", Dest.Home, gateOf(ConnectionGate.Kind.BLUETOOTH_OFF))
    }

    // ================================================================== world D: ring connected, nothing stored yet

    @Test
    fun d_ringNoData() {
        world { app ->
            SyntheticWorld.rememberRing(app)
            SyntheticWorld.onboardingDone(app)
            SyntheticWorld.seedDeviceOnly(app)
        }
        connectedFlags(log = false)
        camera.settle()
        val empty = "synthetic ring $NAME connected (UI flag), its device row stored, no data synced yet"
        shell("home-nodata", "Home (Dest.Home)", "bottom tab Home", empty, Dest.Home)
        for (s in HealthSection.entries) {
            shell("health-${s.key}-nodata", "Health, chip ${s.label} (Dest.Health(${s.name}))", "bottom tab Health, chip ${s.label}", empty, Dest.Health(s))
        }
        shell("day-detail-nodata", "Day detail (Dest.DayDetail(today))", "Home last-night card", empty, Dest.DayDetail(today))
        shell("metric-rhr-nodata", "Metric trend (Dest.MetricTrend(rhr_night))", "Home resting-heart-rate card", empty, Dest.MetricTrend(Metrics.RHR))
        shell("live-nodata", "Live (Dest.Live)", "bottom tab Live", empty, Dest.Live)
        shell("rings-nodata", "Rings (Dest.Rings)", "bottom tab Rings", empty, Dest.Rings)
        shell("data-nodata", "Data and history (Dest.Data)", "Rings → Data and history", empty, Dest.Data)
        shell("walk-nodata", "Counted walks (Dest.CountedWalk)", "Rings → Counted walks", empty, Dest.CountedWalk)
    }

    // ================================================================== world E: two nights above the usual

    @Test
    fun e_ringUnusual() {
        world { app ->
            SyntheticWorld.rememberRing(app)
            SyntheticWorld.onboardingDone(app)
            SyntheticWorld.seed(app, highNights = SyntheticWorld.HIGH_RUN, highShift = 9.0, shiftMorning = true)
        }
        connectedFlags(log = false)
        camera.settle()
        val data = "synthetic ring $NAME connected (UI flag), history as in world B but last night and the night before " +
            "about 9 bpm above the usual (the engine colours them)"
        shell("home-unusual", "Home (Dest.Home)", "bottom tab Home", "$data; the unusual-for-you card", Dest.Home)
        shell("day-detail-red", "Day detail (Dest.DayDetail(today))", "Home unusual card, or a red Calendar day", "$data; the second high night in a row", Dest.DayDetail(today))
        shell("day-detail-yellow", "Day detail (Dest.DayDetail(today-1))", "a yellow Calendar day", "$data; the first high night", Dest.DayDetail(today.minusDays(1)))
        shell("health-calendar-unusual", "Health, chip Calendar (Dest.Health(CALENDAR))", "bottom tab Health, chip Calendar", "$data; coloured days", Dest.Health(HealthSection.CALENDAR))
    }

    // ================================================================== world F: ring released (v0.12)

    @Test
    fun f_ringReleased() {
        world { app ->
            SyntheticWorld.rememberRing(app)
            SyntheticWorld.onboardingDone(app)
            SyntheticWorld.seed(app)
            SyntheticWorld.releaseRing(app)
        }
        val data = "synthetic ring $NAME remembered and released (\"Release ring\": the stored flag, read by the controller at " +
            "start), history as in world B, not connected"
        shell("home-released", "Home (Dest.Home)", "bottom tab Home, after Release ring", "$data; the released card and the greyed sync button", Dest.Home)
        shell("home-released-why", "Home (Dest.Home)", "bottom tab Home, tap 'What it does not do'", "$data; what releasing cannot do, opened", Dest.Home, prepare = click(dev.ringlab.app.service.ReleaseTexts.LIMITS_LABEL))
        shell("ring-detail-released", "Ring details and log (Dest.RingDetail)", "Rings → ring card, after Release ring", "$data; actions off with the reason, Connect", Dest.RingDetail)
        shell("rings-released", "Rings (Dest.Rings)", "bottom tab Rings, after Release ring", "$data; the hero with the pause mark and Connect", Dest.Rings)
        shell("live-released", "Live (Dest.Live)", "bottom tab Live, after Release ring", "$data; live off with the reason", Dest.Live)
        shell("raw-signal-released", "Raw signal (Dest.RawSignal)", "Live → raw signal card, after Release ring", "$data; the spot checks off with the reason", Dest.RawSignal)
    }

    // ================================================================== world G: a failed pick, a ring not used on this phone (v0.13)

    @Test
    fun g_ringChoices() {
        world { app ->
            SyntheticWorld.onboardingDone(app)
            SyntheticWorld.seed(app)
            // The prefs file written the way an install can be seeded (adb run-as, app stopped): raw XML, read by
            // Android's own SharedPreferences when the controller starts. Nothing opened "ringlab" before this.
            SyntheticWorld.seedRingChoicesXml(app)
        }
        // The seeding format is honoured by Android's real prefs reader (Robolectric): the list and the hold.
        check(c.isNeverHere(SyntheticWorld.OTHER_ADDRESS)) { "the seeded never_connect_rings set was not read" }
        check(c.pickHeld) { "the seeded pick_failed_hold was not read" }
        check(c.lastRing?.address == SyntheticWorld.ADDRESS)
        val far = "R09_FAR"
        val farAddress = "AA:BB:CC:DD:E0:03"
        val failed = dev.ringlab.app.service.ChoiceTexts.couldNotConnect(far, farAddress, "Could not connect to $farAddress (Android GATT status 147).")
        c.homeStage = failed
        c.ringStatus = failed
        val data = "synthetic ring $NAME remembered, history as in world B, not connected; a pick of the made-up ring $far " +
            "failed (status lines set by the test, the stored hold seeded); ${SyntheticWorld.OTHER_NAME} on this phone's never list (seeded prefs XML)"
        shell("home-pick-failed", "Home (Dest.Home)", "bottom tab Home, after a failed pick", "$data; the failure, the remembered ring's line, Connect and Pick a ring", Dest.Home)
        shell("rings-pick-failed", "Rings (Dest.Rings)", "bottom tab Rings, after a failed pick", "$data; the failure above the hero, Connect", Dest.Rings)
        addFoundRings()
        shell("pick-ring-pick-failed", "Pick a ring (Dest.PickRing)", "Rings → Pick a ring, a pick failed", "$data; two synthetic rings found, ${SyntheticWorld.OTHER_NAME} greyed", Dest.PickRing)
        c.ringStatus = ""
        shell("pick-ring-never-confirm", "Pick a ring (Dest.PickRing)", "Pick a ring → 'Never use on this phone' under $NAME", "$data; the confirm (nothing saved)", Dest.PickRing, prepare = click(dev.ringlab.app.service.ChoiceTexts.NEVER_USE))
        shell("settings-never", "Settings (Dest.Settings)", "Rings → Settings", "$data; the list of rings not used on this phone", Dest.Settings)
        shell("settings-never-allow", "Settings (Dest.Settings)", "Rings → Settings → 'Allow again'", "$data; the confirm (nothing saved)", Dest.Settings, prepare = click(dev.ringlab.app.service.ChoiceTexts.ALLOW_AGAIN))
        c.found.clear()
    }

    // ================================================================== reports

    @Test
    fun z_reports() {
        ShotReports.write()
    }

    // ================================================================== helpers

    private fun connectedFlags(log: Boolean = true) {
        c.connected = true
        c.ringName = NAME
        c.ringAddress = SyntheticWorld.ADDRESS
        c.ringModel = "R09"
        c.hardware = SyntheticWorld.HARDWARE
        c.firmware = SyntheticWorld.FIRMWARE
        c.battery = BatteryInfo(72, false)
        if (!log) return
        c.settingsText = "Heart rate: on, every 5 min\nSpO2: off\nStress: on\nHRV: on\nTemperature: on\n(synthetic text)"
        c.syncText = listOf(
            "Sync of $NAME", "Address:  ${SyntheticWorld.ADDRESS}", "Model:    R09", "Hardware: ${SyntheticWorld.HARDWARE}",
            "Firmware: ${SyntheticWorld.FIRMWARE}", "Mode:     regular", "Day 0 = $today, 2 days back.", "Set-time was answered.",
            "Big data: on", "ASK = requests sent, ANS = answered, CHG = changed",
            "DATA      ASK  ANS  SMPL  NEW  CHG  SAME  WARN", "hr          3    3   864   96    0   768     0",
            "steps       3    3    45   12    0    33     0", "(synthetic report)",
        ).joinToString("\n")
        for (line in listOf(
            "10:02:11.204 -- sync REGULAR (manual)", "10:02:11.310 >> 01 set time", "10:02:11.402 << 01 ok",
            "10:02:14.880 -- sync finished: 921 samples", "10:05:40.017 -- live heart rate started (1e)",
            "10:15:40.020 -- live heart rate paused after 10 min",
        )) c.log.add("$line (synthetic)")
    }

    private fun addFoundRings() {
        val adapter = RuntimeEnvironment.getApplication().getSystemService(BluetoothManager::class.java).adapter
        for ((address, name, rssi, model) in listOf(
            Quad(SyntheticWorld.ADDRESS, NAME, -58, "R09"),
            Quad(SyntheticWorld.OTHER_ADDRESS, SyntheticWorld.OTHER_NAME, -71, "R12"),
        )) {
            c.found[address] = FoundRing(address, name, rssi, model, adapter.getRemoteDevice(address))
        }
    }

    private data class Quad(val a: String, val b: String, val c: Int, val d: String)

    /** The reset button of the Reset screen (its label is ProfileModel.RESET_BUTTON). */
    private fun clickButton(): (ShotRun) -> Unit = click(dev.ringlab.app.ui.calibration.ProfileModel.RESET_BUTTON)

    @Suppress("UNCHECKED_CAST")
    private fun <T> flowOf(session: Any): MutableStateFlow<T> {
        val f = session.javaClass.getDeclaredField("mutableState")
        f.isAccessible = true
        return f.get(session) as MutableStateFlow<T>
    }

    private fun setLive(s: LiveState) {
        flowOf<LiveState>(c.live).value = s
    }

    private fun setRaw(s: RawState) {
        flowOf<RawState>(c.raw).value = s
    }

    /** 20 synthetic live readings, one a second, as the live session would report them. */
    private fun feedLive(run: ShotRun) {
        val bpm = listOf(64, 65, 65, 66, 67, 66, 65, 64, 64, 63, 63, 64, 65, 66, 66, 67, 68, 67, 66, 65)
        for ((i, v) in bpm.withIndex()) {
            setLive(LiveState(phase = LivePhase.MEASURING, bpm = v, method = "1e", secondsSinceReading = 0, readings = i + 1))
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            run.rule.mainClock.advanceTimeBy(1_000)
            run.rule.waitForIdle()
        }
        run.settle()
    }

    private fun syntheticRaw(): RawState {
        val accel = (0 until 120).map { i -> AccelPoint(i * 200L, 0.1 * sin(i / 5.0), 0.05 * sin(i / 7.0), 0.98 + 0.02 * sin(i / 3.0)) }
        val ppg = (0 until 300).map { i -> GraphPoint(i * 80L, 12_000 + 900 * sin(2 * PI * i / 12.0) + 200 * sin(i / 40.0)) }
        val spo2 = (0 until 300).map { i -> GraphPoint(i * 80L, 8_000 + 400 * sin(2 * PI * i / 12.0 + 0.7)) }
        return RawState(
            phase = RawPhase.STREAMING, elapsedS = 24, packets = 600, counts = mapOf("accel" to 120, "ppg" to 300, "spo2" to 180),
            rawRate = 5.0, rows = 600, graphs = GraphSnapshot(accel = accel, ppg = ppg, spo2 = spo2),
        )
    }

    companion object {
        const val NAME = SyntheticWorld.NAME

        /** The trend metrics drawn as Dest.MetricTrend (the rows of the Trends chip and the Home cards). */
        val TREND_METRICS = listOf(
            "rhr" to Metrics.RHR, "temp" to Metrics.TEMP, "steps" to Metrics.STEPS, "energy" to Metrics.ENERGY,
            "asleep" to Metrics.SLEEP_ASLEEP, "inbed" to Metrics.SLEEP_TIB, "midsleep" to Metrics.SLEEP_MID,
        )
    }
}
