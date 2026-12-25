package com.bobsdevattic.ipcamera

import java.net.InetAddress
import java.net.ServerSocket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A small web server that plays the camera. */
class FakeWeb : AutoCloseable {
    private val server = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val port: Int get() = server.localPort
    val requests = CopyOnWriteArrayList<String>()

    override fun close() = server.close()

    /** Answers each request with the status line, extra headers and body that [answer] gives for it. */
    fun serve(answer: (path: String, login: String?, body: String) -> Triple<String, String, String>) {
        thread(isDaemon = true) {
            while (true) {
                val socket = runCatching { server.accept() }.getOrNull() ?: break
                socket.use {
                    val input = it.getInputStream().bufferedReader()
                    val head = generateSequence { input.readLine()?.ifEmpty { null } }.toList()
                    if (head.isEmpty()) return@use
                    fun header(name: String) =
                        head.find { line -> line.startsWith("$name:", ignoreCase = true) }?.substringAfter(':')?.trim()
                    val body = CharArray(header("Content-Length")?.toInt() ?: 0)
                    var read = 0
                    while (read < body.size) read += input.read(body, read, body.size - read)
                    val path = head[0].split(' ')[1]
                    requests.add(path)
                    val (status, extra, text) = answer(path, header("Authorization"), String(body))
                    it.getOutputStream().write(
                        "HTTP/1.1 $status\r\n${extra}Content-Length: ${text.length}\r\nConnection: close\r\n\r\n$text"
                            .toByteArray(),
                    )
                }
            }
        }
    }
}
