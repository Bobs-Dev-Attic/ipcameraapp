package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.ServerEvent
import com.bobsdevattic.ipcamera.ServerSegment
import com.bobsdevattic.ipcamera.ServerSighting
import java.io.File
import java.io.IOException

/** Counts the events of all folders, and wakes up whoever waits for the next one. */
class Bell {
    private val lock = Object()

    /** The highest number so far. Never lower than before, because phones ask for higher ones. */
    var last = 0L
        private set

    fun next(): Long = synchronized(lock) {
        last = maxOf(last + 1, System.currentTimeMillis())
        last
    }

    fun known(id: Long) = synchronized(lock) { last = maxOf(last, id) }

    fun ring() = synchronized(lock) { lock.notifyAll() }

    /** Returns when there is an event after [after], or after [waitMs]. */
    fun await(after: Long, waitMs: Long) = synchronized(lock) {
        val end = System.nanoTime() + waitMs * 1_000_000
        while (last <= after) {
            val left = (end - System.nanoTime()) / 1_000_000
            if (left <= 0) break
            lock.wait(left)
        }
    }
}

/**
 * The main folder for recordings and the spare one, which is used while the main one is gone or full. What is in either
 * can be seen as one.
 */
class Shelves(
    private val settings: () -> StorageSettings,
    private val minFree: Long,
    private val onRecording: (cameraId: String, file: File, start: Long) -> Unit = { _, _, _ -> },
) {
    private inner class Place(val folder: String) {
        @Volatile var library: Library? = null
        @Volatile var problem: String? = null
        @Volatile var full = false
        private var failures = 0

        fun check() {
            val known = library
            try {
                if (known == null) library = Library(File(folder), bell).also { it.onRecording = onRecording } else known.check()
                problem = null
                failures = 0
            } catch (e: Exception) {
                // A disk that is busy for a moment is not gone.
                if (known != null && ++failures < 2) return
                library = null
                problem = e.message ?: "The folder $folder cannot be used."
            }
            if (full && File(folder).usableSpace > minFree + minFree / 4) full = false
        }

        val good get() = library != null && !full
    }

    private val bell = Bell()
    private val main = Place(settings().folder)
    private val spare = settings().spare.takeIf { it.isNotEmpty() }?.let { Place(it) }

    /** Where new recordings go. Null if no folder can be used. */
    @Volatile
    var active: Library? = null
        private set

    /** What the user should know about the folders. */
    @Volatile
    var problem: String? = null
        private set

    private val all: List<Library> get() = listOfNotNull(main.library, spare?.library)

    /** Looks whether the folders can be used. Returns whether new recordings now go somewhere else. */
    @Synchronized
    fun check(): Boolean {
        main.check()
        spare?.check()
        val before = active
        active = when {
            main.good -> main.library
            spare?.good == true -> spare.library
            else -> main.library ?: spare?.library
        }
        val trouble = main.problem ?: "The disk of ${main.folder} is full.".takeIf { main.full }
        problem = when {
            active == null -> "Nothing is recorded: ${main.problem}"
            trouble != null && active !== main.library -> "Recording to the spare folder. $trouble"
            trouble != null -> trouble
            spare?.problem != null -> "The spare folder cannot be used. ${spare.problem}"
            else -> null
        }
        return active !== before
    }

    /** Deletes what is too old or too much. */
    fun prune(now: Long, keepFor: Long) {
        val rules = settings()
        for ((place, limitGb) in listOfNotNull(main to rules.limitGb, spare?.let { it to rules.spareLimitGb })) {
            val library = place.library ?: continue
            val stale = maxOf(
                if (rules.always) 0 else now - keepFor,
                if (rules.recordingDays > 0) now - rules.recordingDays * DAY_MS else 0,
            )
            if (rules.eventDays > 0) library.deleteEventsBefore(now - rules.eventDays * DAY_MS)
            val other = if (place === main) spare else main
            // With another folder to go to, a disk full of other things is no reason to delete everything.
            val enough = library.prune(limitGb * Engine.GIGABYTE, minFree, stale, mayGiveUp = other?.good == true)
            if (!enough) place.full = true
        }
    }

    fun deleteSightingsBefore(time: Long) = all.forEach { it.sightings.deleteBefore(time) }

    val usedBytes: Long get() = all.sumOf { it.usedBytes }

    /** The folder that has this event. */
    fun holding(eventId: Long): Library? = all.find { it.event(eventId) != null }

    fun event(id: Long): ServerEvent? = all.firstNotNullOfOrNull { it.event(id) }

    fun events(cameraId: String?, from: Long, to: Long): List<ServerEvent> =
        all.flatMap { it.events(cameraId, from, to) }.sortedByDescending { it.id }

    val lastEvent: Long get() = bell.last

    /** Events after [after], as soon as there are any, or nothing after [waitMs]. */
    fun news(after: Long, waitMs: Long): List<ServerEvent> {
        bell.await(after, waitMs)
        return all.flatMap { it.eventsAfter(after) }.sortedBy { it.id }.takeLast(MOST_NEWS)
    }

    fun segments(cameraId: String, from: Long, to: Long): List<ServerSegment> =
        all.flatMap { it.segments(cameraId, from, to) }.sortedBy { it.start }

    fun files(cameraId: String, from: Long, to: Long): List<Pair<File, ServerSegment>> =
        all.flatMap { it.files(cameraId, from, to) }.sortedBy { it.second.start }

    fun file(cameraId: String, start: Long): File? = all.firstNotNullOfOrNull { it.file(cameraId, start) }

    fun marks(cameraId: String, from: Long, to: Long): String = all.joinToString("") { it.marks.read(cameraId, from, to) }

    fun pruneMarks(now: Long) = all.forEach { it.pruneMarks(now) }

    fun flag(flagged: Boolean, which: (ServerSighting) -> Boolean) = all.forEach { it.sightings.flag(flagged, which) }

    fun sighting(id: Long): ServerSighting? = all.firstNotNullOfOrNull { it.sightings.find(id) }

    fun sightings(kind: String?, text: String, most: Int, flagged: Boolean = false): List<ServerSighting> =
        all.flatMap { it.sightings.find(kind, text, most, flagged) }.sortedByDescending { it.id }.take(most)

    fun sightingPhoto(id: Long): File? = all.map { it.sightings.photo(id) }.find { it.isFile }

    fun deleteSighting(id: Long) = all.forEach { it.sightings.delete(id) }

    fun deleteSightings(kind: String) = all.forEach { it.sightings.deleteAll(kind) }

    companion object {
        const val DAY_MS = 86_400_000L
        private const val MOST_NEWS = 20

        /** Fails with words for the user if the server cannot save files there. */
        fun tryFolder(folder: File) {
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
    }
}
