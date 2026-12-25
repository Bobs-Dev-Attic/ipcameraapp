package com.bobsdevattic.ipcamera

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * A stretch of video on the camera's memory card, in the camera's own clock.
 * [urls] are ways to play it, best first. They can hold the login: never log or display them.
 */
data class Recording(val start: LocalDateTime, val end: LocalDateTime, val urls: List<String>)

class LoginRejected : IOException("The camera rejected the username or password. Correct them before trying again.")

/** The camera has no usable way to ask what is on its card. */
class NoListing(message: String) : IOException(message)

/** Lists what is on one camera's memory card. The calls block, so make them off the main thread. */
interface RecordingSource : Closeable {
    fun list(day: LocalDate): List<Recording>
}

fun recordingSource(camera: Camera): RecordingSource = when (camera.brand) {
    CameraBrand.LOREX -> DahuaRecordings(camera)
    CameraBrand.REOLINK -> ReolinkRecordings(camera)
}

private class HttpReply(val status: Int, val body: String)

private fun Camera.webAddress() = "http://$urlHost:$webPort"

private fun request(url: String, authorization: String? = null, body: String? = null): Pair<HttpReply, String?> {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5_000
        connection.readTimeout = 20_000
        connection.instanceFollowRedirects = false
        if (authorization != null) connection.setRequestProperty("Authorization", authorization)
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", "application/json")
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        val challenges = connection.headerFields.entries
            .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
            .flatMap { it.value }
        return HttpReply(status, text) to strongest(challenges)
    } finally {
        connection.disconnect()
    }
}

/** Lorex and Dahua: searched with their CGI interface, played over RTSP by time. */
class DahuaRecordings(private val camera: Camera) : RecordingSource {
    override fun list(day: LocalDate): List<Recording> {
        val created = try {
            get("action=factory.create")
        } catch (e: LoginRejected) {
            throw e
        } catch (_: IOException) {
            null
        }
        val finder = created?.takeIf { it.status == 200 }?.let { value(it.body, "result") }
            ?: throw NoListing("This camera does not list its recordings, so pick an hour to play.")
        try {
            // Firmware versions disagree on whether the first channel is 1 or 0.
            for (channel in listOf(camera.channel, camera.channel - 1)) {
                val search = get(
                    "action=findFile&object=$finder&condition.Channel=$channel" +
                        "&condition.StartTime=$day%2000:00:00&condition.EndTime=$day%2023:59:59" +
                        "&condition.Types[0]=dav&condition.Types[1]=mp4",
                )
                if (search.status != 200) continue
                val found = LinkedHashMap<LocalDateTime, Recording>()
                for (page in 0 until MAX_PAGES) {
                    val files = parseDahuaFiles(get("action=findNextFile&object=$finder&count=$PAGE").body)
                    files.forEach { (start, end) ->
                        // The same time can be listed once for each stream.
                        found.getOrPut(start) { Recording(start, end, listOf(camera.playbackUrl(start, end))) }
                    }
                    if (files.size < PAGE) break
                }
                if (found.isNotEmpty()) return found.values.sortedByDescending { it.start }
            }
            return emptyList()
        } finally {
            // The camera only keeps a few searches open at once.
            for (action in listOf("factory.close", "factory.destroy")) {
                runCatching { get("action=$action&object=$finder") }
            }
        }
    }

    private fun get(query: String): HttpReply {
        val path = "/cgi-bin/mediaFileFind.cgi?$query"
        val (first, challenge) = request(camera.webAddress() + path)
        if (first.status != 401 || challenge == null) return first
        val login = loginHeader(challenge, "GET", path, camera.username, camera.password)
        val reply = request(camera.webAddress() + path, login).first
        if (reply.status == 401) throw LoginRejected()
        return reply
    }

    override fun close() = Unit

    private companion object {
        const val PAGE = 100
        const val MAX_PAGES = 20
    }
}

private fun value(body: String, name: String): String? =
    body.lineSequence().map { it.trim() }.find { it.startsWith("$name=") }?.substringAfter('=')

private val DAHUA_TIME = DateTimeFormatter.ofPattern("u-M-d H:m:s")

/** Reads the start and end of each `items[n]` in a findNextFile answer. */
fun parseDahuaFiles(body: String): List<Pair<LocalDateTime, LocalDateTime>> {
    val fields = body.lineSequence().map { it.trim() }.filter { '=' in it }
        .associate { it.substringBefore('=') to it.substringAfter('=') }
    fun time(key: String) = fields[key]?.let { runCatching { LocalDateTime.parse(it, DAHUA_TIME) }.getOrNull() }
    return generateSequence(0) { it + 1 }
        .takeWhile { "items[$it].StartTime" in fields }
        .mapNotNull {
            val start = time("items[$it].StartTime")
            val end = time("items[$it].EndTime")
            if (start != null && end != null && end > start) start to end else null
        }
        .toList()
}

