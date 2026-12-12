package io.github.mooseontehloose.zplprint

import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket
import java.net.SocketTimeoutException

/** Raw TCP ("socket://host:9100") connection to the label printer. */
class PrinterClient(private val host: String, private val port: Int = 9100) {

    /** Thrown when nothing answers at the printer's address. */
    class UnreachableException(message: String, cause: Throwable) : IOException(message, cause)

    /** Thrown when the printer answers but says it can't print right now. */
    class NotReadyException(val problems: List<String>) :
        IOException("The printer can't print right now: ${joinWithAnd(problems)}.")

    /**
     * Throws [NotReadyException] if the printer reports a problem that stops
     * printing (head open, out of labels, paused...). A printer that doesn't
     * answer ~HS is assumed ready.
     */
    fun checkReady() {
        val problems = hostStatus()?.problems().orEmpty()
        if (problems.isNotEmpty()) throw NotReadyException(problems)
    }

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
     * <STX>MODEL,VERSION,DPMM,MEMORY,OPTIONS<ETX>. A TSPL printer such as the
     * Phomemo D530 Pro answers "Cmd error:~HI" (see [isTsplReply]) and prints
     * nothing.
     */
    fun hostIdentification(): String {
        connect().use { socket ->
            socket.getOutputStream().apply { write("~HI\n".toByteArray(Charsets.US_ASCII)); flush() }
            val reply = drain(socket, 3000, stopAt = ETX, stopOnTsplError = true)
            return reply.toString(Charsets.US_ASCII).trim { it.code == STX || it.code == ETX || it.isWhitespace() }
        }
    }

    /**
     * Asks a TSPL printer for its model (~!T), such as "TE310"; null if it
     * doesn't say. Only for TSPL printers: a ZPL printer doesn't know ~!T.
     */
    fun tsplModel(): String? {
        connect().use { socket ->
            socket.getOutputStream().apply { write("~!T\r\n".toByteArray(Charsets.US_ASCII)); flush() }
            val reply = drain(socket, 2000, stopAt = '\n'.code)
            return parseTsplModel(reply.toString(Charsets.US_ASCII))
        }
    }

    /**
     * What the printer is: its language, from how it answers ~HI, and its
     * model and resolution where it says or they can be told from its model.
     * Null if it answers nothing at all.
     */
    fun identify(): Identity? {
        val reply = hostIdentification()
        if (isTsplReply(reply)) {
            val model = runCatching { tsplModel() }.getOrNull()
            return Identity(PrintLanguage.TSPL, model, model?.let(::tsplDpiForModel), reply)
        }
        val id = parseHostId(reply) ?: return null
        return Identity(PrintLanguage.ZPL, id.model, id.dpi?.takeIf { it in LabelSize.RESOLUTIONS }, reply)
    }

    /**
     * What [identify] found. [dpi] is null when it can't be known: TSPL
     * printers don't report their resolution, so it comes from [model].
     */
    data class Identity(val language: PrintLanguage, val model: String?, val dpi: Int?, val reply: String)

    /**
     * Asks for the printer's status (~HS). A ZPL printer answers with three
     * <STX>...<ETX> strings; null if it doesn't answer (some printers don't).
     */
    fun hostStatus(timeoutMs: Int = 2000): HostStatus? {
        connect().use { socket ->
            socket.getOutputStream().apply { write("~HS\r\n".toByteArray(Charsets.US_ASCII)); flush() }
            val reply = drain(socket, timeoutMs, stopAt = ETX, stopAfter = 3)
            return parseHostStatus(reply.toString(Charsets.US_ASCII))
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
            throw UnreachableException("Can't reach the printer at $host:$port (${e.message})", e)
        }
        return socket
    }

    /**
     * Reads whatever the printer sends until EOF, a timeout, [stopAfter]
     * [stopAt] bytes, or (with [stopOnTsplError]) a whole TSPL error line.
     */
    private fun drain(
        socket: Socket,
        timeoutMs: Int,
        stopAt: Int = -1,
        stopAfter: Int = 1,
        stopOnTsplError: Boolean = false,
    ): ByteArray {
        val reply = ByteArrayOutputStream()
        socket.soTimeout = timeoutMs
        val buf = ByteArray(1024)
        try {
            val input = socket.getInputStream()
            while (true) {
                val n = input.read(buf)
                if (n < 0) break
                reply.write(buf, 0, n)
                if (stopAt >= 0 && reply.toByteArray().count { it.toInt() == stopAt } >= stopAfter) break
                if (stopOnTsplError && tsplErrorComplete(reply.toByteArray().toString(Charsets.US_ASCII))) break
            }
        } catch (_: SocketTimeoutException) {
        } catch (_: IOException) {
        }
        return reply.toByteArray()
    }

