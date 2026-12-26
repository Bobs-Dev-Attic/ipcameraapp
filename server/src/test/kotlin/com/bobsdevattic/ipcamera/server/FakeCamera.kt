package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.RtspClient
import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

/** Describes the streams of a Reolink camera to those who log in as admin with [password], and has no video. */
class FakeCamera(private val password: String) : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    val wrongLogins = AtomicInteger()

    init {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                thread(isDaemon = true) { runCatching { socket.use { answer(it.getInputStream().bufferedReader(), it.getOutputStream()) } } }
            }
        }
    }

    private fun answer(input: java.io.BufferedReader, output: java.io.OutputStream) {
        while (true) {
            val request = generateSequence { input.readLine()?.ifEmpty { null } }.toList().ifEmpty { return }
            val (method, url) = request[0].split(' ')
            val login = request.find { it.startsWith("Authorization:") }
            val user = RtspClient.digest("MD5", "admin:BC Streaming Media:$password")
            val expected = RtspClient.digest("MD5", "$user:abc:" + RtspClient.digest("MD5", "$method:$url"))
            val body = "v=0\r\nm=video 0 RTP/AVP 96\r\na=rtpmap:96 H264/90000\r\n"
            output.write(
                when {
                    login == null || RtspClient.parameter(login, "response") != expected -> {
                        if (login != null) wrongLogins.incrementAndGet()
                        "RTSP/1.0 401 Unauthorized\r\nWWW-Authenticate: Digest realm=\"BC Streaming Media\", nonce=\"abc\"\r\n\r\n"
                    }
                    method != "DESCRIBE" || "Preview_01" !in url -> "RTSP/1.0 404 Not Found\r\n\r\n"
                    else -> "RTSP/1.0 200 OK\r\nContent-Length: ${body.length}\r\n\r\n$body"
                }.toByteArray(),
            )
        }
    }

    override fun close() = server.close()
}
