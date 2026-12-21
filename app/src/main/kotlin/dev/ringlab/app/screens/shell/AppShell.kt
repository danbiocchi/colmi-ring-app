package dev.ringlab.app.screens.shell

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.displayCutout
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.union
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.foundation.layout.systemGestures
import androidx.compose.foundation.layout.ime
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutLinearInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import android.view.HapticFeedbackConstants
import kotlinx.coroutines.launch
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.core.content.ContextCompat
import androidx.compose.ui.unit.dp
import dev.ringlab.app.RingController
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.components.RlBottomBar
import dev.ringlab.app.design.components.RlDockFrame
import dev.ringlab.app.nav.ConnectionGate
import dev.ringlab.app.nav.Dest
import dev.ringlab.app.nav.HealthSection
import dev.ringlab.app.nav.Nav
import dev.ringlab.app.screens.calibration.CountedWalkScreen
import dev.ringlab.app.screens.calibration.ProfileScreen
import dev.ringlab.app.screens.calibration.ReferencesScreen
import dev.ringlab.app.screens.calibration.ResetUsualScreen
import dev.ringlab.app.screens.gestures.GesturesTabScreen
import dev.ringlab.app.screens.health.DayDetailScreen
import dev.ringlab.app.screens.health.HealthScreen
import dev.ringlab.app.screens.health.LimitsScreen
import dev.ringlab.app.screens.health.MetricTrendScreen
import dev.ringlab.app.screens.home.HomeScreen
import dev.ringlab.app.screens.live.LiveScreen
import dev.ringlab.app.screens.live.RawSignalScreen
import dev.ringlab.app.screens.onboarding.OnboardingFlow
import dev.ringlab.app.screens.onboarding.OnboardingPrefs
import dev.ringlab.app.screens.onboarding.TrustLegendScreen
import dev.ringlab.app.screens.rings.DataScreen
import dev.ringlab.app.screens.rings.DeveloperScreen
import dev.ringlab.app.screens.rings.PickRingScreen
import dev.ringlab.app.screens.rings.RingDetailScreen
import dev.ringlab.app.screens.rings.RingsScreen
import dev.ringlab.app.screens.rings.SettingsScreen

private fun neededPermissions(): Array<String> =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT)
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }

private fun hasPermissions(context: Context): Boolean = neededPermissions().all {
    ContextCompat.checkSelfPermission(context, it) == PackageManager.PERMISSION_GRANTED
}

/**
 * The app shell: the saveable back stack of [Dest] routes, the five-tab bottom bar,
 * the system back gesture, the first run, the permission and Bluetooth gate, and every behaviour the 0.6 `App()` had
 * (auto-connect on start, the jump to Home after a connection, status lines cleared on the way out, the raw stream
 * stopped when its screen is left, the screen kept on while something runs). The decisions are in [BackStack] and
 * [ShellRules]; this file only applies them.
 */
