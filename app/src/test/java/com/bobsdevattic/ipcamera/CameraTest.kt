package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class CameraTest {
    private val camera = Camera(name = "Porch", host = "192.168.1.50", password = "secret1")

    @Test
    fun lorexMainAndSubStreams() {
        val base = "rtsp://admin:secret1@192.168.1.50:554/cam/realmonitor?channel=1"
        assertEquals("$base&subtype=0", camera.rtspUrl(StreamType.MAIN))
        assertEquals("$base&subtype=1", camera.rtspUrl(StreamType.SUB))
    }

    @Test
    fun reservedCharactersInCredentialsAreEncoded() {
        val url = camera.copy(password = "p@ss:w/r?d# %é").rtspUrl(StreamType.MAIN)
        assertEquals(
            "rtsp://admin:p%40ss%3Aw%2Fr%3Fd%23%20%25%C3%A9@192.168.1.50:554/cam/realmonitor?channel=1&subtype=0",
            url,
        )
    }

    @Test
    fun customPathIpv6AndNoCredentials() {
        val custom = camera.copy(host = "fd00::5", username = "", port = 8554, customPath = "/live")
        assertEquals("rtsp://[fd00::5]:8554/live", custom.rtspUrl(StreamType.SUB))
    }

    @Test
    fun readsRtspStatusButNotNumbersInAddresses() {
        assertEquals(401, rtspStatus("Source error\nDESCRIBE 401"))
        assertEquals(null, rtspStatus("failed to connect to /192.168.1.401 port 404"))
    }

    @Test
    fun reolinkPathsAndBrandGuess() {
        val reolink = camera.copy(brand = CameraBrand.REOLINK)
        val base = "rtsp://admin:secret1@192.168.1.50:554/"
        assertEquals("${base}Preview_01_main", reolink.rtspUrl(StreamType.MAIN))
        assertEquals("${base}h264Preview_01_sub", reolink.rtspUrl(StreamType.SUB, 1))
        assertEquals("${base}h265Preview_01_main", reolink.rtspUrl(StreamType.MAIN, 2))
        assertEquals(CameraBrand.REOLINK, CameraBrand.guess("IPC RLC-812A"))
        assertEquals(CameraBrand.LOREX, CameraBrand.guess(null))
    }

    @Test
    fun triesTheOtherBrandWhenAPathIsRefusedAndRemembersIt() {
        var variant = Connections.variant(camera)
        assertEquals(0, variant)
        assertEquals("a refused login is not a wrong path", 0, Connections.failed(camera.copy(id = "x"), variant, 401))
        variant = Connections.failed(camera, variant, 404)
        assertTrue(camera.rtspUrl(StreamType.SUB, variant).endsWith("/Preview_01_sub"))
        Connections.worked(camera, variant)
        assertEquals(CameraBrand.REOLINK, Connections.learned.remove(camera.id))
        // The same path comes first once the camera's brand is corrected.
        assertEquals(0, Connections.variant(camera.copy(brand = CameraBrand.REOLINK)))
    }

    @Test
    fun allSpellingsComeRoundToTheFirst() {
        var variant = 0
        val urls = List(camera.spellings.size) {
            camera.rtspUrl(StreamType.SUB, variant).also { variant = Connections.failed(camera, variant, 404) }
        }
        assertEquals(urls.size, urls.toSet().size)
        assertEquals(0, variant)
    }

    @Test
    fun detectingWithTheAppClosedNeedsDetectionAndSaving() {
        val on = Camera(name = "a", host = "h").withBackground(true)
        assertTrue(on.watched)
        assertEquals(RecordMode.CLIP, on.record.mode)
        val off = on.withBackground(false)
        assertEquals(false, off.watched)
        assertTrue("turning it off leaves detection on", off.records)
    }

    @Test
    fun savingDetectionsTurnsOnBothButKeepsPhotos() {
        val off = Camera(name = "a", host = "h")
        assertEquals(RecordMode.CLIP, off.savingDetections().record.mode)
        assertTrue(off.savingDetections().records)
        val photos = off.copy(record = RecordSettings(mode = RecordMode.PHOTO))
        assertEquals(RecordMode.PHOTO, photos.savingDetections().record.mode)
    }
}
