package io.github.mooseontehloose.zplprint

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.net.ServerSocket
import kotlin.concurrent.thread

class WebTitleTest {
    private val whtp203eHome = javaClass.getResource("/whtp203e-home.html")!!.readText()

    @Test
    fun readsTheWhtp203eTitle() {
        assertEquals("WHTP203e Print Server", PrinterFinder.titleOf(whtp203eHome))
        assertEquals("WHTP203e", PrinterFinder.printerNameFromTitle("WHTP203e Print Server"))
    }

    @Test
    fun keepsOtherTitles() {
        assertEquals("ZD421 - Home", PrinterFinder.printerNameFromTitle("ZD421 - Home"))
        assertEquals("Printer", PrinterFinder.printerNameFromTitle("Printer - Web Server"))
        assertNull(PrinterFinder.titleOf("<html><body>no title</body></html>"))
    }

    @Test
    fun fetchesTheTitleOverASocket() {
        // Serves the WHTP203e's page the way its Ethernut web server does.
        ServerSocket(0).use { server ->
            val t = thread {
                server.accept().use { s ->
                    s.getInputStream().read(ByteArray(1024))
                    s.getOutputStream().write(
                        ("HTTP/1.1 200 Ok\r\nServer: Ethernut 4.8.7.0\r\nContent-Type: text/html\r\n" +
                            "Connection: close\r\n\r\n$whtp203eHome").toByteArray(),
                    )
                }
            }
            assertEquals("WHTP203e Print Server", PrinterFinder.webTitle("127.0.0.1", server.localPort))
            t.join()
        }
    }

    @Test
    fun nothingListeningGivesNull() {
        val port = ServerSocket(0).use { it.localPort }
        assertNull(PrinterFinder.webTitle("127.0.0.1", port, timeoutMs = 500))
    }
}
