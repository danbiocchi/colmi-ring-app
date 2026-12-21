package dev.ringlab.app.gesture.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import dev.ringlab.app.data.GestureEventRow
import dev.ringlab.app.design.Rl
import dev.ringlab.app.design.RlDimens
import dev.ringlab.app.design.RlIcons
import dev.ringlab.app.design.RlType
import dev.ringlab.app.design.components.ChainStatus
import dev.ringlab.app.design.components.ChecklistRow
import dev.ringlab.app.design.components.EventLogTable
import dev.ringlab.app.design.components.HeroCard
import dev.ringlab.app.design.components.MonoBlock
import dev.ringlab.app.design.components.MonoMeta
import dev.ringlab.app.design.components.OutlineButton
import dev.ringlab.app.design.components.Overline
import dev.ringlab.app.design.components.PrimaryButton
import dev.ringlab.app.design.components.RadioRow
import dev.ringlab.app.design.components.RlCard
import dev.ringlab.app.design.components.RlDivider
import dev.ringlab.app.design.components.RlScaffold
import dev.ringlab.app.design.components.Secondary
import dev.ringlab.app.design.components.SwitchRow
import dev.ringlab.app.design.components.TextLink
import dev.ringlab.app.gesture.ActionRegistry
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureAction
import dev.ringlab.app.gesture.GestureBinding
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.GestureSettingsStore
import dev.ringlab.app.gesture.QuietHours
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.GestureEngine
import dev.ringlab.app.gesture.engine.GestureFaults
import dev.ringlab.app.gesture.engine.GesturePhase
import dev.ringlab.app.gesture.engine.GestureUiState
import dev.ringlab.app.gesture.engine.RecommendsRequirements
import dev.ringlab.app.gesture.engine.Resolver
import dev.ringlab.app.gesture.engine.TapModes
import java.time.LocalDateTime
import java.time.ZoneId
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Vendor apps that fight over the ring (best effort, harmless if wrong). */
object VendorApps {
    const val QC_WATCH = "com.qcwireless.qcwatch"

    fun installed(context: Context): List<String> {
        val pm = context.packageManager
        val out = mutableSetOf<String>()
        try {
            pm.getPackageInfo(QC_WATCH, 0)
            out += QC_WATCH
        } catch (_: Exception) {
        }
        try {
            @Suppress("DEPRECATION")
            pm.getInstalledApplications(0).forEach { if (it.packageName.contains("qring", ignoreCase = true)) out += it.packageName }
        } catch (_: Exception) {
        }
        return out.sorted()
    }
}

/**
 * The Gestures screen: the status hero with the master
 * switch, the action picker with requirement chips, the tap filters, the checklist "Needed on this phone", the
 * recent taps, then the "Try it" panel, Advanced and the warnings.
 *
 * @param onOpenCamera opens RingCameraActivity.
 * @param onPair runs the "Pair once" HID bond (the caller wires HidPairing with the ring address).
 * @param onResumeRefresh re-reads the phone requirements (AndroidPhoneState.refresh); called on resume.
 * @param loadEvents the last N gesture_events from the store; null = the engine's in-memory log.
 */
@Composable
fun GesturesScreen(
    engine: GestureEngine,
    registry: ActionRegistry,
    settings: GestureSettingsStore,
    onOpenCamera: () -> Unit,
    onPair: () -> Unit,
    onResumeRefresh: () -> Unit = {},
    loadEvents: (suspend (Int) -> List<GestureEventRow>)? = null,
) {
    RlScaffold(title = "Gestures") {
        GesturesContent(engine, registry, settings, onOpenCamera, onPair, onResumeRefresh, loadEvents)
    }
}

/**
 * The cards of the Gestures screen, for a column that scrolls and spaces them (RlScaffold). [ringLabel] is the ring's
 * name for the status sentence; null = "the ring".
 */
