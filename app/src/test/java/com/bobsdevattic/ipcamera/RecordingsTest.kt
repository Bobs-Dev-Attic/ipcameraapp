package com.bobsdevattic.ipcamera

import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.URLDecoder
import java.time.LocalDate
import java.time.LocalDateTime

class RecordingsTest {
    private val server = FakeWeb()
    private val requests get() = server.requests
    private val day = LocalDate.of(2026, 12, 24)

    private fun camera(brand: CameraBrand, password: String = "secret1") =
        Camera(name = "Test", host = "127.0.0.1", webPort = server.port, password = password, brand = brand)

    @After
    fun stop() = server.close()

    private fun dahua(files: String) = server.serve { path, login, _ ->
        val expected = RtspClient.digest(
            "MD5",
            RtspClient.digest("MD5", "admin:Login to X:secret1") + ":n1:00000001:" +
                login?.let { RtspClient.parameter(it, "cnonce") } + ":auth:" + RtspClient.digest("MD5", "GET:$path"),
        )
        when {
            login == null || RtspClient.parameter(login, "response") != expected -> Triple(
                "401 Unauthorized",
                "WWW-Authenticate: Digest realm=\"Login to X\", qop=\"auth\", nonce=\"n1\"\r\n",
                "",
            )
            "factory.create" in path -> Triple("200 OK", "", "result=77\r\n")
            "findNextFile" in path -> Triple("200 OK", "", files)
            else -> Triple("200 OK", "", "OK")
        }
    }

    @Test
    fun listsDahuaRecordingsNewestFirstAndPlaysByTime() {
        dahua(
            "found=2\r\nitems[0].Channel=1\r\nitems[0].StartTime=2026-12-24 08:00:00\r\n" +
                "items[0].EndTime=2026-12-24 08:30:00\r\nitems[1].StartTime=2026-12-24 9:5:7\r\n" +
                "items[1].EndTime=2026-12-24 09:10:00\r\n",
        )
        val list = DahuaRecordings(camera(CameraBrand.LOREX)).list(day)
        assertEquals(listOf(LocalDateTime.of(2026, 12, 24, 9, 5, 7), day.atTime(8, 0)), list.map { it.start })
        assertEquals(
            "rtsp://admin:secret1@127.0.0.1:554/cam/playback?channel=1&subtype=0" +
                "&starttime=2026_12_24_09_05_07&endtime=2026_12_24_09_10_00",
            list[0].urls.single(),
        )
        assertTrue(requests.any { "factory.destroy&object=77" in it })
    }

    @Test
    fun wrongDahuaPasswordIsTriedOnce() {
        dahua("")
        assertThrows(LoginRejected::class.java) { DahuaRecordings(camera(CameraBrand.LOREX, "wrong")).list(day) }
        assertEquals(2, requests.size)
    }

    @Test
    fun aCameraWithoutListingIsReported() {
        server.serve { _, _, _ -> Triple("404 Not Found", "", "") }
        assertThrows(NoListing::class.java) { DahuaRecordings(camera(CameraBrand.LOREX)).list(day) }
        val slots = hourSlots(camera(CameraBrand.LOREX), day, day.atTime(2, 30))
        assertEquals(listOf(2, 1, 0), slots.map { it.start.hour })
    }

    private fun reolink() = server.serve { path, _, body ->
        fun ok(value: String) = Triple("200 OK", "", """[{"code":0,"value":$value}]""")
        when {
            "cmd=Login" in path && "\"password\":\"secret1\"" in body -> ok("""{"Token":{"name":"tok","leaseTime":3600}}""")
            "cmd=Login" in path ->
                Triple("200 OK", "", """[{"code":1,"error":{"detail":"login failed","rspCode":-7}}]""")
            "cmd=Search" in path && "\"streamType\":\"main\"" in body && "token=tok" in path -> ok(
                """{"SearchResult":{"File":[{"name":"Mp4Record/2026-12-24/Rec M01.mp4",
                "StartTime":{"year":2026,"mon":12,"day":24,"hour":7,"min":1,"sec":2},
                "EndTime":{"year":2026,"mon":12,"day":24,"hour":7,"min":2,"sec":2}}]}}""",
            )
            else -> ok("{}")
        }
    }

    @Test
    fun listsReolinkRecordingsAndLogsOut() {
        reolink()
        val source = ReolinkRecordings(camera(CameraBrand.REOLINK))
        val recording = source.list(day).single()
        assertEquals(day.atTime(7, 1, 2), recording.start)
        assertEquals(2, recording.urls.size)
        assertTrue("cmd=Playback&source=Mp4Record/2026-12-24/Rec%20M01.mp4&" in recording.urls[0])
        assertTrue(recording.urls[1], "cmd=Download" in URLDecoder.decode(recording.urls[1], "UTF-8"))
        source.close()
        assertTrue("cmd=Logout" in requests.last())
    }

    @Test
    fun wrongReolinkPasswordIsTriedOnce() {
        reolink()
        assertThrows(LoginRejected::class.java) { ReolinkRecordings(camera(CameraBrand.REOLINK, "no")).list(day) }
        assertEquals(1, requests.size)
    }
}
