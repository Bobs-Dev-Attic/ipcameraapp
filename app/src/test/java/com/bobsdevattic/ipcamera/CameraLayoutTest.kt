package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test

class CameraLayoutTest {
    @Test
    fun movesItemsBothWays() {
        val list = listOf("a", "b", "c", "d")
        assertEquals(listOf("b", "c", "a", "d"), list.moved(0, 2))
        assertEquals(listOf("d", "a", "b", "c"), list.moved(3, 0))
        assertEquals(list, list.moved(1, 1))
        assertEquals(list, list.moved(-1, 2))
        assertEquals(list, list.moved(0, 4))
    }

    @Test
    fun layoutButtonVisitsEveryLayout() {
        val visited = generateSequence(CameraLayout.LARGE) { it.next }.take(CameraLayout.entries.size).toList()
        assertEquals(CameraLayout.entries.toList(), visited)
        assertEquals(CameraLayout.LARGE, visited.last().next)
    }
}
