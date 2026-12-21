package dev.ringlab.app.design

import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.em
import androidx.compose.ui.unit.sp
import dev.ringlab.app.ui.SourceTree
import dev.ringlab.app.ui.WordCount
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** RlTypeTest: no style under 12 sp; running text at 15 sp (secondary 14 sp) with line height 1.4; the table values. */
class RlTypeTest {
    private val styles: Map<String, TextStyle> = mapOf(
        "displayLive" to RlType.displayLive, "displayMetric" to RlType.displayMetric, "displayClock" to RlType.displayClock,
        "displayTask" to RlType.displayTask, "displayName" to RlType.displayName, "metric" to RlType.metric,
        "metricDense" to RlType.metricDense, "statusWord" to RlType.statusWord, "titleOnboarding" to RlType.titleOnboarding,
        "titleScreen" to RlType.titleScreen, "titleDetail" to RlType.titleDetail, "headline" to RlType.headline,
        "rowValue" to RlType.rowValue, "titleCard" to RlType.titleCard, "titleCardSmall" to RlType.titleCardSmall,
        "body" to RlType.body, "bodyStrong" to RlType.bodyStrong, "secondary" to RlType.secondary,
        "secondarySmall" to RlType.secondarySmall, "chip" to RlType.chip, "chipSmall" to RlType.chipSmall,
        "button" to RlType.button, "buttonLarge" to RlType.buttonLarge, "navLabel" to RlType.navLabel,
        "navLabelSelected" to RlType.navLabelSelected, "monoLabel" to RlType.monoLabel, "monoBadge" to RlType.monoBadge,
        "monoMeta" to RlType.monoMeta, "monoAxis" to RlType.monoAxis, "monoBlock" to RlType.monoBlock,
        "calendarDay" to RlType.calendarDay, "calendarLegend" to RlType.calendarLegend,
    )

    @Test
    fun noStyleIsUnderTwelveSp() {
        for ((name, s) in styles) assertTrue(s.fontSize.value >= 12f, "$name is ${s.fontSize}")
    }

    @Test
    fun runningTextIsAtTheR1SizeWithLineHeightOnePointFour() {
        assertEquals(15.sp, RlType.body.fontSize)
        assertEquals(15.sp, RlType.bodyStrong.fontSize)
        assertEquals(14.sp, RlType.secondary.fontSize)
        for (s in listOf(RlType.body, RlType.bodyStrong, RlType.secondary)) assertEquals(1.4.em, s.lineHeight)
    }

    @Test
    fun theTableValues() {
        val want = mapOf(
            "displayLive" to 76f, "displayMetric" to 56f, "displayClock" to 44f, "displayTask" to 40f, "displayName" to 40f,
            "metric" to 36f, "metricDense" to 28f, "statusWord" to 34f, "titleOnboarding" to 28f, "titleScreen" to 22f,
            "titleDetail" to 20f, "headline" to 18f, "rowValue" to 20f, "titleCard" to 16f, "titleCardSmall" to 15f,
            "secondarySmall" to 13f, "chip" to 14f, "chipSmall" to 13f, "button" to 15f, "buttonLarge" to 16f,
            "navLabel" to 12f, "navLabelSelected" to 12f, "monoLabel" to 12f, "monoBadge" to 12f, "monoMeta" to 12.5f,
            "monoAxis" to 12f, "monoBlock" to 12.5f, "calendarDay" to 14f, "calendarLegend" to 12f,
        )
        for ((name, sp) in want) assertEquals(sp, styles.getValue(name).fontSize.value, name)
    }
}

/** DimensTest. */
class DimensTest {
    @Test
    fun thePlanValues() {
        assertEquals(48.dp, RlDimens.touchTarget)
        assertEquals(48.dp, RlDimens.buttonSmall)
        assertEquals(12.dp, RlDimens.mark)
        assertEquals(10.dp, RlDimens.markInBadge)
        assertEquals(12.dp, RlDimens.rowPadV)
        assertEquals(600.dp, RlDimens.contentMaxWidth)
    }
}

/** SmallTextScanTest: no `x.sp` literal under 12 in design/, screens/ or ui/. */
class SmallTextScanTest {
    private val sp = Regex("""(?<![\w.])(\d+(?:\.\d+)?)f?\.sp\b""")

    @Test
    fun noSpLiteralUnderTwelve() {
        val hits = mutableListOf<String>()
        for (dir in listOf("design", "screens", "ui")) {
            for (f in SourceTree.kotlinFiles("app/src/main/kotlin/dev/ringlab/app/$dir")) {
                f.readLines().forEachIndexed { i, line ->
                    for (m in sp.findAll(line)) {
                        if (m.groupValues[1].toDouble() < 12.0) hits += "${SourceTree.relative(f)}:${i + 1}: ${line.trim()}"
                    }
                }
            }
        }
        assertTrue(hits.isEmpty(), hits.joinToString("\n"))
    }
}

/** NoBreakTest: values stay on one line; the word count does not change. */
class NoBreakTest {
    private val nb = NoBreak.NBSP

    @Test
    fun valuesAndUnitsAreJoined() {
        assertEquals("62${nb}bpm", NoBreak.of("62 bpm"))
        assertEquals("9${nb}h${nb}07 in bed", NoBreak.of("9 h 07 in bed"))
        assertEquals("about 2,300${nb}kcal", NoBreak.of("about 2,300 kcal"))
        assertEquals("±${nb}2", NoBreak.of("± 2"))
        assertEquals("in bed about", NoBreak.of("in bed about"))
        assertEquals("3 hours", NoBreak.of("3 hours"), "a unit only as a whole word")
    }

    @Test
    fun theWordCountIsTheSame() {
        for (t in listOf("62 bpm", "9 h 07 in bed", "about 2,300 kcal · 14 nights", "+ 2 bpm vs your usual")) {
            assertEquals(WordCount.of(t), WordCount.of(NoBreak.of(t)), t)
        }
    }
}
