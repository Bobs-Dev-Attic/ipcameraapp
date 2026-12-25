package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin

class SoundsTest {
    private val names = File("src/main/assets/sound_labels.txt").readLines()

    @Test
    fun everyNameIsOneTheModelKnows() {
        assertEquals(521, names.size)
        assertEquals(emptyList<String>(), SoundGroup.entries.flatMap { it.names }.filter { it !in names })
    }

    @Test
    fun sensitivityDecidesWhatIsHeard() {
        val scores = FloatArray(names.size)
        scores[names.indexOf("Bark")] = 0.4f
        scores[names.indexOf("Speech")] = 0.5f
        scores[names.indexOf("Meow")] = 0.9f
        val all = mapOf(SoundGroup.DOGS to Sensitivity.MEDIUM, SoundGroup.TALKING to Sensitivity.HIGH)
        assertEquals(
            listOf(Heard(SoundGroup.TALKING, 0.5f), Heard(SoundGroup.DOGS, 0.4f)),
            heard(scores, names, all),
        )
        assertEquals(emptyList<Heard>(), heard(scores, names, mapOf(SoundGroup.DOGS to Sensitivity.LOW)))
    }

    @Test
    fun measuresLoudness() {
        assertEquals(0f, decibels(FloatArray(100) { 1f }), 0.01f)
        assertEquals(-20f, decibels(FloatArray(100) { 0.1f }), 0.01f)
        assertTrue(decibels(FloatArray(100)) < Quiet.NOTHING.decibels)
    }

    /** Feeds a tone at [rate] in uneven pieces, and compares what comes out with the tone at 16 kHz. */
    private fun checkRate(rate: Int, allowed: Float) {
        val windows = mutableListOf<FloatArray>()
        val window = SoundWindow(15_600, 16_000) { windows.add(it.copyOf()) }
        val tone = FloatArray(rate * 3) { sin(2 * PI * 300 * it / rate).toFloat() }
        var at = 0
        var piece = 100
        while (at < tone.size) {
            val end = minOf(at + piece, tone.size)
            window.add(tone.copyOfRange(at, end), rate)
            at = end
            piece = if (piece == 100) 333 else 100
        }
        // Three seconds are 48,000 samples, and a window starts every 7,800.
        assertEquals(5, windows.size)
        windows.forEachIndexed { index, samples ->
            // The first sample comes one step after the silence before the tone.
            val worst = (1 until samples.size).maxOf { i ->
                val seconds = (index * 7_800 + i) / 16_000.0 - 1.0 / rate
                if (seconds < 0) 0f else abs(samples[i] - sin(2 * PI * 300 * seconds).toFloat())
            }
            assertTrue("window $index at $rate is off by $worst", worst < allowed)
        }
    }

    @Test
    fun convertsEveryUsualRate() {
        checkRate(8_000, 0.02f)
        checkRate(16_000, 0.001f)
        checkRate(44_100, 0.02f)
        checkRate(48_000, 0.02f)
    }

    @Test
    fun soundAloneIsEnoughToSave() {
        val clips = RecordSettings(mode = RecordMode.CLIP)
        val camera = Camera(name = "Yard", host = "192.168.1.2", record = clips)
        assertFalse(camera.records)
        assertFalse(camera.needsSound)
        val listening = camera.copy(sounds = SoundSettings(on = true), record = clips.copy(sound = false))
        assertTrue(listening.records)
        assertTrue(listening.needsSound)
        assertFalse(listening.withBackground(true).detect)
        assertTrue(camera.withBackground(true).detect)
        assertFalse(camera.copy(sounds = SoundSettings(on = true, wanted = emptyMap())).records)
    }
}
