package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ZoneTest {
    /** The upper half is ignored, like a street behind a driveway. */
    private val street = Zone((0 until Zone.CELLS / 2).toSet())
    private val camera = Camera(name = "", host = "", zone = street, detectMax = 2)

    private fun box(left: Float, top: Float, right: Float, bottom: Float) = Detected("car", 0.5f, left, top, right, bottom)

    @Test
    fun watchesEverythingAtFirst() {
        for (x in listOf(0f, 0.5f, 1f)) for (y in listOf(0f, 0.5f, 1f)) assertTrue(Zone().watches(x, y))
        assertFalse(Zone.NOTHING.watches(1f, 1f))
    }

    @Test
    fun whereAnObjectStandsDecides() {
        assertFalse(camera.watches(box(0.4f, 0.1f, 0.6f, 0.4f)))
        // Tall and close by: most of it covers the street.
        assertTrue(camera.watches(box(0.4f, 0.1f, 0.6f, 0.6f)))
        assertTrue(camera.watches(box(0.4f, 0.1f, 0.6f, 1f)))
    }

    @Test
    fun aFlippedPictureKeepsItsZone() {
        val left = Zone((0 until Zone.CELLS).filter { it % Zone.COLUMNS < Zone.COLUMNS / 2 }.toSet())
        val seen = box(0.1f, 0.1f, 0.2f, 0.4f)
        assertFalse(camera.copy(zone = left).watches(seen))
        assertTrue(camera.copy(zone = left, flipHorizontal = true).watches(seen))
        assertTrue(camera.copy(flipVertical = true).watches(seen))
    }

    @Test
    fun paintingChangesOnlyWhatIsTouched() {
        val painted = Zone().painted(0.5f, 0.5f, ignore = true)
        assertFalse(painted.watches(0.5f, 0.5f))
        assertTrue(painted.watches(0.7f, 0.5f))
        assertTrue(painted.ignored.size in 2..12)
        assertEquals(Zone(), painted.painted(0.5f, 0.5f, ignore = false))
    }

    @Test
    fun theLimitIsForEachPart() {
        val inStreet = List(5) { box(0.1f * it, 0.1f, 0.1f * it + 0.1f, 0.3f) }
        val inDriveway = List(3) { box(0.1f * it, 0.6f, 0.1f * it + 0.1f, 0.9f) }
        val found = camera.sorted(inStreet + inDriveway)
        assertEquals(inDriveway.take(2), found.counting)
        assertEquals(inStreet.take(2), found.outside)
    }

    @Test
    fun survivesSaving() {
        assertEquals(street, Zone.parse(street.text()))
        assertEquals(Zone(), Zone.parse(Zone().text()))
        assertEquals(Zone(), Zone.parse("1010"))
    }

    @Test
    fun motionBesideTheZoneMattersButNotFarAway() {
        assertTrue(street.isNear(Zone.CELLS - 1))
        assertTrue(street.isNear(Zone.CELLS / 2 - 1))
        assertFalse(street.isNear(Zone.CELLS / 2 - 1 - Zone.COLUMNS))
        assertFalse(Zone.NOTHING.isNear(0))
    }
}
