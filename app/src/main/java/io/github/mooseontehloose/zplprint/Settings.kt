package io.github.mooseontehloose.zplprint

import android.content.Context

/**
 * The app's settings: how documents are fitted to labels, plus the saved
 * printers. Each printer keeps its own address, label size and darkness.
 */
class Settings(context: Context) {
    private val prefs = context.applicationContext.getSharedPreferences("settings", Context.MODE_PRIVATE)

    val printers = PrinterStore(context).apply {
        migrateFrom(prefs, context.getString(R.string.printer_name))
    }

    /** Crop white space around the content and enlarge it to fill the label. */
    var trimMargins: Boolean
        get() = prefs.getBoolean("trim", true)
        set(v) = prefs.edit().putBoolean("trim", v).apply()

    /** Turn landscape content sideways when that makes it bigger on the label. */
    var autoRotate: Boolean
        get() = prefs.getBoolean("autoRotate", true)
        set(v) = prefs.edit().putBoolean("autoRotate", v).apply()

    /** How to fit documents onto labels for a printer of [dpi] dots per inch. */
    fun renderOptions(dpi: Int) = LabelRenderer.Options(trimMargins = trimMargins, autoRotate = autoRotate, dpi = dpi)
}
