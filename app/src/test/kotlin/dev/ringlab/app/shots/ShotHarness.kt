package dev.ringlab.app.shots

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.ComposeTestRule
import dev.ringlab.app.RingController
import dev.ringlab.app.design.RingLabTheme
import org.robolectric.Robolectric
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.shadows.ShadowDialog
import org.robolectric.android.controller.ActivityController
import java.awt.image.BufferedImage
import java.io.File
import javax.imageio.ImageIO
import kotlin.math.roundToInt

/** One device setup a screen is drawn in. */
data class Variant(val id: String, val label: String, val qualifiers: String, val fontScale: Float)

object Variants {
    /** A foldable phone's outer screen: about 411 x 900 dp at density 2.625 (420 dpi). */
    val PHONE_LIGHT = Variant("phone-light", "phone 411x900 dp, light", "w411dp-h900dp-notnight-420dpi", 1f)
    val PHONE_DARK = Variant("phone-dark", "phone 411x900 dp, dark", "w411dp-h900dp-night-420dpi", 1f)

    /** The unfolded inner screen: about 840 x 900 dp. */
    val FOLD_LIGHT = Variant("fold-light", "unfolded 840x900 dp, light", "w840dp-h900dp-notnight-420dpi", 1f)

    /** The phone with the system font size at 130 %. */
    val PHONE_FONT130 = Variant("phone-font130", "phone 411x900 dp, light, font scale 1.3", "w411dp-h900dp-notnight-420dpi", 1.3f)

    val ALL = listOf(PHONE_LIGHT, PHONE_DARK, FOLD_LIGHT, PHONE_FONT130)
}

/** One visible text block of a screen (one Text or text field), in reading order. */
data class TextBlock(val text: String) {
    val words: Int get() = wordCount(text)

    companion object {
        /**
         * Words: whitespace-separated pieces that hold a letter or a digit (a lone "·" or "→" is not a word). v0.8: the
         * no-break spaces that keep a value on one line (U+00A0, U+202F) count as spaces, so "62 bpm" stays 2 words.
         */
        fun wordCount(text: String): Int = text.split(SPACES).count { piece -> piece.any { it.isLetterOrDigit() } }

        private val SPACES = Regex("[\\s\u00A0\u202F]+")
    }
}

/**
 * One screen in one state: what is drawn ([content], given the controller), how it was reached and what it shows.
 * [prepare] runs after the first settle (taps that open a collapsed part, a step change of the first run); it gets
 * the [ShotRun] to click with. Nothing in a shot may reach a ring: the controller has no connection and every
 * "connected" flag is a plain UI state set by the test.
 */
class Shot(
    val id: String,
    val screen: String,
    val reached: String,
    val state: String,
    val variants: List<Variant> = Variants.ALL,
    val prepare: (ShotRun) -> Unit = {},
    val content: @Composable (RingController) -> Unit,
)

/** What a shot's [Shot.prepare] can use. */
class ShotRun(val rule: ComposeTestRule, val c: RingController, val settle: () -> Unit, private val camera: ShotCamera) {
    /** Scrolls the main scroller once so [node] stands in the middle of the window (a tap outside the window is lost). */
    fun bringIntoView(node: SemanticsNode) = camera.bringIntoView(node)
}

/** Where the files go: handoff/<dir>/shots/<phase>/ and handoff/<dir>/text/<phase>/ (dir: v08, or v09 with -Pringlab.shots.dir=v09). */
object ShotOut {
    val root: File = File(System.getProperty("ringlab.shots.out") ?: error("run through Gradle: -Pringlab.shots=true"))
    val phase: String = System.getProperty("ringlab.shots.phase") ?: "before"
    val shots: File get() = File(root, "shots/$phase").also { it.mkdirs() }
    val text: File get() = File(root, "text/$phase").also { it.mkdirs() }

    /** One record per shot (for INDEX.md and WORDS.md, which are written from all records at the end). */
    val records: File get() = File(root, "shots/$phase/.records").also { it.mkdirs() }

    /** -Pringlab.shots.only=home,live: only the shots whose id starts with one of these. */
    private val only: List<String> = System.getProperty("ringlab.shots.only")?.split(',')?.map { it.trim() }?.filter { it.isNotEmpty() }.orEmpty()

    fun wanted(id: String): Boolean = only.isEmpty() || only.any { id.startsWith(it) }
}

/**
 * Draws [Shot]s in a plain ComponentActivity under Robolectric (native graphics) and writes, per variant, one tall
 * PNG of the whole scroll height, plus the text dump of the phone-light variant.
 */
