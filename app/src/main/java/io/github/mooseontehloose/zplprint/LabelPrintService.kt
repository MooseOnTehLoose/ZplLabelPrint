package io.github.mooseontehloose.zplprint

import android.app.PendingIntent
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.print.PrintAttributes
import android.print.PrinterCapabilitiesInfo
import android.print.PrinterId
import android.print.PrinterInfo
import android.printservice.PrintJob
import android.printservice.PrintService
import android.printservice.PrinterDiscoverySession
import android.util.Log
import io.github.mooseontehloose.zplprint.zpl.ZplEncoder
import java.io.File
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

/**
 * Android print service: shows each saved printer in the system Print dialog
 * (the default first), renders each page at the printer's resolution and sends it as
 * ZPL over port 9100.
 */
class LabelPrintService : PrintService() {

    private val worker = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private val cancelled = ConcurrentHashMap.newKeySet<String>()

    override fun onCreatePrinterDiscoverySession(): PrinterDiscoverySession = Session()

    override fun onDestroy() {
        worker.shutdown()
        super.onDestroy()
    }

    override fun onRequestCancelPrintJob(job: PrintJob) {
        job.id?.toString()?.let { cancelled.add(it) }
        job.cancel()
    }

    override fun onPrintJobQueued(job: PrintJob) {
        if (!job.isQueued || !job.start()) return
        val settings = Settings(this)
        val id = job.id.toString()
        val info = job.info
        val printer = settings.printers.get(info.printerId?.localId) ?: settings.printers.default()
        if (printer == null || !printer.isConfigured) {
            job.fail(getString(R.string.printer_not_configured))
            return
        }
        val attrs = info.attributes
        val media = attrs.mediaSize
        // A built-in size, the printer's custom size, or whatever size the app chose.
        val size = media?.let { m ->
            LabelSize.ALL.firstOrNull { it.id == m.id } ?: LabelSize(m.id, m.id, m.widthMils, m.heightMils)
        } ?: printer.labelSize
        val landscape = media != null && !media.isPortrait
        val copies = info.copies.coerceAtLeast(1)
        val data: ParcelFileDescriptor? = job.document.data

        if (data == null) {
            job.fail("The print job has no document")
            return
        }

        worker.execute {
            val tmp = File.createTempFile("job", ".pdf", cacheDir)
            val error: String? = try {
                ParcelFileDescriptor.AutoCloseInputStream(data).use { input ->
                    tmp.outputStream().use { input.copyTo(it) }
                }
                val pages = printer.aligned(LabelRenderer.renderPdf(tmp, size, settings.renderOptions(printer.dpi), landscape))
                val labels = List(copies) { pages }.flatten()
                val zpl = ZplEncoder.encodeJob(labels, printer.zplOptions())
                if (id !in cancelled) {
                    val client = printer.client()
                    client.checkReady()
                    client.send(zpl)
                }
                null
            } catch (e: Exception) {
                Log.e(TAG, "Print job failed", e)
                e.message ?: e.toString()
            } finally {
                tmp.delete()
            }

            main.post {
                cancelled.remove(id)
                when {
                    job.isCancelled -> Unit
                    error != null -> job.fail(error)
                    else -> job.complete()
                }
            }
        }
    }

    private inner class Session : PrinterDiscoverySession() {
        private val store get() = Settings(this@LabelPrintService).printers

        override fun onStartPrinterDiscovery(priorityList: MutableList<PrinterId>) = publishAll(priorityList)

        override fun onStopPrinterDiscovery() {}

        override fun onValidatePrinters(printerIds: MutableList<PrinterId>) = publishAll(printerIds)

        /**
         * Lists every saved printer, the default first. Printers the dialog
         * remembers but that are no longer saved (deleted ones, and the single
         * printer of version 1.0) are removed.
         */
        private fun publishAll(asked: List<PrinterId> = emptyList()) {
            val saved = store.allDefaultFirst()
            val ids = saved.map { it.id }.toSet() + (if (saved.isEmpty()) setOf(PLACEHOLDER_ID) else emptySet())
            val gone = (printers.map { it.id } + asked).filter { it.localId !in ids }.distinct()
            if (gone.isNotEmpty()) removePrinters(gone)
            addPrinters(
                if (saved.isEmpty()) listOf(placeholder())
                else saved.map { printerInfo(it, reachable = null) },
            )
        }

        override fun onStartPrinterStateTracking(printerId: PrinterId) {
            // Tell the dialog whether the printer answers before the user hits Print.
            val p = store.get(printerId.localId) ?: return removePrinters(listOf(printerId))
            worker.execute {
                val reachable = p.isConfigured && runCatching {
                    java.net.Socket().use { it.connect(java.net.InetSocketAddress(p.host, p.port), 3000) }
                }.isSuccess
                main.post { if (!isDestroyed) addPrinters(listOf(printerInfo(p, reachable))) }
            }
        }

        override fun onStopPrinterStateTracking(printerId: PrinterId) {}
        override fun onDestroy() {}

        /** Shown when no printer is saved yet: tapping its info opens the app. */
        private fun placeholder(): PrinterInfo =
            PrinterInfo.Builder(generatePrinterId(PLACEHOLDER_ID), getString(R.string.printer_name), PrinterInfo.STATUS_UNAVAILABLE)
                .setDescription(getString(R.string.printer_not_configured))
                .setInfoIntent(settingsIntent())
                .build()

        private fun printerInfo(p: PrinterProfile, reachable: Boolean?): PrinterInfo {
            val printerId = generatePrinterId(p.id)
            val status = when {
                !p.isConfigured || reachable == false -> PrinterInfo.STATUS_UNAVAILABLE
                else -> PrinterInfo.STATUS_IDLE
            }
            val description = when {
                !p.isConfigured -> getString(R.string.printer_not_configured)
                reachable == false -> getString(R.string.printer_unreachable, p.address)
                else -> p.address
            }

            val caps = PrinterCapabilitiesInfo.Builder(printerId).apply {
                val default = p.labelSize
                val sizes = if (default.id == LabelSize.CUSTOM_ID) LabelSize.ALL + default else LabelSize.ALL
                sizes.forEach { s ->
                    // A custom size gets an id with its dimensions, so a changed size is a new one to Android.
                    val media = if (s.id == LabelSize.CUSTOM_ID) {
                        PrintAttributes.MediaSize("custom_${s.widthMils}x${s.heightMils}", s.label, s.widthMils, s.heightMils)
                    } else {
                        s.toMediaSize()
                    }
                    addMediaSize(media, s == default)
                }
                addResolution(PrintAttributes.Resolution("${p.dpi}dpi", "${p.dpi} dpi", p.dpi, p.dpi), true)
                setColorModes(PrintAttributes.COLOR_MODE_MONOCHROME, PrintAttributes.COLOR_MODE_MONOCHROME)
                setMinMargins(PrintAttributes.Margins.NO_MARGINS)
            }.build()

            return PrinterInfo.Builder(printerId, p.name.ifBlank { p.address }, status)
                .setDescription(description)
                .setCapabilities(caps)
                .setInfoIntent(settingsIntent())
                .build()
        }

        private fun settingsIntent(): PendingIntent = PendingIntent.getActivity(
            this@LabelPrintService, 0,
            Intent(this@LabelPrintService, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE,
        )
    }

    companion object {
        private const val TAG = "LabelPrintService"
        private const val PLACEHOLDER_ID = "zpl-socket"
    }
}