@Composable
fun ColumnScope.GesturesContent(
    engine: GestureEngine,
    registry: ActionRegistry,
    @Suppress("UNUSED_PARAMETER") settings: GestureSettingsStore,
    onOpenCamera: () -> Unit,
    onPair: () -> Unit,
    onResumeRefresh: () -> Unit = {},
    loadEvents: (suspend (Int) -> List<GestureEventRow>)? = null,
    ringLabel: String? = null,
) {
    val context = LocalContext.current
    val ui by engine.state.collectAsState()
    val s by engine.settings.collectAsState()
    val memoryEvents by engine.recentEvents.collectAsState()
    val scope = rememberCoroutineScope()
    val resolver = remember(registry) { Resolver(registry) }

    // Re-read permissions and the a11y state whenever the screen comes back (the user may return from Settings).
    val lifecycleOwner = LocalLifecycleOwner.current
    DisposableEffect(lifecycleOwner) {
        val obs = LifecycleEventObserver { _, e -> if (e == Lifecycle.Event.ON_RESUME) onResumeRefresh() }
        lifecycleOwner.lifecycle.addObserver(obs)
        onDispose { lifecycleOwner.lifecycle.removeObserver(obs) }
    }
    val permissionLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { onResumeRefresh() }

    fun change(f: (GestureSettings) -> GestureSettings) = engine.update(f(engine.settings.value))

    val tapAction = resolver.binding(s, GestureKind.TAP, null)?.actionId ?: ActionIds.MEDIA_NEXT
    val vendor = remember { VendorApps.installed(context) }
    var testResult by remember { mutableStateOf<String?>(null) }

    // The stored events (newest first), read again after every tap; the engine's in-memory log until then.
    var stored by remember { mutableStateOf<List<GestureEventRow>?>(null) }
    LaunchedEffect(loadEvents, ui.eventCount) {
        stored = loadEvents?.let { load -> runCatching { load(100) }.getOrNull() }
    }
    val events = stored ?: memoryEvents

    if (vendor.isNotEmpty()) {
        Notice(
            "The ring's vendor app is installed (${vendor.joinToString()}). It can take the ring over or change " +
                "the tap mode. Quit or uninstall it while you use gestures.",
        )
    }

    // 1. Status: will a tap do anything right now? With the master switch.
    val chain = GestureChainModel.build(ui, s, ringLabel, registry.byId(tapAction)?.label)
    StatusHero(chain, ui.faults, s.enabled) { on -> change { it.copy(enabled = on) } }

    // 2. Action picker
    val picker: @Composable () -> Unit = {
    RlCard(padding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), spacing = 0.dp) {
        Overline("A tap on the ring does", Modifier.padding(bottom = 6.dp))
        registry.all().forEach { a ->
            val ringOnlyOk = s.engine == Engine.APP || Resolver.ringOnlyMode(a.id) != null
            RadioRow(
                icon = actionIcon(a.id),
                label = a.label,
                sub = requirementChips(a).joinToString(" · "),
                selected = a.id == tapAction,
                onSelect = { change { st -> st.copy(bindings = withBinding(st.bindings, GestureKind.TAP, a.id)) } },
                enabled = ringOnlyOk,
            )
        }
        if (s.engine == Engine.RING_ONLY) {
            Secondary(
                "Ring only: the ring sends the key itself (next song, play/pause, camera shutter). Other actions need the App engine.",
                Modifier.padding(vertical = 6.dp),
            )
        }
        if (tapAction == ActionIds.CAMERA_RINGLAB) {
            TextLink("Open RingLab camera →", onOpenCamera)
        }
        if (tapAction == ActionIds.CAMERA_PHONE) {
            Secondary(
                "While a camera app is in front, the ring switches to camera-shutter mode (Volume Down). " +
                    "These taps are not shown in Try it.",
                Modifier.padding(vertical = 6.dp),
            )
        }
    }
    }

    // 3. When a tap counts
    val filters: @Composable () -> Unit = {
    RlCard(padding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), spacing = 0.dp) {
        QuietHoursEditor(s.quietHours) { q -> change { it.copy(quietHours = q) } }
        SwitchRow(
            "Ignore while walking", "arm swing can look like a tap", s.ignoreWhileWalking,
            { on -> change { it.copy(ignoreWhileWalking = on) } }, divider = true,
        )
        SwitchRow(
            "Only when the screen is on", "taps with the screen off are ignored", s.onlyWhenScreenOn,
            { on -> change { it.copy(onlyWhenScreenOn = on) } }, divider = true,
        )
        SwitchRow(
            "Shake gesture",
            if (s.shakeEnabled) "Shake may only work while a tap mode is armed (the ring streams motion only then)." else "its action is under Advanced",
            s.shakeEnabled, { on -> change { it.copy(shakeEnabled = on) } }, divider = true,
        )
    }
    }

    // 4. Needed on this phone: the missing items with their fix, then the met ones
    val missing = ui.unmet
    val needsSetup = s.enabled && missing.isNotEmpty()
    val checklist: @Composable () -> Unit = {
        RlCard(padding = PaddingValues(start = 16.dp, end = 16.dp, top = 12.dp, bottom = 6.dp), spacing = 0.dp) {
            Overline("Needed on this phone", Modifier.padding(bottom = 8.dp))
            GestureRequirementText.rows(missing, resolver.relevantRequirements(s)).forEach { (r, met) ->
                val fix: (() -> Unit)? = if (met) null else requirementFix(
                    r, context, onPair, onOpenAppSettings = { openAppDetails(context) },
                ) { perm -> permissionLauncher.launch(perm) }
                ChecklistRow(
                    met = met,
                    title = GestureRequirementText.title(r),
                    sub = if (met) null else GestureRequirementText.detail(r),
                    actionLabel = if (fix == null) null else GestureRequirementText.action(r),
                    onAction = fix,
                    primary = GestureRequirementText.primary(r),
                )
                if (!met && r == Requirement.ACCESSIBILITY) TextLink("App info →", { openAppDetails(context) })
            }
        }
    }

    // 5. Recent taps (the stored event rows)
    val recent: @Composable () -> Unit = {
    RlCard(spacing = 10.dp) {
        Overline("Recent taps")
        val rows = remember(events) {
            GestureEventText.rows(events, ZoneId.systemDefault(), LocalDateTime.now()) { id -> registry.byId(id)?.label }
        }
        if (rows.isEmpty()) Secondary(GestureEventText.EMPTY) else EventLogTable(rows)
    }
    }

    // While something is missing, what to fix stands right under the status, then the recent taps; the picker
    // and the filters follow. Nothing missing: picker, filters, recent taps.
    if (needsSetup) {
        checklist()
        recent()
        picker()
        filters()
    } else {
        picker()
        filters()
        recent()
    }

    // 6. Try it
    TryItPanel(ui, tapAction, s.engine, testResult, onTest = { id ->
        scope.launch { testResult = describeResult(engine.testAction(id)) }
    })

    // 7. Advanced
    Advanced(engine, registry, s, events, ::change)

    if (Requirement.BOND_HID !in ui.unmet && (s.engine == Engine.RING_ONLY || tapAction == ActionIds.CAMERA_PHONE)) {
        Notice(
            "The ring is paired at system level. The PC tool cannot reach it while phone Bluetooth is on. " +
                "Unpair in the system Bluetooth settings if you stop using the camera shutter.",
        )
    }
}

