package io.github.mooseontehloose.zplprint

import android.content.Intent
import android.net.Uri

/**
 * How another app (such as Label Maker) asks ZPL Label Print to print labels
 * it has already laid out:
 *
 *     Intent(ACTION)
 *         .setPackage("io.github.mooseontehloose.zplprint")
 *         .setDataAndType(pdfUri, "application/pdf")
 *         .putExtra(EXTRA_WIDTH_MILS, 4000)
 *         .putExtra(EXTRA_HEIGHT_MILS, 2000)
 *         .putExtra(EXTRA_PRINTER_ID, id)   // optional: a printer from PrintersProvider
 *         .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
 *
 * Each PDF page is one label, exactly the given size (in thousandths of an
 * inch). Pages are printed as they are: not trimmed, turned or scaled, so
 * barcodes drawn in whole printer dots stay sharp. The app shows its usual
 * preview first.
 *
 * Once the labels are printed, or the preview is cancelled, it goes back to
 * the app that sent them. Started with startActivityForResult, the result
 * says how many labels were sent to the printer, in [EXTRA_PRINTED]:
 * RESULT_OK with the number printed, or RESULT_CANCELED with 0. A result
 * without [EXTRA_PRINTED] is from a version before this was reported.
 */
object PrintLabelsIntent {
    const val ACTION = "io.github.mooseontehloose.zplprint.action.PRINT_LABELS"
    const val EXTRA_WIDTH_MILS = "io.github.mooseontehloose.zplprint.extra.WIDTH_MILS"
    const val EXTRA_HEIGHT_MILS = "io.github.mooseontehloose.zplprint.extra.HEIGHT_MILS"
    /** The saved printer to print on (its id from [PrintersProvider]); else the one last used. */
    const val EXTRA_PRINTER_ID = "io.github.mooseontehloose.zplprint.extra.PRINTER_ID"
    /** In the result: how many labels were sent to the printer, copies included. */
    const val EXTRA_PRINTED = "io.github.mooseontehloose.zplprint.extra.PRINTED"

    /** The labels' size, if the intent gives a sensible one. */
    fun size(intent: Intent): LabelSize? {
        val w = intent.getIntExtra(EXTRA_WIDTH_MILS, 0)
        val h = intent.getIntExtra(EXTRA_HEIGHT_MILS, 0)
        if (w !in LabelSize.CUSTOM_WIDTH_MILS || h !in LabelSize.CUSTOM_HEIGHT_MILS) return null
        return exact(w, h)
    }

    /** A label size given by the sending app. */
    fun exact(widthMils: Int, heightMils: Int) =
        LabelSize(EXACT_ID, "${LabelSize.inches(widthMils)} × ${LabelSize.inches(heightMils)} in", widthMils, heightMils)

    const val EXACT_ID = "exact"

    @Suppress("DEPRECATION") // the typed getParcelableExtra() needs API 33
    fun uri(intent: Intent): Uri? = intent.data ?: intent.getParcelableExtra(Intent.EXTRA_STREAM)
}
