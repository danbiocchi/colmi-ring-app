package dev.ringlab.app.design

import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

/**
 * The colour tokens of one theme as opaque ARGB values (0xFFRRGGBB). Pure Kotlin: no Compose type, so the palette
 * test runs on the JVM. Converted from the oklch values of the design (hue 195).
 */
data class RlTokens(
    val bg: Long, val surface: Long, val surface2: Long,
    val ink: Long, val ink2: Long, val ink3: Long,
    /** The colour of the no-data pattern (v0.10: crossed rings) and of empty tracks; was "hatch" until v0.8 (no hatch since v0.9). */
    val line: Long, val noData: Long,
    val accent: Long, val onAccent: Long, val accentSoft: Long,
    val warn: Long, val onWarn: Long, val warnSoft: Long,
    val alert: Long, val onAlert: Long, val alertSoft: Long,
    val hero: Long, val heroTrack: Long, val heroLine: Long,
    val onHero: Long, val onHero2: Long, val glow: Long,
    /** v0.8: accent-coloured text and links. Light: a darker accent that keeps 4.5:1; dark: = accent. */
    val accentInk: Long = accent,
    /** v0.8: yellow text, warn icons and warn borders. Light: a dark ochre that keeps 4.5:1; dark: = warn. */
    val warnInk: Long = warn,
    /** v0.9: the small "connected" dot (a green status colour). Always drawn with a shape too, never alone. */
    val ok: Long = accent,
    /**
     * v0.10: the night. The time-in-bed bar and the sleep charts are a softer indigo-blue, so night reads as night.
     * [sleepInk] is the same hue for text (4.5:1); [sleepSoft] the band fill; [sleepOnHero] the bar inside a hero card.
     */
    val sleep: Long = accent,
    val sleepInk: Long = accentInk,
    val sleepSoft: Long = accentSoft,
    val sleepOnHero: Long = glow,
) {
    /** Token name -> ARGB, in the order of the design table. */
    fun asMap(): Map<String, Long> = linkedMapOf(
        "bg" to bg, "surface" to surface, "surface2" to surface2, "ink" to ink, "ink2" to ink2, "ink3" to ink3,
        "line" to line, "noData" to noData, "accent" to accent, "onAccent" to onAccent, "accentSoft" to accentSoft,
        "warn" to warn, "onWarn" to onWarn, "warnSoft" to warnSoft, "alert" to alert, "onAlert" to onAlert,
        "alertSoft" to alertSoft, "hero" to hero, "heroTrack" to heroTrack, "heroLine" to heroLine,
        "onHero" to onHero, "onHero2" to onHero2, "glow" to glow, "accentInk" to accentInk, "warnInk" to warnInk,
        "ok" to ok, "sleep" to sleep, "sleepInk" to sleepInk, "sleepSoft" to sleepSoft, "sleepOnHero" to sleepOnHero,
    )
}

object RlPalette {
    val Light = RlTokens(
        bg = 0xFFF7F6F2, surface = 0xFFFEFDFB, surface2 = 0xFFEEEDE8,
        ink = 0xFF1B2328, ink2 = 0xFF515960, ink3 = 0xFF61686E,
        line = 0xFFDAD9D5, noData = 0xFF7A8187,
        // v0.10: a calm mid blue instead of the teal.
        accent = 0xFF2F66CC, onAccent = 0xFFFBFAF6, accentSoft = 0xFFD8E5FA,
        warn = 0xFFEEC55E, onWarn = 0xFF31240E, warnSoft = 0xFFFDEDC9,
        alert = 0xFFB93F31, onAlert = 0xFFFFFBFA, alertSoft = 0xFFFFE3DE,
        hero = 0xFF0C263A, heroTrack = 0xFF203B50, heroLine = 0xFF3B5367,
        onHero = 0xFFF9F7F1, onHero2 = 0xFFB8C7DE, glow = 0xFF8DB6FF,
        accentInk = 0xFF2257B8, warnInk = 0xFF7A5C0A,
        ok = 0xFF2E7D4F,
        sleep = 0xFF5B68D6, sleepInk = 0xFF4C58C4, sleepSoft = 0xFFE1E4FA, sleepOnHero = 0xFFA3ABF8,
    )