fun withBinding(bindings: List<GestureBinding>, gesture: GestureKind, actionId: String): List<GestureBinding> =
    bindings.filterNot { it.gesture == gesture && it.packages == null } + GestureBinding(gesture, actionId)

private fun describeResult(r: ActionResult): String = when (r) {
    ActionResult.Ok -> "Done"
    is ActionResult.Skipped -> "Skipped: ${r.why.replace('_', ' ')}"
    is ActionResult.Failed -> "Failed: ${r.why.replace('_', ' ')}"
}

fun statusLine(ui: GestureUiState, s: GestureSettings): String = when (ui.phase) {
    GesturePhase.OFF -> "Off"
    GesturePhase.NEEDS_SETUP -> "Needs setup (see below)"
    GesturePhase.WAIT_LINK -> "Waiting for ring"
    GesturePhase.VERIFY ->
        if (GestureFaults.FAULT_RING in ui.faults) "The ring did not answer; retrying (or tap Re-arm now)" else "Setting up the ring…"
    GesturePhase.PAUSED ->
        if (GestureFaults.UNSUPPORTED_RING in ui.faults) "Not armed: gestures support only the R09 (RT09CR2) for now" else "Paused (quiet hours)"
    GesturePhase.ARMED -> when (val m = ui.armedMode) {
        TapModes.HID_VOLUME_DOWN -> "Armed (camera shutter, mode 5)"
        TapModes.HID_NEXT, TapModes.HID_PLAY_PAUSE -> "Armed (ring only, mode $m)"
        TapModes.OFF -> if (s.engine == Engine.RING_ONLY) "Ring only: this action is not supported" else "Not armed"
        else -> "Armed (mode $m)"
    } + if (GestureFaults.CHARGING in ui.faults) " · Charging" else ""
    else -> ui.phase
}


private fun chainIcon(icon: GestureChainIcon): ImageVector = when (icon) {
    GestureChainIcon.CHECK -> RlIcons.CheckCircle
    GestureChainIcon.PAUSE -> RlIcons.PauseCircle
    GestureChainIcon.ERROR -> RlIcons.Error
    GestureChainIcon.BLOCK -> RlIcons.Block
    GestureChainIcon.WAIT -> RlIcons.Sync
    GestureChainIcon.OFF -> RlIcons.Gestures
}

