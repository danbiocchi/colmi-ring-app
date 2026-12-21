package dev.ringlab.app.design

import androidx.compose.ui.unit.dp

/** Shapes, borders and spacing of the design. */
object RlDimens {
    val heroRadius = 22.dp
    val heroPadH = 18.dp
    val heroPadTop = 18.dp
    val heroPadBottom = 16.dp
    val heroShadow = 10.dp

    val cardRadius = 16.dp
    val cardPadV = 14.dp
    val cardPadH = 16.dp
    val smallCardRadius = 14.dp
    val smallCardPadV = 12.dp
    val smallCardPadH = 14.dp
    val border = 1.dp
    val alertBorder = 1.5.dp

    val pillRadius = 99.dp
    val chipPadV = 8.dp
    val chipPadH = 12.dp
    val tagChipPadV = 11.dp
    val tagChipPadH = 14.dp
    val buttonSmall = 48.dp
    val buttonMedium = 48.dp
    val buttonLarge = 52.dp

    val badgeRadius = 6.dp
    val badgePadV = 4.dp
    val badgePadH = 7.dp

    val calendarCellRadius = 10.dp
    val calendarGap = 6.dp

    val rangeBarHeight = 10.dp
    val sleepBarHeight = 36.dp
    val sleepBarRadius = 10.dp
    val sleepBarSmallHeight = 26.dp
    val sleepBarSmallRadius = 6.dp

    val segmentHeight = 8.dp
    val segmentRadius = 2.dp
    val segmentGap = 4.dp
    val segmentGapDense = 3.dp

    val mark = 12.dp
    val markInBadge = 10.dp
    val markLegend = 22.dp
    val markBorder = 1.5.dp

    /**
     * v0.9: no data was a flat, quiet tint with a dotted outline (diagonal hatch was hard on the eyes).
     * The dots: a 1.5 dp round dot every 4 dp. Since v0.10 no data is the crossed-ring pattern; kept for the dotted helper.
     */
    val dotStroke = 1.5.dp
    val dotPeriod = 4.dp

    /**
     * v0.10: the no-data pattern: a ring-with-slash glyph this big, repeated; it shrinks to fit a narrow gap and is
     * left out under [noDataGlyphMin]. The large illustration of the not-connected state.
     */
    val noDataGlyph = 12.dp
    val noDataGlyphMin = 5.dp
    /** The glyph of a chart gap narrower than [noDataGlyphMin] (3 months, 1 year), centred on the gap. */
    val noDataGlyphNarrow = 7.dp
    val noRingIllustration = 60.dp
    val noRingBanner = 96.dp

    /** v0.10: the floating dock: inset from the screen edges, above the gesture bar, at most this wide. */
    val dockMarginH = 16.dp
    val dockMarginBottom = 12.dp
    val dockMinHeight = 64.dp
    val dockMaxWidth = 480.dp
    /** The space left between the last item of a screen and the top of the dock. */
    val dockGap = 8.dp

    /** v0.10: a metric's picture at the head of its card (a moon, a heart, footprints). */
    val metricIcon = 20.dp

    /** v0.10: the sync button at the top right of Home and Rings. */
    val headerButton = 44.dp

    /** The connection badge (v0.9): the ring glyph and its status dot. */
    val connectionBadge = 22.dp
    val connectionBadgeLarge = 36.dp

    val titlePadTop = 8.dp
    val titlePadH = 20.dp
    val titlePadBottom = 14.dp
    val screenPadH = 16.dp

    /** Side padding when the window is 600 dp wide or more. */
    val screenPadHWide = 24.dp

    /** Content is at most this wide and centred: long lines stay readable on an unfolded phone. */
    val contentMaxWidth = 600.dp
    val screenPadBottom = 16.dp
    val cardGap = 12.dp
    val gridGap = 12.dp

    val rowPadV = 12.dp
    val chevron = 20.dp
    val navIcon = 22.dp
    val touchTarget = 48.dp

    /** The accent edge lines of the usual band. */
    val bandEdge = 1.5.dp

    /** A thin progress bar for a count. */
    val progressHeight = 6.dp
}
