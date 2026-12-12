package io.github.mooseontehloose.zplprint

import android.content.ContentResolver
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import io.github.mooseontehloose.zplprint.zpl.Dither
import io.github.mooseontehloose.zplprint.zpl.MonoBitmap
import java.io.File
import java.io.IOException
import kotlin.math.max
import kotlin.math.min

/** Turns PDF pages and images into label bitmaps at the printer's resolution. */
object LabelRenderer {

    data class Options(
        val trimMargins: Boolean = true,
        val autoRotate: Boolean = true,
        /** The printer's resolution in dots per inch. */
        val dpi: Int = LabelSize.DPI,
    )

    /** Something drawable, measured in its own units (PDF points or image pixels). */
    interface Source {
        val width: Int
        val height: Int
        /** Draws onto [target], which is already white, mapping source units through [matrix]. */
        fun draw(target: Bitmap, matrix: Matrix)
    }

    private class PdfPageSource(private val page: PdfRenderer.Page) : Source {
        override val width get() = page.width
        override val height get() = page.height
        override fun draw(target: Bitmap, matrix: Matrix) =
            page.render(target, null, matrix, PdfRenderer.Page.RENDER_MODE_FOR_PRINT)
    }

    class ImageSource(private val image: Bitmap) : Source {
        override val width get() = image.width
        override val height get() = image.height
        override fun draw(target: Bitmap, matrix: Matrix) {
            Canvas(target).drawBitmap(image, matrix, Paint(Paint.FILTER_BITMAP_FLAG or Paint.ANTI_ALIAS_FLAG))
        }
    }

    /** Hears about each label as soon as it's rendered: its index, and how many there will be. */
    fun interface Progress {
        fun onLabel(index: Int, count: Int, label: MonoBitmap)
    }

    /** Thrown when rendering is stopped early (see [renderPdf]'s isCancelled). */
    class CancelledException : IOException("Rendering was cancelled")

    /**
     * Every page of a PDF file, one label each. [progress] hears about each
     * label as it's done; [isCancelled] is checked before each page.
     */
    fun renderPdf(
        file: File,
        size: LabelSize,
        options: Options,
        landscape: Boolean = false,
        progress: Progress? = null,
        isCancelled: () -> Boolean = { false },
    ): List<MonoBitmap> =
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { fd ->
            PdfRenderer(fd).use { pdf ->
                if (pdf.pageCount == 0) throw IOException("The document has no pages")
                (0 until pdf.pageCount).map { i ->
                    if (isCancelled()) throw CancelledException()
                    pdf.openPage(i).use { page -> render(PdfPageSource(page), size, options, landscape) }
                        .also { progress?.onLabel(i, pdf.pageCount, it) }
                }
            }
        }

    /** A PDF or image from a content:// or file:// URI. */
    fun renderUri(
        resolver: ContentResolver,
        uri: Uri,
        cacheDir: File,
        size: LabelSize,
        options: Options,
        progress: Progress? = null,
        isCancelled: () -> Boolean = { false },
    ): List<MonoBitmap> {
        val type = resolver.getType(uri) ?: ""
        if (type == "application/pdf" || uri.path.orEmpty().endsWith(".pdf", ignoreCase = true)) {
            val tmp = File.createTempFile("doc", ".pdf", cacheDir)
            try {
                (resolver.openInputStream(uri) ?: throw IOException("Can't open $uri")).use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                return renderPdf(tmp, size, options, progress = progress, isCancelled = isCancelled)
            } finally {
                tmp.delete()
            }
        }
        val image = try {
            ImageDecoder.decodeBitmap(ImageDecoder.createSource(resolver, uri)) { decoder, _, _ ->
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            }
        } catch (e: Exception) {
            resolver.openInputStream(uri)?.use { BitmapFactory.decodeStream(it) }
                ?: throw IOException("Can't read this file as a PDF or an image", e)
        }
        return listOf(render(ImageSource(image), size, options).also { progress?.onLabel(0, 1, it) })
    }

    /**
     * Fits [source] onto a [size] label, centered. With trimMargins, white
     * space around the content is cropped first; with autoRotate (or a
     * landscape print job) content is turned sideways if it then fills more
     * of the label. A page that already has the label's shape (as the Print
     * dialog lays out a 4x6 job) keeps its own orientation, whatever the
     * shape of its content.
     */
    fun render(source: Source, size: LabelSize, options: Options, landscape: Boolean = false): MonoBitmap {
        val w = size.widthDots(options.dpi)
        val h = size.heightDots(options.dpi)
        val box = if (options.trimMargins) contentBox(source) else RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())

        val upright = min(w / box.width(), h / box.height())
        val sideways = min(w / box.height(), h / box.width())
        val rotate = landscape || (options.autoRotate && when (pageShape(source, w, h)) {
            PageShape.LABEL -> false
            PageShape.LABEL_SIDEWAYS -> true
            PageShape.OTHER -> sideways > upright * 1.01f
        })
        val scale = if (rotate) sideways else upright

        val matrix = Matrix().apply {
            postTranslate(-box.centerX(), -box.centerY())
            if (rotate) postRotate(90f)
            postScale(scale, scale)
            postTranslate(w / 2f, h / 2f)
        }

        val bitmap = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        source.draw(bitmap, matrix)
        val mono = Dither.toMono(luminance(bitmap), w, h, Dither.gammaFor(options.dpi))
        bitmap.recycle()
        return mono
    }

    private enum class PageShape { LABEL, LABEL_SIDEWAYS, OTHER }

    /** Whether the page has the label's proportions (within 3%), upright or turned. */
    private fun pageShape(source: Source, w: Int, h: Int): PageShape {
        val page = source.width.toFloat() / source.height
        val label = w.toFloat() / h
        return when {
            kotlin.math.abs(page / label - 1f) < 0.03f -> PageShape.LABEL
            kotlin.math.abs(page * label - 1f) < 0.03f -> PageShape.LABEL_SIDEWAYS
            else -> PageShape.OTHER
        }
    }

    /** The bounding box of non-white content, in source units, or the whole source if blank. */
    private fun contentBox(source: Source): RectF {
        val full = RectF(0f, 0f, source.width.toFloat(), source.height.toFloat())
        // A quick low-resolution pass is plenty to find the content.
        val s = min(1f, 1000f / max(source.width, source.height))
        val bw = max(1, (source.width * s).toInt())
        val bh = max(1, (source.height * s).toInt())
        val bitmap = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888)
        bitmap.eraseColor(Color.WHITE)
        source.draw(bitmap, Matrix().apply { setScale(s, s) })
        val gray = luminance(bitmap)
        bitmap.recycle()

        var left = bw; var top = bh; var right = -1; var bottom = -1
        for (y in 0 until bh) for (x in 0 until bw) {
            if (gray[y * bw + x] < 224) {
                if (x < left) left = x
                if (x > right) right = x
                if (y < top) top = y
                if (y > bottom) bottom = y
            }
        }
        if (right < 0) return full

        val pad = 2
        return RectF(
            max(0, left - pad) / s,
            max(0, top - pad) / s,
            min(bw, right + 1 + pad) / s,
            min(bh, bottom + 1 + pad) / s,
        )
    }

    private fun luminance(bitmap: Bitmap): IntArray {
        val px = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(px, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        for (i in px.indices) {
            val c = px[i]
            px[i] = (299 * ((c shr 16) and 255) + 587 * ((c shr 8) and 255) + 114 * (c and 255)) / 1000
        }
        return px
    }
}
