package io.github.mooseontehloose.zplprint

import android.print.PrintAttributes
import kotlin.math.roundToInt

/** Label stock the printer can take: 4 inches wide at most, 203 dpi. */
data class LabelSize(val id: String, val label: String, val widthMils: Int, val heightMils: Int) {
    val widthDots: Int get() = dots(widthMils)
    val heightDots: Int get() = dots(heightMils)

    fun toMediaSize() = PrintAttributes.MediaSize(id, label, widthMils, heightMils)

    override fun toString() = label

    companion object {
        const val DPI = 203

        fun dots(mils: Int): Int = (mils * DPI / 1000.0).roundToInt()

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

        fun byId(id: String?): LabelSize = ALL.firstOrNull { it.id == id } ?: DEFAULT
    }
}
