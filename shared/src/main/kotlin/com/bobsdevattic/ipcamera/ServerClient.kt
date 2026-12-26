package com.bobsdevattic.ipcamera

import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.URI
import java.security.SecureRandom
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLException
import javax.net.ssl.X509TrustManager

/** The server on the PC that this phone is paired with. [token] is as good as a password: never log or display it. */
data class ServerLink(val host: String, val fingerprint: String, val token: String, val name: String) {
    fun toJson(): JSONObject =
        JSONObject().put("host", host).put("fingerprint", fingerprint).put("token", token).put("name", name)

    companion object {
        const val PORT = 8790

        fun from(json: JSONObject) = ServerLink(
            json.getString("host"),
            json.getString("fingerprint"),
            json.getString("token"),
            json.getString("name"),
        )
    }
}

/** Something that was detected by the server. [id] counts up. Times are in milliseconds since 1970. */
data class ServerEvent(
    val id: Long,
    val cameraId: String,
    val camera: String,
    val time: Long,
    /** What was detected, such as `person, car`. */
    val label: String,
    /** The same in the words of an alert. */
    val message: String,
    /** Whether phones should show an alert. */
    val alert: Boolean,
    /** Whether its clip is ready. Until then there is only a photo. */
    val clip: Boolean = false,
    /** How long it stayed in view, or 0 if that is not known. */
    val seconds: Int = 0,
    /** Where it went, for each object like `12,80 14,79` in percent of the picture, with `;` between objects. */
    val path: String = "",
) {
    val localTime: LocalDateTime get() = localTime(time)

    fun toJson(): JSONObject = JSONObject()
        .put("id", id).put("cameraId", cameraId).put("camera", camera).put("time", time)
        .put("label", label).put("message", message).put("alert", alert).put("clip", clip)
        .put("seconds", seconds).put("path", path)

    companion object {
        fun from(json: JSONObject) = ServerEvent(
            json.getLong("id"),
            json.getString("cameraId"),
            json.getString("camera"),
            json.getLong("time"),
            json.getString("label"),
            json.getString("message"),
            json.getBoolean("alert"),
            json.optBoolean("clip"),
            json.optInt("seconds"),
            json.optString("path"),
        )
    }
}

/** A picture of a face or a license plate that the server kept. */
data class ServerSighting(
    val id: Long,
    /** [FACE] or [PLATE]. */
    val kind: String,
    val cameraId: String,
    val camera: String,
    val time: Long,
    /** What the plate says. */
    val text: String,
    /** The detection it belongs to, or 0. */
    val eventId: Long,
    /** Marked by the user on the PC, so it is not deleted with the others. */
    val flagged: Boolean = false,
) {
    val localTime: LocalDateTime get() = localTime(time)

    fun toJson(): JSONObject = JSONObject().put("id", id).put("kind", kind).put("cameraId", cameraId)
        .put("camera", camera).put("time", time).put("text", text).put("eventId", eventId).put("flagged", flagged)

    companion object {
        const val FACE = "face"
        const val PLATE = "plate"

        fun from(json: JSONObject) = ServerSighting(
            json.getLong("id"),
            json.getString("kind"),
            json.getString("cameraId"),
            json.getString("camera"),
            json.getLong("time"),
            json.optString("text"),
            json.optLong("eventId"),
            json.optBoolean("flagged"),
        )
    }
}

fun localTime(millis: Long): LocalDateTime =
    LocalDateTime.ofInstant(Instant.ofEpochMilli(millis), ZoneId.systemDefault())

fun millis(time: LocalDateTime): Long = time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()

/** One file of the recording around the clock. */
data class ServerSegment(val start: Long, val end: Long)

/** Files without a gap worth mentioning between them, played as one. */
fun together(segments: List<ServerSegment>, mostMs: Long): List<List<ServerSegment>> {
    val groups = mutableListOf<MutableList<ServerSegment>>()
    for (segment in segments.sortedBy { it.start }) {
        val group = groups.lastOrNull()
        val fits = group != null && segment.start - group.last().end < SMALL_GAP_MS &&
            // Starts anew on the full hour, or whatever the most is.
            segment.start / mostMs == group.first().start / mostMs
        if (fits) group?.add(segment) else groups.add(mutableListOf(segment))
    }
    return groups
}

private const val SMALL_GAP_MS = 5_000L

/** What the server is doing with a camera. */
data class ServerCamera(val id: String, val name: String, val state: String, val recording: Boolean, val detecting: Boolean)

data class ServerState(
    val name: String,
    val version: String,
    val cameras: List<ServerCamera>,
    val usedBytes: Long,
    val limitBytes: Long,
    /** What keeps it from saving, or null. */
    val problem: String?,
)

