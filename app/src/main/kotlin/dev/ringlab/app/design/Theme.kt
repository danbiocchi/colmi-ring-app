package dev.ringlab.app.design

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

/** The colour tokens as Compose colours. [isHero] = the remapped set inside a hero card. */
@Immutable
class RlColors(val tokens: RlTokens, val isDark: Boolean, val isHero: Boolean = false) {
    val bg = Color(tokens.bg)
    val surface = Color(tokens.surface)
    val surface2 = Color(tokens.surface2)
    val ink = Color(tokens.ink)
    val ink2 = Color(tokens.ink2)
    val ink3 = Color(tokens.ink3)
    val line = Color(tokens.line)
    /** The no-data pattern (v0.10: crossed rings, repeated) and empty tracks; never hatched. */
    val noData = Color(tokens.noData)
    /** v0.10: the no-data glyphs' opacity, lower inside a hero card (the pattern stays equally quiet). */
    val noDataGlyphAlpha: Float = if (isHero) RlPalette.NO_DATA_GLYPH_ALPHA_HERO else RlPalette.NO_DATA_GLYPH_ALPHA
    val accent = Color(tokens.accent)
    val onAccent = Color(tokens.onAccent)
    val accentSoft = Color(tokens.accentSoft)
    val warn = Color(tokens.warn)
    val onWarn = Color(tokens.onWarn)
    val warnSoft = Color(tokens.warnSoft)
    val alert = Color(tokens.alert)
    val onAlert = Color(tokens.onAlert)
    val alertSoft = Color(tokens.alertSoft)
    val hero = Color(tokens.hero)
    val heroTrack = Color(tokens.heroTrack)
    val heroLine = Color(tokens.heroLine)
    val onHero = Color(tokens.onHero)
    val onHero2 = Color(tokens.onHero2)
    val glow = Color(tokens.glow)
    /** Accent-coloured text and links; never [accent] for text. */
    val accentInk = Color(tokens.accentInk)
    /** Yellow text, warn icons and warn borders; never [warn] for text. */
    val warnInk = Color(tokens.warnInk)
    /** The small "connected" dot; always with a shape, never colour alone. */
    val ok = Color(tokens.ok)
    /** v0.10: the night (time in bed, sleep charts): a softer indigo-blue. */
    val sleep = Color(tokens.sleep)
    val sleepInk = Color(tokens.sleepInk)
    val sleepSoft = Color(tokens.sleepSoft)

    /** The same theme with the hero remapping (bg = hero, ink = onHero, accent = glow, ...). */
    fun hero(): RlColors = if (isHero) this else RlColors(RlPalette.heroScope(tokens), isDark, isHero = true)

    /** v0.10: the same theme with the night's indigo-blue as its accent (sleep screens). */
    fun sleep(): RlColors = RlColors(RlPalette.sleepScope(tokens), isDark, isHero)

    companion object {
        val Light = RlColors(RlPalette.Light, isDark = false)
        val Dark = RlColors(RlPalette.Dark, isDark = true)
    }
}

val LocalRlColors = staticCompositionLocalOf { RlColors.Light }

/** `Rl.colors.accent`, `Rl.type.body`: the tokens at the place of use. */
object Rl {
    val colors: RlColors
        @Composable @ReadOnlyComposable
        get() = LocalRlColors.current
    val type: RlType get() = RlType
    val dimens: RlDimens get() = RlDimens
}

/** The Material 3 scheme for stock widgets (switches, text fields, dialogs). No dynamic colour. */
fun materialScheme(c: RlColors): ColorScheme {
    // Inside a hero the soft accent would sit under light text: the hero track takes its place.
    val container = if (c.isHero) c.surface2 else c.accentSoft
    val base = if (c.isDark || c.isHero) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = c.accent, onPrimary = c.onAccent, primaryContainer = container, onPrimaryContainer = c.ink,
        inversePrimary = c.accentSoft,
        secondary = c.ink2, onSecondary = c.bg, secondaryContainer = container, onSecondaryContainer = c.ink,
        tertiary = c.accent, onTertiary = c.onAccent, tertiaryContainer = container, onTertiaryContainer = c.ink,
        background = c.bg, onBackground = c.ink,
        surface = if (c.isHero) c.bg else c.surface, onSurface = c.ink,
        surfaceVariant = c.surface2, onSurfaceVariant = c.ink2,
        surfaceTint = Color.Transparent,
        inverseSurface = c.ink, inverseOnSurface = c.bg,
        error = c.alert, onError = c.onAlert, errorContainer = c.alertSoft, onErrorContainer = c.ink,
        outline = c.ink3, outlineVariant = c.line,
        scrim = Color.Black,
        surfaceBright = c.surface, surfaceDim = c.surface2,
        surfaceContainerLowest = c.surface2, surfaceContainerLow = c.surface2, surfaceContainer = c.surface2,
        surfaceContainerHigh = c.surface2, surfaceContainerHighest = c.surface2,
    )
}

@Composable
private fun ProvideRl(colors: RlColors, content: @Composable () -> Unit) {
    MaterialTheme(colorScheme = materialScheme(colors), typography = RlType.material) {
        CompositionLocalProvider(
            LocalRlColors provides colors,
            LocalContentColor provides colors.ink,
            LocalTextStyle provides RlType.body,
            content = content,
        )
    }
}

/** The app theme. Follows the system theme; there is no in-app switch. */
@Composable
fun RingLabTheme(dark: Boolean = isSystemInDarkTheme(), content: @Composable () -> Unit) {
    ProvideRl(if (dark) RlColors.Dark else RlColors.Light, content)
}

/** v0.10: the sleep colour scope: the accent is the night's indigo-blue inside (sleep charts and their values). */
@Composable
fun SleepScope(content: @Composable () -> Unit) {
    ProvideRl(LocalRlColors.current.sleep(), content)
}

/** The hero colour scope: everything inside draws with the remapped tokens. Used by HeroCard. */
@Composable
fun HeroScope(content: @Composable () -> Unit) {
    ProvideRl(LocalRlColors.current.hero(), content)
}
