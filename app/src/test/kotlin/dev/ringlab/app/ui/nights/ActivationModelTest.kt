package dev.ringlab.app.ui.nights

import dev.ringlab.app.ui.FakeScience
import dev.ringlab.app.ui.HealthModel
import dev.ringlab.app.ui.HealthView
import dev.ringlab.app.ui.Said.saidAll
import dev.ringlab.app.ui.nights.NightsFixture.night
import dev.ringlab.app.ui.nights.NightsFixture.today
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** Health, Activation chip: locked cards with the gate words, the two switches, no timeline. */
class ActivationModelTest {
    private fun view(rawPassed: Boolean = false): ActivationView {
        val f = FakeScience(rawPassed = rawPassed, nightOf = { night(it) })
        return ActivationModel.of(HealthModel.build(f, 1, today)).also { saidAll(it.allText()) }
    }

    @Test
    fun threeLockedFeaturesWithTheGateWordsAndNoNumberOfTheirOwn() {
        val v = view()
        assertTrue(v.ready)
        assertEquals(listOf("HRV", "Breathing rate", "Body activation"), v.locked.map { it.title })
        for (f in v.locked) {
            assertTrue(f.text.startsWith("Locked: needs a 25 Hz raw capture"), f.text)
            assertTrue("So far: about 1.0 samples per second" in f.text, f.text)
        }
        assertEquals("Body activation", v.overline)
        assertEquals("pattern guess", v.badge)
        // The lock is the card's lock row; the note says only what the feature would be.
        assertEquals("A pattern guess, not a measurement.", v.note)
    }

    @Test
    fun theSwitchesCannotBeMovedWhileTheCaptureIsLocked() {
        val v = view()
        assertEquals(listOf(HealthModel.EXP_BREATHING, HealthModel.EXP_ACTIVATION), v.switches.map { it.feature })
        assertEquals(listOf("Breathing rate (experimental)", "Body activation (experimental)"), v.switches.map { it.label })
        assertTrue(v.switches.none { it.enabled || it.on })
        // The lock is said once, in the card's lock row; the switches carry no "locked" sub.
        assertTrue(v.switches.all { it.sub == null })
    }

    @Test
    fun theSwitchesOpenWithTheGate() {
        val v = view(rawPassed = true)
        assertTrue(v.switches.all { it.enabled })
        assertTrue(v.switches.all { it.sub == null })
    }

    @Test
    fun beforeTheViewIsBuiltNothingIsClaimed() {
        val v = ActivationModel.of(HealthView())
        assertFalse(v.ready)
        assertTrue(v.switches.isEmpty())
        // A missing line still reads as locked, never as a value.
        // The need is the gate's fixed words (GateFormat.RAW_NEED); nothing about what was captured is claimed.
        assertEquals(List(3) { ActivationModel.LOCKED_FALLBACK }, v.locked.map { it.text })
        assertNull(v.switches.firstOrNull())
    }
}
