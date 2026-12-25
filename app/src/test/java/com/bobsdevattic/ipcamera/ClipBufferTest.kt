package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ClipBufferTest {
    private class Clip(val label: String) : ClipWriter {
        val times = mutableListOf<Long>()
        var startsAtKey = false
        var finished = false

        override fun write(frame: Frame, timeUs: Long) {
            if (times.isEmpty()) startsAtKey = frame.key
            times.add(timeUs / 100_000)
        }

        val sound = mutableListOf<Long>()

        override fun writeSound(frame: Frame, timeUs: Long) {
            sound.add(timeUs / 100_000)
        }

        override fun finish() {
            finished = true
        }
    }

    private val clips = mutableListOf<Clip>()

    private fun buffer(before: Int, length: Int, wait: Int) =
        ClipBuffer(before, length, wait) { label -> Clip(label).also(clips::add) }

    /** Ten frames a second with a key frame every two seconds, from and to in tenths of a second. */
    private fun ClipBuffer.play(from: Int, to: Int) =
        (from until to).forEach { add(Frame(ByteArray(10), it * 100_000L, it % 20 == 0)) }

    @Test
    fun startsBeforeTheDetectionAtAKeyFrame() {
        val buffer = buffer(before = 5, length = 10, wait = 0)
        buffer.play(0, 100)
        buffer.trigger("person")
        buffer.play(100, 250)
        val clip = clips.single()
        assertTrue(clip.startsAtKey && clip.finished)
        // The detection was at 9.9 s. Five seconds before is 4.9 s, and the key frame before that is at 4 s.
        assertEquals((0L..158L).toList(), clip.times)
    }

    @Test
    fun aRecordingByHandStartsAtOnceAndStopsWhenAsked() {
        val buffer = buffer(before = 0, length = 1800, wait = 0)
        buffer.play(0, 55)
        buffer.trigger("recording")
        buffer.play(55, 300)
        buffer.stop()
        assertFalse(buffer.recording)
        // The key frame before 5.4 s is at 4 s.
        assertTrue(clips.single().startsAtKey && clips.single().finished)
        assertEquals(260, clips.single().times.size)
        buffer.trigger("recording")
        assertEquals("another can follow at once", 2, clips.size)
    }

    @Test
    fun soundStartsWithTheVideoAndNotBefore() {
        val buffer = buffer(before = 1, length = 1800, wait = 0)
        fun sound(tenth: Int) = buffer.addSound(Frame(ByteArray(1), tenth * 100_000L, true))
        // The sound runs half a second ahead of the video.
        for (tenth in 0 until 55) {
            sound(tenth + 5)
            buffer.play(tenth, tenth + 1)
        }
        assertTrue(buffer.hasSound)
        buffer.trigger("recording")
        for (tenth in 55 until 60) {
            sound(tenth + 5)
            buffer.play(tenth, tenth + 1)
        }
        // The video starts at the key frame at 4 s.
        assertEquals((0L..24L).toList(), clips.single().sound)
        buffer.reset()
        assertFalse(buffer.hasSound)
    }

    @Test
    fun knowsWhetherSoundStillArrives() {
        val buffer = buffer(before = 0, length = 10, wait = 0)
        // A new key frame has just come in, and its sound is late.
        buffer.play(0, 20)
        buffer.addSound(Frame(ByteArray(1), 1_800_000L, true))
        buffer.play(20, 21)
        assertTrue(buffer.hasSound)
        buffer.play(21, 80)
        assertFalse(buffer.hasSound)
    }

    @Test
    fun soundEndsWithTheClip() {
        val buffer = buffer(before = 0, length = 1, wait = 0)
        buffer.play(0, 1)
        buffer.trigger("person")
        for (tenth in 0 until 30) buffer.addSound(Frame(ByteArray(1), tenth * 100_000L, true))
        assertEquals((0L..9L).toList(), clips.single().sound)
    }

    @Test
    fun ignoresDetectionsDuringAClipAndTheWaitAfterIt() {
        val buffer = buffer(before = 0, length = 10, wait = 30)
        buffer.play(0, 50)
        buffer.trigger("person")
        buffer.play(50, 100)
        buffer.trigger("car")
        buffer.play(100, 200)
        assertFalse(buffer.recording)
        buffer.trigger("dog")
        buffer.play(200, 460)
        buffer.trigger("cat")
        assertEquals(listOf("person", "cat"), clips.map { it.label })
    }

    @Test
    fun endsTheClipWhenTheStreamRestarts() {
        val buffer = buffer(before = 5, length = 60, wait = 0)
        buffer.play(1000, 1050)
        buffer.trigger("person")
        buffer.play(0, 30)
        assertTrue(clips.single().finished)
        buffer.trigger("person")
        assertEquals(30, clips[1].times.size)
    }

    @Test
    fun waitsForAKeyFrame() {
        val buffer = buffer(before = 5, length = 10, wait = 0)
        buffer.play(1, 10)
        buffer.trigger("person")
        assertTrue(clips.isEmpty())
    }
}
