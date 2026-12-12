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
        // The real WHTP203e's reply: dots per mm as "8.0".
        val id = PrinterClient.parseHostId("WHTP203e,V1.036,8.0,5083KB")!!
        assertEquals("WHTP203e", id.model)
        assertEquals("V1.036", id.firmware)
        assertEquals(203, id.dpi)
        assertEquals(203, PrinterClient.parseHostId("WHTP203e,V1.0,8,8192KB")!!.dpi)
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

    /** The real WHTP203e's ~HS reply, with fields flipped to test each flag. */
    private fun hs(a: String = "150,0,0,1215,000,0,0,0,000,0,0,0", b: String = "000,0,0,0,0,2,0,0,00000000,1,000") =
        "\u0002$a\u0003\r\n\u0002$b\u0003\r\n\u00028888,0\u0003\r\n"

    @Test
    fun hostStatusOfAReadyPrinter() {
        val status = PrinterClient.parseHostStatus(hs())!!
        assertEquals(PrinterClient.HostStatus(), status)
        assertTrue(status.problems().isEmpty())
    }

    @Test
    fun hostStatusProblems() {
        assertEquals(listOf("it's out of labels"), PrinterClient.parseHostStatus(hs(a = "150,1,0,1215,000,0,0,0,000,0,0,0"))!!.problems())
        assertEquals(listOf("it's paused"), PrinterClient.parseHostStatus(hs(a = "150,0,1,1215,000,0,0,0,000,0,0,0"))!!.problems())
        assertEquals(listOf("the print head is too hot"), PrinterClient.parseHostStatus(hs(a = "150,0,0,1215,000,0,0,0,000,0,0,1"))!!.problems())
        val open = PrinterClient.parseHostStatus(hs(b = "000,0,1,0,0,2,0,0,00000000,1,000"))!!
        assertTrue(open.headOpen)
        assertEquals("The printer can't print right now: the print head is open and it's out of labels.",
            PrinterClient.NotReadyException(listOf("the print head is open", "it's out of labels")).message)
        // Ribbon out doesn't stop a direct thermal printer.
        assertTrue(PrinterClient.parseHostStatus(hs(b = "000,0,0,1,0,2,0,0,00000000,1,000"))!!.problems().isEmpty())
    }

    @Test
    fun noOrGarbledStatusMeansUnknown() {
        assertNull(PrinterClient.parseHostStatus(""))
        assertNull(PrinterClient.parseHostStatus("\u0002150,0\u0003"))
    }

    @Test
    fun joinsProblemsInWords() {
        assertEquals("a", PrinterClient.joinWithAnd(listOf("a")))
        assertEquals("a and b", PrinterClient.joinWithAnd(listOf("a", "b")))
        assertEquals("a, b and c", PrinterClient.joinWithAnd(listOf("a", "b", "c")))
    }

    @Test
    fun labelsFromAnotherAppKeepTheirExactSize() {
        val size = PrintLabelsIntent.exact(2250, 1250)
        assertEquals("2.25 × 1.25 in", size.label)
        assertEquals(457 to 254, size.widthDots() to size.heightDots())
    }

    @Test
    fun customLabelSizes() {
        val size = LabelSize.custom(3500, 1250)
        assertEquals("3.5 × 1.25 in (custom)", size.label)
        assertEquals(711, size.widthDots())
        assertEquals("4", LabelSize.inches(4000))
        val p = PrinterProfile("id", "p", "h")
        p.labelSize = size
        assertEquals(LabelSize.CUSTOM_ID, p.labelSizeId)
        assertEquals(size, p.labelSize)
        p.labelSize = LabelSize.ALL[1]
        assertEquals(LabelSize.ALL[1], p.labelSize)
        assertEquals(3500, p.customWidthMils) // kept for next time
    }

    @Test
    fun tsplPrintersAnswerCmdError() {
        // What the Phomemo D530 Pro sends back to ~HI, sometimes after a
        // status line left over from an earlier connection.
        val reply = "SSSGETPRINTING:DONE\r\nCmd error:~HI"
        assertTrue(PrinterClient.isTsplReply(reply))
        assertNull(PrinterClient.parseHostId(reply))
        assertTrue(PrinterClient.tsplErrorComplete("Cmd error:~HI\r\n"))
        assertFalse(PrinterClient.tsplErrorComplete("Cmd error:~H"))
        assertFalse(PrinterClient.isTsplReply("WHTP203e,V1.036,8.0,5083KB"))
    }

    @Test
    fun becomingTsplUsesLPrintsTsplSettings() {
        val p = PrinterProfile("id", "D530 Pro", "192.168.1.126")
        assertEquals(PrintLanguage.ZPL, p.language)
        assertTrue(p.reportsStatus)
        p.becomeTspl()
        assertEquals(PrintLanguage.TSPL, p.language)
        assertFalse(p.rotate180)
        assertEquals(PrinterProfile.TSPL_SPEED_IPS, p.speedIps)
        assertFalse(p.reportsStatus)
        // A speed already chosen is kept.
        val q = PrinterProfile("id2", "Other", "h", speedIps = 4).apply { becomeTspl() }
        assertEquals(4, q.speedIps)
        p.becomeZpl()
        assertEquals(PrintLanguage.ZPL, p.language)
        assertTrue(p.rotate180)
    }

    @Test
    fun encodesInThePrintersLanguage() {
        val label = MonoBitmap(1200, 1800)
        val p = PrinterProfile("id", "D530 Pro", "h", dpi = 300).apply { becomeTspl() }
        val tspl = String(p.encode(listOf(label)), Charsets.ISO_8859_1)
        assertTrue(tspl.startsWith("SIZE 102 mm,152 mm\nDIRECTION 0,0\nGAP 3 mm,0 mm\nDENSITY 8\nSPEED 2\nCLS\n"))
        val zpl = String(PrinterProfile("id", "WHTP203e", "h").encode(listOf(MonoBitmap(812, 1218))), Charsets.US_ASCII)
        assertTrue(zpl.startsWith("^MMT,Y\n~SD15\n^XA\n^POI\n"))
    }

    @Test
    fun darknessKeepsItsShareInTspl() {
        // ZPL darkness 0-30 as LPrint's percentage gives the same ~SD back.
        for (sd in 0..30) assertEquals(sd, 30 * PrinterProfile.darknessPercent(sd) / 100)
        assertEquals(50, PrinterProfile.darknessPercent(15))
    }
}
