package dev.ringlab.app

import android.view.KeyEvent
import dev.ringlab.app.gesture.ActionContext
import dev.ringlab.app.gesture.ActionResult
import dev.ringlab.app.gesture.Engine
import dev.ringlab.app.gesture.GestureBinding
import dev.ringlab.app.gesture.GestureEvent
import dev.ringlab.app.gesture.GestureKind
import dev.ringlab.app.gesture.GestureSettings
import dev.ringlab.app.gesture.QuietHours
import dev.ringlab.app.gesture.Requirement
import dev.ringlab.app.gesture.RingTransport
import dev.ringlab.app.gesture.actions.DefaultActionRegistry
import dev.ringlab.app.gesture.actions.MediaKeyAction
import dev.ringlab.app.gesture.engine.ActionIds
import dev.ringlab.app.gesture.engine.GestureSettingsCodec
import dev.ringlab.app.gesture.engine.GestureStrokes
import dev.ringlab.app.gesture.engine.Resolver
import dev.ringlab.app.gesture.engine.TapModes
import dev.ringlab.app.gesture.ui.requirementChips
import dev.ringlab.app.gesture.ui.withBinding
import dev.ringlab.core.Protocol
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class ResolverTest {
    private val reg = fakeRegistry().first
    private val resolver = Resolver(reg)

    @Test
    fun perAppBindingWinsOverTheDefault() {
        val s = GestureSettings(
            bindings = listOf(
                GestureBinding(GestureKind.TAP, ActionIds.MEDIA_NEXT),
                GestureBinding(GestureKind.TAP, ActionIds.FEED_NEXT, setOf("com.tiktok")),
                GestureBinding(GestureKind.TAP, ActionIds.PAGE_NEXT, setOf("com.reader")),
            ),
        )
        assertEquals(ActionIds.FEED_NEXT, resolver.action(s, GestureKind.TAP, "com.tiktok")?.id)
        assertEquals(ActionIds.PAGE_NEXT, resolver.action(s, GestureKind.TAP, "com.reader")?.id)
        assertEquals(ActionIds.MEDIA_NEXT, resolver.action(s, GestureKind.TAP, "com.other")?.id)
        assertEquals(ActionIds.MEDIA_NEXT, resolver.action(s, GestureKind.TAP, null)?.id)
        assertNull(resolver.action(s, GestureKind.SHAKE, null))
        assertFalse(resolver.doubleBound(s, null))
        val withDouble = s.copy(bindings = s.bindings + GestureBinding(GestureKind.DOUBLE_TAP, ActionIds.MEDIA_PLAY_PAUSE))
        assertTrue(resolver.doubleBound(withDouble, "com.x"))
    }

    @Test
    fun unknownActionIdResolvesToNothing() {
        val s = GestureSettings(bindings = listOf(GestureBinding(GestureKind.TAP, "gone.action")))
        assertNull(resolver.action(s, GestureKind.TAP, null))
    }

    @Test
    fun transportDefaultsToTheAppEventMode() {
        assertEquals(10, resolver.transport(GestureSettings(), null, true).mode)
        assertEquals(7, resolver.transport(GestureSettings(appEventMode = 7), null, true).mode)
        // A stored value off the allow-list falls back to 10.
        assertEquals(10, resolver.transport(GestureSettings(appEventMode = 2), null, true).mode)
    }

    @Test
    fun cameraPhoneUsesHid5OnlyInACameraAppWithTheInputDevicePresent() {
        val s = GestureSettings(bindings = listOf(GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE)))
        assertEquals(5, resolver.transport(s, CAMERA_PKG, true).mode)
        assertEquals(RingTransport.Hid(5), resolver.transport(s, CAMERA_PKG, true).transport)
        assertEquals(10, resolver.transport(s, "com.other", true).mode)
        val absent = resolver.transport(s, CAMERA_PKG, false)
        assertEquals(10, absent.mode)
        assertTrue(absent.hidAbsent)
        // "always HID" without a11y: every app.
        assertEquals(5, resolver.transport(s.copy(cameraPhoneAlwaysHid = true), null, true).mode)
    }

    @Test
    fun hidTransportsOffTheAllowListAreNeverChosen() {
        val swipe = FakeAction("x.swipe", transportFn = { _, _ -> RingTransport.Hid(2) })
        val stub = FakeAction("x.stub", transportFn = { _, _ -> RingTransport.Hid(9) })
        val r = Resolver(DefaultActionRegistry(listOf(swipe, stub)))
        for (id in listOf("x.swipe", "x.stub")) {
            val d = r.transport(GestureSettings(bindings = listOf(GestureBinding(GestureKind.TAP, id))), null, true)
            assertEquals(10, d.mode, id)
        }
    }

    @Test
    fun ringOnlyModes() {
        fun mode(id: String) = resolver.transport(
            GestureSettings(engine = Engine.RING_ONLY, bindings = listOf(GestureBinding(GestureKind.TAP, id))),
            null,
            false,
        )
        assertEquals(1, mode(ActionIds.MEDIA_NEXT).mode)
        assertEquals(6, mode(ActionIds.MEDIA_PLAY_PAUSE).mode)
        assertEquals(5, mode(ActionIds.CAMERA_PHONE).mode)
        for (id in listOf(ActionIds.MEDIA_PREVIOUS, ActionIds.FEED_NEXT, ActionIds.PAGE_NEXT, ActionIds.CAMERA_RINGLAB)) {
            assertEquals(0, mode(id).mode, id)
            assertTrue(mode(id).unsupported, id)
        }
    }

    @Test
    fun everyModeTheEngineCanChooseIsOnTheProtocolAllowList() {
        // The protocol allow-list: 00, 01, 05, 06, 07, 0A, nothing else.
        assertEquals(setOf(0, 1, 5, 6, 7, 10), TapModes.ALLOWED)
        TapModes.ALLOWED.forEach { Protocol.tapModeWriteRequest(it) }
        for (m in listOf(2, 3, 4, 8, 9, 11, 255)) {
            assertFailsWith<Exception>("mode $m") { Protocol.tapModeWriteRequest(m) }
        }
    }

    @Test
    fun requirements() {
        val media = GestureSettings()
        assertEquals(setOf(Requirement.BLUETOOTH, Requirement.SERVICE), resolver.hardRequirements(media))
        val feed = GestureSettings(bindings = listOf(GestureBinding(GestureKind.TAP, ActionIds.FEED_NEXT)))
        assertEquals(setOf(Requirement.BLUETOOTH, Requirement.SERVICE, Requirement.ACCESSIBILITY), resolver.hardRequirements(feed))
        val ringOnly = GestureSettings(engine = Engine.RING_ONLY)
        assertEquals(setOf(Requirement.BLUETOOTH, Requirement.BOND_HID), resolver.hardRequirements(ringOnly))
        val rel = resolver.relevantRequirements(media)
        assertTrue(Requirement.NOTIFICATIONS in rel && Requirement.BATTERY_UNRESTRICTED in rel)
        assertFalse(Requirement.SCREEN_ON_UNLOCKED in rel)
        assertFalse(Requirement.CAMERA_PERMISSION in rel)
        // A shake binding counts only while shake is on.
        val shake = media.copy(bindings = media.bindings + GestureBinding(GestureKind.SHAKE, ActionIds.CAMERA_RINGLAB))
        assertFalse(Requirement.CAMERA_PERMISSION in resolver.hardRequirements(shake))
        assertTrue(Requirement.CAMERA_PERMISSION in resolver.hardRequirements(shake.copy(shakeEnabled = true)))
    }

    // ---------------------------------------------------------------- the real v1 registry

    @Test
    fun registryIdsAreUniqueAndStable() {
        val r = realRegistry()
        assertEquals(
            listOf(
                "media.next", "media.previous", "media.play_pause",
                "feed.next", "feed.previous", "page.next",
                "camera.ringlab", "camera.phone",
            ),
            r.all().map { it.id },
        )
        assertEquals(r.all().size, r.all().map { it.id }.toSet().size)
        r.all().forEach { assertEquals(it, r.byId(it.id)) }
        assertFailsWith<IllegalArgumentException> {
            DefaultActionRegistry(listOf(FakeAction("a"), FakeAction("a")))
        }
    }

    @Test
    fun realActionsBehave() = runTest {
        val p = FakePlatform()
        val r = realRegistry(p)
        val ctx = ActionContext(GestureEvent(GestureKind.TAP, "", 0), "com.music", screenOnUnlocked = true)
        assertEquals(ActionResult.Ok, r.byId(ActionIds.MEDIA_NEXT)!!.execute(ctx))
        assertEquals(ActionResult.Ok, r.byId(ActionIds.MEDIA_PLAY_PAUSE)!!.execute(ctx))
        assertEquals(listOf(KeyEvent.KEYCODE_MEDIA_NEXT, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE), p.keys)
        assertEquals(ActionResult.Ok, r.byId(ActionIds.FEED_NEXT)!!.execute(ctx))
        assertEquals(GestureStrokes.FEED_NEXT, p.strokes.single())
        assertEquals(ActionResult.Skipped("locked"), r.byId(ActionIds.PAGE_NEXT)!!.execute(ctx.copy(screenOnUnlocked = false)))
        val cam = r.byId(ActionIds.CAMERA_PHONE)!!
        assertEquals(RingTransport.Hid(5), cam.transport(CAMERA_PKG, 10))
        assertEquals(RingTransport.AppEvents(10), cam.transport("com.music", 10))
        assertEquals(ActionResult.Skipped("not_camera_app"), cam.execute(ctx))
        assertEquals(ActionResult.Skipped("hid_absent"), cam.execute(ctx.copy(foregroundPkg = CAMERA_PKG)))
        assertEquals(KeyEvent.KEYCODE_MEDIA_PREVIOUS, (r.byId(ActionIds.MEDIA_PREVIOUS) as MediaKeyAction).keyCode)
    }

    @Test
    fun strokesStayOnScreenAndReverse() {
        assertEquals(GestureStrokes.FEED_NEXT.fromY, GestureStrokes.FEED_PREVIOUS.toY)
        assertTrue(GestureStrokes.FEED_NEXT.fromY > GestureStrokes.FEED_NEXT.toY) // swipe up
        assertTrue(GestureStrokes.PAGE_NEXT.fromX > GestureStrokes.PAGE_NEXT.toX) // right to left
        assertEquals(150L, GestureStrokes.SWIPE_MS)
    }

    @Test
    fun pickerChips() {
        val r = realRegistry()
        assertTrue("Works with screen off" in requirementChips(r.byId(ActionIds.MEDIA_NEXT)!!))
        assertTrue("Needs Accessibility" in requirementChips(r.byId(ActionIds.FEED_NEXT)!!))
        assertTrue("Pair once" in requirementChips(r.byId(ActionIds.CAMERA_PHONE)!!))
        assertTrue("Camera permission" in requirementChips(r.byId(ActionIds.CAMERA_RINGLAB)!!))
        val b = withBinding(listOf(GestureBinding(GestureKind.TAP, "a"), GestureBinding(GestureKind.TAP, "p", setOf("x"))), GestureKind.TAP, "b")
        assertEquals(listOf(GestureBinding(GestureKind.TAP, "p", setOf("x")), GestureBinding(GestureKind.TAP, "b")), b)
    }

    // ---------------------------------------------------------------- settings codec

    @Test
    fun settingsRoundTrip() {
        val s = GestureSettings(
            enabled = true,
            engine = Engine.RING_ONLY,
            appEventMode = 7,
            bindings = listOf(
                GestureBinding(GestureKind.TAP, ActionIds.CAMERA_PHONE),
                GestureBinding(GestureKind.SHAKE, ActionIds.CAMERA_RINGLAB, setOf("b.pkg", "a.pkg")),
            ),
            shakeEnabled = true,
            ignoreWhileWalking = false,
            onlyWhenScreenOn = true,
            quietHours = QuietHours(1320, 420),
            cameraPhoneAlwaysHid = true,
            lastArmedMode = 5,
            userDisarmed = false,
        )
        assertEquals(s, GestureSettingsCodec.decode(GestureSettingsCodec.encode(s)))
    }

    @Test
    fun brokenSettingsGiveDefaults() {
        assertEquals(GestureSettings(), GestureSettingsCodec.decode(null))
        assertEquals(GestureSettings(), GestureSettingsCodec.decode("{not json"))
        val odd = GestureSettingsCodec.decode(
            """{"enabled":true,"appEventMode":4,"lastArmedMode":2,"engine":"X","quietHours":{"startMinute":5000,"endMinute":1},""" +
                """"bindings":[{"gesture":"WAVE","actionId":"a"},{"gesture":"TAP","actionId":""},{"gesture":"TAP","actionId":"page.next"}]}""",
        )
        assertTrue(odd.enabled)
        assertEquals(10, odd.appEventMode)
        assertEquals(0, odd.lastArmedMode)
        assertEquals(Engine.APP, odd.engine)
        assertNull(odd.quietHours)
        assertEquals(listOf(GestureBinding(GestureKind.TAP, ActionIds.PAGE_NEXT)), odd.bindings)
    }
}
