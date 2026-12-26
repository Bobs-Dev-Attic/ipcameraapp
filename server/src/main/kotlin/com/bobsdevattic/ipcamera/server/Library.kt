package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.ServerEvent
import com.bobsdevattic.ipcamera.ServerSegment
import org.json.JSONObject
import java.io.DataInputStream
import java.io.EOFException
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.TreeMap
import java.util.concurrent.ConcurrentHashMap

/**
 * What was recorded: files of about a minute for each camera, and for each detection a photo and a clip. File names
 * have the time in UTC, so that nothing is overwritten when the clocks go back.
 */
class Library(private val root: File) {
    private class Segment(val file: File, val start: Long, val end: Long, val size: Long)

    private val segments = ConcurrentHashMap<String, TreeMap<Long, Segment>>()
    private val events = TreeMap<Long, ServerEvent>()
    val sightings = Sightings(File(root, "sightings"))
    private val eventSizes = HashMap<Long, Long>()
    private val eventList = File(root, "events.jsonl")
    private val lock = Object()
    private var last = 0L

    init {
        makeFolder(root)
        makeFolder(File(root, RECORDINGS))
        makeFolder(File(root, EVENTS))
        File(root, RECORDINGS).listFiles().orEmpty().filter { it.isDirectory }.forEach(::loadSegments)
        loadEvents()
    }

    private fun makeFolder(folder: File) {
        if (!folder.isDirectory && !folder.mkdirs()) throw IOException("The folder ${folder.path} could not be made.")
        // A folder can exist and still belong to someone else.
        val test = File(folder, ".test")
        try {
            test.writeText("")
        } catch (_: IOException) {
            throw IOException("The server may not write to ${folder.path}.")
        }
        test.delete()
    }

    /** Where the camera's recordings go. */
    fun folder(cameraId: String): File = File(File(root, RECORDINGS), cameraId).also { it.mkdirs() }

    private fun loadSegments(folder: File) {
        val files = folder.listFiles().orEmpty().filter { it.extension == "mp4" }.sortedBy { it.name }
        files.forEachIndexed { index, file ->
            // Only the last one can have been cut off, when the PC lost power.
            if (index == files.lastIndex && !isWhole(file)) file.delete() else add(folder.name, file)
        }
    }

    /** Takes in a finished recording. */
    fun add(cameraId: String, file: File) {
        val start = startOf(file) ?: return
        val size = file.length()
        if (size == 0L) {
            file.delete()
            return
        }
        // Nothing else writes to it, so the last change is when it ended.
        val end = file.lastModified().coerceIn(start + 1, start + LONGEST_MS)
        val list = segments.computeIfAbsent(cameraId) { TreeMap() }
        synchronized(list) { list[start] = Segment(file, start, end, size) }
    }

    fun segments(cameraId: String, from: Long, to: Long): List<ServerSegment> =
        overlapping(cameraId, from, to).map { ServerSegment(it.start, it.end) }

    /** The files that cover a time span, in order. */
    fun files(cameraId: String, from: Long, to: Long): List<Pair<File, ServerSegment>> =
        overlapping(cameraId, from, to).map { it.file to ServerSegment(it.start, it.end) }

    fun file(cameraId: String, start: Long): File? =
        segments[cameraId]?.let { list -> synchronized(list) { list[start]?.file } }

    private fun overlapping(cameraId: String, from: Long, to: Long): List<Segment> {
        val list = segments[cameraId] ?: return emptyList()
        return synchronized(list) { list.subMap(from - LONGEST_MS, to).values.filter { it.end > from } }
    }

    private fun loadEvents() {
        if (!eventList.exists()) return
        for (line in eventList.readLines()) {
            // The last line may be cut off after a power failure.
            val event = runCatching { ServerEvent.from(JSONObject(line)) }.getOrNull() ?: continue
            last = maxOf(last, event.id)
            if (photo(event.id).exists() || clip(event.id).exists()) events[event.id] = event.copy(clip = clip(event.id).exists())
        }
        events.keys.forEach { eventSizes[it] = photo(it).length() + clip(it).length() }
        eventList.replaceWith(events.values.joinToString("") { "${it.toJson()}\n" })
    }

    fun photo(id: Long) = File(File(root, EVENTS), "$id.jpg")

    fun clip(id: Long) = File(File(root, EVENTS), "$id.mp4")

    val lastEvent: Long get() = synchronized(lock) { last }

    /** Keeps a detection with its [photo], and wakes up whoever waits for news. [make] gets its number. */
    fun addEvent(photo: ByteArray, make: (id: Long) -> ServerEvent): ServerEvent = synchronized(lock) {
        // Never lower than before, even if all events were deleted, because phones ask for higher ones.
        val event = make(maxOf(last + 1, System.currentTimeMillis()))
        photo(event.id).writeBytes(photo)
        eventList.appendText("${event.toJson()}\n")
        last = event.id
        events[event.id] = event
        eventSizes[event.id] = photo.size.toLong()
        lock.notifyAll()
        event
    }