class ShotCamera(private val rule: ComposeTestRule, private val c: () -> RingController) {
    private var activity: ActivityController<ComponentActivity>? = null

    fun shoot(shot: Shot) {
        if (!ShotOut.wanted(shot.id)) return
        val images = ArrayList<String>()
        var text: List<TextBlock> = emptyList()
        val notes = ArrayList<String>()
        for (variant in shot.variants) {
            RuntimeEnvironment.setQualifiers(variant.qualifiers)
            RuntimeEnvironment.setFontScale(variant.fontScale)
            val ac = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activity = ac
            val controller = c()
            ac.get().setContent { RingLabTheme { shot.content(controller) } }
            rule.mainClock.autoAdvance = false
            settle()
            shot.prepare(ShotRun(rule, controller, ::settle, this))
            settle()
            val result = capture(ac.get().window.decorView)
            val name = "${shot.id}__${variant.id}.png"
            ImageIO.write(result.image, "png", File(ShotOut.shots, name))
            images += name
            if (result.pages > 1) notes += "${variant.id}: ${result.pages} scroll pages stitched"
            if (result.capped) notes += "${variant.id}: CUT after ${result.pages} pages (the list goes on; image and text stop there)"
            if (variant == Variants.PHONE_LIGHT || text.isEmpty()) text = result.text
            ac.pause().stop().destroy()
            activity = null
            idleMain()
        }
        writeText(shot, text)
        writeRecord(shot, images, text, notes)
    }

    // ------------------------------------------------------------------ settling

    private fun idleMain() {
        shadowOf(Looper.getMainLooper()).idle()
    }

    /**
     * Lets the screen reach a still state: the controller's reads run on Dispatchers.IO and publish on the main
     * thread, the model reads follow. Rounds of 200 ms on the Compose clock until the visible text and the scroll
     * range did not change for 4 rounds (at least 8 rounds, at most 120).
     */
    fun settle() {
        var last = ""
        var stable = 0
        for (round in 0 until 120) {
            rule.mainClock.advanceTimeBy(200)
            rule.waitForIdle()
            idleMain()
            Thread.sleep(if (round < 8) 40 else 25)
            val sig = signature()
            if (sig == last) stable++ else {
                stable = 0
                last = sig
            }
            if (round >= 8 && stable >= 4) return
        }
    }

    private fun signature(): String {
        val root = roots().firstOrNull() ?: return ""
        val sb = StringBuilder()
        fun walk(n: SemanticsNode) {
            n.config.getOrNull(SemanticsProperties.Text)?.forEach { sb.append(it.text).append('|') }
            n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.let { sb.append("#").append(it.maxValue()) }
            n.children.forEach(::walk)
        }
        walk(root)
        return sb.toString()
    }

    private fun roots(): List<SemanticsNode> =
        rule.onAllNodes(isRoot(), useUnmergedTree = true).fetchSemanticsNodes(atLeastOneRootRequired = false)

    // ------------------------------------------------------------------ capture

    private class Captured(val image: BufferedImage, val pages: Int, val text: List<TextBlock>, val capped: Boolean = false)

    companion object {
        // MAX_PAGES: read by ShotReports too.
        /** A very long lazy list (Data: up to 500 stored rows) is cut after this many pages, and the record says so. */
        const val MAX_PAGES = 12
    }

