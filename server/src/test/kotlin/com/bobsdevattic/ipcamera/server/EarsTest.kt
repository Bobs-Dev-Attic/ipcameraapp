package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.RtspClient
import com.bobsdevattic.ipcamera.Sensitivity
import com.bobsdevattic.ipcamera.SoundGroup
import com.bobsdevattic.ipcamera.SoundSettings
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class EarsTest {
    private val all = SoundSettings(true, SoundGroup.entries.associateWith { Sensitivity.MEDIUM })

    /** Two tones with many overtones, like a car horn. */
    private fun horn(loudness: Float, size: Int = Ears.SIZE) = FloatArray(size) {
        val time = it.toDouble() / Ears.RATE
        (loudness * (2 * (420 * time % 1) + 2 * (500 * time % 1) - 2)).toFloat()
    }

    @Test
    fun `recognises a car horn`() = Ears(ServerTest.models).use { ears ->
        assertEquals(listOf(SoundGroup.HORNS), ears.listen(horn(0.3f), all).map { it.group })
        assertTrue(ears.listen(horn(0.3f), all.copy(wanted = mapOf(SoundGroup.DOGS to Sensitivity.HIGH))).isEmpty())
        assertTrue("too quiet", ears.listen(horn(0.001f), all).isEmpty())
        assertTrue(ears.listen(FloatArray(Ears.SIZE), all).isEmpty())
    }

    @Test
    fun `the stronger model recognises it too`() = Ears(ServerTest.models).use { ears ->
        ears.use(SoundModel.STRONG)
        val heard = ears.listen(horn(0.3f, ears.size), all)
        assertEquals(SoundGroup.HORNS, heard.first().group)
        assertTrue("sure of it", heard.first().score > 0.6f)
        assertTrue(ears.listen(FloatArray(ears.size), all).isEmpty())
        // It must still work after going back.
        ears.use(SoundModel.STANDARD)
        assertEquals(listOf(SoundGroup.HORNS), ears.listen(horn(0.3f, ears.size), all).map { it.group })
    }

    @Test
    fun `prepares sound like the toolkit that the model was trained with`() {
        val samples = FloatArray(8_000) { (0.3 * (420.0 * it / 16_000 % 1) + 0.2 * (1_530.0 * it / 16_000 % 1) - 0.25).toFloat() }
        val values = Fbank.of(samples)
        assertEquals(50 * Fbank.BINS, values.size)
        // These come from kaldi-native-fbank.
        val expected = mapOf(
            0 to listOf(-6.355f, -5.518f, -2.058f, -0.971f, -1.15f, 0.329f),
            25 to listOf(-9.06f, -9.977f, -6.374f, -4.496f, -2.233f, 0.89f),
            49 to listOf(-6.489f, -5.318f, -2.228f, -1.615f, -1.429f, 0.304f),
        )
        for ((frame, row) in expected) {
            listOf(0, 1, 10, 30, 50, 79).zip(row).forEach { (bin, value) -> assertEquals(value, values[frame * Fbank.BINS + bin], 0.02f) }
        }
    }

    @Test
    fun `reads samples`() {
        val bytes = byteArrayOf(0, 0, 0, 64, 0, -128, -1, -1)
        assertArrayEquals(floatArrayOf(0f, 0.5f, -1f, -1 / 32_768f), CameraWorker.samples(bytes), 0f)
    }

    @Test
    fun `knows whether a stream has sound`() {
        assertTrue(RtspClient.hasSound("v=0\r\nm=video 0 RTP/AVP 96\r\nm=audio 0 RTP/AVP 0\r\n"))
        assertFalse(RtspClient.hasSound("v=0\r\nm=video 0 RTP/AVP 96\r\n"))
    }

    @Test
    fun `the PC gets the sound settings`() {
        val camera = Camera(name = "", host = "", detect = false, sounds = all)
        assertEquals(all, camera.onPc().forServer().sounds)
        assertFalse("sounds are enough", camera.onPc().detect)
        assertTrue(camera.copy(sounds = SoundSettings()).onPc().detect)
        assertFalse(camera.copy(sounds = SoundSettings(), motion = MotionSettings(on = true)).onPc().detect)
    }
}
