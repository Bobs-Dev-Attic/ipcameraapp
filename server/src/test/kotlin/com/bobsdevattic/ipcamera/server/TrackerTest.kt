package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Detected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotSame
import org.junit.Assert.assertNull
import org.junit.Assert.assertSame
import org.junit.Assert.assertTrue
import org.junit.Test

class TrackerTest {
    private val tracker = Tracker()

    private fun box(x: Float, name: String = "person", bottom: Float = 0.8f, width: Float = 0.06f) =
        Detected(name, 0.8f, x - width / 2, bottom - 0.3f, x + width / 2, bottom)

    @Test
    fun `follows people who pass each other`() {
        val tracks = (0..10).map { step ->
            val left = box(0.2f + step * 0.05f)
            val right = box(0.7f - step * 0.05f, bottom = 0.86f)
            val seen = tracker.update(listOf(left, right).shuffled(), step * 250L).seen
            seen.getValue(left) to seen.getValue(right)
        }
        assertEquals(1, tracks.map { it.first }.distinct().size)
        assertEquals(1, tracks.map { it.second }.distinct().size)
        assertNotSame(tracks[0].first, tracks[0].second)
    }

    @Test
    fun `finds someone again who was hidden for a moment`() {
        val before = (0..4).map { tracker.update(listOf(box(0.2f + it * 0.03f)), it * 250L).seen.values.single() }.last()
        repeat(4) { assertTrue(tracker.update(emptyList(), 1_250L + it * 250).ended.isEmpty()) }
        assertSame(before, tracker.update(listOf(box(0.44f)), 2_000).seen.values.single())
    }

    @Test
    fun `does not take a passing car for a parked one`() {
        val parked = box(0.5f, "car", width = 0.2f)
        repeat(30) { tracker.update(listOf(parked), it * 250L) }
        val passing = box(0.68f, "car", bottom = 0.9f, width = 0.2f)
        val seen = tracker.update(listOf(parked, passing), 7_500).seen
        assertNotSame(seen.getValue(parked), seen.getValue(passing))
        assertTrue(seen.getValue(parked).parked)
    }

    @Test
    fun `counts a vehicle with two names once, and calls it by the likelier one`() {
        val car = box(0.5f, "car")
        repeat(3) { tracker.update(listOf(car, car.copy(name = "truck", score = 0.5f)), it * 250L) }
        val track = tracker.update(listOf(car.copy(name = "truck", score = 0.9f)), 750).seen.values.single()
        assertEquals(4, track.hits)
        assertEquals("car", track.name)
    }

    @Test
    fun `ends tracks and tells the way`() {
        repeat(5) { tracker.update(listOf(box(0.2f + it * 0.1f)), it * 250L) }
        val ended = tracker.update(emptyList(), 7_000).ended.single()
        assertEquals("20,80 30,80 40,80 50,80 60,80", ended.pathText())
        assertEquals(1_000, ended.lastAt - ended.firstAt)
        assertTrue(tracker.end().isEmpty())
    }

    @Test
    fun `reads what the plate model says`() {
        // One row of 37 scores for each of the nine places. The last one means that the place is empty.
        fun scores(text: String, sure: Float) = FloatArray(9 * 37).also { all ->
            for (place in 0 until 9) {
                val letter = text.getOrNull(place)?.let { "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ".indexOf(it) } ?: 36
                all[place * 37 + letter] = if (place == 1) sure else 0.99f
            }
        }
        assertEquals(Reading("7ABC123", 0.6f), Closeups.decodePlate(scores("7ABC123", 0.6f)))
        assertNull(Closeups.decodePlate(scores("AB", 0.9f)))
    }
}
