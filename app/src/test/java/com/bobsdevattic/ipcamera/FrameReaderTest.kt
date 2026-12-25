package com.bobsdevattic.ipcamera

import org.junit.Assert.assertArrayEquals
import org.junit.Test

class FrameReaderTest {
    // The corners drawn at the bottom left, bottom right, top left and top right. OpenGL hands back
    // the bottom row first, which becomes the top row of the bitmap.
    @Test
    fun `an unflipped picture has its top row first`() {
        assertArrayEquals(floatArrayOf(0f, 1f, 1f, 1f, 0f, 0f, 1f, 0f), pictureCorners(false, false), 0f)
    }

    @Test
    fun `flips swap the sides they are named after`() {
        assertArrayEquals(floatArrayOf(1f, 1f, 0f, 1f, 1f, 0f, 0f, 0f), pictureCorners(true, false), 0f)
        assertArrayEquals(floatArrayOf(0f, 0f, 1f, 0f, 0f, 1f, 1f, 1f), pictureCorners(false, true), 0f)
    }
}
