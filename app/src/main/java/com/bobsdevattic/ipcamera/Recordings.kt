package com.bobsdevattic.ipcamera

import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.URLEncoder
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/**
 * A stretch of video on the camera's memory card, in the camera's own clock.
 * [urls] are ways to play it, best first. They can hold the login: never log or display them.
 */
data class Recording(val start: LocalDateTime, val end: LocalDateTime, val urls: List<String>)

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
        val finder = created?.takeIf { it.status == 200 }?.let { dahuaValues(it.body)["result"] }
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

    private fun get(query: String) = camera.dahuaGet("/cgi-bin/mediaFileFind.cgi?$query")

    override fun close() = Unit

    private companion object {
        const val PAGE = 100
        const val MAX_PAGES = 20
    }
}

private val DAHUA_TIME = DateTimeFormatter.ofPattern("u-M-d H:m:s")

/** Reads the start and end of each `items[n]` in a findNextFile answer. */
fun parseDahuaFiles(body: String): List<Pair<LocalDateTime, LocalDateTime>> {
    val fields = dahuaValues(body)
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

/** Reolink: searched and played over its HTTP interface. */
class ReolinkRecordings(private val camera: Camera) : RecordingSource {
    private val api = ReolinkApi(camera)

    override fun list(day: LocalDate): List<Recording> {
        // Some cameras only keep the lighter stream.
        for (type in listOf("main", "sub")) {
            val files = search(day, type)
            // Some cameras list a recording more than once.
            if (files.isNotEmpty()) return files.distinctBy { it.start to it.end }.sortedByDescending { it.start }
        }
        return emptyList()
    }

    private fun search(day: LocalDate, type: String): List<Recording> {
        fun time(hour: Int, minute: Int) = JSONObject()
            .put("year", day.year).put("mon", day.monthValue).put("day", day.dayOfMonth)
            .put("hour", hour).put("min", minute).put("sec", minute)
        val param = JSONObject()
            .put("channel", camera.channel - 1).put("onlyStatus", 0).put("streamType", type)
            .put("StartTime", time(0, 0)).put("EndTime", time(23, 59))
        val value = try {
            api.send("Search", JSONObject().put("Search", param))
        } catch (e: ReolinkRefused) {
            throw IOException("The camera could not search its card (${e.reason}).")
        }
        val files = value.optJSONObject("SearchResult")?.optJSONArray("File") ?: return emptyList()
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
                    "${api.address}?cmd=$it&source=$source&output=playback_$stamp.mp4&start=$stamp&token=${api.key}"
                },
            )
        }
    }

    override fun close() = api.close()
}

private fun reolinkTime(json: JSONObject): LocalDateTime? = runCatching {
    LocalDateTime.of(
        json.getInt("year"), json.getInt("mon"), json.getInt("day"),
        json.getInt("hour"), json.getInt("min"), json.getInt("sec"),
    )
}.getOrNull()
