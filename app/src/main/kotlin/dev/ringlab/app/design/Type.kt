package dev.ringlab.app.design

import androidx.compose.material3.Typography
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.DeviceFontFamilyName
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.googlefonts.Font
import androidx.compose.ui.text.googlefonts.GoogleFont
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.ringlab.app.R

/**
 * The two families of the design, loaded as downloadable fonts through the Google Play services font provider
 * (no font file ships in the app). Each weight is followed by a device font of the same weight, which is what shows
 * while the font loads and on phones where the provider is missing.
 */
object RlFonts {
    private val provider = GoogleFont.Provider(
        providerAuthority = "com.google.android.gms.fonts",
        providerPackage = "com.google.android.gms",
        certificates = R.array.com_google_android_gms_fonts_certs,
    )

    private fun family(name: String, deviceFallback: String, weights: List<FontWeight>): FontFamily {
        val google = GoogleFont(name)
        return FontFamily(
            weights.flatMap { w ->
                listOf(
                    Font(googleFont = google, fontProvider = provider, weight = w),
                    Font(DeviceFontFamilyName(deviceFallback), weight = w),
                )
            },
        )
    }

    /** Hanken Grotesk 400, 500, 600, 700: reading text. Falls back to the system sans serif. */
    val Sans: FontFamily = family(
        "Hanken Grotesk", "sans-serif",
        listOf(FontWeight.W400, FontWeight.W500, FontWeight.W600, FontWeight.W700),
    )

    /** IBM Plex Mono 400, 500: provenance labels, badges, axes, table times. Falls back to the system monospace. */
    val Mono: FontFamily = family("IBM Plex Mono", "monospace", listOf(FontWeight.W400, FontWeight.W500))
}

/**
 * The type scale of the design, resized for v0.8 readability: no style is under
 * 12 sp, sentences are 14 sp or more with a line height of 1.4. Colours come from the place of use.
 */
object RlType {
    private fun sans(size: Double, weight: FontWeight, tracking: Double = 0.0, line: Double = 1.35) = TextStyle(
        fontFamily = RlFonts.Sans, fontSize = size.sp, fontWeight = weight,
        letterSpacing = tracking.em, lineHeight = line.em,
    )

    private fun mono(size: Double, weight: FontWeight, tracking: Double = 0.0, line: Double = 1.3) = TextStyle(
        fontFamily = RlFonts.Mono, fontSize = size.sp, fontWeight = weight,
        letterSpacing = tracking.em, lineHeight = line.em,
    )

    private const val TABULAR = "tnum"

    /** Live heart rate. */
    val displayLive = sans(76.0, FontWeight.W700, -0.04, 1.0).copy(fontFeatureSettings = TABULAR)

    /** Metric detail value, drawn in the accent colour. */
    val displayMetric = sans(56.0, FontWeight.W700, -0.04, 1.0).copy(fontFeatureSettings = TABULAR)

    /** Sleep window times, big count. */
    val displayClock = sans(44.0, FontWeight.W600, -0.025, 1.0).copy(fontFeatureSettings = TABULAR)

    /** Counted-walk instruction. */
    val displayTask = sans(40.0, FontWeight.W700, -0.03, 1.05)

    /** Ring name. */
    val displayName = sans(40.0, FontWeight.W700, -0.03, 1.05)

    /** Card value. */
    val metric = sans(36.0, FontWeight.W600, -0.025, 1.0).copy(fontFeatureSettings = TABULAR)

    /** Card value in a dense pair. */
    val metricDense = sans(28.0, FontWeight.W600, -0.025, 1.0).copy(fontFeatureSettings = TABULAR)

    /** Gesture status word. */
    val statusWord = sans(34.0, FontWeight.W700, -0.03, 1.05)
    val titleOnboarding = sans(28.0, FontWeight.W700, -0.02, 1.15)

    /** Tab titles, the date on Home. */
    val titleScreen = sans(22.0, FontWeight.W600, -0.01, 1.2)

    /** Pushed screens (with a back arrow). */
    val titleDetail = sans(20.0, FontWeight.W600, 0.0, 1.2)

    /** Note headlines. */
    val headline = sans(18.0, FontWeight.W600, 0.0, 1.25)

    /** Row values. */
    val rowValue = sans(20.0, FontWeight.W600, -0.01, 1.25).copy(fontFeatureSettings = TABULAR)
    val titleCard = sans(16.0, FontWeight.W600, 0.0, 1.3)
    val titleCardSmall = sans(15.0, FontWeight.W600, 0.0, 1.3)
    val body = sans(15.0, FontWeight.W400, line = 1.4)
    val bodyStrong = sans(15.0, FontWeight.W600, line = 1.4)

    /** Explanations under values (ink2 at the place of use). */
    val secondary = sans(14.0, FontWeight.W400, line = 1.4)
    val secondarySmall = sans(13.0, FontWeight.W400)
    val chip = sans(14.0, FontWeight.W600, 0.0, 1.2)
    val chipSmall = sans(13.0, FontWeight.W600, 0.0, 1.2)

    /** 48 dp buttons. */
    val button = sans(15.0, FontWeight.W600, 0.0, 1.2)

    /** 48 and 52 dp buttons. */
    val buttonLarge = sans(16.0, FontWeight.W700, 0.0, 1.2)
    val navLabel = sans(12.0, FontWeight.W500, 0.0, 1.2)
    val navLabelSelected = sans(12.0, FontWeight.W700, 0.0, 1.2)

    /** Card overlines ("LAST NIGHT"): upper case at the place of use. */
    val monoLabel = mono(12.0, FontWeight.W500, 0.05)

    /** Grade and validation badges. */
    val monoBadge = mono(12.0, FontWeight.W500, 0.0, 1.2)

    /** Counts ("9 of 14 nights"), the status pill, table times. */
    val monoMeta = mono(12.5, FontWeight.W500, 0.0, 1.3).copy(fontFeatureSettings = TABULAR)

    /** Chart and bar axes. */
    val monoAxis = mono(12.0, FontWeight.W400, 0.0, 1.2).copy(fontFeatureSettings = TABULAR)

    /** Blocks of technical text (packets, reports, the log); they scroll sideways and never wrap. */
    val monoBlock = mono(12.5, FontWeight.W400, 0.0, 1.35)

    /** Calendar day number. */
    val calendarDay = sans(14.0, FontWeight.W600, 0.0, 1.0)

    /** Calendar legend words and samples. */
    val calendarLegend = sans(12.0, FontWeight.W400, 0.0, 1.2)

    /** For stock Material 3 widgets (text fields, dialogs, switches). */
    val material: Typography = Typography().let { base ->
        base.copy(
            displayLarge = displayLive, displayMedium = displayMetric, displaySmall = displayClock,
            headlineLarge = displayName, headlineMedium = statusWord, headlineSmall = titleOnboarding,
            titleLarge = titleScreen, titleMedium = titleCard, titleSmall = bodyStrong,
            bodyLarge = body.copy(fontSize = 16.sp), bodyMedium = body, bodySmall = secondarySmall,
            labelLarge = bodyStrong, labelMedium = chipSmall, labelSmall = navLabel,
        )
    }
}
