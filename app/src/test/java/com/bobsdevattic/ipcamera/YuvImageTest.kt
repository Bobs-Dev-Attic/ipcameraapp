package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test
import java.nio.ByteBuffer
import kotlin.math.abs

class YuvImageTest {
    private fun bytes(vararg values: Int) = ByteBuffer.wrap(ByteArray(values.size) { values[it].toByte() })

    /** 4 by 2 pixels after an unused column pair: left half red, right half blue, with padded rows. */
    private val picture = YuvImage(
        y = Plane(bytes(0, 0, 82, 82, 41, 41, 9, 0, 0, 82, 82, 41, 41, 9), rowStride = 7, pixelStride = 1),
        // Color values share one buffer, as many decoders produce them.
        u = Plane(bytes(0, 0, 90, 240, 240, 110), rowStride = 6, pixelStride = 2),
        v = Plane(bytes(0, 90, 240, 240, 110), rowStride = 6, pixelStride = 2),
        left = 2,
        top = 0,
        width = 4,
        height = 2,
    )

    private fun assertColor(expected: Int, actual: Int) {
        for (shift in listOf(0, 8, 16, 24)) {
            val difference = abs((expected shr shift and 0xFF) - (actual shr shift and 0xFF))
            assertEquals("%08x is not %08x".format(actual, expected), true, difference <= 3)
        }
    }

    @Test
    fun convertsColorsAndSkipsPadding() {
        val out = IntArray(2)
        picture.toArgb(out, 2, 1, flipHorizontal = false, flipVertical = false)
        assertColor(0xFFFF0000.toInt(), out[0])
        assertColor(0xFF0000FF.toInt(), out[1])
    }

    @Test
    fun flips() {
        val out = IntArray(2)
        picture.toArgb(out, 2, 1, flipHorizontal = true, flipVertical = true)
        assertColor(0xFF0000FF.toInt(), out[0])
        assertColor(0xFFFF0000.toInt(), out[1])
    }
}
