package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test

class DetectionTest {
    private val names = listOf("person", "car")
    // Three anchors: two almost on top of each other, one elsewhere.
    private val anchors = floatArrayOf(
        0.5f, 0.5f, 0.2f, 0.2f,
        0.5f, 0.51f, 0.2f, 0.2f,
        0.2f, 0.2f, 0.2f, 0.2f,
    )
    private val boxes = FloatArray(12)
    private val scores = floatArrayOf(0.9f, 0.1f, 0.8f, 0.1f, 0.2f, 0.6f)

    private fun found(threshold: Float = 0.5f, limit: Int = 10, wanted: Set<String> = emptySet()) =
        decode(scores, boxes, anchors, names, threshold, limit, wanted).map { it.name to it.score }

    @Test
    fun dropsOverlapsAndAppliesTheSettings() {
        assertEquals(listOf("person" to 0.9f, "car" to 0.6f), found())
        assertEquals(listOf("person" to 0.9f), found(threshold = 0.7f))
        assertEquals(listOf("person" to 0.9f), found(limit = 1))
        assertEquals(listOf("car" to 0.6f), found(wanted = setOf("car")))
    }

    @Test
    fun hasOneAnchorPerModelOutput() {
        assertEquals(19206, anchors(320).size / 4)
        assertEquals(37629, anchors(448).size / 4)
    }
}
