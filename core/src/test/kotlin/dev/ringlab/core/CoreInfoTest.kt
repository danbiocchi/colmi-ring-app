package dev.ringlab.core

import kotlin.test.Test
import kotlin.test.assertEquals

class CoreInfoTest {
    @Test
    fun nameIsRinglab() {
        assertEquals("ringlab", CoreInfo.NAME)
    }
}
