package io.github.mooseontehloose.zplprint

import android.content.ContentProvider
import android.content.ContentValues
import android.content.UriMatcher
import android.database.Cursor
import android.database.MatrixCursor
import android.net.Uri

/**
 * The saved printers, for other apps (such as Label Maker) to lay out labels
 * for: each printer's name, resolution and loaded label size, default first.
 *
 *     content://io.github.mooseontehloose.zplprint.printers/printers
 *
 * Columns are in [Columns]. Any app may read this, so it holds nothing
 * private: no addresses. Pass a printer's id as [PrintLabelsIntent.EXTRA_PRINTER_ID]
 * to print on it.
 */
class PrintersProvider : ContentProvider() {
    object Columns {
        const val ID = "id"
        const val NAME = "name"
        const val DPI = "dpi"
        const val WIDTH_MILS = "width_mils"
        const val HEIGHT_MILS = "height_mils"
        const val IS_DEFAULT = "is_default"
        val ALL = arrayOf(ID, NAME, DPI, WIDTH_MILS, HEIGHT_MILS, IS_DEFAULT)
    }

    private val matcher = UriMatcher(UriMatcher.NO_MATCH).apply { addURI(AUTHORITY, "printers", 1) }

    override fun onCreate() = true

    override fun query(uri: Uri, projection: Array<out String>?, selection: String?, selectionArgs: Array<out String>?, sortOrder: String?): Cursor? {
        if (matcher.match(uri) != 1) return null
        val store = Settings(context!!).printers
        val defaultId = store.defaultId
        val columns = projection?.filter { it in Columns.ALL }?.toTypedArray()?.takeIf { it.isNotEmpty() } ?: Columns.ALL
        return MatrixCursor(columns).apply {
            for (p in store.allDefaultFirst()) {
                val size = p.labelSize
                val values = mapOf(
                    Columns.ID to p.id,
                    Columns.NAME to p.name.ifBlank { p.host },
                    Columns.DPI to p.dpi,
                    Columns.WIDTH_MILS to size.widthMils,
                    Columns.HEIGHT_MILS to size.heightMils,
                    Columns.IS_DEFAULT to if (p.id == defaultId) 1 else 0,
                )
                addRow(columns.map { values[it] })
            }
        }
    }

    override fun getType(uri: Uri): String? =
        if (matcher.match(uri) == 1) "vnd.android.cursor.dir/vnd.$AUTHORITY.printer" else null

    override fun insert(uri: Uri, values: ContentValues?): Uri? = throw UnsupportedOperationException("Read only")
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read only")
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = throw UnsupportedOperationException("Read only")

    companion object {
        const val AUTHORITY = "io.github.mooseontehloose.zplprint.printers"
        val URI: Uri = Uri.parse("content://$AUTHORITY/printers")
    }
}
