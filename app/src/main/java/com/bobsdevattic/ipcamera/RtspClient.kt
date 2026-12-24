package com.bobsdevattic.ipcamera

import java.io.IOException
import java.io.InputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.security.MessageDigest
import java.util.Base64

/**
 * A camera's answer to "what is at this path?".
 * [realm] is how the camera names itself when it asks for a login, and [codec] is the video format.
 */
data class RtspAnswer(val status: Int, val realm: String?, val codec: String?)

/** Asks a camera about its streams without playing them. */
class RtspClient(host: String, private val port: Int, private val username: String, private val password: String) {
    private val connectHost = host.removeSurrounding("[", "]")
    private val urlHost = if (':' in connectHost) "[$connectHost]" else connectHost

    /** Sends the login only if [login] is set and the camera asks for it, and then only once. */
    fun describe(path: String, login: Boolean = true): RtspAnswer = Socket().use { socket ->
        socket.connect(InetSocketAddress(connectHost, port), 2_000)
        socket.soTimeout = 5_000
        val url = "rtsp://$urlHost:$port/$path"
        val first = exchange(socket, url, 1, null)
        val challenge = first.challenge()
        val realm = challenge?.let { parameter(it, "realm") }
        val last = if (first.status == 401 && login && challenge != null) {
            exchange(socket, url, 2, authorize(challenge, url))
        } else {
            first
        }
        RtspAnswer(last.status, realm, videoCodec(last.body))
    }

    private class Response(val status: Int, val headers: List<Pair<String, String>>, val body: String) {
        /** Digest is preferred, because Basic sends the password readable. */
        fun challenge(): String? {
            val offers = headers.filter { it.first == "www-authenticate" }.map { it.second }
            return offers.find { it.startsWith("Digest", ignoreCase = true) } ?: offers.firstOrNull()
        }
    }

    private fun exchange(socket: Socket, url: String, sequence: Int, authorization: String?): Response {
        val request = buildString {
            append("DESCRIBE $url RTSP/1.0\r\nCSeq: $sequence\r\nAccept: application/sdp\r\n")
            if (authorization != null) append("Authorization: $authorization\r\n")
            append("\r\n")
        }
        socket.getOutputStream().run {
            write(request.toByteArray())
            flush()
        }
        val input = socket.getInputStream()
        val status = readLine(input).split(' ').getOrNull(1)?.toIntOrNull() ?: throw IOException("Not an RTSP server")
        val headers = generateSequence { readLine(input).ifEmpty { null } }.take(100)
            .map { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
            .toList()
        val length = headers.find { it.first == "content-length" }?.second?.toIntOrNull() ?: 0
        val body = ByteArray(length.coerceIn(0, 65_536))
        var read = 0
        while (read < body.size) {
            val count = input.read(body, read, body.size - read)
            if (count < 0) break
            read += count
        }
        return Response(status, headers, String(body, 0, read))
    }

    private fun readLine(input: InputStream): String = buildString {
        while (length < 8_192) {
            val byte = input.read()
            if (byte < 0) throw IOException("The camera closed the connection")
            if (byte == '\n'.code) break
            if (byte != '\r'.code) append(byte.toChar())
        }
    }

    private fun authorize(challenge: String, url: String): String {
        if (!challenge.startsWith("Digest", ignoreCase = true)) {
            return "Basic " + Base64.getEncoder().encodeToString("$username:$password".toByteArray())
        }
        val realm = parameter(challenge, "realm").orEmpty()
        val nonce = parameter(challenge, "nonce").orEmpty()
        val algorithm = parameter(challenge, "algorithm")
        val hash = if (algorithm.equals("SHA-256", ignoreCase = true)) "SHA-256" else "MD5"
        val quality = parameter(challenge, "qop")?.split(',')?.map { it.trim() }?.find { it == "auth" }
        val user = digest(hash, "$username:$realm:$password")
        val request = digest(hash, "DESCRIBE:$url")
        val response =
            digest(hash, if (quality == null) "$user:$nonce:$request" else "$user:$nonce:00000001:$CNONCE:auth:$request")
        return buildString {
            append("Digest username=\"$username\", realm=\"$realm\", nonce=\"$nonce\", uri=\"$url\", response=\"$response\"")
            if (algorithm != null) append(", algorithm=$algorithm")
            if (quality != null) append(", qop=auth, nc=00000001, cnonce=\"$CNONCE\"")
            parameter(challenge, "opaque")?.let { append(", opaque=\"$it\"") }
        }
    }

    companion object {
        private const val CNONCE = "6970636d"

        fun digest(algorithm: String, text: String): String =
            MessageDigest.getInstance(algorithm).digest(text.toByteArray()).joinToString("") { "%02x".format(it) }

        fun parameter(header: String, name: String): String? =
            Regex("""\b$name=(?:"([^"]*)"|([^\s,]+))""", RegexOption.IGNORE_CASE).find(header)
                ?.groupValues?.drop(1)?.firstOrNull { it.isNotEmpty() }

        /** Reads the video format, such as H265, from a stream description. */
        fun videoCodec(description: String): String? =
            Regex("""a=rtpmap:\d+ ([A-Za-z0-9.\-]+)/""")
                .find(description.substringAfter("m=video", ""))?.groupValues?.get(1)?.uppercase()
    }
}
