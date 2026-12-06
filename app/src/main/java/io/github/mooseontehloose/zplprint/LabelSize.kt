package io.github.mooseontehloose.zplprint

import android.print.PrintAttributes
import kotlin.math.roundToInt

/** Label stock the printer can take: 4 inches wide at most. */
data class LabelSize(val id: String, val label: String, val widthMils: Int, val heightMils: Int) {
    fun widthDots(dpi: Int = DPI): Int = dots(widthMils, dpi)
    fun heightDots(dpi: Int = DPI): Int = dots(heightMils, dpi)

    fun toMediaSize() = PrintAttributes.MediaSize(id, label, widthMils, heightMils)

    override fun toString() = label

    companion object {
        /** The usual resolution, and the one assumed until the printer says otherwise. */
        const val DPI = 203

        /** ZPL printer resolutions: 8, 12 and 24 dots per mm. */
        val RESOLUTIONS = listOf(203, 300, 600)

        fun dots(mils: Int, dpi: Int = DPI): Int = (mils * dpi / 1000.0).roundToInt()

        /** The resolution for a ~HI dots-per-mm figure (8, 12 or 24), or null. */
        fun dpiForDotsPerMm(dpmm: Int): Int? = when (dpmm) {
            6 -> 152
            8 -> 203
            12 -> 300
            24 -> 600
            else -> null
        }

        val ALL = listOf(
            LabelSize("label_4x6", "4 × 6 in (shipping)", 4000, 6000),
            LabelSize("label_4x4", "4 × 4 in", 4000, 4000),
            LabelSize("label_4x3", "4 × 3 in", 4000, 3000),
            LabelSize("label_4x2", "4 × 2 in", 4000, 2000),
            LabelSize("label_4x1", "4 × 1 in", 4000, 1000),
            LabelSize("label_3x2", "3 × 2 in", 3000, 2000),
            LabelSize("label_3x1", "3 × 1 in", 3000, 1000),
            LabelSize("label_2.25x1.25", "2.25 × 1.25 in", 2250, 1250),
            LabelSize("label_2x1", "2 × 1 in", 2000, 1000),
        )

        val DEFAULT = ALL[0]

        /** The id of a printer's own custom size; see [custom]. */
        const val CUSTOM_ID = "custom"

        /** Custom sizes are limited to what a 4-inch label printer can take. */
        val CUSTOM_WIDTH_MILS = 500..4500
        val CUSTOM_HEIGHT_MILS = 250..22000

        /** A custom label size, e.g. "3.5 × 1.25 in". */
        fun custom(widthMils: Int, heightMils: Int): LabelSize =
            LabelSize(CUSTOM_ID, "${inches(widthMils)} × ${inches(heightMils)} in (custom)", widthMils, heightMils)

        /** 3500 -> "3.5", 4000 -> "4". */
        fun inches(mils: Int): String =
            java.math.BigDecimal(mils).movePointLeft(3).stripTrailingZeros().toPlainString()

        fun byId(id: String?): LabelSize = ALL.firstOrNull { it.id == id } ?: DEFAULT
    }
}
