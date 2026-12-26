package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Detected
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class MarksTest {
    @get:Rule
    val folder = TemporaryFolder()

    private fun box(left: Float) = Detected("person", 0.9f, left, 0.2f, left + 0.1f, 0.6f)

    @Test
    fun `notes what moves and when it is gone`() {
        val marks = Marks(folder.root)
        val writer = MarkWriter(marks, "cam")
        val start = 1_798_300_000_000
        val track = Track("person", box(0.1f), 0)
        writer.see(listOf(track), start)
        // It stays, so there is nothing new to note.
        for (i in 1..4) writer.see(listOf(track), start + i * 250)
        track.see(box(0.3f), 1_250)
        writer.see(listOf(track), start + 1_250)
        writer.ended(track)
        writer.save(start + 2_000)
        val lines = marks.read("cam", start, start + 10_000).trim().lines().map { it.split(',') }
        assertEquals(listOf("$start", "${start + 1_250}", "${start + 1_250}"), lines.map { it[0] })
        assertEquals(listOf("person", "100", "200", "200", "600"), lines[0].drop(2))
        assertEquals("300", lines[1][3])
        assertEquals(2, lines[2].size)
        assertEquals(1, lines.map { it[1] }.distinct().size)
        assertEquals("", marks.read("cam", start + 2_000, start + 10_000))
        assertEquals("", marks.read("other", start, start + 10_000))
    }

    @Test
    fun `is deleted by the hour`() {
        val marks = Marks(folder.root)
        val hour = 3_600_000L
        val time = 1_798_300_800_000 / hour * hour
        marks.add("cam", time, "$time,1\n")
        marks.add("cam", time + hour, "${time + hour},2\n")
        marks.deleteBefore("cam", time + hour + 1)
        assertEquals("${time + hour},2\n", marks.read("cam", 0, time + 2 * hour))
    }

    @Test
    fun `reads when a picture came`() {
        assertEquals(1_798_305_346_250, Ffmpeg.pictureTime("picture-time 7193221385*1/4"))
        assertNull(Ffmpeg.pictureTime("picture-time N/A*1/4"))
    }

    @Test
    fun `offers everything the models know, once`() {
        val taught = resource("labels.txt").toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() && it != "???" }
        val offered = ObjectKinds.ALL.values.flatten()
        assertEquals(taught.sorted(), offered.sorted())
        assertTrue(DetectionSettings.samePlate("AB O1", "ab-0i"))
    }
}