    /** A ~HI reply, e.g. "WHTP203e,V1.036,8.0,5083KB": model, firmware, dots per mm, memory. */
    data class HostId(val model: String, val firmware: String, val dotsPerMm: Int?) {
        /** The printer's resolution in dots per inch, if it reported a known one. */
        val dpi: Int? get() = dotsPerMm?.let(LabelSize::dpiForDotsPerMm)
    }

    /** What a ~HS reply says is wrong, if anything. */
    data class HostStatus(
        val paperOut: Boolean = false,
        val paused: Boolean = false,
        val headOpen: Boolean = false,
        val ribbonOut: Boolean = false,
        val bufferFull: Boolean = false,
        val corruptRam: Boolean = false,
        val underTemperature: Boolean = false,
        val overTemperature: Boolean = false,
    ) {
        /**
         * The problems that stop labels printing, in words. Ribbon out is left
         * out: direct thermal printers (like the WHTP203e) have no ribbon.
         */
        fun problems(): List<String> = buildList {
            if (headOpen) add("the print head is open")
            if (paperOut) add("it's out of labels")
            if (paused) add("it's paused")
            if (overTemperature) add("the print head is too hot")
            if (underTemperature) add("the print head is too cold")
            if (corruptRam) add("its memory reports an error")
            if (bufferFull) add("its buffer is full")
        }
    }

    companion object {
        /** "a", "a and b", "a, b and c". */
        fun joinWithAnd(items: List<String>): String =
            if (items.size <= 1) items.joinToString("") else items.dropLast(1).joinToString(", ") + " and " + items.last()

        private const val TSPL_ERROR = "Cmd error:"

        /**
         * Whether a ~HI reply came from a TSPL printer: it doesn't know ZPL,
         * so it answers "Cmd error:" and the line it didn't understand
         * (sometimes after a status line such as "SSSGETPRINTING:DONE").
         */
        fun isTsplReply(reply: String): Boolean = TSPL_ERROR in reply && STX.toChar() !in reply

        internal fun tsplErrorComplete(reply: String): Boolean =
            reply.substringAfter(TSPL_ERROR, "").contains('\n')

        /** The model in a ~!T reply, or null for none or an error. */
        fun parseTsplModel(reply: String): String? =
            reply.trim { it.isWhitespace() || it.code < 0x20 }.takeIf { it.isNotEmpty() && TSPL_ERROR !in it }

        /** TSC's model numbers start with the resolution: TE210, TTP-345, MH640. */
        private val TSC_MODEL = Regex("^(TTP|TDP|TX|TE|TA|TC|TH|DA|DH|ML|MH|MB|MX|TB)-?([236])\\d{2}")

        /**
         * The resolution of a TSPL printer, told from its model, or null if
         * it can't be: the Phomemo D530 Pro is 300 dpi, and TSC's models
         * are numbered by it (2xx 203 dpi, 3xx 300 dpi, 6xx 600 dpi).
         */
        fun tsplDpiForModel(model: String): Int? {
            val m = model.uppercase().trim()
            if (Regex("D530\\s*PRO").containsMatchIn(m)) return 300
            return when (TSC_MODEL.find(m.removePrefix("TSC").trim())?.groupValues?.get(2)) {
                "2" -> 203
                "3" -> 300
                "6" -> 600
                else -> null
            }
        }

        fun parseHostId(reply: String): HostId? {
            if (isTsplReply(reply)) return null
            val fields = reply.split(',').map { it.trim() }
            if (fields.isEmpty() || fields[0].isEmpty()) return null
            // The WHTP203e says "8.0"; Zebra printers say "8".
            val dpmm = fields.getOrNull(2)?.toDoubleOrNull()?.let { Math.round(it).toInt() }
            return HostId(fields[0], fields.getOrElse(1) { "" }, dpmm)
        }

        /**
         * Parses a ~HS reply. The fields used, by position:
         * string 1 "aaa,b,c,dddd,eee,f,g,h,iii,j,k,l": b paper out, c paused,
         * f buffer full, j corrupt RAM, k under temperature, l over temperature;
         * string 2 "mmm,n,o,p,...": o head open, p ribbon out.
         */
        fun parseHostStatus(reply: String): HostStatus? {
            val strings = Regex("\u0002([^\u0003]*)\u0003").findAll(reply).map { m -> m.groupValues[1].split(',').map { it.trim() } }.toList()
            if (strings.size < 2 || strings[0].size < 12 || strings[1].size < 4) return null
            val (a, b) = strings
            fun flag(list: List<String>, i: Int) = list.getOrNull(i) == "1"
            return HostStatus(
                paperOut = flag(a, 1),
                paused = flag(a, 2),
                bufferFull = flag(a, 5),
                corruptRam = flag(a, 9),
                underTemperature = flag(a, 10),
                overTemperature = flag(a, 11),
                headOpen = flag(b, 2),
                ribbonOut = flag(b, 3),
            )
        }

        private const val CONNECT_TIMEOUT_MS = 5000
        private const val CHUNK = 8192
        private const val STX = 0x02
        private const val ETX = 0x03
    }
}
