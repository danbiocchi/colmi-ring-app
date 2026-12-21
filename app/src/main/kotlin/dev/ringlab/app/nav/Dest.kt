package dev.ringlab.app.nav

import java.time.LocalDate

/** The five bottom tabs, in bar order. */
enum class Tab(val label: String) {
    HOME("Home"), HEALTH("Health"), GESTURES("Gestures"), LIVE("Live"), RINGS("Rings");

    /** The screen a tab opens on. */
    val root: Dest
        get() = when (this) {
            HOME -> Dest.Home
            HEALTH -> Dest.Health()
            GESTURES -> Dest.Gestures
            LIVE -> Dest.Live
            RINGS -> Dest.Rings
        }
}

/** The chips of the Health tab. */
enum class HealthSection(val label: String, val key: String) {
    CALENDAR("Calendar", "calendar"), TRENDS("Trends", "trends"), ACTIVATION("Activation", "activation"), TAGS("Tags", "tags"),
}

/**
 * One screen of the app. Hand-rolled navigation: the shell keeps a back stack of [route] strings (saveable) and
 * restores each with [parse]. [tab] is the bottom tab that is highlighted while the screen shows.
 */
sealed interface Dest {
    val tab: Tab

    /** "day/2026-12-04"; [parse] restores it. */
    fun route(): String

    /** True for the five tab roots (no back arrow). */
    val isRoot: Boolean get() = this == tab.root || this is Health

    data object Home : Dest {
        override val tab get() = Tab.HOME
        override fun route() = "home"
    }

    data class Health(val section: HealthSection = HealthSection.CALENDAR) : Dest {
        override val tab get() = Tab.HEALTH
        override fun route() = "health/${section.key}"
    }

    /** The night that ends on [day]. */
    data class DayDetail(val day: LocalDate) : Dest {
        override val tab get() = Tab.HEALTH
        override fun route() = "day/$day"
    }

    data class MetricTrend(val metric: String) : Dest {
        override val tab get() = Tab.HEALTH
        override fun route() = "metric/$metric"
    }

    /** Locked features, data honesty, what the ring cannot measure. */
    data object Limits : Dest {
        override val tab get() = Tab.HEALTH
        override fun route() = "limits"
    }

    data object Gestures : Dest {
        override val tab get() = Tab.GESTURES
        override fun route() = "gestures"
    }

    data object Live : Dest {
        override val tab get() = Tab.LIVE
        override fun route() = "live"
    }

    data object RawSignal : Dest {
        override val tab get() = Tab.LIVE
        override fun route() = "raw"
    }

    data object Rings : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "rings"
    }

    data object RingDetail : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "ring"
    }

    data object PickRing : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "pick"
    }

    data object Settings : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "settings"
    }

    data object Data : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "data"
    }

    data object Developer : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "developer"
    }

    data object CountedWalk : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "walk"
    }

    data object References : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "references"
    }

    data object Profile : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "profile"
    }

    data object ResetUsual : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "reset"
    }

    data object TrustLegend : Dest {
        override val tab get() = Tab.RINGS
        override fun route() = "legend"
    }

    companion object {
        /**
         * Every destination without a parameter, plus the four Health sections. A getter, not a stored list: a
         * stored list was built while the JVM was still creating whichever screen object was touched first, so that
         * entry was null and [parse] crashed (v0.7 phone crash; DestInitOrderTest).
         */
        val FIXED: List<Dest> get() = listOf(
            Home, Limits, Gestures, Live, RawSignal, Rings, RingDetail, PickRing, Settings, Data, Developer,
            CountedWalk, References, Profile, ResetUsual, TrustLegend,
        ) + HealthSection.entries.map { Health(it) }

        /** The destination of [route], or null when the text is not a route (the shell then shows the tab root). */
        fun parse(route: String?): Dest? {
            if (route == null) return null
            FIXED.firstOrNull { it.route() == route }?.let { return it }
            return when {
                route.startsWith("day/") -> try {
                    DayDetail(LocalDate.parse(route.removePrefix("day/")))
                } catch (e: java.time.format.DateTimeParseException) {
                    null
                }
                route.startsWith("metric/") -> route.removePrefix("metric/").takeIf { it.isNotBlank() }?.let { MetricTrend(it) }
                else -> null
            }
        }
    }
}
