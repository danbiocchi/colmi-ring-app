package dev.ringlab.app.nav

import java.net.URLClassLoader
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Regression for the v0.7 crash on the phone (NullPointerException in Dest.parse): the route list was built while
 * the JVM was still creating the first screen object the app touched, so that entry was null. Which object came
 * first depended on the tap, so some screens crashed and others did not.
 *
 * Each case loads the nav classes in a fresh class loader, touches one screen object first (as the app may), and
 * then checks that every route still parses. A shared test JVM cannot show this: whichever test ran first fixed
 * the order for all of them.
 */
class DestInitOrderTest {
    private val objectNames = listOf(
        "Home", "Limits", "Gestures", "Live", "RawSignal", "Rings", "RingDetail", "PickRing", "Settings", "Data",
        "Developer", "CountedWalk", "References", "Profile", "ResetUsual", "TrustLegend",
    )

    private fun freshLoader(): ClassLoader {
        val urls = listOf(Dest::class.java, Unit::class.java)
            .map { it.protectionDomain.codeSource.location }
            .distinct()
            .toTypedArray()
        // Parent null: only the JDK's own classes are shared, so the nav classes start uninitialised.
        return URLClassLoader(urls, null)
    }

    @Test
    fun everyRouteParsesWhicheverScreenIsTouchedFirst() {
        for (first in objectNames + listOf("Health", "Companion")) {
            val loader = freshLoader()
            Class.forName("dev.ringlab.app.nav.Dest\$$first", true, loader)
            val companionClass = Class.forName("dev.ringlab.app.nav.Dest\$Companion", true, loader)
            val companion = Class.forName("dev.ringlab.app.nav.Dest", true, loader).getField("Companion").get(null)
            val fixed = companionClass.getMethod("getFIXED").invoke(companion) as List<*>
            assertTrue(fixed.none { it == null }, "a route entry is null when Dest.$first is touched first")
            val parse = companionClass.getMethod("parse", String::class.java)
            val route = Class.forName("dev.ringlab.app.nav.Dest", true, loader).getMethod("route")
            for (d in fixed) {
                val r = route.invoke(d) as String
                assertEquals(d, parse.invoke(companion, r), "parse(\"$r\") after touching Dest.$first first")
            }
        }
    }
}