@Composable
fun AppShell(c: RingController) {
    val context = LocalContext.current
    var granted by remember { mutableStateOf(hasPermissions(context)) }
    var bluetoothOn by remember { mutableStateOf(c.bluetoothOn()) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        granted = hasPermissions(context)
    }
    val liveState by c.live.state.collectAsState()
    val rawState by c.raw.state.collectAsState()
    val measureState by c.measure.state.collectAsState()

    // Decided once and kept until the flow says it is done: connecting in its first step sets the remembered ring,
    // which must not end the flow before the first sync and the legend.
    var onboarding by rememberSaveable {
        val ringKnown = c.lastRing != null
        // An install that already has a ring never sees the first run, also not after it later forgets the ring.
        if (ringKnown && !OnboardingPrefs.done(context)) OnboardingPrefs.setDone(context)
        mutableStateOf(ShellRules.showOnboarding(ringKnown, OnboardingPrefs.done(context)))
    }

    var saved by rememberSaveable { mutableStateOf(BackStack.encode(BackStack.start(c.lastRing != null))) }
    val stack = BackStack.decode(saved, BackStack.start(c.lastRing != null))
    val top = stack.last()
    val holder = rememberSaveableStateHolder()
    // The Health chip that was last shown: the tab comes back on it.
    var lastHealth by rememberSaveable { mutableStateOf(HealthSection.CALENDAR.name) }
    val healthSection = HealthSection.entries.firstOrNull { it.name == lastHealth } ?: HealthSection.CALENDAR
    // What went wrong when a button of the permission / Bluetooth card was pressed; shown in the card.
    var gateNote by remember { mutableStateOf("") }

    /** Change the stack. A status line belongs to the screen that produced it: it is cleared on the way out. */
    fun show(next: List<Dest>) {
        if (next.isEmpty()) return
        for (effect in ShellRules.effects(top, next.last())) {
            when (effect) {
                ShellEffect.CLEAR_HOME_NOTE -> c.homeNote = ""
                ShellEffect.CLEAR_RING_STATUS -> c.ringStatus = ""
                ShellEffect.CLEAR_DATA_STATUS -> c.dataStatus = ""
                // Leaving the raw signal screen stops the raw stream and a measurement (off / stop packet sent).
                ShellEffect.LEAVE_RAW_SIGNAL -> c.leaveSensors()
                ShellEffect.REFRESH_HOME -> c.refreshHome()
            }
        }
        if (ShellRules.clearsHealthNote(top, next.last())) c.healthNote = ""
        lastHealth = BackStack.healthSection(next.last(), healthSection).name
        // A pushed screen that left the stack starts fresh the next time; the five tab roots keep their state.
        val kept = next.map { BackStack.stateKey(it) }.toSet()
        for (gone in stack) {
            val key = BackStack.stateKey(gone)
            if (!gone.isRoot && key !in kept) holder.removeState(key)
        }
        saved = BackStack.encode(next)
    }

    val nav = remember {
        object : Nav {
            var onGo: (Dest) -> Unit = {}
            var onBack: () -> Unit = {}
            override fun go(dest: Dest) = onGo(dest)
            override fun back() = onBack()
        }
    }
    nav.onGo = { dest -> show(BackStack.go(stack, dest)) }
    nav.onBack = { BackStack.back(stack)?.let { show(it) } }

    // Coming back to the app: the permission or Bluetooth may have been changed in the phone's settings.
    LaunchedEffect(c.appStarts) {
        granted = hasPermissions(context)
        bluetoothOn = c.bluetoothOn()
    }
    // Every time the app comes to the screen (permissions granted, Bluetooth on): connect to the
    // remembered ring by itself, unless it is connected or the user disconnected on purpose.
    LaunchedEffect(granted, bluetoothOn, c.appStarts) {
        if (granted && bluetoothOn && c.lastRing != null) c.autoConnect()
    }
    // A ring was just connected from the pick-a-ring screen: show Home. Not during the first run (it goes on to the
    // first sync), and not again after a rotation.
    var seenHomeRequests by rememberSaveable { mutableIntStateOf(c.homeRequests) }
    LaunchedEffect(c.homeRequests) {
        if (ShellRules.homeRequested(c.homeRequests, seenHomeRequests) && !onboarding) show(BackStack.go(stack, Dest.Home))
        seenHomeRequests = c.homeRequests
    }

    // Keep the screen on while a sync, live heart rate, the raw stream or a measurement runs
    // (all of them only run while the app is on screen). Also during the first run.
    val view = LocalView.current
    val keepOn = ShellRules.keepScreenOn(c.syncing, liveState.running, rawState.running, measureState.running != null)
    DisposableEffect(keepOn) {
        view.keepScreenOn = keepOn
        onDispose { view.keepScreenOn = false }
    }

    val gate: ConnectionGate? = ShellRules.gateKind(granted, bluetoothOn, c.connected, c.connecting)?.let { kind ->
        ConnectionGate(
            kind = kind,
            onGrant = { launcher.launch(neededPermissions()) },
            onBluetoothSettings = {
                try {
                    context.startActivity(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
                    gateNote = ""
                } catch (e: Exception) {
                    gateNote = ShellRules.BLUETOOTH_SETTINGS_FAILED
                }
            },
            onCheckAgain = {
                gateNote = ""
                bluetoothOn = c.bluetoothOn()
            },
            note = gateNote,
        )
    }
    val onBluetoothOff = { bluetoothOn = false }

    if (onboarding) {
        Box(Modifier.fillMaxSize().background(Rl.colors.bg).safeDrawingPadding()) {
            OnboardingFlow(c, gate, onDone = {
                // The first step shows the ring status (connect errors); it does not follow the user out.
                c.ringStatus = ""
                onboarding = false
                saved = BackStack.encode(listOf(Dest.Home))
                c.refreshHome()
            })
        }
        return
    }

    BackHandler(enabled = BackStack.handlesBack(stack)) { nav.back() }

    // v0.10: the floating dock. The screen fills the window and scrolls under the dock; the dock floats above the
    // gesture bar on the five tab roots only (the artboards with a back arrow have none). A pushed screen keeps the
    // lower system inset as plain background.
    val bar = ShellRules.showsBottomBar(top)
    val bottomInsets = WindowInsets.systemBars.union(WindowInsets.displayCutout).only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal)

    // v0.13: swipe between tabs (TabSwipe.kt). The direction is the finger's travel; since v0.14.2 left = forward (next
    // tab), right = back (previous tab, or one level back on a deeper screen). The screen follows the finger, the new one
    // slides in behind it, and the dock follows. Reduce motion: instant. The dock taps and the back gesture are as before.
    val swipe = remember { Animatable(0f) }
    var swipeBusy by remember { mutableStateOf(false) }
    var swipeWidth by remember { mutableIntStateOf(0) }
    val scope = rememberCoroutineScope()
    val density = LocalDensity.current
    val layoutDirection = LocalLayoutDirection.current
    val edges = WindowInsets.systemGestures
    val edgeLeft by rememberUpdatedState(edges.getLeft(density, layoutDirection).toFloat())
    val edgeRight by rememberUpdatedState(edges.getRight(density, layoutDirection).toFloat())
    // No swipes while the keyboard is up: a sideways drag while typing must not leave the screen (a pushed
    // screen that leaves the stack loses what was typed into it).
    val imeUp by rememberUpdatedState(WindowInsets.ime.getBottom(density) > 0)
    val decideSwipe by rememberUpdatedState { dir: SwipeDir -> TabSwipe.decide(stack, dir, healthSection) }
    val applySwipe by rememberUpdatedState { next: List<Dest> -> show(next) }
    val shuntPx = with(density) { SwipeRules.SHUNT_DP.dp.toPx() }
    fun swipeEnd(dx: Float, vx: Float) {
        val width = swipeWidth.toFloat()
        val dir = SwipeRules.commit(dx / density.density, vx / density.density, width / density.density)
        val action = dir?.let { decideSwipe(it) }
        // The stack the decision was made on. A dock tap or the jump to Home after a connect during the
        // slide wins: the swipe's stack is then not applied over it.
        val decidedOn = saved
        swipeBusy = true
        scope.launch {
            try {
                if (dir == null || action == null) {
                    swipe.animateTo(0f, spring(stiffness = Spring.StiffnessMediumLow))
                    return@launch
                }
                if (action is SwipeAction.Shunt && action.tick) view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                when (TabSwipe.motion(action, animationsOff())) {
                    SwipeMotion.SLIDE -> {
                        swipe.animateTo(dir.sign * width, tween(140, easing = FastOutLinearInEasing))
                        if (!TabSwipe.stillCurrent(decidedOn, saved)) {
                            swipe.snapTo(0f) // something else navigated meanwhile: show it, as it is
                            return@launch
                        }
                        applySwipe((action as SwipeAction.Go).next)
                        swipe.snapTo(-dir.sign * width)
                        swipe.animateTo(0f, tween(240, easing = LinearOutSlowInEasing))
                    }
                    SwipeMotion.SWITCH -> {
                        if (TabSwipe.stillCurrent(decidedOn, saved)) applySwipe((action as SwipeAction.Go).next)
                        swipe.snapTo(0f)
                    }
                    SwipeMotion.SHUNT -> {
                        swipe.animateTo(dir.sign * shuntPx, tween(70))
                        swipe.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = Spring.StiffnessMedium))
                    }
                    SwipeMotion.STILL -> swipe.snapTo(0f)
                }
            } finally {
                swipeBusy = false
            }
        }
    }
    RlDockFrame(
        docked = bar,
        dock = { if (bar) RlBottomBar(selected = top.tab, onSelect = { tab -> show(BackStack.selectTab(stack, tab, healthSection)) }) },
        modifier = Modifier.background(Rl.colors.bg),
        dockInsets = bottomInsets,
    ) {
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { swipeWidth = it.width }
                .tabSwipe(
                    enabled = { !swipeBusy && swipeWidth > 0 && !imeUp },
                    edgeLeft = { edgeLeft },
                    edgeRight = { edgeRight },
                    onDrag = { dx ->
                        val follows = !animationsOff() && SwipeDir.of(dx)?.let { decideSwipe(it) } is SwipeAction.Go
                        val at = if (animationsOff()) 0f else SwipeRules.offset(dx, follows, shuntPx)
                        scope.launch { swipe.snapTo(at) }
                    },
                    onEnd = ::swipeEnd,
                    onCancel = { scope.launch { swipe.animateTo(0f) } },
                )
                .graphicsLayer { translationX = swipe.value }
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top + WindowInsetsSides.Horizontal))
                // A pushed screen stands above the gesture bar; a tab screen runs under the dock (its content keeps the
                // dock's clearance free at its end), so only the keyboard pads it.
                .then(if (bar) Modifier else Modifier.windowInsetsPadding(bottomInsets))
                .imePadding(),
        ) {
            holder.SaveableStateProvider(BackStack.stateKey(top)) {
                Screen(c, top, nav, gate, onBluetoothOff)
            }
        }
    }
}