/** The phone was removed on the PC, or the PC was set up anew. */
class NotPaired : IOException("The PC does not know this phone anymore. Disconnect, then pair again.")

/** The answer comes from something other than the server that was paired with. */
class WrongServer : IOException("Something else answers at this address. If you reinstalled the server, pair again.")

/** Talks to the server on the PC. The calls block. */
class ServerClient(val link: ServerLink) {
    private val sockets = pinned(link.fingerprint) {}.socketFactory

    fun state(): ServerState {
        val json = JSONObject(text("GET", "/state"))
        val cameras = json.getJSONArray("cameras")
        return ServerState(
            json.getString("name"),
            json.getString("version"),
            List(cameras.length()) { index ->
                cameras.getJSONObject(index).let {
                    ServerCamera(
                        it.getString("id"),
                        it.getString("name"),
                        it.getString("state"),
                        it.getBoolean("recording"),
                        it.getBoolean("detecting"),
                    )
                }
            },
            json.getLong("usedBytes"),
            json.getLong("limitBytes"),
            json.optString("problem").ifEmpty { null },
        )
    }

    /** Hands over [camera] with its password, or its new settings. */
    fun put(camera: Camera) {
        text("PUT", "/cameras/${camera.id}", camera.toJson().toString())
    }

    /** Stops watching a camera. What was recorded stays. */
    fun removeCamera(id: String) {
        text("DELETE", "/cameras/$id")
    }

