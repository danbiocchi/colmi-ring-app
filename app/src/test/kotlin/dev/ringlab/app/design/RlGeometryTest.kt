package dev.ringlab.app.design

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class RlGeometryTest {
    private fun near(expected: Float, actual: Float) = assertEquals(expected, actual, 1e-4f)

    @Test
    fun minutesOfReadsLocalTimesOnly() {
        assertEquals(0, RlGeometry.minutesOf("00:00"))
        assertEquals(23 * 60 + 42, RlGeometry.minutesOf("23:42"))
        assertEquals(7 * 60 + 8, RlGeometry.minutesOf(" 07:08 "))
        for (bad in listOf(null, "", "7", "24:00", "12:60", "ab:cd", "1:2:3", "-1:00")) assertNull(RlGeometry.minutesOf(bad), "$bad")
    }

    @Test
    fun aNightOnTheNineToNineAxis() {
        // 23:42 to 07:08 on 21:00..09:00 (720 minutes): 162 and 608 minutes after the axis start
        val s = assertNotNull(RlGeometry.timeSpan("23:42", "07:08"))
        near(162f / 720f, s.start)
        near(608f / 720f, s.end)
        near(446f / 720f, s.width)
    }

    @Test
    fun aStretchIsClippedToTheAxisAndNeverInvented() {
        // began before the axis starts
        val early = assertNotNull(RlGeometry.timeSpan("20:30", "06:00"))
        near(0f, early.start)
        near(540f / 720f, early.end)
        // ends after the axis ends
        val late = assertNotNull(RlGeometry.timeSpan("01:00", "10:30"))
        near(240f / 720f, late.start)
        near(1f, late.end)
        // wholly outside the axis, or unreadable: nothing is drawn
        assertNull(RlGeometry.timeSpan("12:00", "15:00"))
        assertNull(RlGeometry.timeSpan("10:00", "20:00"))
        assertNull(RlGeometry.timeSpan("23:00", "23:00"))
        assertNull(RlGeometry.timeSpan(null, "07:00"))
        assertNull(RlGeometry.timeSpan("23:00", "x"))
        assertNull(RlGeometry.timeSpan("23:00", "07:00", hours = 0))
    }

    @Test
    fun aGapInsideTheNight() {
        val g = assertNotNull(RlGeometry.timeSpan("02:10", "03:40"))
        near(310f / 720f, g.start)
        near(400f / 720f, g.end)
    }

    @Test
    fun axisLabelsOfTheDesign() {
        assertEquals(listOf("21", "00", "03", "06", "09"), RlGeometry.axisLabels())
        assertEquals(listOf("18", "22", "02", "06"), RlGeometry.axisLabels(axisStartHour = 18, hours = 12, step = 4))
    }

    @Test
    fun filledSegmentsNeverExceedTheNeedOrGoBelowZero() {
        assertEquals(0, RlGeometry.filledSegments(0, 14))
        assertEquals(9, RlGeometry.filledSegments(9, 14))
        assertEquals(14, RlGeometry.filledSegments(40, 14))
        assertEquals(0, RlGeometry.filledSegments(-3, 14))
        assertEquals(0, RlGeometry.filledSegments(5, 0))
        assertEquals(0, RlGeometry.filledSegments(5, -2))
    }

    @Test
    fun theUsualBandIsCentredAndAValueOneSpreadAwaySitsOnItsEdge() {
        val at = assertNotNull(RlGeometry.usualBar(54.0, 2.0, 54.0))
        near(RlGeometry.BAND_START, at.band.start)
        near(RlGeometry.BAND_END, at.band.end)
        near(0.5f, at.marker.start)
        near(0.5f, at.marker.end)
        assertFalse(at.pinned)
        val above = assertNotNull(RlGeometry.usualBar(54.0, 2.0, 56.0))
        near(RlGeometry.BAND_END, above.marker.start)
        val below = assertNotNull(RlGeometry.usualBar(54.0, 2.0, 52.0))
        near(RlGeometry.BAND_START, below.marker.start)
    }

    @Test
    fun aRoughEstimateIsARangeAndItsEndsMayComeInAnyOrder() {
        val r = assertNotNull(RlGeometry.usualBar(410.0, 20.0, 390.0, 420.0))
        near(0.35f, r.marker.start)
        near(0.575f, r.marker.end)
        assertEquals(r, RlGeometry.usualBar(410.0, 20.0, 420.0, 390.0))
    }

    @Test
    fun aFarValueIsPinnedToTheEdgeAndSaysSo() {
        val far = assertNotNull(RlGeometry.usualBar(54.0, 2.0, 70.0))
        near(1f, far.marker.end)
        assertTrue(far.pinned)
        val low = assertNotNull(RlGeometry.usualBar(54.0, 2.0, 30.0))
        near(0f, low.marker.start)
        assertTrue(low.pinned)
    }

    @Test
    fun withoutAUsualOrAValueTheBarStaysEmpty() {
        assertNull(RlGeometry.usualBar(null, 2.0, 54.0))
        assertNull(RlGeometry.usualBar(54.0, null, 54.0))
        assertNull(RlGeometry.usualBar(54.0, 0.0, 54.0))
        assertNull(RlGeometry.usualBar(54.0, -1.0, 54.0))
        assertNull(RlGeometry.usualBar(54.0, 2.0, null))
        assertNull(RlGeometry.usualBar(54.0, 2.0, 54.0, null))
        assertNull(RlGeometry.usualBar(54.0, Double.NaN, 54.0))
        assertNull(RlGeometry.usualBar(Double.NaN, 2.0, 54.0))
        assertNull(RlGeometry.usualBar(54.0, 2.0, Double.NaN))
    }

    @Test
    fun chartHeightsStayInsideTheChart() {
        near(0f, RlGeometry.yFraction(48.0, 48.0, 62.0))
        near(1f, RlGeometry.yFraction(62.0, 48.0, 62.0))
        near(0.5f, RlGeometry.yFraction(55.0, 48.0, 62.0))
        near(1f, RlGeometry.yFraction(90.0, 48.0, 62.0))
        near(0f, RlGeometry.yFraction(10.0, 48.0, 62.0))
        near(0.5f, RlGeometry.yFraction(55.0, 60.0, 60.0))
    }

    @Test
    fun chartColumns() {
        val c = assertNotNull(RlGeometry.column(3, 14))
        near(3f / 14f, c.start)
        near(4f / 14f, c.end)
        assertNull(RlGeometry.column(14, 14))
        assertNull(RlGeometry.column(-1, 14))
        assertNull(RlGeometry.column(0, 0))
    }

    @Test
    fun batteryFraction() {
        assertNull(RlGeometry.percentFraction(null))
        near(0.62f, RlGeometry.percentFraction(62)!!)
        near(1f, RlGeometry.percentFraction(130)!!)
        near(0f, RlGeometry.percentFraction(-5)!!)
    }
}
