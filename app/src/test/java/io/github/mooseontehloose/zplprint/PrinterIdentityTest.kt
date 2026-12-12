package io.github.mooseontehloose.zplprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PrinterIdentityTest {
    @Test
    fun tsplModelRepliesAreTrimmedAndErrorsIgnored() {
        assertEquals("TE310", PrinterClient.parseTsplModel("TE310\r\n"))
        assertEquals("D530 PRO", PrinterClient.parseTsplModel("  D530 PRO\r"))
        assertNull(PrinterClient.parseTsplModel("Cmd error:~!T\r\n"))
        assertNull(PrinterClient.parseTsplModel(""))
        assertNull(PrinterClient.parseTsplModel("\r\n"))
    }

    @Test
    fun tsplResolutionIsToldFromTheModel() {
        assertEquals(300, PrinterClient.tsplDpiForModel("D530 PRO"))
        assertEquals(300, PrinterClient.tsplDpiForModel("Phomemo D530Pro"))
        assertEquals(203, PrinterClient.tsplDpiForModel("TE210"))
        assertEquals(300, PrinterClient.tsplDpiForModel("TE310"))
        assertEquals(203, PrinterClient.tsplDpiForModel("TTP-244 Pro"))
        assertEquals(300, PrinterClient.tsplDpiForModel("TTP-345"))
        assertEquals(600, PrinterClient.tsplDpiForModel("MH640"))
        assertEquals(203, PrinterClient.tsplDpiForModel("TSC TX200"))
        assertEquals(203, PrinterClient.tsplDpiForModel("ttp-2410mt"))
        // Not known: left for the user to choose.
        assertNull(PrinterClient.tsplDpiForModel("D520"))
        assertNull(PrinterClient.tsplDpiForModel("XP-420B"))
        assertNull(PrinterClient.tsplDpiForModel("TE"))
        assertNull(PrinterClient.tsplDpiForModel(""))
    }

    @Test
    fun addressesAreHostAndPort() {
        assertEquals("192.168.1.20" to 9100, PrinterProfile.parseAddress(" 192.168.1.20 "))
        assertEquals("192.168.1.20" to 6101, PrinterProfile.parseAddress("192.168.1.20:6101"))
        assertEquals("printer.local" to 9100, PrinterProfile.parseAddress("socket://printer.local/"))
        assertNull(PrinterProfile.parseAddress(""))
        assertNull(PrinterProfile.parseAddress("192.168.1.20:99999"))
        assertNull(PrinterProfile.parseAddress("my printer"))
        assertNull(PrinterProfile.parseAddress("..."))
    }
}
