package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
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
}
