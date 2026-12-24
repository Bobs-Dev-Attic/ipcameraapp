package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test

class ZoomTest {
    @Test
    fun pointUnderTheFingersStaysPut() {
        val zoomed = Zoom().transform(2f, 100f, 50f, 0f, 0f, 1000f, 600f)
        assertEquals(Zoom(2f, -100f, -50f), zoomed)
    }

    @Test
    fun staysWithinZoomRangeAndEdges() {
        assertEquals(Zoom(), Zoom(2f, 400f, 0f).transform(0.1f, 0f, 0f, 0f, 0f, 1000f, 600f))
        val far = Zoom().transform(100f, 0f, 0f, 99_999f, -99_999f, 1000f, 600f)
        assertEquals(Zoom(MAX_ZOOM, 3500f, -2100f), far)
    }
}
