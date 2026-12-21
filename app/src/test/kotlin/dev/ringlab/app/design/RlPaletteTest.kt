package dev.ringlab.app.design

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Every token equals the oklch value of the design (hue 195) converted to sRGB, within 1/255 per channel, and the
 * text pairs keep a contrast of at least 4.5:1 in both themes.
 */
class RlPaletteTest {
    private class Oklch(val l: Double, val c: Double, val h: Double)

    private fun ok(l: Double, c: Double, h: Double) = Oklch(l, c, h)

    /** oklch -> sRGB 0..255 per channel; a value outside sRGB is clipped per channel. */
    private fun toSrgb(o: Oklch): IntArray {
        val a = o.c * cos(Math.toRadians(o.h))
        val b = o.c * sin(Math.toRadians(o.h))
        val l = (o.l + 0.3963377774 * a + 0.2158037573 * b).pow(3)
        val m = (o.l - 0.1055613458 * a - 0.0638541728 * b).pow(3)
        val s = (o.l - 0.0894841775 * a - 1.2914855480 * b).pow(3)
        val linear = doubleArrayOf(
            4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
            -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
            -0.0041960863 * l - 0.7034186147 * m + 1.7076147010 * s,
        )
        return IntArray(3) { i ->
            val v = linear[i].coerceIn(0.0, 1.0)
            val gamma = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1 / 2.4) - 0.055
            (gamma * 255).roundToInt()
        }
    }

    private val hue = 195.0

    /** The design's `:root` blocks; the second block overrides accent and accent-soft and adds the hero tokens. */
    private val light = mapOf(
        "bg" to ok(0.972, 0.005, 90.0), "surface" to ok(0.995, 0.003, 90.0), "surface2" to ok(0.945, 0.006, 90.0),
        "ink" to ok(0.25, 0.015, 240.0), "ink2" to ok(0.46, 0.015, 240.0), "ink3" to ok(0.62, 0.012, 240.0),
        "line" to ok(0.885, 0.006, 90.0), "noData" to ok(0.78, 0.008, 240.0),
        "accent" to ok(0.52, 0.115, hue), "onAccent" to ok(0.985, 0.005, 90.0), "accentSoft" to ok(0.90, 0.055, hue),
        "warn" to ok(0.84, 0.13, 88.0), "onWarn" to ok(0.27, 0.04, 80.0), "warnSoft" to ok(0.95, 0.05, 88.0),
        "alert" to ok(0.54, 0.16, 30.0), "onAlert" to ok(0.99, 0.005, 30.0), "alertSoft" to ok(0.94, 0.035, 30.0),
        "hero" to ok(0.26, 0.05, 245.0), "heroTrack" to ok(0.34, 0.05, 245.0), "heroLine" to ok(0.43, 0.045, 245.0),
        "onHero" to ok(0.975, 0.008, 90.0), "onHero2" to ok(0.83, 0.035, 220.0), "glow" to ok(0.85, 0.125, hue),
    )

    /** `:root[data-theme=dark]`: what it does not override is inherited from the light blocks. */
    private val dark = light + mapOf(
        "bg" to ok(0.19, 0.01, 240.0), "surface" to ok(0.235, 0.012, 240.0), "surface2" to ok(0.285, 0.012, 240.0),
        "ink" to ok(0.94, 0.005, 90.0), "ink2" to ok(0.76, 0.01, 240.0), "ink3" to ok(0.58, 0.01, 240.0),
        "line" to ok(0.34, 0.012, 240.0), "noData" to ok(0.46, 0.012, 240.0),
        "accent" to ok(0.80, 0.11, hue), "onAccent" to ok(0.18, 0.02, hue), "accentSoft" to ok(0.36, 0.06, hue),
        "warn" to ok(0.82, 0.13, 88.0), "warnSoft" to ok(0.32, 0.045, 88.0),
        "alert" to ok(0.70, 0.14, 30.0), "onAlert" to ok(0.18, 0.03, 30.0), "alertSoft" to ok(0.31, 0.05, 30.0),
        "hero" to ok(0.35, 0.08, 240.0), "heroTrack" to ok(0.28, 0.055, 240.0), "heroLine" to ok(0.48, 0.06, 240.0),
    )

    /**
     * v0.8: tokens moved off the design's oklch values for contrast, or added for text in the accent
     * and warn colours. They are pinned here instead of checked against the oklch conversion.
     */
    private val v08Overrides = mapOf(
        "light" to mapOf("ink3" to 0xFF61686EL, "noData" to 0xFF7A8187L, "accentInk" to 0xFF006A6BL, "warnInk" to 0xFF7A5C0AL, "ok" to 0xFF2E7D4FL),
        "dark" to mapOf("ink3" to 0xFF8E9499L, "noData" to 0xFF737A80L, "accentInk" to 0xFF57D4D4L, "warnInk" to 0xFFE7BF57L, "ok" to 0xFF6BCB8BL),
    )

    /**
     * v0.10 (feedback on v0.9): the teal / blue-green is replaced by a calm mid blue, the night by a softer
     * indigo-blue, and the dark hero by a navy. These tokens are pinned here;
     * they override the v0.8 table above where both name a token.
     */
    private val v10Overrides = mapOf(
        "light" to mapOf(
            "accent" to 0xFF2F66CCL, "accentSoft" to 0xFFD8E5FAL, "accentInk" to 0xFF2257B8L, "glow" to 0xFF8DB6FFL,
            "onHero2" to 0xFFB8C7DEL,
            "sleep" to 0xFF5B68D6L, "sleepInk" to 0xFF4C58C4L, "sleepSoft" to 0xFFE1E4FAL, "sleepOnHero" to 0xFFA3ABF8L,
        ),
        "dark" to mapOf(
            "accent" to 0xFF7FAEF8L, "onAccent" to 0xFF0B1A30L, "accentSoft" to 0xFF1E355AL, "accentInk" to 0xFF7FAEF8L,
            "glow" to 0xFF8DB6FFL, "onHero2" to 0xFFB8C7DEL,
            "hero" to 0xFF14305CL, "heroTrack" to 0xFF0C2242L, "heroLine" to 0xFF3E5A86L,
            "sleep" to 0xFF8E98F0L, "sleepInk" to 0xFF8E98F0L, "sleepSoft" to 0xFF2A2F5CL, "sleepOnHero" to 0xFFA3ABF8L,
        ),
    )

    private fun check(theme: String, tokens: RlTokens, source: Map<String, Oklch>) {
        val overrides = v08Overrides.getValue(theme) + v10Overrides.getValue(theme)
        val all = tokens.asMap()
        for ((name, argb) in overrides) assertEquals(argb, all.getValue(name), "$theme $name (v0.8 / v0.10 override)")
        val actual = all - overrides.keys
        assertEquals(source.keys - overrides.keys, actual.keys, "$theme: the token names")
        for ((name, argb) in actual) {
            assertEquals(0xFFL, argb ushr 24, "$theme $name must be opaque")
            val want = toSrgb(source.getValue(name))
            val got = intArrayOf(((argb shr 16) and 0xFF).toInt(), ((argb shr 8) and 0xFF).toInt(), (argb and 0xFF).toInt())
            for (ch in 0..2) {
                assertTrue(
                    abs(want[ch] - got[ch]) <= 1,
                    "$theme $name: #%06X differs from the oklch conversion %s".format(argb and 0xFFFFFF, want.joinToString(",")),
                )
            }
        }
    }

    @Test
    fun everyLightTokenEqualsTheOklchConversion() = check("light", RlPalette.Light, light)

    @Test
    fun everyDarkTokenEqualsTheOklchConversion() = check("dark", RlPalette.Dark, dark)

    @Test
    fun thePlanTableValuesArePinned() {
        // Spot checks of pinned values, so a change of the conversion code cannot move both sides at once.
        assertEquals(0xFFF7F6F2, RlPalette.Light.bg)
        assertEquals(0xFF2F66CC, RlPalette.Light.accent)
        assertEquals(0xFF0C263A, RlPalette.Light.hero)
        assertEquals(0xFF101418, RlPalette.Dark.bg)
        assertEquals(0xFF7FAEF8, RlPalette.Dark.accent)
        assertEquals(0xFF14305C, RlPalette.Dark.hero)
        assertEquals(0xFF8DB6FF, RlPalette.Dark.glow)
    }

    @Test
    fun textPairsKeepAContrastOfAtLeastFourPointFiveToOne() {
        for ((theme, t) in listOf("light" to RlPalette.Light, "dark" to RlPalette.Dark)) {
            val pairs = listOf(
                "ink on bg" to (t.ink to t.bg),
                "ink on surface" to (t.ink to t.surface),
                "ink2 on surface" to (t.ink2 to t.surface),
                "ink2 on bg" to (t.ink2 to t.bg),
                "onAccent on accent" to (t.onAccent to t.accent),
                "onWarn on warn" to (t.onWarn to t.warn),
                "onAlert on alert" to (t.onAlert to t.alert),
                "onHero on hero" to (t.onHero to t.hero),
                "onHero2 on hero" to (t.onHero2 to t.hero),
                "ink on warnSoft" to (t.ink to t.warnSoft),
                "ink on alertSoft" to (t.ink to t.alertSoft),
                "accent on bg (links)" to (t.accent to t.bg),
                // v0.8: text in the accent and warn colours, and the third ink.
                "accentInk on bg" to (t.accentInk to t.bg),
                "accentInk on surface" to (t.accentInk to t.surface),
                "warnInk on surface" to (t.warnInk to t.surface),
                "ink3 on bg" to (t.ink3 to t.bg),
                "ink3 on surface" to (t.ink3 to t.surface),
                "ink2 on surface2" to (t.ink2 to t.surface2),
                // v0.10: links and buttons in the new blue, the night's text colour, the selected dock label.
                "accentInk on surface2" to (t.accentInk to t.surface2),
                "sleepInk on surface" to (t.sleepInk to t.surface),
                "sleepInk on bg" to (t.sleepInk to t.bg),
                "ink on accentSoft" to (t.ink to t.accentSoft),
                "ink on sleepSoft" to (t.ink to t.sleepSoft),
            )
            for ((name, p) in pairs) {
                val ratio = RlPalette.contrast(p.first, p.second)
                assertTrue(ratio >= 4.5, "$theme: $name is %.2f:1".format(ratio))
            }
        }
    }

    @Test
    fun shapesAndTheThirdInkKeepThreeToOne() {
        // Drawn marks, the no-data outline, the connected dot and borders at 3:1 against the card they sit on.
        for ((theme, t) in listOf("light" to RlPalette.Light, "dark" to RlPalette.Dark)) {
            for ((name, p) in listOf(
                "ink3 on surface" to (t.ink3 to t.surface),
                "noData on surface" to (t.noData to t.surface),
                "ok (connected dot) on surface" to (t.ok to t.surface),
                "warnInk on bg" to (t.warnInk to t.bg),
                // v0.10: the accent marks (selected dock icon, progress fill, band edges, the connected ring) and the
                // night's bar, against what they sit on.
                "accent on surface" to (t.accent to t.surface),
                "accent on surface2" to (t.accent to t.surface2),
                "accent on accentSoft (connected ring on its disc)" to (t.accent to t.accentSoft),
                "sleep on surface2 (bar on its track)" to (t.sleep to t.surface2),
                "sleep on sleepSoft" to (t.sleep to t.sleepSoft),
                "sleepOnHero on heroTrack" to (t.sleepOnHero to t.heroTrack),
                "glow on heroTrack" to (t.glow to t.heroTrack),
            )) {
                val ratio = RlPalette.contrast(p.first, p.second)
                assertTrue(ratio >= 3.0, "$theme: $name is %.2f:1".format(ratio))
            }
        }
    }

    @Test
    fun theNewBlueIsNotTealAndStaysApartFromWarnAndTheConnectedGreen() {
        fun hue(argb: Long): Double {
            val r = ((argb shr 16) and 0xFF) / 255.0
            val g = ((argb shr 8) and 0xFF) / 255.0
            val b = (argb and 0xFF) / 255.0
            val max = maxOf(r, g, b)
            val min = minOf(r, g, b)
            val d = max - min
            if (d == 0.0) return 0.0
            val h = when (max) {
                r -> ((g - b) / d).mod(6.0)
                g -> (b - r) / d + 2
                else -> (r - g) / d + 4
            }
            return h * 60
        }
        for ((theme, t) in listOf("light" to RlPalette.Light, "dark" to RlPalette.Dark)) {
            // Blue, not blue-green: the old teal was at about 180 degrees.
            for ((name, v) in listOf("accent" to t.accent, "accentInk" to t.accentInk, "glow" to t.glow)) {
                val h = hue(v)
                assertTrue(h in 205.0..230.0, "$theme $name hue %.0f is not a calm blue".format(h))
            }
            // The night is an indigo-blue, bluer than the accent.
            for ((name, v) in listOf("sleep" to t.sleep, "sleepOnHero" to t.sleepOnHero)) {
                val h = hue(v)
                assertTrue(h in 225.0..245.0, "$theme $name hue %.0f is not indigo-blue".format(h))
            }
            // The warn amber and the connected green keep their own hues.
            assertTrue(abs(hue(t.warn) - hue(t.accent)) > 120, "$theme warn vs accent")
            assertTrue(abs(hue(t.ok) - hue(t.accent)) > 60, "$theme ok vs accent")
        }
    }

    @Test
    fun contrastIsTheWcagRatio() {
        assertEquals(21.0, RlPalette.contrast(0xFF000000, 0xFFFFFFFF), 1e-9)
        assertEquals(1.0, RlPalette.contrast(0xFF777777, 0xFF777777), 1e-9)
        assertEquals(RlPalette.contrast(0xFF123456, 0xFFABCDEF), RlPalette.contrast(0xFFABCDEF, 0xFF123456), 1e-12)
    }

    @Test
    fun theHeroScopeRemapsTheTokensOfTheDesign() {
        for (t in listOf(RlPalette.Light, RlPalette.Dark)) {
            val h = RlPalette.heroScope(t)
            assertEquals(t.hero, h.bg)
            assertEquals(t.onHero, h.ink)
            assertEquals(t.onHero2, h.ink2)
            assertEquals(t.onHero2, h.ink3)
            assertEquals(t.heroLine, h.line)
            assertEquals(t.heroTrack, h.surface2)
            assertEquals(t.glow, h.accent)
            assertEquals(t.hero, h.onAccent)
            assertEquals(t.onHero2, h.noData)
            // not remapped
            assertEquals(t.surface, h.surface)
            assertEquals(t.accentSoft, h.accentSoft)
            assertEquals(t.warn, h.warn)
            assertEquals(t.alert, h.alert)
            // text inside a hero stays readable, and a button on a hero too
            assertTrue(RlPalette.contrast(h.ink, h.bg) >= 4.5)
            assertTrue(RlPalette.contrast(h.ink2, h.bg) >= 4.5)
            assertTrue(RlPalette.contrast(h.onAccent, h.accent) >= 4.5)
        }
    }
}
