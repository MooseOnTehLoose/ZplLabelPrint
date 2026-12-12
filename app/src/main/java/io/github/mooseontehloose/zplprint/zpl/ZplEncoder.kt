package io.github.mooseontehloose.zplprint.zpl

import java.io.ByteArrayOutputStream

/**
 * A 1-bit label image. Each row is [bytesPerRow] bytes, most significant bit
 * first, and a set bit prints black (the ZPL ^GF convention).
 */
class MonoBitmap(val width: Int, val height: Int) {
    val bytesPerRow = (width + 7) / 8
    val data = ByteArray(bytesPerRow * height)

    fun setBlack(x: Int, y: Int) {
        val i = y * bytesPerRow + (x ushr 3)
        data[i] = (data[i].toInt() or (0x80 ushr (x and 7))).toByte()
    }

    fun isBlack(x: Int, y: Int): Boolean =
        data[y * bytesPerRow + (x ushr 3)].toInt() and (0x80 ushr (x and 7)) != 0

    /** ARGB pixels (opaque black or white), row by row: exactly the dots that will print. */
    fun toArgb(): IntArray {
        val px = IntArray(width * height)
        for (y in 0 until height) for (x in 0 until width) {
            px[y * width + x] = if (isBlack(x, y)) BLACK else WHITE
        }
        return px
    }

    /**
     * A copy moved [dx] dots right and [dy] dots down (negative: left, up).
     * What moves past an edge is cut off; the space left behind is white.
     */
    fun shifted(dx: Int, dy: Int): MonoBitmap {
        if (dx == 0 && dy == 0) return this
        val out = MonoBitmap(width, height)
        for (y in 0 until height) {
            val ty = y + dy
            if (ty !in 0 until height) continue
            for (x in 0 until width) {
                val tx = x + dx
                if (tx in 0 until width && isBlack(x, y)) out.setBlack(tx, ty)
            }
        }
        return out
    }

    private companion object {
        const val BLACK = 0xFF000000.toInt()
        const val WHITE = 0xFFFFFFFF.toInt()
    }
}

/** How the printer finds the start of each label (ZPL ^MN). */
enum class MediaTracking {
    /** ^MNM, which LPrint sends for both gap and black-mark labels. Works on the WHTP203e. */
    MARK,
    /** ^MNY: gaps (or notches) between labels, the standard ZPL setting. */
    WEB,
    /** ^MNN with ^LL: a continuous roll, cut or torn to the label length. */
    CONTINUOUS,
}

data class ZplOptions(
    /** ZPL darkness, 0-30 (~SD). LPrint's default darkness of 50% is 15. */
    val darkness: Int = 15,
    /** Print upside down (^POI), as LPrint does for every ZPL printer. */
    val rotate180: Boolean = true,
    /** Direct thermal (^MTD) rather than thermal transfer (^MTT). */
    val directThermal: Boolean = true,
    val tracking: MediaTracking = MediaTracking.MARK,
    /** Print speed in inches per second (^PR); 0 leaves it to the printer, as LPrint does by default. */
    val speedIps: Int = 0,
)

/**
 * Builds ZPL for label bitmaps, byte for byte the way the WHTP203e fork of
 * LPrint does (lprint-zpl.c): each label is sent inline with ^GFA using ZPL
 * ASCII compression, so nothing is stored in the printer's small RAM.
 */
object ZplEncoder {
    private val HEX = "0123456789ABCDEF".toByteArray(Charsets.US_ASCII)

    /** The whole job: start-of-job commands, then each label in turn. */
    fun encodeJob(labels: List<MonoBitmap>, options: ZplOptions = ZplOptions()): ByteArray {
        val out = ByteArrayOutputStream()
        out.ascii(jobHeader(options))
        for (label in labels) encodeLabel(label, options, out)
        return out.toByteArray()
    }

    /** lprint_zpl_rstartjob(): tear-off mode and darkness. */
    fun jobHeader(options: ZplOptions): String =
        "^MMT,Y\n~SD%02d\n".format(options.darkness.coerceIn(0, 30))

    /** lprint_zpl_rstartpage(), rwriteline() and rendpage() for one label. */
    fun encodeLabel(label: MonoBitmap, options: ZplOptions, out: ByteArrayOutputStream) {
        val total = label.bytesPerRow * label.height

        out.ascii("^XA\n")
        out.ascii(if (options.rotate180) "^POI\n" else "^PON\n")
        out.ascii("^PW${label.width}\n^LH0,0\n^LT0\n")
        // As lprint_zpl_rstartpage(): LPrint sends ^MNM for both gap and mark
        // tracking (only continuous and web are special-cased), and that is
        // what works on the WHTP203e.
        out.ascii(
            when (options.tracking) {
                MediaTracking.CONTINUOUS -> "^LL${label.height}\n^MNN\n"
                MediaTracking.WEB -> "^MNY\n"
                MediaTracking.MARK -> "^MNM\n"
            },
        )
        out.ascii(if (options.directThermal) "^MTD\n" else "^MTT\n")
        if (options.speedIps > 0) out.ascii("^PR${options.speedIps},${options.speedIps},${options.speedIps}\n")
        out.ascii("^PQ1, 0, 0, N\n")
        out.ascii("^FO0,0^GFA,$total,$total,${label.bytesPerRow},")

        val hex = ByteArray(label.bytesPerRow * 2)
        for (y in 0 until label.height) {
            val start = y * label.bytesPerRow
            if (y > 0 && rowEquals(label.data, start, start - label.bytesPerRow, label.bytesPerRow)) {
                out.write(':'.code)
                continue
            }
            for (i in 0 until label.bytesPerRow) {
                val b = label.data[start + i].toInt() and 0xFF
                hex[2 * i] = HEX[b ushr 4]
                hex[2 * i + 1] = HEX[b and 15]
            }
            writeCompressedRow(hex, out)
        }

        out.ascii("^FS\n^XZ\n")
    }

    /** ZPL ASCII compression of one row of hex digits. */
    internal fun writeCompressedRow(hex: ByteArray, out: ByteArrayOutputStream) {
        var repeatChar = hex[0]
        var repeatCount = 1
        for (i in 1 until hex.size) {
            if (hex[i] == repeatChar) {
                repeatCount++
            } else {
                writeRun(repeatChar, repeatCount, out)
                repeatChar = hex[i]
                repeatCount = 1
            }
        }

        if (repeatChar == '0'.code.toByte()) {
            // Zeros to the end of the row: "," fills them in. Keep an odd
            // zero explicit, as LPrint does.
            if (repeatCount and 1 != 0) {
                repeatCount--
                out.write('0'.code)
            }
            if (repeatCount > 0) out.write(','.code)
        } else {
            writeRun(repeatChar, repeatCount, out)
        }
    }

    /** One run: 'z' = 400, 'g'..'y' = 20..380, 'G'..'Y' = 1..19, then the digit. */
    internal fun writeRun(ch: Byte, count: Int, out: ByteArrayOutputStream) {
        var n = count
        if (n > 1) {
            while (n >= 400) {
                n -= 400
                out.write('z'.code)
            }
            if (n >= 20) {
                out.write('f'.code + n / 20)
                n %= 20
            }
            if (n > 0) out.write('F'.code + n)
        }
        out.write(ch.toInt())
    }

    private fun rowEquals(data: ByteArray, a: Int, b: Int, len: Int): Boolean {
        for (i in 0 until len) if (data[a + i] != data[b + i]) return false
        return true
    }

    private fun ByteArrayOutputStream.ascii(s: String) = write(s.toByteArray(Charsets.US_ASCII))
}
