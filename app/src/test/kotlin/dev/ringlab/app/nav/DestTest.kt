package dev.ringlab.app.nav

import java.time.LocalDate
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class DestTest {
    private val all: List<Dest> = Dest.FIXED + listOf(
        Dest.DayDetail(LocalDate.of(2026, 12, 4)), Dest.DayDetail(LocalDate.of(2024, 2, 29)),
        Dest.MetricTrend("rhr"), Dest.MetricTrend("sleep_tib"), Dest.MetricTrend("a/b c"),
    )

    @Test
    fun everyRouteRoundTrips() {
        for (d in all) assertEquals(d, Dest.parse(d.route()), d.route())
    }

    @Test
    fun routesAreDistinctAndPlain() {
        val routes = all.map { it.route() }
        assertEquals(routes.size, routes.toSet().size, "two destinations share a route: $routes")
        assertEquals("day/2026-12-04", Dest.DayDetail(LocalDate.of(2026, 12, 4)).route())
        assertEquals("health/calendar", Dest.Health().route())
        assertEquals("metric/rhr", Dest.MetricTrend("rhr").route())
        assertEquals("home", Dest.Home.route())
    }

    @Test
    fun theFixedListHoldsEveryDestinationWithoutAParameter() {
        // 16 destination objects plus the four Health sections
        assertEquals(20, Dest.FIXED.size)
        assertEquals(HealthSection.entries.toSet(), Dest.FIXED.filterIsInstance<Dest.Health>().map { it.section }.toSet())
        for (o in listOf(
            Dest.Home, Dest.Limits, Dest.Gestures, Dest.Live, Dest.RawSignal, Dest.Rings, Dest.RingDetail, Dest.PickRing,
            Dest.Settings, Dest.Data, Dest.Developer, Dest.CountedWalk, Dest.References, Dest.Profile, Dest.ResetUsual,
            Dest.TrustLegend,
        )) assertTrue(o in Dest.FIXED, "$o")
    }

    @Test
    fun whatIsNotARouteParsesToNull() {
        for (bad in listOf(null, "", "nowhere", "day/", "day/2026-13-40", "day/yesterday", "metric/", "metric/  ", "health/", "health/sleep", "Home")) {
            assertNull(Dest.parse(bad), "$bad")
        }
    }

    @Test
    fun theTabOfEachDestination() {
        val expected = mapOf(
            Dest.Home to Tab.HOME,
            Dest.Health(HealthSection.CALENDAR) to Tab.HEALTH, Dest.Health(HealthSection.TRENDS) to Tab.HEALTH,
            Dest.Health(HealthSection.ACTIVATION) to Tab.HEALTH, Dest.Health(HealthSection.TAGS) to Tab.HEALTH,
            Dest.DayDetail(LocalDate.of(2026, 12, 4)) to Tab.HEALTH, Dest.MetricTrend("rhr") to Tab.HEALTH, Dest.Limits to Tab.HEALTH,
            Dest.Gestures to Tab.GESTURES,
            Dest.Live to Tab.LIVE, Dest.RawSignal to Tab.LIVE,
            Dest.Rings to Tab.RINGS, Dest.RingDetail to Tab.RINGS, Dest.PickRing to Tab.RINGS, Dest.Settings to Tab.RINGS,
            Dest.Data to Tab.RINGS, Dest.Developer to Tab.RINGS, Dest.CountedWalk to Tab.RINGS, Dest.References to Tab.RINGS,
            Dest.Profile to Tab.RINGS, Dest.ResetUsual to Tab.RINGS, Dest.TrustLegend to Tab.RINGS,
        )
        // every destination of the test is covered
        assertEquals(all.map { it::class }.toSet(), expected.keys.map { it::class }.toSet())
        for ((dest, tab) in expected) assertEquals(tab, dest.tab, dest.route())
    }

    @Test
    fun tabRootsAndTheirOrder() {
        assertEquals(listOf("Home", "Health", "Gestures", "Live", "Rings"), Tab.entries.map { it.label })
        assertEquals(Dest.Home, Tab.HOME.root)
        assertEquals(Dest.Health(HealthSection.CALENDAR), Tab.HEALTH.root)
        assertEquals(Dest.Gestures, Tab.GESTURES.root)
        assertEquals(Dest.Live, Tab.LIVE.root)
        assertEquals(Dest.Rings, Tab.RINGS.root)
        for (tab in Tab.entries) {
            assertEquals(tab, tab.root.tab)
            assertTrue(tab.root.isRoot)
        }
        // every Health section is the tab's root screen (chips, no back arrow); pushed screens are not roots
        assertTrue(Dest.Health(HealthSection.TAGS).isRoot)
        for (pushed in all.filterNot { it is Dest.Health || it == it.tab.root }) assertFalse(pushed.isRoot, pushed.route())
    }

    @Test
    fun theHealthChipsOfTheDesign() {
        assertEquals(listOf("Calendar", "Trends", "Activation", "Tags"), HealthSection.entries.map { it.label })
    }
}