/** Hour-long pieces of [day], latest first, for cameras that cannot list what they have. */
fun hourSlots(camera: Camera, day: LocalDate, now: LocalDateTime): List<Recording> =
    (23 downTo 0).map { day.atTime(it, 0) }.filter { it < now }.map {
        val end = it.plusHours(1)
        Recording(it, end, listOf(camera.playbackUrl(it, end)))
    }

/** Reolink: searched and played over its HTTP interface, which hands out a temporary token. */
class ReolinkRecordings(private val camera: Camera) : RecordingSource {
    private var token: String? = null
    private val api get() = camera.webAddress() + "/cgi-bin/api.cgi"

    @Synchronized
    override fun list(day: LocalDate): List<Recording> {
        // Some cameras only keep the lighter stream.
        for (type in listOf("main", "sub")) {
            val files = search(day, type)
            // Some cameras list a recording more than once.
            if (files.isNotEmpty()) return files.distinctBy { it.start to it.end }.sortedByDescending { it.start }
        }
        return emptyList()
    }

    private fun search(day: LocalDate, type: String, retry: Boolean = true): List<Recording> {
        fun time(hour: Int, minute: Int) = JSONObject()
            .put("year", day.year).put("mon", day.monthValue).put("day", day.dayOfMonth)
            .put("hour", hour).put("min", minute).put("sec", minute)
        val param = JSONObject()
            .put("channel", camera.channel - 1).put("onlyStatus", 0).put("streamType", type)
            .put("StartTime", time(0, 0)).put("EndTime", time(23, 59))
        val key = token ?: login().also { token = it }
        val reply = call("Search", key, JSONObject().put("Search", param))
        if (reply.optInt("code", -1) != 0) {
            val reason = reply.optJSONObject("error")
            // The token has run out: get another, once.
            if (reason?.optInt("rspCode") == -6 && retry) {
                token = null
                return search(day, type, retry = false)
            }
            throw IOException("The camera could not search its card (${reason?.optString("detail") ?: "no reason given"}).")
        }
        val files = reply.optJSONObject("value")?.optJSONObject("SearchResult")?.optJSONArray("File") ?: return emptyList()
        return (0 until files.length()).map(files::getJSONObject).mapNotNull { file ->
            val name = file.optString("name")
            val start = file.optJSONObject("StartTime")?.let(::reolinkTime)
            val end = file.optJSONObject("EndTime")?.let(::reolinkTime)
            if (name.isEmpty() || start == null || end == null) return@mapNotNull null
            val source = URLEncoder.encode(name, "UTF-8").replace("+", "%20").replace("%2F", "/")
            val stamp = start.format(DateTimeFormatter.ofPattern("yyyyMMddHHmmss"))
            Recording(
                start,
                end,
                // Models differ in which of the two they support.
                listOf("Playback", "Download").map {
                    "$api?cmd=$it&source=$source&output=playback_$stamp.mp4&start=$stamp&token=$key"
                },
            )
        }
    }

    private fun login(): String {
        val user = JSONObject().put("userName", camera.username).put("password", camera.password)
        val reply = call("Login", null, JSONObject().put("User", user))
        if (reply.optInt("code", -1) != 0) {
            val reason = reply.optJSONObject("error")
            if (reason?.optInt("rspCode") == -7) throw LoginRejected()
            throw IOException("The camera refused to log in (${reason?.optString("detail") ?: "no reason given"}).")
        }
        return reply.getJSONObject("value").getJSONObject("Token").getString("name")
    }

    private fun call(command: String, key: String?, param: JSONObject): JSONObject {
        val body = JSONArray().put(JSONObject().put("cmd", command).put("action", 0).put("param", param))
        val url = "$api?cmd=$command" + if (key == null) "" else "&token=$key"
        val reply = try {
            request(url, body = body.toString()).first
        } catch (_: IOException) {
            throw NoListing(
                "The camera did not answer on web port ${camera.webPort}. Turn HTTP on in its network settings " +
                    "(advanced, port settings), then refresh.",
            )
        }
        return runCatching { JSONArray(reply.body).getJSONObject(0) }.getOrNull()
            ?: throw IOException("The camera gave an unexpected answer (HTTP ${reply.status}).")
    }

    /** Logs out, because the camera only allows a few logins at once. */
    @Synchronized
    override fun close() {
        val key = token ?: return
        token = null
        runCatching { call("Logout", key, JSONObject()) }
    }
}

private fun reolinkTime(json: JSONObject): LocalDateTime? = runCatching {
    LocalDateTime.of(
        json.getInt("year"), json.getInt("mon"), json.getInt("day"),
        json.getInt("hour"), json.getInt("min"), json.getInt("sec"),
    )
}.getOrNull()