    private fun grab(view: View): IntArray {
        val bmp = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bmp))
        val px = IntArray(view.width * view.height)
        bmp.getPixels(px, 0, view.width, 0, 0, view.width, view.height)
        bmp.recycle()
        return px
    }

    /** The main vertical scroller: the tallest node that scrolls vertically, or null when the screen fits. */
    private fun scroller(): SemanticsNode? {
        val all = ArrayList<SemanticsNode>()
        fun walk(n: SemanticsNode) {
            if (n.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) != null) all += n
            n.children.forEach(::walk)
        }
        roots().forEach(::walk)
        return all.maxByOrNull { it.boundsInRoot.height * it.boundsInRoot.width }
    }

    fun bringIntoView(target: SemanticsNode) {
        val sc = scroller() ?: return
        val box = sc.boundsInRoot
        val y = target.positionInRoot.y + target.size.height / 2f
        val dy = y - (box.top + box.bottom) / 2f
        if (y in box.top..box.bottom && target.positionInRoot.y >= box.top) return
        rule.runOnUiThread { sc.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, dy) }
        settleQuick()
    }

    private fun findById(id: Int): SemanticsNode? {
        var found: SemanticsNode? = null
        fun walk(n: SemanticsNode) {
            if (n.id == id) found = n
            if (found == null) n.children.forEach(::walk)
        }
        roots().forEach(::walk)
        return found
    }

    private fun capture(view: View): Captured {
        val w = view.width
        val h = view.height
        // Start at the top (a tap in prepare may have scrolled the screen to reach its target).
        scroller()?.let { sc ->
            rule.runOnUiThread { sc.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, -1e7f) }
            settleQuick()
        }
        val first = grab(view)
        val texts = LinkedHashMap<String, TextBlock>()
        // A dialog (its own window) is drawn over the screen with a scrim; the screen is not scrolled then.
        val dialog = ShadowDialog.getLatestDialog()?.takeIf { it.isShowing }
        if (dialog != null) {
            collectText(texts, null, 0f)
            overlay(first, w, h, dialog.window!!.decorView)
            return Captured(toImage(first, w, h), 1, texts.values.toList())
        }
        val node = scroller()
        collectText(texts, node?.id, 0f)
        if (node == null || node.config[SemanticsProperties.VerticalScrollAxisRange].maxValue() <= 0f) {
            return Captured(toImage(first, w, h), 1, texts.values.toList())
        }
        val id = node.id
        val box: Rect = node.boundsInRoot
        val top = box.top.roundToInt().coerceIn(0, h)
        val bottom = box.bottom.roundToInt().coerceIn(top, h)
        val viewport = bottom - top
        // The offset of each page is measured from how far the nodes inside the scroller moved, not read from the
        // scroll range: a lazy list reports an estimate there (item index based), which would tear the stitching.
        var offset = 0
        val pages = ArrayList<Pair<Int, IntArray>>()
        pages += 0 to first
        var capped = false
        while (true) {
            val sc = findById(id) ?: break
            if (pages.size > MAX_PAGES) {
                capped = sc.config[SemanticsProperties.VerticalScrollAxisRange].let { it.value() < it.maxValue() - 0.5f }
                break
            }
            val before = positionsIn(sc)
            val step = (viewport * 0.8f).coerceAtLeast(1f)
            rule.runOnUiThread { sc.config.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, step) }
            settleQuick()
            val after = findById(id)?.let { positionsIn(it) } ?: break
            val moved = before.keys.intersect(after.keys).map { before.getValue(it) - after.getValue(it) }.sorted()
            val delta = if (moved.isEmpty()) 0f else moved[moved.size / 2]
            if (delta < 0.5f) break
            offset += delta.roundToInt()
            pages += offset to grab(view)
            collectText(texts, id, offset.toFloat())
        }
        val maxScroll = pages.maxOf { it.first }
        val tallH = h + maxScroll
        val out = IntArray(w * tallH)
        // Above the scroller from the first page; each page's scroller part at its offset; the part below the
        // scroller (the bottom bar) at the very end.
        val p0 = pages.first().second
        copyRows(p0, w, 0, top, out, 0)
        for ((v, px) in pages) copyRows(px, w, top, bottom, out, top + v)
        copyRows(p0, w, bottom, h, out, bottom + maxScroll)
        val count = pages.size
        pages.clear()
        // Scroll back so a later capture starts at the top.
        rule.runOnUiThread { findById(id)?.config?.getOrNull(SemanticsActions.ScrollBy)?.action?.invoke(0f, -1e7f) }
        settleQuick()
        return Captured(toImage(out, w, tallH), count, texts.values.toList(), capped)
    }

    /** The y position in the window of every node inside [scroller], by node id. */
    private fun positionsIn(scroller: SemanticsNode): Map<Int, Float> {
        val out = HashMap<Int, Float>()
        fun walk(n: SemanticsNode) {
            if (n.id != scroller.id) out[n.id] = n.positionInRoot.y
            n.children.forEach(::walk)
        }
        walk(scroller)
        return out
    }

    /** Darkens [px] (the scrim) and draws [top] centred on it. */
    private fun overlay(px: IntArray, w: Int, h: Int, top: View) {
        for (i in px.indices) {
            val p = px[i]
            val r = ((p shr 16) and 0xff) * 2 / 5
            val g = ((p shr 8) and 0xff) * 2 / 5
            val b = (p and 0xff) * 2 / 5
            px[i] = (0xff shl 24) or (r shl 16) or (g shl 8) or b
        }
        if (top.width <= 0 || top.height <= 0) return
        val d = grab(top)
        val x0 = ((w - top.width) / 2).coerceAtLeast(0)
        val y0 = ((h - top.height) / 2).coerceAtLeast(0)
        for (y in 0 until minOf(top.height, h - y0)) {
            for (x in 0 until minOf(top.width, w - x0)) {
                val p = d[y * top.width + x]
                val a = (p ushr 24) and 0xff
                if (a == 0) continue
                val i = (y0 + y) * w + x0 + x
                px[i] = if (a == 0xff) p else blend(px[i], p, a)
            }
        }
    }

    private fun blend(under: Int, over: Int, a: Int): Int {
        fun ch(shift: Int) = (((over shr shift) and 0xff) * a + ((under shr shift) and 0xff) * (255 - a)) / 255
        return (0xff shl 24) or (ch(16) shl 16) or (ch(8) shl 8) or ch(0)
    }

    private fun settleQuick() {
        for (i in 0 until 6) {
            rule.mainClock.advanceTimeBy(100)
            rule.waitForIdle()
            idleMain()
        }
    }

    private fun copyRows(src: IntArray, w: Int, fromRow: Int, toRow: Int, dst: IntArray, dstRow: Int) {
        if (toRow <= fromRow) return
        System.arraycopy(src, fromRow * w, dst, dstRow * w, (toRow - fromRow) * w)
    }

    private fun toImage(px: IntArray, w: Int, h: Int): BufferedImage {
        val img = BufferedImage(w, h, BufferedImage.TYPE_INT_RGB)
        img.setRGB(0, 0, w, h, px, 0, w)
        return img
    }

    /**
     * The text blocks of the unmerged semantics tree in tree (reading) order. A block inside the scroller is keyed by
     * its position in the scrolled content, so the pages of a lazy list add their new rows once.
     */
    private fun collectText(into: LinkedHashMap<String, TextBlock>, scrollerId: Int?, scroll: Float) {
        fun walk(n: SemanticsNode, inScroller: Boolean) {
            val inside = inScroller || n.id == scrollerId
            val parts = ArrayList<String>()
            n.config.getOrNull(SemanticsProperties.EditableText)?.let { parts += it.text }
            if (parts.isEmpty()) n.config.getOrNull(SemanticsProperties.Text)?.forEach { parts += it.text }
            for (t in parts) {
                if (t.isBlank()) continue
                // positionInRoot is not clipped by the scroller (boundsInRoot is), so it plus the scroll value is
                // the block's place in the scrolled content: the same on every page.
                val y = n.positionInRoot.y + if (inside) scroll else 0f
                val key = "$t@${(y / 8).roundToInt()}@${(n.positionInRoot.x / 8).roundToInt()}"
                if (key !in into) into[key] = TextBlock(t)
            }
            n.children.forEach { walk(it, inside) }
        }
        roots().forEach { walk(it, false) }
    }

    // ------------------------------------------------------------------ files

    private fun writeText(shot: Shot, text: List<TextBlock>) {
        val sb = StringBuilder()
        sb.append("# ").append(shot.id).append('\n')
        sb.append("# ").append(shot.screen).append(" | ").append(shot.state).append('\n')
        sb.append("# Visible text of the phone-light variant, one block per entry, in reading order (whole scroll height).\n")
        sb.append("# words: ").append(text.sumOf { it.words }).append(", blocks: ").append(text.size).append('\n')
        sb.append('\n')
        for (b in text) {
            sb.append("- ").append(b.text.replace("\n", "\n  ")).append("   [").append(b.words).append("]\n")
        }
        File(ShotOut.text, "${shot.id}.txt").writeText(sb.toString())
    }

    private fun writeRecord(shot: Shot, images: List<String>, text: List<TextBlock>, notes: List<String>) {
        val longest = text.maxOfOrNull { it.words } ?: 0
        val lines = listOf(
            "id=${shot.id}",
            "screen=${shot.screen.oneLine()}",
            "reached=${shot.reached.oneLine()}",
            "state=${shot.state.oneLine()}",
            "images=${images.joinToString(",")}",
            "words=${text.sumOf { it.words }}",
            "blocks=${text.size}",
            "longest=$longest",
            "longestText=${(text.maxByOrNull { it.words }?.text ?: "").oneLine()}",
            "notes=${notes.joinToString("; ").oneLine()}",
        )
        File(ShotOut.records, "${shot.id}.txt").writeText(lines.joinToString("\n") + "\n")
    }

    private fun String.oneLine() = replace('\n', ' ').replace('\r', ' ')
}
