package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReelTest {
    private val pieces = listOf(ServerSegment(10_000, 70_400), ServerSegment(70_000, 130_400), ServerSegment(200_000, 260_000))

    @Test
    fun findsTheFileForATime() {
        val reel = Reel(pieces, endsExact = true)
        assertEquals(0 to 5_000L, reel.find(15_000))
        // What was not recorded is skipped.
        assertEquals(2 to 0L, reel.find(150_000))
        assertEquals(0 to 0L, reel.find(0))
        assertEquals(2 to 59_000L, reel.find(999_000))
        assertEquals(205_000L, reel.timeOf(2, 5_000))
    }

    @Test
    fun learnsWhenAFileReallyStarts() {
        val reel = Reel(pieces, endsExact = true)
        reel.measure(0, 60_000)
        assertEquals(10_400L, reel.timeOf(0, 0))
        // A length that cannot be right.
        reel.measure(1, 20_000)
        assertEquals(70_000L, reel.timeOf(1, 0))
        val clip = Reel(listOf(ServerSegment(0, 1_000)))
        clip.measure(0, 12_000)
        assertEquals(12_000L, clip.end)
    }

    @Test
    fun addsNewFiles() {
        val reel = Reel(pieces.take(2), endsExact = true)
        assertEquals(pieces.drop(2), reel.add(pieces))
        assertEquals(emptyList<ServerSegment>(), reel.add(pieces))
        assertEquals(260_000L, reel.end)
    }

    @Test
    fun jumpsBetweenDetections() {
        val moments = listOf(Moment(100_000, "person"), Moment(20_000, "car"), Moment(50_000, "dog"))
        assertEquals("car", moments.beside(0, later = true, lead = 3_000)?.label)
        // It is at the car, and goes on from there.
        assertEquals("dog", moments.beside(17_000, later = true, lead = 3_000)?.label)
        assertEquals("car", moments.beside(47_500, later = false, lead = 3_000)?.label)
        assertEquals("dog", moments.beside(60_000, later = false, lead = 3_000)?.label)
        assertNull(moments.beside(97_000, later = true, lead = 3_000))
        assertNull(moments.beside(17_000, later = false, lead = 3_000))
    }

    @Test
    fun marksObjects() {
        val marks = RecordedMarks("1000,1,car,100,200,300,400\n2000,1,car,200,200,400,400\n2500,2,person,0,0,100,500\nbroken\n3000,1\n")
        assertEquals(emptyList<Detected>(), marks.at(500))
        assertEquals(0.15f, marks.at(1_500).single().left, 0.001f)
        assertEquals(listOf("car", "person"), marks.at(2_600).map { it.name })
        assertEquals(listOf("person"), marks.at(3_100).map { it.name })
        assertEquals(emptyList<Detected>(), marks.at(9_000))
        assertEquals(emptyList<Detected>(), RecordedMarks("").at(0))
    }
}
