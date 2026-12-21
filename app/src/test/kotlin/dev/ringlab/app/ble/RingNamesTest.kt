package dev.ringlab.app.ble

import dev.ringlab.core.Protocol
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class RingNamesTest {
    @Test
    fun personalR09NamesAreListedLikeTheGenericColmiName() {
        assertEquals("COLMI", RingNames.modelFromName("Alex's R09"))
        assertEquals("COLMI", RingNames.modelFromName("Sam's R09"))
        assertEquals("COLMI", RingNames.modelFromName("Someone R09 "))
        assertEquals(Protocol.ringModelFromName("COLMI Ring 2"), RingNames.modelFromName("COLMI Ring 2"))
    }

    @Test
    fun everyNameProtocolKnowsKeepsItsModel() {
        for (n in listOf("R09_1234", "COLMI R12_E00B", "R12_AB", "R11_X", "R11C_Y", "COLMI Ring 2")) {
            assertEquals(n, Protocol.ringModelFromName(n), RingNames.modelFromName(n))
        }
    }

    @Test
    fun otherNamesStayUnknown() {
        for (n in listOf(null, "", "R09", "MyR09", "Headphones", "R09 tracker", "Pixel Buds")) {
            assertNull(n, RingNames.modelFromName(n))
        }
    }

    // v0.14.1: the Ring 2 label (hardware RT12CR2_...) is no longer "R12".
    @Test
    fun theHardwareStringNamesTheModel() {
        assertEquals("Ring 2", RingNames.modelFromHardware("RT12CR2_V1.0"))
        assertEquals("R12", RingNames.modelFromHardware("RT11CR_V1.0"))
        assertEquals("R12", RingNames.modelFromHardware("R12_V1"))
        assertEquals("R09", RingNames.modelFromHardware("RT09CR2_V3.0"))
        assertEquals("R09", RingNames.modelFromHardware(" RT09CR2_V3.0 "))
        for (h in listOf(null, "", "  ", "RT12COL_V1.0", "RT11X", "R11_V1", "XYZ")) {
            assertNull(h, RingNames.modelFromHardware(h))
        }
    }

    @Test
    fun theOnlyModelCheckWithAnEffectIsUnchanged() {
        // Temperature is allowed for "R09" only; the new rule must say "R09" exactly where the frozen rule does.
        for (h in listOf("RT09CR2_V3.0", "R09_X", "RT09", "RT12CR2_V1.0", "RT11CR_V1.0", "R12", "R11", "RT12COL_V1.0", "", null)) {
            assertEquals(h, Protocol.ringModelFromHardware(h) == "R09", RingNames.modelFromHardware(h) == "R09")
        }
    }

    @Test
    fun theConnectionAsksTheNewRule() {
        val src = dev.ringlab.app.ui.SourceTree.file("app/src/main/kotlin/dev/ringlab/app/ble/RingConnection.kt").readText()
        kotlin.test.assertTrue("RingNames.modelFromHardware(hardware) ?: RingNames.modelFromName(name)" in src)
    }
}
