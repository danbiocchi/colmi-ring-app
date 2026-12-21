package dev.ringlab.app

import dev.ringlab.app.gesture.android.ringInputName
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The ring's HID input nodes: hid-multitouch names them "<ring> Touchscreen" / "<ring> Consumer Control". */
class HidNameTest {
    @Test
    fun ringInputNodesMatchWithOrWithoutTheKernelSuffix() {
        assertTrue(ringInputName("R09_TEST", "R09_TEST"))
        assertTrue(ringInputName("R09_TEST Touchscreen", "R09_TEST"))
        assertTrue(ringInputName("R09_TEST Consumer Control", "R09_TEST"))
        assertFalse(ringInputName("R09_TEST1", "R09_TEST"))
        assertFalse(ringInputName("Other R09_TEST", "R09_TEST"))
        assertFalse(ringInputName(null, "R09_TEST"))
        assertFalse(ringInputName("R09_TEST", null))
        assertFalse(ringInputName("", ""))
    }
}
