package io.github.mooseontehloose.zplprint.zpl

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * lprint-sample-label.zpl is what the WHTP203e fork of LPrint (driver
 * zpl_4inch-203dpi-dt, default settings) sent for testsuite/sample-label.pwg.
 * Decoding its bitmap and encoding it again must give the same bytes, apart
 * from the ~HQES status queries LPrint mixes into the stream.
 */
class LPrintCompatibilityTest {

    @Test
    fun reencodingLPrintOutputGivesIdenticalBytes() {
        val lprint = javaClass.getResourceAsStream("/lprint-sample-label.zpl")!!
            .readBytes().toString(Charsets.US_ASCII)
            .replace("~HQES\n", "")

        val label = decodeGfa(lprint)
        assertEquals(812, label.width)
        assertEquals(1218, label.height)
        val inked = (0 until label.height).sumOf { y -> (0 until label.width).count { x -> label.isBlack(x, y) } }
        assertTrue("sample label should have content, got $inked black dots", inked > 10_000)

        val ours = ZplEncoder.encodeJob(listOf(label)).toString(Charsets.US_ASCII)
        assertEquals(lprint, ours)
    }

    companion object {
        /** Decodes the first ^GFA field (ZPL ASCII compression) into a bitmap. */
        fun decodeGfa(zpl: String): MonoBitmap {
            val width = Regex("""\^PW(\d+)""").find(zpl)!!.groupValues[1].toInt()
            val header = Regex("""\^GFA,(\d+),(\d+),(\d+),""").find(zpl)!!
            val total = header.groupValues[1].toInt()
            val bytesPerRow = header.groupValues[3].toInt()
            val height = total / bytesPerRow
            val bitmap = MonoBitmap(width, height)
            assertEquals(bitmap.bytesPerRow, bytesPerRow)

            val data = zpl.substring(header.range.last + 1, zpl.indexOf("^FS", header.range.last))
            val row = StringBuilder()
            var y = 0
            var count = 0

            fun finishRow() {
                for (i in 0 until bytesPerRow) {
                    bitmap.data[y * bytesPerRow + i] = row.substring(2 * i, 2 * i + 2).toInt(16).toByte()
                }
                row.clear()
                y++
            }

            for (c in data) {
                when (c) {
                    in 'G'..'Y' -> count += c - 'F'
                    in 'g'..'y' -> count += (c - 'f') * 20
                    'z' -> count += 400
                    ',' -> { while (row.length < 2 * bytesPerRow) row.append('0'); finishRow() }
                    '!' -> { while (row.length < 2 * bytesPerRow) row.append('F'); finishRow() }
                    ':' -> {
                        val prev = (y - 1) * bytesPerRow
                        for (i in 0 until bytesPerRow) row.append("%02X".format(bitmap.data[prev + i].toInt() and 0xFF))
                        finishRow()
                    }
                    in '0'..'9', in 'A'..'F' -> {
                        repeat(maxOf(count, 1)) { row.append(c) }
                        count = 0
                        if (row.length == 2 * bytesPerRow) finishRow()
                    }
                    else -> error("unexpected '$c' in ^GFA data")
                }
            }
            assertEquals("rows decoded", height, y)
            return bitmap
        }
    }
}
