package io.github.mooseontehloose.zplprint.zpl

import kotlin.math.pow

/**
 * Grayscale to 1-bit, a port of LPrint's lprintDitherAlloc() and
 * lprintDitherLine() (lprint-common.c) with PAPPL's default clustered-dot
 * matrix, so labels come out dot for dot as LPrint prints them:
 *
 * - Grays darker than 56 print black and lighter than 199 print white, so
 *   text and barcodes stay crisp.
 * - A gray pixel next to pure black or white is thresholded at 50 %, which
 *   keeps edges sharp; other grays get the 16x16 clustered-dot dither.
 */
object Dither {
    private const val WHITE = 56      // LPRINT_WHITE: grays below this are black
    private const val BLACK = 199     // LPRINT_BLACK: grays above this are white

    /** PAPPL's clustered-dot matrix (printer-driver.c), its default for graphics and text. */
    private val CLUSTERED = intArrayOf(
        96, 40, 48, 104, 140, 188, 196, 148, 97, 41, 49, 105, 141, 189, 197, 149,
        32, 0, 8, 56, 180, 236, 244, 204, 33, 1, 9, 57, 181, 237, 245, 205,
        88, 24, 16, 64, 172, 228, 252, 212, 89, 25, 17, 65, 173, 229, 253, 213,
        120, 80, 72, 112, 132, 164, 220, 156, 121, 81, 73, 113, 133, 165, 221, 157,
        136, 184, 192, 144, 100, 44, 52, 108, 137, 185, 193, 145, 101, 45, 53, 109,
        176, 232, 240, 200, 36, 4, 12, 60, 177, 233, 241, 201, 37, 5, 13, 61,
        168, 224, 248, 208, 92, 28, 20, 68, 169, 225, 249, 209, 93, 29, 21, 69,
        128, 160, 216, 152, 124, 84, 76, 116, 129, 161, 217, 153, 125, 85, 77, 117,
        98, 42, 50, 106, 142, 190, 198, 150, 99, 43, 51, 107, 143, 191, 199, 151,
        34, 2, 10, 58, 182, 238, 246, 206, 35, 3, 11, 59, 183, 239, 247, 207,
        90, 26, 18, 66, 174, 230, 254, 214, 91, 27, 19, 67, 175, 231, 254, 215,
        122, 82, 74, 114, 134, 166, 222, 158, 123, 83, 75, 115, 135, 167, 223, 159,
        138, 186, 194, 146, 102, 46, 54, 110, 139, 187, 195, 147, 103, 47, 55, 111,
        178, 234, 242, 202, 38, 6, 14, 62, 179, 235, 243, 203, 39, 7, 15, 63,
        170, 226, 250, 210, 94, 30, 22, 70, 171, 227, 251, 211, 95, 31, 23, 71,
        130, 162, 218, 154, 126, 86, 78, 118, 131, 163, 219, 155, 127, 87, 79, 119,
    )

    private val linear = thresholds(1.0)
    private val gamma12 = thresholds(1.2)
    private val gamma144 = thresholds(1.44)

    /**
     * lprintDitherAlloc(): the matrix compressed into WHITE..BLACK. A gamma
     * above 1 lowers the thresholds, so grays get a little more ink to make
     * up for a 300 dpi printer's smaller dots.
     */
    private fun thresholds(gamma: Double): IntArray =
        IntArray(256) { ((BLACK - WHITE) * (CLUSTERED[it] / 255.0).pow(gamma) + WHITE).toInt() }

    /** LPrint's output gamma for a printer resolution: 1.2 at 300 dpi, 1.44 at 600 dpi, else 1. */
    fun gammaFor(dpi: Int): Double = when {
        dpi >= 600 -> 1.44
        dpi >= 300 -> 1.2
        else -> 1.0
    }

    /** [gray] is width*height luminance values, 0 = black and 255 = white. */
    fun toMono(gray: IntArray, width: Int, height: Int, gamma: Double = 1.0): MonoBitmap {
        require(gray.size >= width * height)
        val thresholds = when (gamma) {
            1.0 -> linear
            1.2 -> gamma12
            1.44 -> gamma144
            else -> thresholds(gamma)
        }
        val out = MonoBitmap(width, height)
        val blank = IntArray(width)   // rows outside the page count as pure white

        // Ink levels (0 = white, 255 = black) for a row, clamped as lprintDitherLine() does.
        fun ink(y: Int): IntArray {
            if (y < 0 || y >= height) return blank
            val row = IntArray(width)
            val base = y * width
            for (x in 0 until width) {
                val g = gray[base + x]
                row[x] = when {
                    g < WHITE -> 255
                    g > BLACK -> 0
                    else -> 255 - g
                }
            }
            return row
        }

        var prev = blank
        var current = ink(0)
        for (y in 0 until height) {
            val next = ink(y + 1)
            // LPrint dithers one line behind its input, so output row y uses
            // matrix row y + 1.
            val dline = ((y + 1) and 15) * 16
            for (x in 0 until width) {
                val c = current[x]
                if (c == 0) continue
                val black = if (c == 255) {
                    true
                } else if ((x > 0 && current[x - 1].let { it == 255 || it == 0 }) ||
                    (x < width - 1 && current[x + 1].let { it == 255 || it == 0 }) ||
                    prev[x] == 255 || prev[x] == 0 || next[x] == 255 || next[x] == 0
                ) {
                    c > 127   // next to pure black or white: threshold
                } else {
                    c > thresholds[dline + (x and 15)]
                }
                if (black) out.setBlack(x, y)
            }
            prev = current
            current = next
        }
        return out
    }
}
