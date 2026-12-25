package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class StillObjectsTest {
    private val still = StillObjects()
    private var now = 1_000_000L

    private fun box(name: String, x: Float, y: Float = 0.5f, size: Float = 0.2f, score: Float = 0.7f) =
        Detected(name, score, x, y, x + size, y + size)

    /** Looks once, half a second after the last time, and returns the names of what counts. */
    private fun look(vararg objects: Detected): List<String> {
        now += 500
        return still.active(objects.toList(), now).map { it.name }
    }

    private fun lookFor(seconds: Int, vararg objects: Detected) = (1..seconds * 2).map { look(*objects) }

    /** Past the first seconds, when everything may have been there before. */
    private fun settle() = lookFor(11)

    @Test
    fun ignoresACarThatWasAlreadyParked() {
        val parked = box("car", 0.3f)
        assertTrue(lookFor(600, parked).all { it.isEmpty() })
    }

    @Test
    fun countsAPersonFromTheFirstPicture() {
        assertEquals(listOf("person"), look(box("person", 0.3f)))
    }

    @Test
    fun countsACarThatArrivesUntilItHasParked() {
        settle()
        for (step in 0..5) assertEquals(listOf("car"), look(box("car", step * 0.08f)))
        val parked = box("car", 0.4f)
        val looks = lookFor(60, parked)
        assertEquals(listOf("car"), looks[5])
        assertTrue(looks.drop(21).all { it.isEmpty() })
    }

    @Test
    fun countsAParkedCarThatDrivesOff() {
        lookFor(20, box("car", 0.3f))
        val leaving = (1..6).map { look(box("car", 0.3f + it * 0.05f)) }
        assertEquals(listOf("car"), leaving.last())
    }

    @Test
    fun countsAPersonNextToAParkedCar() {
        val parked = box("car", 0.3f)
        lookFor(20, parked)
        assertEquals(listOf("person"), look(parked, box("person", 0.35f)))
    }

    @Test
    fun countsASecondCarDrivingPast() {
        val parked = box("car", 0.7f)
        lookFor(20, parked)
        assertEquals(listOf("car"), look(parked, box("car", 0.1f)))
    }

    @Test
    fun ignoresAParkedCarWhoseBoxOrNameChanges() {
        lookFor(20, box("car", 0.3f))
        assertTrue(look(box("truck", 0.32f)).isEmpty())
        assertTrue(look(box("car", 0.3f), box("truck", 0.31f, score = 0.5f)).isEmpty())
        // Half hidden for a moment.
        assertTrue(look(box("car", 0.3f, size = 0.1f)).isEmpty())
        assertTrue(look(box("car", 0.3f)).isEmpty())
    }

    @Test
    fun remembersAParkedCarThatIsNotFoundForAWhile() {
        lookFor(20, box("car", 0.3f))
        lookFor(30 * 60)
        assertTrue(look(box("car", 0.3f)).isEmpty())
    }

    @Test
    fun remembersAParkedCarWhileNothingIsLookedAt() {
        lookFor(20, box("car", 0.3f))
        now += 12 * 60 * 60_000L
        assertTrue(look(box("car", 0.3f)).isEmpty())
    }

    @Test
    fun learnsAParkedCarThatIsFoundOnlyNowAndThen() {
        settle()
        val parked = box("car", 0.3f)
        val found = (1..40).map { index -> if (index % 8 == 0) look(parked) else look() }
        assertTrue(found.drop(25).all { it.isEmpty() })
    }

    @Test
    fun aPersonWhoStaysCountsForAMinute() {
        settle()
        val looks = lookFor(90, box("person", 0.3f))
        assertEquals(listOf("person"), looks[100])
        assertTrue(looks.drop(125).all { it.isEmpty() })
    }
}
