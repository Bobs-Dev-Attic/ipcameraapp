package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import kotlin.random.Random

class MotionGateTest {
    private val random = Random(1)

    /** A grey, noisy picture with a brighter box, whose size is in pixels. */
    private fun picture(boxX: Int? = null, clock: Boolean = false) = IntArray(MotionGate.WIDTH * MotionGate.HEIGHT) {
        val x = it % MotionGate.WIDTH
        val y = it / MotionGate.WIDTH
        val inBox = boxX != null && x in boxX until boxX + 6 && y in 40 until 55
        val inClock = clock && x < 5 && y < 5
        val light = (if (inBox || inClock) 180 else 90) + random.nextInt(-8, 9)
        light shl 16 or (light shl 8) or light
    }

    @Test
    fun aStillPictureDoesNotMoveDespiteNoise() {
        val gate = MotionGate()
        assertTrue("the first picture is always looked at", gate.moved(picture()))
        repeat(200) { assertFalse(gate.moved(picture())) }
    }

    @Test
    fun somethingSmallThatWalksThroughMoves() {
        val gate = MotionGate()
        repeat(20) { gate.moved(picture()) }
        for (x in 0..140 step 4) assertTrue(gate.moved(picture(boxX = x)))
    }

    @Test
    fun aClockIsIgnoredAfterAWhileButOtherMotionIsNot() {
        val gate = MotionGate()
        // It changes every second, and there are two looks in a second.
        repeat(240) { gate.moved(picture(clock = it / 2 % 2 == 0)) }
        val moves = (0 until 100).count { gate.moved(picture(clock = it / 2 % 2 == 0)) }
        assertEquals(0, moves)
        assertTrue(gate.moved(picture(boxX = 80)))
    }

    @Test
    fun motionOutsideTheZoneIsIgnored() {
        // The right half is watched.
        val gate = MotionGate(Zone((0 until Zone.CELLS).filter { it % Zone.COLUMNS < Zone.COLUMNS / 2 }.toSet()))
        repeat(20) { gate.moved(picture()) }
        assertFalse(gate.moved(picture(boxX = 40)))
        assertTrue(gate.moved(picture(boxX = 100)))
    }

    @Test
    fun whateverStaysBecomesUsual() {
        val gate = MotionGate()
        repeat(20) { gate.moved(picture()) }
        assertTrue(gate.moved(picture(boxX = 60)))
        repeat(20) { gate.moved(picture(boxX = 60)) }
        assertFalse(gate.moved(picture(boxX = 60)))
    }
}