    val Dark = RlTokens(
        bg = 0xFF101418, surface = 0xFF191F23, surface2 = 0xFF252B30,
        ink = 0xFFECEBE7, ink2 = 0xFFACB2B7, ink3 = 0xFF8E9499,
        line = 0xFF33393E, noData = 0xFF737A80,
        accent = 0xFF7FAEF8, onAccent = 0xFF0B1A30, accentSoft = 0xFF1E355A,
        warn = 0xFFE7BF57, onWarn = 0xFF31240E, warnSoft = 0xFF3C3116,
        alert = 0xFFE87A69, onAlert = 0xFF1D0C0A, alertSoft = 0xFF462621,
        // v0.10: the hero is a navy blue (was a petrol blue that read blue-green).
        hero = 0xFF14305C, heroTrack = 0xFF0C2242, heroLine = 0xFF3E5A86,
        onHero = 0xFFF9F7F1, onHero2 = 0xFFB8C7DE, glow = 0xFF8DB6FF,
        accentInk = 0xFF7FAEF8, warnInk = 0xFFE7BF57,
        ok = 0xFF6BCB8B,
        sleep = 0xFF8E98F0, sleepInk = 0xFF8E98F0, sleepSoft = 0xFF2A2F5C, sleepOnHero = 0xFFA3ABF8,
    )

    /**
     * The hero scope (`.rl-dark` in the design): inside a hero card the tokens are remapped so one component works
     * in both scopes. bg = hero, ink = onHero, ink2 = ink3 = onHero2, line = heroLine, surface2 = heroTrack,
     * accent = glow, onAccent = hero, noData = onHero2, accentInk = glow, warnInk = warn, sleep = sleepOnHero
     * (v0.10). The other tokens stay.
     */
    fun heroScope(t: RlTokens): RlTokens = t.copy(
        bg = t.hero, ink = t.onHero, ink2 = t.onHero2, ink3 = t.onHero2, line = t.heroLine, surface2 = t.heroTrack,
        accent = t.glow, onAccent = t.hero, noData = t.onHero2, accentInk = t.glow, warnInk = t.warn,
        sleep = t.sleepOnHero, sleepInk = t.sleepOnHero,
    )

    /**
     * v0.10: the sleep scope. Inside it the chart tokens take the night's indigo-blue (accent = sleep, accentSoft =
     * sleepSoft), so a sleep chart and its band read as night. accentInk stays the calm blue, so "Why?"
     * and the other links keep one colour on every screen; the big value is drawn in sleepInk directly.
     */
    fun sleepScope(t: RlTokens): RlTokens = t.copy(accent = t.sleep, accentSoft = t.sleepSoft)

    /** v0.10: the no-data pattern: the tint's opacity and the glyphs' opacity (quiet, never a strong mark). */
    const val NO_DATA_TINT = 0.07f
    const val NO_DATA_GLYPH_ALPHA = 0.55f
    /**
     * v0.10: the glyphs' opacity inside a hero card. The hero's no-data colour (onHero2) is light on a
     * dark card, so at the plain opacity the pattern was the strongest on the screen (about 3:1); this keeps it near
     * the 2:1 of the plain cards.
     */
    const val NO_DATA_GLYPH_ALPHA_HERO = 0.30f

    /** [fg] at [alpha] over the opaque [bg], as an opaque ARGB colour (the drawn result, for contrast checks). */
    fun over(fg: Long, alpha: Float, bg: Long): Long {
        var out = 0xFF000000L
        for (shift in intArrayOf(16, 8, 0)) {
            val f = (fg shr shift) and 0xFF
            val b = (bg shr shift) and 0xFF
            out = out or (Math.round(f * alpha + b * (1 - alpha)).toLong() shl shift)
        }
        return out
    }

    /** WCAG relative luminance of an ARGB colour (alpha ignored). */
    fun luminance(argb: Long): Double {
        fun channel(shift: Int): Double {
            val c = ((argb shr shift) and 0xFF) / 255.0
            return if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
        }
        return 0.2126 * channel(16) + 0.7152 * channel(8) + 0.0722 * channel(0)
    }

    /** WCAG contrast ratio, 1..21. */
    fun contrast(a: Long, b: Long): Double {
        val la = luminance(a)
        val lb = luminance(b)
        return (max(la, lb) + 0.05) / (min(la, lb) + 0.05)
    }
}
