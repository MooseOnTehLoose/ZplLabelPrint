package io.github.mooseontehloose.zplprint.zpl

/**
 * Grayscale to 1-bit, like LPrint: near-white and near-black pixels are
 * clamped (so text and barcodes stay crisp) and the grays between them get a
 * 16x16 ordered dither.
 */
object Dither {
    private const val WHITE = 16      // ink levels at or below this print white
    private const val BLACK = 240     // ink levels at or above this print black

    private val thresholds: IntArray = run {
        // Bayer matrix, built by doubling: M(2n) = [[4M, 4M+2], [4M+3, 4M+1]].
        var size = 1
        var m = intArrayOf(0)
        while (size < 16) {
            val n = size * 2
            val next = IntArray(n * n)
            for (y in 0 until size) for (x in 0 until size) {
                val v = 4 * m[y * size + x]
                next[y * n + x] = v
                next[y * n + x + size] = v + 2
                next[(y + size) * n + x] = v + 3
                next[(y + size) * n + x + size] = v + 1
            }
            m = next
            size = n
        }
        // Spread 0..255 over the ink range between WHITE and BLACK.
        IntArray(256) { WHITE + m[it] * (BLACK - WHITE) / 256 }
    }

    /** [gray] is width*height luminance values, 0 = black and 255 = white. */
    fun toMono(gray: IntArray, width: Int, height: Int): MonoBitmap {
        require(gray.size >= width * height)
        val out = MonoBitmap(width, height)
        for (y in 0 until height) {
            val row = (y and 15) * 16
            for (x in 0 until width) {
                val ink = 255 - gray[y * width + x]
                val black = when {
                    ink <= WHITE -> false
                    ink >= BLACK -> true
                    else -> ink > thresholds[row + (x and 15)]
                }
                if (black) out.setBlack(x, y)
            }
        }
        return out
    }
}
