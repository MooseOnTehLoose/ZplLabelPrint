package io.github.mooseontehloose.zplprint.zpl

import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class DitherTest {

    private fun resource(name: String) = javaClass.getResourceAsStream("/$name")!!.readBytes()

    /**
     * dither-lprint-*.bits are what LPrint's own lprintDitherAlloc() and
     * lprintDitherLine() (lprint-common.c, linked into a small harness)
     * produced for dither-input-97x64.gray with PAPPL's clustered-dot
     * matrix: noise, a ramp, black and white blocks in mid gray, and a
     * pattern. The width is odd so the last byte of each row is partial.
     */
    @Test
    fun matchesLPrintDotForDot() {
        val input = resource("dither-input-97x64.gray")
        val gray = IntArray(input.size) { input[it].toInt() and 0xFF }
        for (gamma in listOf(1.0, 1.2)) {
            val expected = resource("dither-lprint-97x64-gamma$gamma.bits")
            assertArrayEquals("gamma $gamma", expected, Dither.toMono(gray, 97, 64, gamma).data)
        }
    }

    private fun inked(gray: Int, gamma: Double, size: Int = 32): Int {
        val mono = Dither.toMono(IntArray(size * size) { gray }, size, size, gamma)
        return (0 until size).sumOf { y -> (0 until size).count { x -> mono.isBlack(x, y) } }
    }

    @Test
    fun clampsNearBlackAndNearWhite() {
        // LPrint: grays below 56 print solid black, above 199 solid white.
        assertEquals(32 * 32, inked(0, 1.0))
        assertEquals(32 * 32, inked(55, 1.0))
        assertEquals(0, inked(200, 1.0))
        assertEquals(0, inked(255, 1.2))
        val mid = inked(128, 1.0)
        assertTrue("mid gray should be partly inked, got $mid", mid in 200..824)
    }

    @Test
    fun gammaDarkensGrays() {
        // LPrint's higher-resolution gammas lower the dither thresholds.
        for (g in listOf(64, 128, 192)) {
            assertTrue("gray $g", inked(g, 1.2) >= inked(g, 1.0))
            assertTrue("gray $g", inked(g, 1.44) >= inked(g, 1.2))
        }
        assertTrue(inked(128, 1.2) > inked(128, 1.0))
    }

    @Test
    fun gammaForResolution() {
        assertEquals(1.0, Dither.gammaFor(203), 0.0)
        assertEquals(1.2, Dither.gammaFor(300), 0.0)
        assertEquals(1.44, Dither.gammaFor(600), 0.0)
    }
}