    /** Asks for news after event [after], for up to [waitSeconds]. Returns the last event's number as well. */
    fun news(after: Long, waitSeconds: Int, onOpened: (HttpsURLConnection) -> Unit = {}): Pair<Long, List<ServerEvent>> {
        val path = "/events?after=$after&wait=$waitSeconds"
        val connection = open("GET", path, readTimeoutMs = (waitSeconds + 15) * 1_000, onOpened = onOpened)
        val json = JSONObject(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        return json.getLong("last") to events(json.getJSONArray("events"))
    }

    fun event(id: Long): ServerEvent = ServerEvent.from(JSONObject(text("GET", "/events/$id")))

    /** What was detected between two times, newest first. */
    fun events(cameraId: String, from: Long, to: Long): List<ServerEvent> =
        events(JSONObject(text("GET", "/events?camera=$cameraId&from=$from&to=$to")).getJSONArray("events"))

    fun deleteEvent(id: Long) {
        text("DELETE", "/events/$id")
    }

    fun segments(cameraId: String, from: Long, to: Long): List<ServerSegment> {
        val array = JSONArray(text("GET", "/recordings/$cameraId?from=$from&to=$to"))
        return List(array.length()) { array.getJSONArray(it).let { pair -> ServerSegment(pair.getLong(0), pair.getLong(1)) } }
    }

    /** Where objects were, a line for each time. */
    fun marks(cameraId: String, from: Long, to: Long): String = text("GET", "/recordings/$cameraId/marks?from=$from&to=$to")

    /** Has a part of the recording made into one file, which can take minutes. Returns its number. */
    fun export(cameraId: String, from: Long, to: Long, convert: Boolean): String {
        val wanted = JSONObject().put("camera", cameraId).put("from", from).put("to", to).put("convert", convert)
        val connection = open("POST", "/exports", wanted.toString(), readTimeoutMs = EXPORT_TIMEOUT_MS)
        return JSONObject(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).getString("id")
    }

    fun photo(id: Long): ByteArray = open("GET", photoPath(id)).inputStream.use(InputStream::readBytes)

    /** The newest faces or plates. [text] is part of a plate. */
    fun sightings(kind: String, text: String = ""): List<ServerSighting> {
        val query = java.net.URLEncoder.encode(text, "UTF-8")
        val array = JSONObject(text("GET", "/sightings?kind=$kind&text=$query")).getJSONArray("sightings")
        return List(array.length()) { ServerSighting.from(array.getJSONObject(it)) }
    }

    fun sightingPhoto(id: Long): ByteArray = open("GET", "/sightings/$id/photo").inputStream.use(InputStream::readBytes)

    fun deleteSighting(id: Long) {
        text("DELETE", "/sightings/$id")
    }

    /** Leaves the server. */
    fun unpair() {
        text("DELETE", "/pair")
    }

    private fun events(array: JSONArray) = List(array.length()) { ServerEvent.from(array.getJSONObject(it)) }

    private fun text(method: String, path: String, body: String? = null): String =
        open(method, path, body).inputStream.use { it.readBytes().toString(Charsets.UTF_8) }

    /** Opens [path]. [range] is an HTTP range, such as `bytes=100-`. Close the connection's input when done. */
    fun open(
        method: String,
        path: String,
        body: String? = null,
        range: String? = null,
        readTimeoutMs: Int = READ_TIMEOUT_MS,
        onOpened: (HttpsURLConnection) -> Unit = {},
    ): HttpsURLConnection {
        val connection = connect(link.host, path, sockets)
        onOpened(connection)
        connection.requestMethod = method
        connection.readTimeout = readTimeoutMs
        connection.setRequestProperty("Authorization", "Bearer ${link.token}")
        if (range != null) connection.setRequestProperty("Range", range)
        val status = send(connection, body)
        if (status == 401) throw NotPaired()
        if (status !in 200..299) throw IOException(problem(connection, status))
        return connection
    }

    companion object {
        private const val READ_TIMEOUT_MS = 15_000
        private const val EXPORT_TIMEOUT_MS = 30 * 60_000

        fun exportPath(id: String) = "/exports/$id"

        fun photoPath(id: Long) = "/events/$id/photo"

        fun clipPath(id: Long) = "/events/$id/clip"

        fun segmentPath(cameraId: String, segment: ServerSegment) = "/recordings/$cameraId/${segment.start}"

        /** Pairs with the server at [host], which shows [code]. [phone] is what the server calls this phone. */
        fun pair(host: String, code: String, phone: String): ServerLink {
            var seen = ""
            val trust = pinned(null) { seen = it }
            // Only shows the certificate. Nothing is sent that the wrong server could use.
            val hello = connect(host, "/hello", trust.socketFactory)
            if (send(hello, null) != 200) throw IOException("There is no IP Camera Server at this address.")
            val name = runCatching { JSONObject(hello.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }).getString("name") }
                .getOrNull() ?: throw IOException("There is no IP Camera Server at this address.")
            val fingerprint = seen
            val connection = connect(host, "/pair", pinned(fingerprint) {}.socketFactory)
            connection.requestMethod = "POST"
            val request = JSONObject().put("phone", phone).put("proof", Pairing.proof(code, Pairing.PHONE, fingerprint, phone))
            val status = send(connection, request.toString())
            if (status != 200) throw IOException(problem(connection, status))
            val answer = JSONObject(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
            val token = answer.getString("token")
            if (!Pairing.same(answer.getString("proof"), Pairing.proof(code, Pairing.SERVER, fingerprint, token))) {
                throw IOException("The server could not prove that it knows the code. Do not trust it.")
            }
            return ServerLink(host, fingerprint, token, name)
        }

        private fun connect(host: String, path: String, sockets: javax.net.ssl.SSLSocketFactory): HttpsURLConnection {
            val address = if (':' in host && !host.startsWith("[")) "[$host]" else host
            val connection = URI("https://$address:${ServerLink.PORT}$path").toURL().openConnection() as HttpsURLConnection
            connection.sslSocketFactory = sockets
            // The certificate itself is known, whatever name it has.
            connection.setHostnameVerifier { _, _ -> true }
            connection.connectTimeout = 5_000
            connection.readTimeout = READ_TIMEOUT_MS
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            return connection
        }

        private fun send(connection: HttpsURLConnection, body: String?): Int {
            try {
                if (body != null) {
                    connection.doOutput = true
                    connection.setRequestProperty("Content-Type", "application/json")
                    connection.outputStream.use { it.write(body.toByteArray()) }
                }
                return connection.responseCode
            } catch (e: SSLException) {
                var cause: Throwable? = e
                while (cause != null) {
                    if (cause is OtherCertificate) throw WrongServer()
                    cause = cause.cause
                }
                throw e
            }
        }

        private fun problem(connection: HttpsURLConnection, status: Int): String {
            val text = runCatching { connection.errorStream?.use { it.readBytes().toString(Charsets.UTF_8) } }.getOrNull()
            return runCatching { JSONObject(text.orEmpty()).getString("error") }.getOrNull() ?: "The PC answered HTTP $status."
        }

        private class OtherCertificate : CertificateException("Another certificate")

        /** Accepts the certificate with [fingerprint] and no other, or any if that is null. */
        private fun pinned(fingerprint: String?, onSeen: (String) -> Unit): SSLContext {
            val trust = object : X509TrustManager {
                override fun checkClientTrusted(chain: Array<X509Certificate>, authType: String) = throw OtherCertificate()

                override fun checkServerTrusted(chain: Array<X509Certificate>, authType: String) {
                    val seen = Pairing.hash(chain[0].encoded)
                    if (fingerprint != null && !Pairing.same(seen, fingerprint)) throw OtherCertificate()
                    onSeen(seen)
                }

                override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            }
            return SSLContext.getInstance("TLS").apply { init(null, arrayOf(trust), SecureRandom()) }
        }
    }
}
