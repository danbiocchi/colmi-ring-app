package dev.ringlab.core.science

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnusualNightTest {
    private fun n(day: Long, rhr: Double, eligible: Boolean = true, excluded: Boolean = false, annotation: String? = null) =
        RhrNight(day, rhr, eligible, excluded, annotation)

    /** Eligible nights 1..count at 51/52/53 (median 52). */
    private fun base(count: Int = 31) = (1L..count).map { n(it, 51.0 + (it % 3)) }

    private fun flag(history: List<RhrNight>, day: Long, epoch: Long? = null) = UnusualNightCalc.classify(history, day, epoch)

    @Test
    fun learningUnderThirty() {
        val h = (1L..29L).map { n(it, 52.0) } + n(30, 60.0)
        val r = flag(h, 30)
        assertEquals(NightFlag.LEARNING, r.flag)
        assertEquals(29, r.baselineNights)
        assertEquals(NightFlag.GREEN, flag((1L..30L).map { n(it, 52.0) } + n(31, 52.0), 31).flag)
    }

    @Test
    fun colourThresholds() {
        val h = base()
        fun tonight(v: Double) = flag(h + n(32, v), 32)
        assertEquals(NightFlag.GREEN, tonight(54.9).flag)
        assertEquals(2.9, tonight(54.9).delta!!, 1e-9)
        assertEquals(NightFlag.YELLOW, tonight(55.0).flag)
        assertEquals(NightFlag.YELLOW, tonight(56.0).flag, "+4 on a single night is yellow")
        assertEquals(NightFlag.GREEN, tonight(40.0).flag)
    }

    @Test
    fun redNeedsTwoConsecutiveNights() {
        val h = base() + n(32, 56.0) + n(33, 56.0)
        assertEquals(NightFlag.YELLOW, flag(h, 32).flag)
        assertEquals(NightFlag.RED, flag(h, 33).flag)
        val gap = base() + n(32, 56.0) + n(34, 56.0)
        assertEquals(NightFlag.YELLOW, flag(gap, 34).flag, "a missing night breaks the run")
        val prevIneligible = base() + n(32, 56.0, eligible = false) + n(33, 56.0)
        assertEquals(NightFlag.YELLOW, flag(prevIneligible, 33).flag)
    }

    @Test
    fun excludedNightsStayOutOfTheReference() {
        val h = base() + (40L..49L).map { n(it, 70.0, excluded = true) } + n(50, 55.5)
        val r = flag(h, 50)
        assertEquals(31, r.baselineNights)
        assertEquals(3.5, r.delta!!, 1e-9)
        assertEquals(NightFlag.YELLOW, r.flag)
        // epoch: nights before the epoch start are not counted
        assertEquals(NightFlag.LEARNING, flag(h, 50, epoch = 10).flag)
    }

    @Test
    fun ineligibleNightIsNoDataWhateverItsValue() {
        for (v in listOf(45.0, 52.0, 70.0)) {
            val r = flag(base() + n(32, v, eligible = false), 32)
            assertEquals(NightFlag.NO_DATA, r.flag, "value $v")
            assertNull(r.delta)
        }
        assertEquals(NightFlag.NO_DATA, flag(base(), 32).flag)
    }

    @Test
    fun illnessNightAndCarryOverAreAnnotatedAndDoNotMakeTheNextNightRed() {
        val h = base() +
            n(32, 58.0, excluded = true, annotation = "tagged illness") +
            n(33, 57.0, excluded = true, annotation = "after illness tag of 1970-02-01") +
            n(34, 56.0)
        val r32 = flag(h, 32)
        assertEquals(NightFlag.ANNOTATED, r32.flag)
        assertEquals(6.0, r32.delta!!, 1e-9)
        assertEquals("tagged illness", r32.annotation)
        assertEquals(NightFlag.ANNOTATED, flag(h, 33).flag)
        assertEquals(NightFlag.YELLOW, flag(h, 34).flag)
        assertEquals(31, flag(h, 34).baselineNights)
        // a non-carry-over exclusion (alcohol) is coloured normally
        val alcohol = base() + n(32, 56.0, excluded = true, annotation = "tagged alcohol") + n(33, 56.0)
        assertEquals(NightFlag.YELLOW, flag(alcohol, 32).flag)
        assertEquals(NightFlag.RED, flag(alcohol, 33).flag)
    }

    @Test
    fun elevatedRun() {
        val h = base() + n(32, 56.0) + n(33, 52.0) + n(34, 56.0) + n(35, 56.0)
        assertTrue(flag(h, 35).elevatedRun)
        assertFalse(flag(h, 33).elevatedRun)
        val once = base() + n(32, 52.0) + n(33, 52.0) + n(34, 56.0) + n(35, 56.0)
        assertFalse(flag(once, 35).elevatedRun)
    }

    @Test
    fun elevatedRunGivesTheExactCountOfTheLastFiveNights() {
        val three = base() + n(32, 56.0) + n(33, 52.0) + n(34, 56.0) + n(35, 56.0)
        assertEquals(3, flag(three, 35).elevatedNights)
        val five = base() + n(32, 56.0) + n(33, 56.0) + n(34, 56.0) + n(35, 56.0) + n(36, 56.0)
        assertEquals(5, flag(five, 36).elevatedNights)
        val once = base() + n(32, 52.0) + n(33, 52.0) + n(34, 56.0) + n(35, 56.0)
        assertNull(flag(once, 35).elevatedNights)
    }

    @Test
    fun corroborating() {
        assertEquals(listOf(Metrics.LN_RMSSD, Metrics.TEMP, Metrics.BREATHING), UnusualNightCalc.corroborating(-1.5, 1.5, 1.6))
        assertEquals(emptyList(), UnusualNightCalc.corroborating(-1.4, 1.4, null))
        assertEquals(listOf(Metrics.TEMP), UnusualNightCalc.corroborating(null, 2.0, null))
    }
}
