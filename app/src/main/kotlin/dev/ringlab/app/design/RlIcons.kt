package dev.ringlab.app.design

import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.ArrowBack
import androidx.compose.material.icons.automirrored.outlined.CompareArrows
import androidx.compose.material.icons.automirrored.outlined.ShowChart
import androidx.compose.material.icons.outlined.ArrowDropDown
import androidx.compose.material.icons.outlined.ArrowDropUp
import androidx.compose.material.icons.outlined.AutoStories
import androidx.compose.material.icons.outlined.Block
import androidx.compose.material.icons.outlined.Bluetooth
import androidx.compose.material.icons.outlined.Bolt
import androidx.compose.material.icons.outlined.ChangeHistory
import androidx.compose.material.icons.outlined.Check
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.HourglassEmpty
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.MonitorHeart
import androidx.compose.material.icons.outlined.PauseCircle
import androidx.compose.material.icons.outlined.PhotoCamera
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Sensors
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SkipNext
import androidx.compose.material.icons.outlined.SkipPrevious
import androidx.compose.material.icons.outlined.Smartphone
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material.icons.outlined.SwipeUp
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.SyncProblem
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.TripOrigin
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material.icons.automirrored.outlined.DirectionsWalk
import androidx.compose.material.icons.outlined.Air
import androidx.compose.material.icons.outlined.Bed
import androidx.compose.material.icons.outlined.Bedtime
import androidx.compose.material.icons.outlined.DeviceThermostat
import androidx.compose.material.icons.outlined.DoNotTouch
import androidx.compose.material.icons.outlined.Favorite
import androidx.compose.material.icons.outlined.LocalFireDepartment
import androidx.compose.material.icons.outlined.NightsStay
import androidx.compose.material.icons.outlined.WbTwilight
import androidx.compose.material.icons.outlined.Calculate
import androidx.compose.material.icons.outlined.Downloading
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.Hotel
import androidx.compose.ui.graphics.vector.ImageVector
import dev.ringlab.app.nav.Tab
import dev.ringlab.core.science.Metrics

/**
 * Every icon of the design (Material Symbols Outlined -> material-icons-extended).
 * Screens take icons from here and never import an icon package themselves.
 */
object RlIcons {
    val Home: ImageVector get() = Icons.Outlined.Home
    val Health: ImageVector get() = Icons.Outlined.MonitorHeart
    val Gestures: ImageVector get() = Icons.Outlined.TouchApp
    val Live: ImageVector get() = Icons.Outlined.Sensors
    val Ring: ImageVector get() = Icons.Outlined.TripOrigin
    /** A ring found by a scan: not a plain circle, so it is not read as the hollow trust mark. */
    val FoundRing: ImageVector get() = Icons.Outlined.Bluetooth
    val Sync: ImageVector get() = Icons.Outlined.Sync
    val SyncProblem: ImageVector get() = Icons.Outlined.SyncProblem
    val ChangeHistory: ImageVector get() = Icons.Outlined.ChangeHistory
    val Lock: ImageVector get() = Icons.Outlined.Lock
    val ChevronRight: ImageVector get() = Icons.Outlined.ChevronRight
    val Back: ImageVector get() = Icons.AutoMirrored.Outlined.ArrowBack
    val Compare: ImageVector get() = Icons.AutoMirrored.Outlined.CompareArrows
    val Check: ImageVector get() = Icons.Outlined.Check
    val CheckCircle: ImageVector get() = Icons.Outlined.CheckCircle
    val PauseCircle: ImageVector get() = Icons.Outlined.PauseCircle
    val Error: ImageVector get() = Icons.Outlined.ErrorOutline
    val Block: ImageVector get() = Icons.Outlined.Block
    val Phone: ImageVector get() = Icons.Outlined.Smartphone
    val Bolt: ImageVector get() = Icons.Outlined.Bolt
    val SkipNext: ImageVector get() = Icons.Outlined.SkipNext
    val SkipPrevious: ImageVector get() = Icons.Outlined.SkipPrevious
    val PlayPause: ImageVector get() = Icons.Outlined.PlayArrow
    val SwipeUp: ImageVector get() = Icons.Outlined.SwipeUp
    val TurnPage: ImageVector get() = Icons.Outlined.AutoStories
    val Camera: ImageVector get() = Icons.Outlined.PhotoCamera
    val VisibilityOff: ImageVector get() = Icons.Outlined.VisibilityOff
    val Info: ImageVector get() = Icons.Outlined.Info
    val Settings: ImageVector get() = Icons.Outlined.Settings
    val Storage: ImageVector get() = Icons.Outlined.Storage
    val ExpandMore: ImageVector get() = Icons.Outlined.KeyboardArrowDown
    val ExpandLess: ImageVector get() = Icons.Outlined.KeyboardArrowUp
    val Warn: ImageVector get() = Icons.Outlined.WarningAmber
    val ArrowBack: ImageVector get() = Icons.AutoMirrored.Outlined.ArrowBack
    /**
     * v0.9: a value shown as a trend only (grade C: never judged against the usual): a small line chart, not
     * an arrow, so an arrow always means "go there".
     */
    val TrendOnly: ImageVector get() = Icons.AutoMirrored.Outlined.ShowChart
    /** v0.9: the engine's own "above your usual" / "below your usual" message, as a triangle. */
    val Above: ImageVector get() = Icons.Outlined.ArrowDropUp
    val Below: ImageVector get() = Icons.Outlined.ArrowDropDown
    /** v0.9: still learning your usual. */
    val Learning: ImageVector get() = Icons.Outlined.HourglassEmpty