/**
 * Every screen of the app, by destination. Internal (not private) only so the offline screenshot harness
 * (src/test/.../shots, docs/development.md) draws each destination through this same dispatch.
 */
@Composable
internal fun Screen(c: RingController, dest: Dest, nav: Nav, gate: ConnectionGate?, onBluetoothOff: () -> Unit) {
    when (dest) {
        Dest.Home -> HomeScreen(c, nav, gate)
        is Dest.Health -> HealthScreen(c, nav, dest.section)
        is Dest.DayDetail -> DayDetailScreen(c, nav, dest.day)
        is Dest.MetricTrend -> MetricTrendScreen(c, nav, dest.metric)
        Dest.Limits -> LimitsScreen(c, nav)
        Dest.Gestures -> GesturesTabScreen(c, nav)
        Dest.Live -> LiveScreen(c, nav, gate)
        Dest.RawSignal -> RawSignalScreen(c, nav, gate)
        Dest.Rings -> RingsScreen(c, nav, gate, onBluetoothOff)
        Dest.RingDetail -> RingDetailScreen(c, nav)
        Dest.PickRing -> PickRingScreen(c, nav, gate, onBluetoothOff)
        Dest.Settings -> SettingsScreen(c, nav)
        Dest.Data -> DataScreen(c, nav)
        Dest.Developer -> DeveloperScreen(c, nav)
        Dest.CountedWalk -> CountedWalkScreen(c, nav)
        Dest.References -> ReferencesScreen(c, nav)
        Dest.Profile -> ProfileScreen(c, nav)
        Dest.ResetUsual -> ResetUsualScreen(c, nav)
        Dest.TrustLegend -> TrustLegendScreen(nav)
    }
}
