package com.bobsdevattic.ipcamera

import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class AutoDetectTest {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    private val logins = AtomicInteger()

    @After
    fun stop() = server.close()

    /** A camera that knows [paths] (each with its codec) and wants admin / secret1 by digest login. */
    private fun camera(realm: String, paths: Map<String, String>) {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val input = it.getInputStream().bufferedReader()
                    while (true) {
                        val request = generateSequence { input.readLine()?.ifEmpty { null } }.toList()
                        if (request.isEmpty()) break
                        val url = request[0].split(' ')[1]
                        val login = request.find { line -> line.startsWith("Authorization:") }
                        if (login != null) logins.incrementAndGet()
                        val expected = RtspClient.digest(
                            "MD5",
                            RtspClient.digest("MD5", "admin:$realm:secret1") + ":abc:" +
                                RtspClient.digest("MD5", "DESCRIBE:$url"),
                        )
                        val codec = paths[url.substringAfter("//").substringAfter('/')]
                        val body = "v=0\r\nm=audio 0 RTP/AVP 8\r\na=rtpmap:8 PCMA/8000\r\n" +
                            "m=video 0 RTP/AVP 96\r\na=rtpmap:96 $codec/90000\r\n"
                        val reply = when {
                            login == null || RtspClient.parameter(login, "response") != expected ->
                                "RTSP/1.0 401 Unauthorized\r\n" +
                                    "WWW-Authenticate: Digest realm=\"$realm\", nonce=\"abc\"\r\n\r\n"
                            codec == null -> "RTSP/1.0 404 Not Found\r\n\r\n"
                            else -> "RTSP/1.0 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body"
                        }
                        it.getOutputStream().write(reply.toByteArray())
                    }
                }
            }
        }
    }

    private fun detect(password: String = "secret1", edit: Camera.() -> Camera = { this }) = runBlocking {
        val draft = Camera(name = "Test", host = "127.0.0.1", port = server.localPort, password = password)
        autoDetect(draft.edit(), listOf(server.localPort))
    }

    @Test
    fun findsReolinkWithAnOlderPath() {
        camera("BC Streaming Media", mapOf("h264Preview_01_main" to "H265", "h264Preview_01_sub" to "H264"))
        val result = detect()
        assertEquals(CameraBrand.REOLINK, result.camera.brand)
        assertTrue(result.message, "Main (HD): H265, Sub (SD): H264" in result.message)
    }

    @Test
    fun findsLorexWithOnlyTheMainStream() {
        camera("Login to ABC", mapOf("cam/realmonitor?channel=1&subtype=0" to "H264"))
        val result = detect { copy(brand = CameraBrand.REOLINK) }
        assertEquals(CameraBrand.LOREX, result.camera.brand)
        assertEquals(StreamType.MAIN, result.camera.liveStream)
    }

    @Test
    fun fallsBackToOtherMakes() {
        camera("Other", mapOf("stream1" to "H264"))
        assertEquals("stream1", detect().camera.customPath)
    }

    @Test
    fun triesAWrongPasswordOnlyOnce() {
        camera("Login to ABC", emptyMap())
        assertTrue("rejected" in detect(password = "wrong").message)
        assertEquals(1, logins.get())
    }

    @Test
    fun asksForAMissingPasswordWithoutTryingOne() {
        camera("Login to ABC", emptyMap())
        assertTrue("Enter its password" in detect(password = "").message)
        assertEquals(0, logins.get())
    }
}
