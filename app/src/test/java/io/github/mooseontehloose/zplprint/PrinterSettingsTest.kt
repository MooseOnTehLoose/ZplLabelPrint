package io.github.mooseontehloose.zplprint

import io.github.mooseontehloose.zplprint.zpl.MediaTracking
import io.github.mooseontehloose.zplprint.zpl.MonoBitmap
import io.github.mooseontehloose.zplprint.zpl.ZplEncoder
import io.github.mooseontehloose.zplprint.zpl.ZplOptions
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PrinterSettingsTest {

    @Test
    fun labelSizesAtEachResolution() {
        val fourBySix = LabelSize.DEFAULT
        assertEquals(812, fourBySix.widthDots())
        assertEquals(1218, fourBySix.heightDots())
        assertEquals(1200, fourBySix.widthDots(300))
        assertEquals(1800, fourBySix.heightDots(300))
        assertEquals(2400, fourBySix.widthDots(600))
    }

    @Test
    fun hostIdentification() {
        val id = PrinterClient.parseHostId("WHTP203e,V1.0,8,8192KB")!!
        assertEquals("WHTP203e", id.model)
        assertEquals("V1.0", id.firmware)
        assertEquals(203, id.dpi)
        assertEquals(300, PrinterClient.parseHostId("ZD421-300dpi,V84.20.18Z,12,8176KB")!!.dpi)
        assertNull(PrinterClient.parseHostId("Some printer")!!.dpi)
        assertNull(PrinterClient.parseHostId(""))
    }

    private fun zplFor(tracking: MediaTracking): String {
        val label = MonoBitmap(16, 4)
        return String(ZplEncoder.encodeJob(listOf(label), ZplOptions(tracking = tracking)), Charsets.US_ASCII)
    }

    @Test
    fun mediaTrackingCommandsMatchLPrint() {
        val mark = zplFor(MediaTracking.MARK)
        assertTrue(mark.contains("^LT0\n^MNM\n^MTD\n"))
        val web = zplFor(MediaTracking.WEB)
        assertTrue(web.contains("^LT0\n^MNY\n^MTD\n"))
        assertFalse(web.contains("^MNM"))
        // Continuous media also needs the label length, as LPrint sends it.
        assertTrue(zplFor(MediaTracking.CONTINUOUS).contains("^LT0\n^LL4\n^MNN\n^MTD\n"))
    }

    @Test
    fun shiftMovesInkAndClipsAtTheEdges() {
        val b = MonoBitmap(10, 10)
        b.setBlack(0, 0)
        b.setBlack(9, 9)
        val moved = b.shifted(2, 3)
        assertTrue(moved.isBlack(2, 3))
        assertFalse(moved.isBlack(0, 0))
        assertEquals(1, moved.toArgb().count { it == 0xFF000000.toInt() }) // (9,9) fell off
        val back = b.shifted(-1, -1)
        assertTrue(back.isBlack(8, 8))
        assertEquals(1, back.toArgb().count { it == 0xFF000000.toInt() })
        assertTrue(b.shifted(0, 0) === b)
    }

    @Test
    fun alignmentConvertsMillimetresAtThePrinterResolution() {
        val p = PrinterProfile("id", "p", "h", offsetXmm = 1f, offsetYmm = -2.5f)
        assertEquals(8, p.mmToDots(1f)) // 203 dpi: 7.99 dots per mm
        assertEquals(-20, p.mmToDots(-2.5f))
        p.dpi = 300
        assertEquals(12, p.mmToDots(1f))

        val label = MonoBitmap(40, 40).apply { setBlack(10, 30) }
        val sent = p.aligned(listOf(label)).single()
        assertTrue(sent.isBlack(22, 0)) // 12 dots right, 30 dots up at 300 dpi
    }
}