    /** The event's clip is ready. */
    fun clipReady(id: Long) = synchronized(lock) {
        val event = events[id] ?: return@synchronized
        events[id] = event.copy(clip = true)
        eventSizes[id] = photo(id).length() + clip(id).length()
    }

    /** Changes what is known of an event, unless it was deleted. */
    fun changeEvent(id: Long, change: (ServerEvent) -> ServerEvent) = synchronized(lock) {
        val event = change(events[id] ?: return@synchronized)
        events[id] = event
        // When the list is read, the last line for an event counts.
        eventList.appendText("${event.toJson()}\n")
    }

    fun event(id: Long): ServerEvent? = synchronized(lock) { events[id] }

    /** Newest first. */
    fun events(cameraId: String?, from: Long, to: Long): List<ServerEvent> = synchronized(lock) {
        events.values.filter { (cameraId == null || it.cameraId == cameraId) && it.time in from until to }.reversed()
    }

    fun deleteEvent(id: Long) {
        synchronized(lock) {
            events.remove(id)
            eventSizes.remove(id)
        }
        photo(id).delete()
        clip(id).delete()
    }

    /** Events after [after], as soon as there are any, or nothing after [waitMs]. */
    fun news(after: Long, waitMs: Long): List<ServerEvent> = synchronized(lock) {
        val end = System.nanoTime() + waitMs * 1_000_000
        while (last <= after) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            lock.wait(left)
        }
        events.tailMap(after, false).values.toList().takeLast(MOST_NEWS)
    }

    val usedBytes: Long
        get() = segments.values.sumOf { list -> synchronized(list) { list.values.sumOf { it.size } } } +
            synchronized(lock) { eventSizes.values.sum() } + sightings.usedBytes

    /**
     * Deletes what is oldest until at most [limit] bytes are used and [minFree] are free on the disk. Recordings go
     * first, as detections are worth more, unless those take up more than half. Recordings that end before [stale] go in any case.
     */
    fun prune(limit: Long, minFree: Long, stale: Long = 0) {
        while (true) {
            val (camera, oldest) = oldest() ?: break
            if (oldest.end >= stale) break
            delete(camera, oldest)
        }
        while (usedBytes > limit || root.usableSpace < minFree) {
            val eventBytes = synchronized(lock) { eventSizes.values.sum() }
            val segment = oldest()
            val event = synchronized(lock) { events.keys.firstOrNull() }
            when {
                event != null && (segment == null || eventBytes > limit / 2) -> deleteEvent(event)
                segment != null -> delete(segment.first, segment.second)
                else -> if (!sightings.deleteOldest()) return
            }
        }
    }

    private fun oldest(): Pair<String, Segment>? =
        segments.mapNotNull { (camera, list) -> synchronized(list) { list.firstEntry()?.value }?.let { camera to it } }
            .minByOrNull { it.second.start }

    private fun delete(cameraId: String, segment: Segment) {
        val list = segments[cameraId] ?: return
        // On Windows this fails while someone plays the file. It goes the next time the server starts.
        segment.file.delete()
        synchronized(list) { list.remove(segment.start) }
    }

    companion object {
        private const val RECORDINGS = "recordings"
        private const val EVENTS = "events"

        /** A recording's length depends on the camera's key frames, but is never near this. */
        private const val LONGEST_MS = 5 * 60_000L
        private const val MOST_NEWS = 20
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        private fun startOf(file: File): Long? = runCatching {
            LocalDateTime.parse(file.nameWithoutExtension, STAMP).toInstant(ZoneOffset.UTC).toEpochMilli()
        }.getOrNull()

        fun nameFor(start: Instant): String = LocalDateTime.ofInstant(start, ZoneOffset.UTC).format(STAMP) + ".mp4"

        /** Whether an MP4 file has its index, which is written last. */
        fun isWhole(file: File): Boolean = try {
            DataInputStream(file.inputStream().buffered()).use { input ->
                while (true) {
                    var size = input.readInt().toLong() and 0xFFFFFFFFL
                    val kind = ByteArray(4).also(input::readFully).toString(Charsets.ISO_8859_1)
                    if (kind == "moov") return true
                    var header = 8L
                    if (size == 1L) {
                        size = input.readLong()
                        header = 16L
                    }
                    if (size < header) return false
                    input.skipNBytes(size - header)
                }
                @Suppress("UNREACHABLE_CODE")
                false
            }
        } catch (_: EOFException) {
            false
        }
    }
}