    // ---------------------------------------------------------------- v0.10: pictures before words

    /** Sleep and last night: a moon. */
    val Sleep: ImageVector get() = Icons.Outlined.Bedtime
    /** Time in bed. */
    val InBed: ImageVector get() = Icons.Outlined.Bed
    /** Time asleep, a person asleep in bed (bedtime keeps the moon), so each sleep row has its own picture. */
    val Asleep: ImageVector get() = Icons.Outlined.Hotel
    /** The middle of the night. */
    val MidSleep: ImageVector get() = Icons.Outlined.NightsStay
    /** Wake time. */
    val Wake: ImageVector get() = Icons.Outlined.WbTwilight
    /** Heart rate (resting heart rate, today's heart rate). */
    val Heart: ImageVector get() = Icons.Outlined.Favorite
    /** Steps: two footprints (drawn by the app). */
    val Steps: ImageVector get() = RlGlyphs.Footprints
    /** A walk (counted walks). */
    val Walk: ImageVector get() = Icons.AutoMirrored.Outlined.DirectionsWalk
    /** Skin temperature. */
    val Temperature: ImageVector get() = Icons.Outlined.DeviceThermostat
    /** Energy use. */
    val Energy: ImageVector get() = Icons.Outlined.LocalFireDepartment
    /** Breathing. */
    val Breathing: ImageVector get() = Icons.Outlined.Air
    /** The ring itself (its model), seen at a slant (drawn by the app). */
    val SmartRing: ImageVector get() = RlGlyphs.SmartRing
    /**
     * Health's Refresh works the numbers out again from what is stored (no ring contact), so it is a
     * calculator, not the sync arrows that mean "sync the ring" on Home and Rings.
     */
    val Recompute: ImageVector get() = Icons.Outlined.Calculate
    /** The Home sync row: the time of the last sync (a clock turning back) and a sync running (data coming in). */
    val LastSync: ImageVector get() = Icons.Outlined.History
    val SyncRunning: ImageVector get() = Icons.Outlined.Downloading
    /** Ring gestures on / off. */
    val GesturesOn: ImageVector get() = Icons.Outlined.TouchApp
    val GesturesOff: ImageVector get() = Icons.Outlined.DoNotTouch

    /** The picture of a metric (core Metrics ids); null when it has none. */
    fun metric(id: String): ImageVector? = when (id) {
        Metrics.RHR -> Heart
        Metrics.STEPS -> Steps
        Metrics.TEMP -> Temperature
        Metrics.ENERGY -> Energy
        Metrics.BREATHING -> Breathing
        Metrics.LN_RMSSD -> Health
        Metrics.SLEEP_TIB -> InBed
        Metrics.SLEEP_ASLEEP -> Asleep
        Metrics.SLEEP_ONSET -> Sleep
        Metrics.SLEEP_MID -> MidSleep
        Metrics.SLEEP_WAKE -> Wake
        else -> null
    }

    /** The icon of a bottom tab. */
    fun of(tab: Tab): ImageVector = when (tab) {
        Tab.HOME -> Home
        Tab.HEALTH -> Health
        Tab.GESTURES -> Gestures
        Tab.LIVE -> Live
        Tab.RINGS -> Ring
    }
}
