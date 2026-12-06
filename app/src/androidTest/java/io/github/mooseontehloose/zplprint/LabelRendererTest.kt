package io.github.mooseontehloose.zplprint

import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfDocument
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import io.github.mooseontehloose.zplprint.zpl.MonoBitmap
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/**
 * Renders PDFs made on the device, each page holding a framed block of
 * "content" with a solid marker square in the block's top-left corner, and
 * checks where the marker lands on the label: top-left if the content kept
 * its orientation, top-right if it was turned a quarter turn clockwise.
 */
@RunWith(AndroidJUnit4::class)
class LabelRendererTest {
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val files = mutableListOf<File>()

    /** A page [w] x [h] points with content in [content]. */
    private data class Page(val w: Int, val h: Int, val content: RectF)

    private fun pdf(vararg pages: Page): File {
        val doc = PdfDocument()
        val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.BLACK }
        pages.forEachIndexed { i, p ->
            val page = doc.startPage(PdfDocument.PageInfo.Builder(p.w, p.h, i + 1).create())
            val c = p.content
            paint.style = Paint.Style.STROKE
            paint.strokeWidth = 2f
            page.canvas.drawRect(c, paint)
            paint.style = Paint.Style.FILL
            val m = minOf(c.width(), c.height()) * 0.3f
            page.canvas.drawRect(c.left, c.top, c.left + m, c.top + m, paint)
            doc.finishPage(page)
        }
        val file = File.createTempFile("test", ".pdf", context.cacheDir)
        file.outputStream().use { doc.writeTo(it) }
        doc.close()
        files += file
        return file
    }

    @After
    fun cleanUp() = files.forEach { it.delete() }

    private fun ink(label: MonoBitmap, x0: Int, y0: Int, x1: Int, y1: Int): Double {
        var n = 0
        for (y in y0 until y1) for (x in x0 until x1) if (label.isBlack(x, y)) n++
        return n.toDouble() / ((x1 - x0) * (y1 - y0))
    }

    private enum class Corner { TOP_LEFT, TOP_RIGHT, BOTTOM_LEFT, BOTTOM_RIGHT }

    /**
     * The corner of the printed content holding the marker: the one much
     * darker than the rest. Corners of the content, not the label, since
     * content of a different shape is centered with white around it.
     */
    private fun markerCorner(label: MonoBitmap): Corner {
        var left = label.width; var top = label.height; var right = 0; var bottom = 0
        for (y in 0 until label.height) for (x in 0 until label.width) if (label.isBlack(x, y)) {
            left = minOf(left, x); right = maxOf(right, x + 1); top = minOf(top, y); bottom = maxOf(bottom, y + 1)
        }
        assertTrue("blank label", right > left)
        val cw = (right - left) / 6
        val ch = (bottom - top) / 6
        val corners = mapOf(
            Corner.TOP_LEFT to ink(label, left, top, left + cw, top + ch),
            Corner.TOP_RIGHT to ink(label, right - cw, top, right, top + ch),
            Corner.BOTTOM_LEFT to ink(label, left, bottom - ch, left + cw, bottom),
            Corner.BOTTOM_RIGHT to ink(label, right - cw, bottom - ch, right, bottom),
        )
        val (corner, darkest) = corners.maxBy { it.value }
        assertTrue("marker not found: $corners", darkest > 0.5)
        assertTrue("two dark corners: $corners", corners.values.count { it > 0.3 } == 1)
        return corner
    }

    private val fourBySix = LabelSize.DEFAULT
    private val options = LabelRenderer.Options()

    private fun renderOne(page: Page, options: LabelRenderer.Options = this.options, size: LabelSize = fourBySix) =
        LabelRenderer.renderPdf(pdf(page), size, options).single()

    @Test
    fun labelShapedPageKeepsItsOrientationEvenWithWideContent() {
        // The Print dialog lays a job out on a 4x6 page. Its content, once
        // trimmed, is wider than tall, but it must not be turned (the bug
        // found in the emulator on 2026-12-06).
        val label = renderOne(Page(288, 432, RectF(20f, 20f, 268f, 180f)))
        assertEquals(Corner.TOP_LEFT, markerCorner(label))
    }

    @Test
    fun portraitLabelInTheCornerOfALetterPage() {
        val label = renderOne(Page(612, 792, RectF(36f, 36f, 324f, 468f)))
        assertEquals(Corner.TOP_LEFT, markerCorner(label))
    }

    @Test
    fun landscapeLetterPageIsTurned() {
        val label = renderOne(Page(792, 612, RectF(36f, 36f, 468f, 324f)))
        assertEquals(Corner.TOP_RIGHT, markerCorner(label))
    }

    @Test
    fun wideLabelOnTheTopHalfOfAPortraitLetterPageIsTurned() {
        val label = renderOne(Page(612, 792, RectF(36f, 36f, 468f, 324f)))
        assertEquals(Corner.TOP_RIGHT, markerCorner(label))
    }

    @Test
    fun withAutoRotateOffNothingIsTurned() {
        val label = renderOne(Page(612, 792, RectF(36f, 36f, 468f, 324f)), options.copy(autoRotate = false))
        assertEquals(Corner.TOP_LEFT, markerCorner(label))
    }

    @Test
    fun labelsAreTheSizeOfTheStockAtThePrinterResolution() {
        val page = Page(612, 792, RectF(36f, 36f, 324f, 468f))
        renderOne(page).let { assertEquals(812 to 1218, it.width to it.height) }
        renderOne(page, options.copy(dpi = 300)).let { assertEquals(1200 to 1800, it.width to it.height) }
        renderOne(page, size = LabelSize.ALL.first { it.id == "label_4x2" }).let { assertEquals(812 to 406, it.width to it.height) }
        renderOne(page, size = LabelSize.custom(2250, 1250)).let { assertEquals(457 to 254, it.width to it.height) }
    }

    @Test
    fun everyPageBecomesALabelAndIsReportedInOrder() {
        val page = Page(288, 432, RectF(20f, 20f, 268f, 412f))
        val seen = mutableListOf<Pair<Int, Int>>()
        val labels = LabelRenderer.renderPdf(pdf(page, page, page), fourBySix, options, progress = { i, count, _ -> seen += i to count })
        assertEquals(3, labels.size)
        assertEquals(listOf(0 to 3, 1 to 3, 2 to 3), seen)
    }

    @Test
    fun renderingStopsWhenCancelled() {
        val page = Page(288, 432, RectF(20f, 20f, 268f, 412f))
        var rendered = 0
        try {
            LabelRenderer.renderPdf(pdf(page, page, page), fourBySix, options, progress = { _, _, _ -> rendered++ }, isCancelled = { rendered >= 1 })
            fail("expected CancelledException")
        } catch (_: LabelRenderer.CancelledException) {
        }
        assertEquals(1, rendered)
    }
}
