package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TripWireTest {
    /** Upright, from the top to the lower end at 0.9. */
    private val wire = TripWire(0.5f, 0.2f, 0.5f, 0.9f)
    private var now = 0L

    /** Someone whose feet are at [x], [y]. */
    private fun at(x: Float, y: Float = 0.6f, name: String = "person", size: Float = 0.1f) =
        Detected(name, 0.7f, x - size / 4, y - size, x + size / 4, y)

    private fun camera(vararg wires: TripWire, zone: Zone = Zone()) =
        Camera(name = "", host = "", wires = wires.toList(), zone = zone)

    /** How often a line is crossed when the pictures show this, half a second apart. */
    private fun crossings(camera: Camera, pictures: List<List<Detected>>): Int {
        val watch = LineWatch(camera)
        return pictures.sumOf { objects ->
            now += 500
            watch.crossed(objects, now).size
        }
    }

    private fun walk(from: Float, to: Float, y: Float = 0.6f, steps: Int = 10) =
        (0..steps).map { listOf(at(from + (to - from) * it / steps, y)) }

    @Test
    fun aWalkAcrossCountsOnce() {
        assertEquals(1, crossings(camera(wire), walk(0.2f, 0.8f)))
        assertEquals(1, crossings(camera(wire), walk(0.8f, 0.2f)))
        assertEquals(2, crossings(camera(wire), walk(0.2f, 0.8f) + walk(0.8f, 0.2f)))
        assertEquals(0, crossings(camera(wire), walk(0.1f, 0.45f)))
    }

    @Test
    fun onlyTheChosenWayCounts() {
        val right = crossings(camera(wire.copy(way = CrossingWay.FORWARD)), walk(0.2f, 0.8f))
        val left = crossings(camera(wire.copy(way = CrossingWay.FORWARD)), walk(0.8f, 0.2f))
        assertEquals(1, right + left)
        assertEquals(left, crossings(camera(wire.copy(way = CrossingWay.BACK)), walk(0.2f, 0.8f)))
        assertEquals(right, crossings(camera(wire.copy(way = CrossingWay.BACK)), walk(0.8f, 0.2f)))
    }

    @Test
    fun walkingAroundTheEndDoesNotCount() {
        assertEquals(0, crossings(camera(wire), walk(0.2f, 0.8f, y = 0.97f)))
    }

    @Test
    fun standingOnTheLineDoesNotCount() {
        val jitter = List(40) { listOf(at(if (it % 2 == 0) 0.496f else 0.504f)) }
        assertEquals(0, crossings(camera(wire), jitter))
        assertEquals(1, crossings(camera(wire), walk(0.3f, 0.5f) + jitter + walk(0.5f, 0.7f)))
        assertEquals(0, crossings(camera(wire), walk(0.3f, 0.5f) + jitter + walk(0.5f, 0.3f)))
    }

    @Test
    fun peopleOnBothSidesAreNotMixedUp() {
        // They walk along the line, close to it.
        val pictures = (0..10).map { listOf(at(0.45f, 0.4f + it * 0.04f), at(0.55f, 0.8f - it * 0.04f)) }
        assertEquals(0, crossings(camera(wire), pictures))
    }

    @Test
    fun aCarThatIsLostForAMomentStillCrosses() {
        val drive = listOf(0.1f, 0.3f, null, 0.65f, 0.9f).map { x -> listOfNotNull(x?.let { at(it, name = "car", size = 0.3f) }) }
        assertEquals(1, crossings(camera(wire), drive))
    }

    @Test
    fun aCarThatPassesAParkedOneIsNotTakenForIt() {
        val parked = at(0.4f, 0.5f, name = "car", size = 0.2f)
        // The parked car is not recognised in the picture in which another one shows up.
        val pictures = List(20) { listOf(parked) } + listOf(listOf(at(0.6f, 0.4f, name = "car", size = 0.2f)))
        assertEquals(0, crossings(camera(wire), pictures))
    }

    @Test
    fun aLineInAnIgnoredPartDoesNotCount() {
        assertEquals(0, crossings(camera(wire, zone = Zone.NOTHING), walk(0.2f, 0.8f)))
        val right = Zone((0 until Zone.CELLS).filter { it % Zone.COLUMNS < Zone.COLUMNS / 2 }.toSet())
        assertEquals(1, crossings(camera(wire, zone = right), walk(0.8f, 0.2f)))
    }

    @Test
    fun aFlippedPictureKeepsItsLines() {
        val atTheSide = camera(wire.copy(startX = 0.2f, endX = 0.2f)).copy(flipHorizontal = true)
        assertEquals(0, crossings(atTheSide, walk(0.1f, 0.3f)))
        assertEquals(1, crossings(atTheSide, walk(0.7f, 0.9f)))
    }

    @Test
    fun survivesSaving() {
        val line = wire.copy(way = CrossingWay.BACK)
        assertEquals(line, TripWire.parse(line.text()))
        assertNull(TripWire.parse("0.1,0.2"))
        assertNull(TripWire.parse("0.1,0.2,0.3,0.4,SIDEWAYS"))
    }
}
