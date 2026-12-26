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
    private fun horn(loudness: Float) = FloatArray(Ears.SIZE) {
        val time = it.toDouble() / Ears.RATE
        (loudness * (2 * (420 * time % 1) + 2 * (500 * time % 1) - 2)).toFloat()
    }

    @Test
    fun `recognises a car horn`() = Ears().use { ears ->
        assertEquals(listOf(SoundGroup.HORNS), ears.listen(horn(0.3f), all).map { it.group })
        assertTrue(ears.listen(horn(0.3f), all.copy(wanted = mapOf(SoundGroup.DOGS to Sensitivity.HIGH))).isEmpty())
        assertTrue("too quiet", ears.listen(horn(0.001f), all).isEmpty())
        assertTrue(ears.listen(FloatArray(Ears.SIZE), all).isEmpty())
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
