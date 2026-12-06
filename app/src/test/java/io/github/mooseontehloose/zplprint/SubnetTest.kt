package io.github.mooseontehloose.zplprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class SubnetTest {
    private fun ip(s: String) = Subnet.toInt(s.split('.').map { it.toInt().toByte() }.toByteArray())

    @Test
    fun roundTrips() {
        assertEquals("192.168.1.8", Subnet.toString(ip("192.168.1.8")))
        assertEquals("10.0.2.15", Subnet.toString(ip("10.0.2.15")))
    }

    @Test
    fun slash24SkipsNetworkBroadcastAndSelf() {
        val hosts = Subnet.hosts(ip("192.168.1.20"), 24).map(Subnet::toString)
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertFalse("192.168.1.20" in hosts)
        assertFalse("192.168.1.0" in hosts)
        assertFalse("192.168.1.255" in hosts)
    }

    @Test
    fun widerNetworksSweepOnlyTheirOwnSlash24() {
        val hosts = Subnet.hosts(ip("10.0.7.9"), 16).map(Subnet::toString)
        assertEquals(253, hosts.size)
        assertEquals("10.0.7.1", hosts.first())
        assertEquals("10.0.7.254", hosts.last())
    }

    @Test
    fun smallNetworks() {
        assertEquals(listOf("172.16.0.2"), Subnet.hosts(ip("172.16.0.1"), 30).map(Subnet::toString))
    }
}

class DocumentPrinterTest {
    @Test
    fun officePrinterWithoutZplIsFlagged() {
        val txt = mapOf("pdl" to "application/octet-stream,image/urf,image/pwg-raster", "ty" to "Canon G600 series")
        org.junit.Assert.assertTrue(PrinterFinder.isDocumentPrinter(txt))
    }

    @Test
    fun zebraIsNotFlagged() {
        org.junit.Assert.assertFalse(PrinterFinder.isDocumentPrinter(mapOf("pdl" to "application/vnd.zebra-zpl")))
        org.junit.Assert.assertFalse(PrinterFinder.isDocumentPrinter(mapOf("pdl" to "application/octet-stream", "ty" to "Zebra ZD421")))
    }

    @Test
    fun noPdlListedIsNotFlagged() {
        org.junit.Assert.assertFalse(PrinterFinder.isDocumentPrinter(mapOf("ty" to "Label printer")))
        org.junit.Assert.assertFalse(PrinterFinder.isDocumentPrinter(emptyMap()))
    }
}
