package io.github.mooseontehloose.zplprint

import android.content.Context
import android.net.ConnectivityManager
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.os.Handler
import android.os.Looper
import android.util.Log
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.ArrayDeque
import java.util.concurrent.ExecutorService
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Looks for raw-socket (port 9100) printers on the local network, two ways at once:
 *
 * - Bonjour/mDNS: printers that announce `_pdl-datastream._tcp` (Zebra and
 *   most network printers do), which also gives their name.
 * - A sweep of the phone's subnet for anything listening on port 9100. Many
 *   cheap label printers, the WHTP203e included, don't announce themselves.
 *
 * The sweep only opens and closes a connection to port 9100; it sends
 * nothing, so an office printer listening there won't print a stray page.
 * To name what it finds, it reads the title of the device's web page on
 * port 80 (the WHTP203e's is "WHTP203e Print Server"), or else its DNS name.
 *
 * Results and completion are reported on the main thread. A host can be
 * reported more than once, as its name becomes known.
 */
class PrinterFinder(
    context: Context,
    private val onFound: (Found) -> Unit,
    private val onDone: () -> Unit,
) {
    /**
     * A printer on the network. [documentPrinter] is true when its Bonjour
     * record lists the page languages it takes and ZPL isn't one of them:
     * most likely an office printer, which would print ZPL as text.
     */
    data class Found(
        val host: String,
        val port: Int,
        val name: String?,
        val source: String,
        val documentPrinter: Boolean = false,
    )

    private val app = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val stopped = AtomicBoolean(false)
    private var pool: ExecutorService? = null
    private var nsd: NsdManager? = null
    private var nsdListener: NsdManager.DiscoveryListener? = null
    private val resolveQueue = ArrayDeque<NsdServiceInfo>()
    private var resolving = false
    private var sweepDone = false
    private var timeUp = false

    fun start() {
        startBonjour()
        startSweep()
        main.postDelayed({ timeUp = true; stopBonjour(); maybeDone() }, BONJOUR_MS)
    }

    fun stop() {
        if (stopped.getAndSet(true)) return
        main.removeCallbacksAndMessages(null)
        stopBonjour()
        pool?.shutdownNow()
    }

    private fun report(f: Found) = main.post { if (!stopped.get()) onFound(f) }

    private fun maybeDone() {
        if (sweepDone && timeUp && !stopped.get()) {
            stopped.set(true)
            onDone()
        }
    }

    // ---- Subnet sweep ----

    private fun startSweep() {
        val cm = app.getSystemService(ConnectivityManager::class.java)
        val link = cm?.activeNetwork?.let { cm.getLinkProperties(it) }
        val v4 = link?.linkAddresses?.firstOrNull { it.address is Inet4Address }
        if (v4 == null) {
            Log.i(TAG, "No IPv4 network; skipping the subnet sweep")
            sweepDone = true
            return
        }
        val own = Subnet.toInt(v4.address.address)
        val hosts = Subnet.hosts(own, v4.prefixLength)
        Log.i(TAG, "Sweeping ${hosts.size} addresses around ${v4.address.hostAddress}/${v4.prefixLength}")

        val p = Executors.newFixedThreadPool(SWEEP_THREADS)
        pool = p
        val open = java.util.Collections.synchronizedList(mutableListOf<String>())
        for (h in hosts) {
            p.execute {
                if (stopped.get()) return@execute
                val ip = Subnet.toString(h)
                val ok = runCatching {
                    Socket().use { it.connect(InetSocketAddress(ip, PORT), CONNECT_TIMEOUT_MS) }
                }.isSuccess
                if (ok) {
                    open += ip
                    report(Found(ip, PORT, null, "port 9100 open"))
                }
            }
        }
        // When the sweep finishes, look up names for what answered, then finish.
        Thread {
            p.shutdown()
            runCatching { p.awaitTermination(60, TimeUnit.SECONDS) }
            for (ip in open.toList()) {
                if (stopped.get()) break
                val name = webTitle(ip)?.let(::printerNameFromTitle)
                    ?: runCatching { InetAddress.getByName(ip).canonicalHostName }.getOrNull()
                        ?.takeIf { it != ip }?.removeSuffix(".local")?.removeSuffix(".lan")
                if (name != null) report(Found(ip, PORT, name, "port 9100 open"))
            }
            main.post { sweepDone = true; maybeDone() }
        }.start()
    }

    // ---- Bonjour ----

    private fun startBonjour() {
        val manager = app.getSystemService(NsdManager::class.java) ?: return
        nsd = manager
        val listener = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(serviceType: String) {}
            override fun onDiscoveryStopped(serviceType: String) {}
            override fun onStartDiscoveryFailed(serviceType: String, errorCode: Int) {
                Log.w(TAG, "Bonjour discovery failed: $errorCode")
            }
            override fun onStopDiscoveryFailed(serviceType: String, errorCode: Int) {}
            override fun onServiceLost(service: NsdServiceInfo) {}
            override fun onServiceFound(service: NsdServiceInfo) {
                main.post { resolveQueue.add(service); resolveNext() }
            }
        }
        nsdListener = listener
        runCatching { manager.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener) }
            .onFailure { Log.w(TAG, "Bonjour unavailable", it); nsdListener = null }
    }

    private fun stopBonjour() {
        val l = nsdListener ?: return
        nsdListener = null
        runCatching { nsd?.stopServiceDiscovery(l) }
    }

    /** NsdManager resolves one service at a time on older Android versions. */
    @Suppress("DEPRECATION") // resolveService and host: their replacements need API 34
    private fun resolveNext() {
        if (resolving || stopped.get()) return
        val service = resolveQueue.poll() ?: return
        resolving = true
        nsd?.resolveService(service, object : NsdManager.ResolveListener {
            override fun onResolveFailed(info: NsdServiceInfo, errorCode: Int) {
                main.post { resolving = false; resolveNext() }
            }
            override fun onServiceResolved(info: NsdServiceInfo) {
                val host = info.host
                val txt = info.attributes.mapValues { (_, v) -> v?.toString(Charsets.UTF_8).orEmpty() }
                Log.i(TAG, "Bonjour: ${info.serviceName} at $host:${info.port} $txt")
                val model = txt["ty"]?.takeIf { it.isNotBlank() }
                if (host is Inet4Address) {
                    report(Found(host.hostAddress!!, info.port, model ?: info.serviceName, "Bonjour", isDocumentPrinter(txt)))
                }
                main.post { resolving = false; resolveNext() }
            }
        }) ?: run { resolving = false }
    }

    companion object {
        private const val TAG = "PrinterFinder"

        /**
         * The <title> of the web page at http://[host]:[port]/, or null. Uses a
         * plain socket, since Android blocks cleartext HTTP for HttpURLConnection.
         */
        fun webTitle(host: String, port: Int = 80, timeoutMs: Int = 2000): String? = runCatching {
            Socket().use { socket ->
                socket.connect(InetSocketAddress(host, port), timeoutMs)
                socket.soTimeout = timeoutMs
                socket.getOutputStream().apply {
                    write("GET / HTTP/1.0\r\nHost: $host\r\nConnection: close\r\n\r\n".toByteArray(Charsets.US_ASCII))
                    flush()
                }
                val page = java.io.ByteArrayOutputStream()
                val buf = ByteArray(4096)
                val input = socket.getInputStream()
                while (page.size() < 16384) {
                    val n = runCatching { input.read(buf) }.getOrDefault(-1)
                    if (n < 0) break
                    page.write(buf, 0, n)
                    if (TITLE.containsMatchIn(page.toString(Charsets.ISO_8859_1.name()))) break
                }
                titleOf(page.toString(Charsets.ISO_8859_1.name()))
            }
        }.getOrNull()

        private val TITLE = Regex("<title[^>]*>([^<]*)</title>", RegexOption.IGNORE_CASE)

        fun titleOf(html: String): String? =
            TITLE.find(html)?.groupValues?.get(1)?.replace(Regex("\\s+"), " ")?.trim()?.takeIf { it.isNotEmpty() }

        /** "WHTP203e Print Server" -> "WHTP203e". */
        fun printerNameFromTitle(title: String): String =
            title.replace(Regex("\\s*(-\\s*)?(print|web|http)\\s*server\\s*$", RegexOption.IGNORE_CASE), "")
                .trim().ifEmpty { title }

        /** True if a Bonjour printer record lists its page languages and none is ZPL. */
        fun isDocumentPrinter(txt: Map<String, String>): Boolean {
            val pdl = txt["pdl"]?.lowercase()?.takeIf { it.isNotBlank() } ?: return false
            val about = (pdl + " " + txt["ty"].orEmpty() + " " + txt["product"].orEmpty()).lowercase()
            return listOf("zpl", "zebra").none { it in about }
        }
        const val PORT = 9100
        private const val SERVICE_TYPE = "_pdl-datastream._tcp"
        private const val SWEEP_THREADS = 48
        private const val CONNECT_TIMEOUT_MS = 500
        private const val BONJOUR_MS = 6000L
    }
}

/** IPv4 arithmetic for the subnet sweep. Addresses are big-endian ints. */
object Subnet {
    fun toInt(bytes: ByteArray): Int =
        bytes.fold(0) { acc, b -> (acc shl 8) or (b.toInt() and 0xFF) }

    fun toString(ip: Int): String =
        "${ip ushr 24 and 255}.${ip ushr 16 and 255}.${ip ushr 8 and 255}.${ip and 255}"

    /**
     * The other host addresses on [own]'s subnet. Networks bigger than a /24
     * are only swept in the /24 around [own], to keep it quick.
     */
    fun hosts(own: Int, prefixLength: Int): List<Int> {
        val prefix = prefixLength.coerceIn(24, 30)
        val mask = -1 shl (32 - prefix)
        val network = own and mask
        val broadcast = network or mask.inv()
        return ((network + 1) until broadcast).filter { it != own }
    }
}
