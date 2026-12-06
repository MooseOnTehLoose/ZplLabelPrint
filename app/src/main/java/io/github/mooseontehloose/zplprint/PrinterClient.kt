package io.github.mooseontehloose.zplprint

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Raw TCP ("socket://host:9100") connection to the label printer. */
class PrinterClient(private val host: String, private val port: Int = 9100) {

    /** Sends a complete job. Throws IOException if the printer can't be reached. */
    fun send(data: ByteArray) {
        connect().use { socket ->
            val out = socket.getOutputStream()
            var off = 0
            while (off < data.size) {
                val n = minOf(CHUNK, data.size - off)
                out.write(data, off, n)
                off += n
            }
            out.flush()
            // Half-close and give the printer a moment to take the last bytes,
            // so closing the socket can't cut the job short.
            socket.shutdownOutput()
            drain(socket, 1500)
        }
    }

    /**
     * Asks the printer to identify itself (~HI). A ZPL printer answers
     * <STX>MODEL,VERSION,DPMM,MEMORY,OPTIONS<ETX>.
     */
    fun hostIdentification(): String {
        connect().use { socket ->
            socket.getOutputStream().apply { write("~HI\n".toByteArray(Charsets.US_ASCII)); flush() }
            val reply = drain(socket, 3000, stopAt = ETX)
            return reply.toString(Charsets.US_ASCII).trim { it.code == STX || it.code == ETX || it.isWhitespace() }
        }
    }

    private fun connect(): Socket {
        if (host.isBlank()) throw IOException("No printer address is set")
        val socket = Socket()
        try {
            socket.connect(InetSocketAddress(host, port), CONNECT_TIMEOUT_MS)
            socket.soTimeout = 10_000
        } catch (e: IOException) {
            socket.close()
            throw IOException("Can't reach the printer at $host:$port (${e.message})", e)
        }
        return socket
    }

    /** Reads whatever the printer sends until EOF, a timeout, or [stopAt]. */
    private fun drain(socket: Socket, timeoutMs: Int, stopAt: Int = -1): ByteArray {
        val reply = ByteArrayOutputStream()
        socket.soTimeout = timeoutMs
        val buf = ByteArray(1024)
        try {
            val input = socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                reply.write(buf, 0, n)
                if (stopAt >= 0 && (0 until n).any { buf[it].toInt() == stopAt }) break
            }
        } catch (_: SocketTimeoutException) {
        } catch (_: IOException) {
        }
        return reply.toByteArray()
    }

    /** A ~HI reply, e.g. "WHTP203e,V1.0,8,8192KB": model, firmware, dots per mm, memory. */
    data class HostId(val model: String, val firmware: String, val dotsPerMm: Int?) {
        /** The printer's resolution in dots per inch, if it reported a known one. */
        val dpi: Int? get() = dotsPerMm?.let(LabelSize::dpiForDotsPerMm)
    }

    companion object {
        fun parseHostId(reply: String): HostId? {
            val fields = reply.split(',').map { it.trim() }
            if (fields.isEmpty() || fields[0].isEmpty()) return null
            return HostId(fields[0], fields.getOrElse(1) { "" }, fields.getOrNull(2)?.toIntOrNull())
        }

        private const val CONNECT_TIMEOUT_MS = 5000
        private const val CHUNK = 8192
        private const val STX = 0x02
        private const val ETX = 0x03
    }
}
