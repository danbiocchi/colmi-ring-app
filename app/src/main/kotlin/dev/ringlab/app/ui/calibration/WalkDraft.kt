package dev.ringlab.app.ui.calibration

import java.time.LocalDate

/**
 * A counted walk in progress and what was saved during this visit, as one plain value (review: a walk must not be
 * lost when the phone rotates in a pocket or a bottom tab is tapped). Pure. The ring totals taken at Start and Stop
 * are kept here and are never shown while the walk runs.
 */
data class WalkDraft(
    /** null = follow the stored walks; set by a tap on a pace chip. */
    val picked: String? = null,
    val trueSteps: String = WalkModel.DEFAULT_TRUE_STEPS.toString(),
    val before: Int? = null,
    val after: Int? = null,
    /** Ages in seconds of the live totals at the two presses (null = no live reading). */
    val beforeAge: Long? = null,
    val afterAge: Long? = null,
    val startDay: LocalDate? = null,
    val stopDay: LocalDate? = null,
    val note: String = "",
    val session: Map<String, SessionWalk> = emptyMap(),
    val acted: Boolean = false,
) {
    /** True between a Start press and the save: there is something to lose. */
    val open: Boolean get() = before != null

    fun cleared(): WalkDraft = copy(before = null, after = null, beforeAge = null, afterAge = null, startDay = null, stopDay = null)

    /** The saved-instance form: one field per line, the note (free text) last. */
    fun encode(): String = listOf(
        picked.orEmpty(), trueSteps.replace('\n', ' '),
        before?.toString().orEmpty(), after?.toString().orEmpty(),
        beforeAge?.toString().orEmpty(), afterAge?.toString().orEmpty(),
        startDay?.toString().orEmpty(), stopDay?.toString().orEmpty(),
        session.entries.joinToString(";") { "${it.key}=${it.value.trueSteps},${it.value.ringSteps}" },
        if (acted) "1" else "0",
        note.replace('\n', ' '),
    ).joinToString("\n")

    companion object {
        private const val FIELDS = 11

        /** Reads [encode]'s form. Anything that does not parse gives an empty draft: never a made-up total. */
        fun decode(text: String?): WalkDraft {
            val f = text?.split('\n') ?: return WalkDraft()
            if (f.size != FIELDS) return WalkDraft()
            return try {
                WalkDraft(
                    picked = f[0].takeIf { it in WalkModel.PACES },
                    trueSteps = f[1],
                    before = f[2].ifEmpty { null }?.toInt(),
                    after = f[3].ifEmpty { null }?.toInt(),
                    beforeAge = f[4].ifEmpty { null }?.toLong(),
                    afterAge = f[5].ifEmpty { null }?.toLong(),
                    startDay = f[6].ifEmpty { null }?.let { LocalDate.parse(it) },
                    stopDay = f[7].ifEmpty { null }?.let { LocalDate.parse(it) },
                    session = f[8].split(';').filter { it.isNotEmpty() }.associate { e ->
                        val (pace, counts) = e.split('=')
                        val (t, r) = counts.split(',')
                        pace to SessionWalk(t.toInt(), r.toInt())
                    },
                    acted = f[9] == "1",
                    note = f[10],
                )
            } catch (e: Exception) {
                WalkDraft()
            }
        }
    }
}

/**
 * Keeps the walk while its screen is away (a bottom tab was tapped, the screen was left and opened again). It lives as
 * long as the app process; a rotation and a process restart go through [WalkDraft.encode]. Main thread only.
 */
object WalkDraftHolder {
    var current: WalkDraft = WalkDraft()
}
