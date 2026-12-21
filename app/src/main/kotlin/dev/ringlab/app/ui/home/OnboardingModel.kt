package dev.ringlab.app.ui.home

import dev.ringlab.app.data.Summaries
import dev.ringlab.app.data.UtcTime
import dev.ringlab.app.ui.ScreenSources
import dev.ringlab.core.science.BaselineCalc
import dev.ringlab.core.science.Gates
import java.time.LocalDate

/** One day of the first-sync list: something from the ring is stored for it, or nothing is. */
data class OnboardingDay(val day: LocalDate, val label: String, val stored: Boolean, val text: String)

/** What the first-sync step shows once a sync has run: per day stored or no data, never a percentage. */
data class OnboardingDays(
    /** Newest first, [OnboardingModel.DAYS] entries. */
    val days: List<OnboardingDay>,
    /** How many of them hold data: the big number. */
    val stored: Int,
    /** "of 7 days hold data" */
    val caption: String,
)

/**
 * The first run: which step shows, and the per-day list after the first sync.
 * Pure. The sync reports no progress per day, so none is shown: a day holds data or it is a gap.
 */
object OnboardingModel {
    const val DAYS = 7
    const val STEPS = 3
    const val STORED = "stored"
    const val NO_DATA = "no data"

    const val TITLE_RING = "Pick your ring"
    const val TITLE_SYNC = "First sync"
    const val TITLE_LEGEND = "How far to trust a number"
    const val SCAN_HINT = "Wake the ring on its charger, then tap it below."
    const val SCAN_LOCATION = "On this Android version Location must be switched on for a scan to find anything."
    const val SCAN_EMPTY = "Nothing listed yet."
    const val SCAN_BLUETOOTH_OFF = "Bluetooth is off. Turn it on, then scan again."
    const val SYNC_INTRO = "Stores what the ring still holds. Gaps are not filled."
    const val SYNC_NOT_CONNECTED = "The ring is not connected. Connect it to sync."
    const val GAPS_INFO = "Keep the ring near the phone."
    const val NOT_READ = "Nothing stored yet."
    const val LEARNS_TITLE = "Then it learns your usual"
    /** On the legend reached from Rings there is no "then". */
    const val LEARNS_TITLE_STANDALONE = "How it learns your usual"
    /** One name for the legend screen, its links and the Rings row. */
    const val LEGEND_SCREEN_TITLE = "What the marks mean"
    /** One label for the switch; no sub that says the same. */
    const val ALL_DEVICES = "Show all devices"
    const val LEARNS_BODY = "No comparisons before that."

    /** The three counts behind "learning": trends, a usual that is no longer provisional, calendar colours. */
    val LEARNS_DETAIL: String =
        "Trends start at ${Gates.TREND_NIGHTS} usable nights, calendar colours at ${Gates.FLAG_NIGHTS}. Your usual is " +
            "provisional until ${BaselineCalc.ESTABLISHED_NIGHTS}."

    /** "Step 2 of 3" */
    fun stepLabel(step: Int): String = "Step ${step.coerceIn(1, STEPS)} of $STEPS"

    /**
     * The step to show. A step is never skipped backwards: [reached] is the furthest step the user has moved to.
     * Step 1 (pick a ring) ends by itself once a ring is connected.
     */
    fun step(reached: Int, connected: Boolean): Int = when {
        reached >= 2 -> reached.coerceAtMost(STEPS)
        connected -> 2
        else -> 1
    }

    /**
     * The system back gesture: the step to go back to, or null when back changes nothing (step 1 leaves the app;
     * step 2 with a connected ring stays, because step 1 ends by itself once a ring is connected).
     */
    fun backFrom(step: Int, connected: Boolean): Int? = when {
        step >= 3 -> if (connected) 2 else 1
        step == 2 && !connected -> 1
        else -> null
    }

    /** The button under the first sync: the sync only continues without the screen when something holds the ring. */
    fun continueLabel(syncing: Boolean, background: Boolean): String =
        if (syncing && background) "Continue in the background" else "Continue"

    /** The toggle that shows the first-sync report. */
    const val DETAILS = "Details"

    /** One found ring as a row: "R09 · signal -58 · AA:BB:CC:DD:E0:01" (the address last, in its own face on screen). */
    /** "R09 · signal -58": sans; the address stands on its own mono line under it. */
    fun ringLine(rssi: Int, model: String?): String = dev.ringlab.app.ui.rings.RingTexts.foundSub(rssi, model)

    /** The last [DAYS] days up to today: stored or no data, from what the phone holds for each day. */
    fun build(src: ScreenSources): OnboardingDays = days(src, src.now.toLocalDate())

    fun days(src: ScreenSources, today: LocalDate): OnboardingDays {
        val first = today.minusDays(DAYS - 1L)
        val lo = Summaries.window(first).first
        val hi = Summaries.window(today).second
        val withData = HashSet<LocalDate>()
        for (s in src.reader.samplesBetween(src.deviceId, lo, hi)) {
            withData += UtcTime.toLocal(s.startUtc, s.localOffsetMin).toLocalDate()
        }
        for (s in src.reader.sleepEndingBetween(src.deviceId, lo, hi)) {
            withData += UtcTime.toLocal(s.endUtc, s.endOffsetMin).toLocalDate()
        }
        val days = (0 until DAYS).map { back ->
            val d = today.minusDays(back.toLong())
            val stored = d in withData
            OnboardingDay(d, HomeCards.dateText(d), stored, if (stored) STORED else NO_DATA)
        }
        return OnboardingDays(days, days.count { it.stored }, "of $DAYS days hold data")
    }
}
