package io.github.mooseontehloose.zplprint.tspl

import io.github.mooseontehloose.zplprint.zpl.MediaTracking
import io.github.mooseontehloose.zplprint.zpl.MonoBitmap
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Expected bytes follow lprint-tspl.c (rstartpage, rwriteline, rendpage) with
 * the defaults LPrint used for the Phomemo D530 Pro (driver tspl_300dpi, 4x6
 * labels, gap tracking, darkness 50 %, portrait), which printed correctly.
 */
class TsplEncoderTest {

    private fun ascii(s: String) = s.toByteArray(Charsets.US_ASCII)

    @Test
    fun blank4x6At300DpiMatchesLPrint() {
        val label = MonoBitmap(1200, 1800)
        val job = TsplEncoder.encodeJob(listOf(label), TsplOptions(dpi = 300))
        val expected = ascii(
            "SIZE 102 mm,152 mm\nDIRECTION 0,0\nGAP 3 mm,0 mm\nDENSITY 8\nCLS\nBITMAP 0,0,150,1800,1,",
        ) + ByteArray(150 * 1800) { 0xFF.toByte() } + ascii("PRINT 1,1\n")
        assertArrayEquals(expected, job)
    }

    @Test
    fun sizeIsTheSameAtEitherResolution() {
        // 4x6 in at 203 dpi is 812 x 1218 dots: still SIZE 102 mm,152 mm.
        assertTrue(TsplEncoder.labelHeader(MonoBitmap(812, 1218), TsplOptions(dpi = 203)).startsWith("SIZE 102 mm,152 mm\n"))
        // 2.25 x 1.25 in at 300 dpi.
        assertTrue(TsplEncoder.labelHeader(MonoBitmap(675, 375), TsplOptions(dpi = 300)).startsWith("SIZE 57 mm,32 mm\n"))
    }

    @Test
    fun blackIsZeroAndRowPaddingIsWhite() {
        // 10 dots wide: 2 bytes per row, the last 6 bits are padding.
        val label = MonoBitmap(10, 2)
        label.setBlack(0, 0)
        label.setBlack(9, 0)
        for (x in 0 until 10) label.setBlack(x, 1)
        val job = TsplEncoder.encodeJob(listOf(label), TsplOptions(dpi = 300))
        val header = ascii("SIZE 1 mm,0 mm\nDIRECTION 0,0\nGAP 3 mm,0 mm\nDENSITY 8\nCLS\nBITMAP 0,0,2,2,1,")
        val rows = byteArrayOf(0x7F, 0xBF.toByte(), 0x00, 0x3F)
        assertArrayEquals(header + rows + ascii("PRINT 1,1\n"), job)
    }

    @Test
    fun eachLabelIsItsOwnPage() {
        val job = String(TsplEncoder.encodeJob(List(3) { MonoBitmap(300, 300) }, TsplOptions(dpi = 300)), Charsets.ISO_8859_1)
        assertEquals(3, Regex("SIZE 25 mm,25 mm\n").findAll(job).count())
        assertEquals(3, Regex("PRINT 1,1\n").findAll(job).count())
    }

    @Test
    fun densityDirectionTrackingAndSpeed() {
        fun header(o: TsplOptions) = TsplEncoder.labelHeader(MonoBitmap(8, 1), o)
        val base = TsplOptions(dpi = 300)
        // DENSITY is (darkness * 15 + 50) / 100, as in LPrint.
        assertTrue(header(base.copy(darknessPercent = 0)).contains("DENSITY 0\n"))
        assertTrue(header(base.copy(darknessPercent = 100)).contains("DENSITY 15\n"))
        assertTrue(header(base.copy(darknessPercent = 70)).contains("DENSITY 11\n"))
        assertTrue(header(base.copy(rotate180 = true)).contains("DIRECTION 180,0\n"))
        assertTrue(header(base.copy(tracking = MediaTracking.WEB)).contains("GAP 3 mm,0 mm\n"))
        assertTrue(header(base.copy(tracking = MediaTracking.CONTINUOUS)).contains("GAP 0 mm,0 mm\n"))
        // SPEED follows DENSITY, as in lprint_tspl_rstartpage().
        assertTrue(header(base.copy(speedIps = 2)).contains("DENSITY 8\nSPEED 2\nCLS\n"))
        assertTrue(!header(base).contains("SPEED"))
    }

    @Test
    fun millimetresRoundLikeLPrint() {
        assertEquals(10160, TsplEncoder.dotsToPwg(1200, 300))
        assertEquals(15240, TsplEncoder.dotsToPwg(1218, 203))
        assertEquals(102, TsplEncoder.pwgToMm(10160))
        assertEquals(152, TsplEncoder.pwgToMm(15240))
        assertEquals(57, TsplEncoder.pwgToMm(5715))
    }
}