private fun actionIcon(id: String): ImageVector = when (id) {
    ActionIds.MEDIA_NEXT -> RlIcons.SkipNext
    ActionIds.MEDIA_PREVIOUS -> RlIcons.SkipPrevious
    ActionIds.MEDIA_PLAY_PAUSE -> RlIcons.PlayPause
    ActionIds.FEED_NEXT, ActionIds.FEED_PREVIOUS -> RlIcons.SwipeUp
    ActionIds.PAGE_NEXT -> RlIcons.TurnPage
    ActionIds.CAMERA_RINGLAB, ActionIds.CAMERA_PHONE -> RlIcons.Camera
    else -> RlIcons.Bolt
}

/** The status hero: overline and master switch, icon and word, the sentence, the engine's own line, fault chips, the chain. */
@Composable
private fun StatusHero(chain: GestureChain, faults: Set<String>, enabled: Boolean, onEnabled: (Boolean) -> Unit) {
    HeroCard {
        val c = Rl.colors
        Row(verticalAlignment = Alignment.CenterVertically) {
            Overline("Status", Modifier.weight(1f))
            Switch(checked = enabled, onCheckedChange = onEnabled)
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(chainIcon(chain.icon), contentDescription = null, tint = c.accent, modifier = Modifier.size(34.dp))
            Text(chain.word, style = RlType.statusWord, color = c.ink)
        }
        Text(chain.sentence, style = RlType.secondary.copy(fontSize = 13.5.sp), color = c.ink2, modifier = Modifier.padding(top = 6.dp))
        if (chain.engineLine != chain.word) MonoMeta(chain.engineLine, Modifier.padding(top = 4.dp))
        FaultChips(faults)
        Spacer(Modifier.height(16.dp))
        ChainStatus(chain.nodes, chain.links)
    }
}

