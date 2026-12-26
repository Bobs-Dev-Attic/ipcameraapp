package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Detected
import com.bobsdevattic.ipcamera.overlap
import java.io.File
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.format.DateTimeFormatter
import java.util.concurrent.atomic.AtomicLong

/**
 * Where each object was at which time, to mark it when a recording is played. There is a file for each camera and hour,
 * with a line for each sighting: time, number of the object, name, and left, top, right and bottom in thousandths of the
 * picture as the app shows it. A line without the last five means that the object was gone.
 */
class Marks(private val root: File) {
    @Synchronized
    fun add(cameraId: String, time: Long, lines: String) {
        val file = File(File(root, cameraId).also { it.mkdirs() }, nameFor(time))
        file.appendText(lines)
    }

    @Synchronized
    fun read(cameraId: String, from: Long, to: Long): String {
        // Lines are written a little late, so the last ones of an hour may be in the next file.
        val files = File(root, cameraId).list().orEmpty().filter { it in nameFor(from)..nameFor(to + LATE_MS) }.sorted()
        return files.asSequence().flatMap { File(File(root, cameraId), it).readLines() }
            .filter { line -> line.substringBefore(',').toLongOrNull()?.let { it in from..to } == true }
            .joinToString("") { "$it\n" }
    }

    /** Whole hours that ended before [time]. */
    @Synchronized
    fun deleteBefore(cameraId: String, time: Long) {
        val folder = File(root, cameraId)
        folder.list().orEmpty().filter { it < nameFor(time) }.forEach { File(folder, it).delete() }
    }

    fun cameras(): List<String> = root.list().orEmpty().toList()

    private companion object {
        const val LATE_MS = 60_000L
        val STAMP: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyyMMdd-HH")

        fun nameFor(time: Long): String = LocalDateTime.ofInstant(Instant.ofEpochMilli(time), ZoneOffset.UTC).format(STAMP) + ".csv"
    }
}

/** Notes where the objects of one camera are, but not again and again while they stay. Not thread safe. */
class MarkWriter(private val marks: Marks, private val cameraId: String) {
    private class Last(val id: Long, var box: Detected, var writtenAt: Long, var seenAt: Long)

    private val known = HashMap<Track, Last>()
    private val lines = StringBuilder()
    private var savedAt = 0L

    /** [time] is that of the clock, as the recordings have it. */
    fun see(tracks: Collection<Track>, time: Long) {
        for (track in tracks) {
            val last = known[track]
            if (last != null) {
                last.seenAt = time
                if (time - last.writtenAt < STILL_MS && overlap(last.box, track.box) > SAME_PLACE) continue
            }
            val note = last ?: Last(NEXT.getAndIncrement(), track.box, time, time).also { known[track] = it }
            note.box = track.box
            note.writtenAt = time
            val edges = track.box.run { listOf(left, top, right, bottom) }.joinToString(",") { "${Math.round(it * 1_000)}" }
            lines.append("$time,${note.id},${track.name},$edges\n")
        }
        if (time - savedAt >= SAVE_MS) save(time)
    }

    fun ended(track: Track) {
        val last = known.remove(track) ?: return
        lines.append("${last.seenAt},${last.id}\n")
    }

    fun save(time: Long) {
        savedAt = time
        if (lines.isEmpty()) return
        marks.add(cameraId, time, lines.toString())
        lines.clear()
    }

    private companion object {
        const val STILL_MS = 5_000L
        const val SAVE_MS = 3_000L
        const val SAME_PLACE = 0.9f

        /** Goes on after a restart without using a number twice. */
        val NEXT = AtomicLong(System.currentTimeMillis() / 1_000)
    }
}
