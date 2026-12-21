package dev.ringlab.app.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.path
import androidx.compose.ui.unit.dp

/**
 * v0.10: the app's own small vector glyphs (no bitmap, no download), drawn on a 24 x 24 grid like the Material icons
 * so they tint and size the same way. Screens take them through [RlIcons].
 */
internal object RlGlyphs {
    /** Two footprints, one a step ahead of the other: steps. */
    val Footprints: ImageVector by lazy {
        ImageVector.Builder("Footprints", 24.dp, 24.dp, 24f, 24f).apply {
            path(fill = SolidColor(Color.Black)) {
                // Left foot: the sole, then the heel.
                moveTo(7.2f, 3.0f)
                curveTo(9.3f, 3.0f, 10.4f, 5.2f, 10.2f, 7.6f)
                curveTo(10.0f, 9.7f, 9.3f, 11.0f, 9.1f, 12.2f)
                lineTo(5.1f, 12.2f)
                curveTo(4.8f, 10.8f, 4.2f, 9.5f, 4.2f, 7.4f)
                curveTo(4.2f, 4.9f, 5.4f, 3.0f, 7.2f, 3.0f)
                close()
                moveTo(5.2f, 13.6f)
                lineTo(9.0f, 13.6f)
                curveTo(9.1f, 15.3f, 8.6f, 16.8f, 7.1f, 16.8f)
                curveTo(5.6f, 16.8f, 5.1f, 15.3f, 5.2f, 13.6f)
                close()
                // Right foot, a step ahead and lower.
                moveTo(16.8f, 7.0f)
                curveTo(18.6f, 7.0f, 19.8f, 8.9f, 19.8f, 11.4f)
                curveTo(19.8f, 13.5f, 19.2f, 14.8f, 18.9f, 16.2f)
                lineTo(14.9f, 16.2f)
                curveTo(14.7f, 15.0f, 14.0f, 13.7f, 13.8f, 11.6f)
                curveTo(13.6f, 9.2f, 14.7f, 7.0f, 16.8f, 7.0f)
                close()
                moveTo(15.0f, 17.6f)
                lineTo(18.8f, 17.6f)
                curveTo(18.9f, 19.3f, 18.4f, 20.8f, 16.9f, 20.8f)
                curveTo(15.4f, 20.8f, 14.9f, 19.3f, 15.0f, 17.6f)
                close()
            }
        }.build()
    }

    /**
     * A smart ring seen from above at a slant (a band in perspective, so it reads as a ring, not an eye):
     * the top rim (outer and inner edge, the opening), the two sides, the front of the band below, and the sensor bump
     * on the inner face at the back, seen through the opening. The ring model.
     */
    val SmartRing: ImageVector by lazy {
        ImageVector.Builder("SmartRing", 24.dp, 24.dp, 24f, 24f).apply {
            // The outer edge of the top rim: a full ellipse.
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 5f)
                curveTo(17f, 5f, 21f, 6.8f, 21f, 9f)
                curveTo(21f, 11.2f, 17f, 13f, 12f, 13f)
                curveTo(7f, 13f, 3f, 11.2f, 3f, 9f)
                curveTo(3f, 6.8f, 7f, 5f, 12f, 5f)
                close()
            }
            // The inner edge of the rim: the opening, smaller and a little lower (the band has a thickness).
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.3f, strokeLineCap = StrokeCap.Round) {
                moveTo(12f, 6.9f)
                curveTo(15.6f, 6.9f, 18.4f, 8.1f, 18.4f, 9.4f)
                curveTo(18.4f, 10.7f, 15.6f, 11.6f, 12f, 11.6f)
                curveTo(8.4f, 11.6f, 5.6f, 10.7f, 5.6f, 9.4f)
                curveTo(5.6f, 8.1f, 8.4f, 6.9f, 12f, 6.9f)
                close()
            }
            // The two sides and the front of the band: the lower edge, parallel to the rim.
            path(stroke = SolidColor(Color.Black), strokeLineWidth = 1.8f, strokeLineCap = StrokeCap.Round) {
                moveTo(3f, 9f)
                lineTo(3f, 14.5f)
                curveTo(3f, 16.7f, 7f, 18.5f, 12f, 18.5f)
                curveTo(17f, 18.5f, 21f, 16.7f, 21f, 14.5f)
                lineTo(21f, 9f)
            }
            // The sensor bump on the inner face at the back, seen through the opening.
            path(fill = SolidColor(Color.Black)) {
                moveTo(10.2f, 8.6f)
                curveTo(10.2f, 8.1f, 11f, 7.9f, 12f, 7.9f)
                curveTo(13f, 7.9f, 13.8f, 8.1f, 13.8f, 8.6f)
                curveTo(13.8f, 9.1f, 13f, 9.4f, 12f, 9.4f)
                curveTo(11f, 9.4f, 10.2f, 9.1f, 10.2f, 8.6f)
                close()
            }
        }.build()
    }
}