private val FAULT_TEXT = mapOf(
    GestureFaults.A11Y_OFF to "Accessibility off",
    GestureFaults.NO_NOTIFICATION_PERMISSION to "No notifications",
    GestureFaults.NO_CAMERA_PERMISSION to "No camera permission",
    GestureFaults.BOND_LOST to "Not paired",
    GestureFaults.HID_ABSENT to "Ring input device missing: enable Input device in Bluetooth settings",
    GestureFaults.HID_MOUSE_MAP to "Paired as mouse",
    GestureFaults.CHARGING to "Charging (shake waits)",
    GestureFaults.FAULT_RING to "Ring did not answer",
    GestureFaults.RING_ONLY_UNSUPPORTED to "Not possible in Ring only",
    GestureFaults.SHAKE_REFUSED to "Shake refused by the ring",
    GestureFaults.UNSUPPORTED_RING to "This ring model is not supported yet",
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun FaultChips(faults: Set<String>) {
    if (faults.isEmpty()) return
    val c = Rl.colors
    val shape = RoundedCornerShape(RlDimens.badgeRadius)
    FlowRow(
        Modifier.padding(top = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        faults.sorted().forEach { f ->
            Text(
                FAULT_TEXT[f] ?: f, style = RlType.monoBadge, color = c.ink2,
                modifier = Modifier.border(RlDimens.border, c.line, shape).padding(horizontal = RlDimens.badgePadH, vertical = RlDimens.badgePadV),
            )
        }
    }
}

/** Requirement chips of the picker. */
fun requirementChips(a: GestureAction): List<String> {
    val all = a.requirements + ((a as? RecommendsRequirements)?.recommended ?: emptySet())
    val out = mutableListOf<String>()
    if (Requirement.SCREEN_ON_UNLOCKED !in a.requirements && Requirement.ACCESSIBILITY !in a.requirements) {
        out += "Works with screen off"
    }
    if (Requirement.ACCESSIBILITY in a.requirements) out += "Needs Accessibility"
    else if (Requirement.ACCESSIBILITY in all) out += "Accessibility recommended"
    if (Requirement.BOND_HID in all) out += "Pair once"
    if (Requirement.CAMERA_PERMISSION in all) out += "Camera permission"
    return out
}

/** What the button of a missing requirement does; null = nothing to press. */
private fun requirementFix(
    r: Requirement,
    context: Context,
    onPair: () -> Unit,
    onOpenAppSettings: () -> Unit,
    requestPermission: (String) -> Unit,
): (() -> Unit)? = when (r) {
    Requirement.BLUETOOTH -> {
        { if (Build.VERSION.SDK_INT >= 31) requestPermission(Manifest.permission.BLUETOOTH_CONNECT) else onOpenAppSettings() }
    }
    Requirement.NOTIFICATIONS -> {
        { if (Build.VERSION.SDK_INT >= 33) requestPermission(Manifest.permission.POST_NOTIFICATIONS) else onOpenAppSettings() }
    }
    Requirement.BATTERY_UNRESTRICTED -> {
        { openBatteryExemption(context) }
    }
    Requirement.ACCESSIBILITY -> {
        { openSettings(context, Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
    }
    Requirement.BOND_HID -> onPair
    Requirement.CAMERA_PERMISSION -> {
        { requestPermission(Manifest.permission.CAMERA) }
    }
    else -> null
}

@Composable
private fun TryItPanel(ui: GestureUiState, tapAction: String, engineMode: Engine, testResult: String?, onTest: (String) -> Unit) {
    var flash by remember { mutableStateOf(false) }
    // Flash "Tap received" for 1 s on every tap/shake push.
    LaunchedEffect(ui.eventCount) {
        if (ui.eventCount > 0) {
            flash = true
            delay(1_000)
            flash = false
        }
    }
    val c = Rl.colors
    val bg by animateColorAsState(if (flash) c.accent else c.surface2, animationSpec = tween(150), label = "tapFlash")
    RlCard(spacing = 10.dp) {
        Overline("Try it")
        Box(
            Modifier.fillMaxWidth().height(88.dp).background(bg, RoundedCornerShape(RlDimens.smallCardRadius)),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                if (flash) "Tap received" else "Knock the ring firmly once",
                style = if (flash) RlType.titleScreen else RlType.titleCard,
                color = if (flash) c.onAccent else c.ink2,
                textAlign = TextAlign.Center,
            )
        }
        Row {
            MonoMeta("Events: ${ui.eventCount}", Modifier.weight(1f))
            MonoMeta("Last latency: ${ui.lastLatencyMs?.let { "$it ms" } ?: "–"}")
        }
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlineButton("Test action", { onTest(tapAction) }, enabled = engineMode == Engine.APP)
            Secondary(testResult ?: "Runs the action without the ring.", Modifier.weight(1f))
        }
    }
}

@Composable
private fun Advanced(
    engine: GestureEngine,
    registry: ActionRegistry,
    s: GestureSettings,
    events: List<GestureEventRow>,
    change: ((GestureSettings) -> GestureSettings) -> Unit,
) {
    var open by rememberSaveable { mutableStateOf(false) }
    val c = Rl.colors
    RlCard(padding = PaddingValues(horizontal = 16.dp, vertical = 4.dp), spacing = 0.dp) {
        Row(
            Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }.heightIn(min = RlDimens.buttonMedium),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text("Advanced", style = RlType.bodyStrong, color = c.ink, modifier = Modifier.weight(1f))
            MonoMeta(if (open) "hide" else "show")
        }
        if (!open) return@RlCard

        RlDivider()
        Overline("Engine", Modifier.padding(top = 10.dp, bottom = 2.dp))
        RadioRow(null, "App", "filters, all actions", s.engine == Engine.APP, { change { it.copy(engine = Engine.APP) } }, divider = false)
        RadioRow(
            null, "Ring only", "works with the app closed; pairing needed", s.engine == Engine.RING_ONLY,
            { change { it.copy(engine = Engine.RING_ONLY) } },
        )

        RlDivider()
        Overline("Event source", Modifier.padding(top = 10.dp, bottom = 2.dp))
        RadioRow(null, "Mode 10 (default)", null, s.appEventMode == TapModes.APP_10, { change { it.copy(appEventMode = TapModes.APP_10) } }, divider = false)
        RadioRow(null, "Mode 7", null, s.appEventMode == TapModes.APP_7, { change { it.copy(appEventMode = TapModes.APP_7) } })

        if (s.shakeEnabled) {
            RlDivider()
            Overline("Shake action", Modifier.padding(top = 10.dp, bottom = 2.dp))
            val shakeId = s.bindings.firstOrNull { it.gesture == GestureKind.SHAKE && it.packages == null }?.actionId
            registry.all().filter { it.id != ActionIds.CAMERA_PHONE }.forEachIndexed { i, a ->
                RadioRow(
                    actionIcon(a.id), a.label, null, a.id == shakeId,
                    { change { st -> st.copy(bindings = withBinding(st.bindings, GestureKind.SHAKE, a.id)) } },
                    divider = i > 0,
                )
            }
        }
        if (s.bindings.any { it.actionId == ActionIds.CAMERA_PHONE }) {
            SwitchRow(
                "Camera shutter everywhere", "no Accessibility; every tap is Volume Down", s.cameraPhoneAlwaysHid,
                { on -> change { it.copy(cameraPhoneAlwaysHid = on) } }, divider = true,
            )
        }

        RlDivider()
        Row(Modifier.padding(vertical = 10.dp)) { OutlineButton("Re-arm now", { engine.rearmNow() }) }

        RlDivider()
        Overline("Event log", Modifier.padding(top = 10.dp, bottom = 6.dp))
        if (events.isEmpty()) Secondary("No events yet.", Modifier.padding(bottom = 10.dp))
        else MonoBlock(
            events.take(100).joinToString("\n") { r ->
                "${r.tUtc.takeLast(12)} ${r.kind}${r.gesture?.let { "/$it" } ?: ""} ${r.actionId ?: ""} " +
                    "${r.result}${r.latencyMs?.let { " ${it}ms" } ?: ""} ${r.transport ?: ""} ${r.foregroundPkg ?: ""}"
            },
            Modifier.padding(bottom = 10.dp),
        )
    }
}

/** Quiet hours: the switch, and while on the two times in steps of 30 minutes. */
@Composable
private fun QuietHoursEditor(q: QuietHours?, onChange: (QuietHours?) -> Unit) {
    SwitchRow(
        "Quiet hours",
        if (q == null) "off" else "${GestureChainModel.clock(q.startMinute)} – ${GestureChainModel.clock(q.endMinute)} · taps are ignored",
        q != null, { on -> onChange(if (on) QuietHours(22 * 60, 7 * 60) else null) },
    )
    if (q == null) return
    fun step(m: Int, d: Int) = ((m + d) % 1440 + 1440) % 1440
    Row(
        Modifier.fillMaxWidth().padding(bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        Secondary("From")
        StepButton("−", "Quiet hours start earlier") { onChange(q.copy(startMinute = step(q.startMinute, -30))) }
        MonoMeta(GestureChainModel.clock(q.startMinute), color = Rl.colors.ink)
        StepButton("+", "Quiet hours start later") { onChange(q.copy(startMinute = step(q.startMinute, 30))) }
        Secondary("to", Modifier.padding(start = 6.dp))
        StepButton("−", "Quiet hours end earlier") { onChange(q.copy(endMinute = step(q.endMinute, -30))) }
        MonoMeta(GestureChainModel.clock(q.endMinute), color = Rl.colors.ink)
        StepButton("+", "Quiet hours end later") { onChange(q.copy(endMinute = step(q.endMinute, 30))) }
    }
}

@Composable
private fun StepButton(sign: String, description: String, onClick: () -> Unit) {
    val c = Rl.colors
    Box(
        Modifier.size(RlDimens.touchTarget).clip(CircleShape)
            .clickable(role = Role.Button, onClickLabel = description, onClick = onClick),
        contentAlignment = Alignment.Center,
    ) {
        Box(Modifier.size(30.dp).border(RlDimens.border, c.line, CircleShape), contentAlignment = Alignment.Center) {
            Text(sign, style = RlType.bodyStrong, color = c.ink)
        }
    }
}

/** A plain notice (the vendor-app and system-pairing warnings): an info icon and the words, no colour. */
@Composable
private fun Notice(text: String) {
    val c = Rl.colors
    RlCard {
        Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(RlIcons.Info, contentDescription = null, tint = c.ink2, modifier = Modifier.size(20.dp))
            Text(text, style = RlType.secondary, color = c.ink, modifier = Modifier.weight(1f))
        }
    }
}

private fun openSettings(context: Context, intent: Intent) {
    try {
        context.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        openAppDetails(context)
    }
}

private fun openAppDetails(context: Context) {
    try {
        context.startActivity(
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${context.packageName}"))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    } catch (_: Exception) {
    }
}

@SuppressLint("BatteryLife") // the checklist explains why
private fun openBatteryExemption(context: Context) {
    val direct = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${context.packageName}"))
    try {
        context.startActivity(direct.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    } catch (_: Exception) {
        openSettings(context, Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
    }
}
