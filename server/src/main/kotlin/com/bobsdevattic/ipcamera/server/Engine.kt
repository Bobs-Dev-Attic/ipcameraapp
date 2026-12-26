package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.ServerCamera
import com.bobsdevattic.ipcamera.ServerEvent
import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** Runs a [CameraWorker] for each camera, makes clips of what they detect and keeps the disk from filling up. */
class Engine(private val config: Config, private val ffmpeg: Ffmpeg, private val eyes: Eyes, private val ears: Ears) : AutoCloseable {
    private class Pending(val event: ServerEvent, val from: Long, val to: Long)

    private val workers = LinkedHashMap<String, CameraWorker>()
    private val pending = mutableListOf<Pending>()

    private val pace = Pace()
    private val housekeeping = Executors.newSingleThreadScheduledExecutor()

    /** Null if the folder cannot be used. */
    @Volatile
    var library: Library? = null
        private set

    /** What keeps the server from saving. */
    @Volatile
    var problem: String? = null
        private set

    fun start() {
        ffmpeg.endLeftovers()
        openLibrary()
        sync()
        housekeeping.scheduleWithFixedDelay({ quietly("clips") { makeClips() } }, 5, 5, TimeUnit.SECONDS)
        housekeeping.scheduleWithFixedDelay({ quietly("cleaning up") { prune() } }, 10, 30, TimeUnit.SECONDS)
    }

    private fun quietly(what: String, task: () -> Unit) = try {
        task()
    } catch (e: Exception) {
        log("$what failed", e)
    }

    private fun openLibrary() {
        library = null
        problem = null
        try {
            library = Library(File(config.storage.folder))
        } catch (e: Exception) {
            problem = e.message ?: "The folder cannot be used."
            log("storage failed", e)
        }
    }

    /** Makes the workers match the settings. */
    @Synchronized
    fun sync() {
        val shelf = library
        val wanted = if (shelf == null) emptyMap() else config.cameras.associateBy { it.id }
        val stopped = workers.filter { (id, worker) -> wanted[id] != worker.camera }
        workers.keys.removeAll(stopped.keys)
        stopped.values.toList().parallelStream().forEach { it.close() }
        if (shelf == null) return
        for ((id, camera) in wanted) {
            if (id !in workers) workers[id] = CameraWorker(camera, ffmpeg, eyes, ears, shelf, ::onDetected)
        }
    }

    fun changeStorage(new: StorageSettings) {
        // Tried first, so that a mistyped folder does not end the recording.
        if (new.folder != config.storage.folder) Library(File(new.folder))
        val moved = new.folder != config.storage.folder || library == null
        config.changeStorage(new)
        if (!moved) return
        synchronized(this) {
            workers.values.toList().parallelStream().forEach { it.close() }
            workers.clear()
            synchronized(pending) { pending.clear() }
            openLibrary()
        }
        sync()
    }

    @Synchronized
    fun states(): List<ServerCamera> = config.cameras.map { camera ->
        workers[camera.id]?.state ?: ServerCamera(camera.id, camera.name, "not recording", recording = false, detecting = false)
    }

    private fun onDetected(camera: Camera, names: List<String>, message: String, picture: Picture) {
        val shelf = library ?: return
        val now = System.currentTimeMillis()
        val event = synchronized(pending) {
            val alert = pace.take(camera, names == listOf(MotionSettings.LABEL), now) ?: return
            shelf.addEvent(picture.jpeg(camera)) { id ->
                ServerEvent(id, camera.id, camera.name, now, names.take(3).joinToString(), message, alert)
            }.also { pending.add(Pending(it, now - camera.record.before * 1_000L, now + camera.record.length * 1_000L)) }
        }
        log("${camera.name}: ${event.message}")
    }

    /** Cuts the clips whose recordings are complete. */
    private fun makeClips() {
        val shelf = library ?: return
        val now = System.currentTimeMillis()
        val ready = synchronized(pending) {
            val done = pending.filter {
                val files = shelf.files(it.event.cameraId, it.from, it.to)
                // If the camera went away, what there is has to do.
                (files.lastOrNull()?.second?.end ?: 0) >= it.to || now > it.to + GIVE_UP_MS
            }
            pending.removeAll(done)
            done
        }
        for (clip in ready) {
            val files = shelf.files(clip.event.cameraId, clip.from, clip.to)
            if (files.isEmpty()) continue
            quietly("a clip") {
                ffmpeg.cut(files, clip.from, clip.to, shelf.clip(clip.event.id))
                shelf.clipReady(clip.event.id)
            }
        }
    }

    private fun prune() {
        val shelf = library ?: return
        val stale = if (config.storage.always) 0 else System.currentTimeMillis() - KEPT_FOR_CLIPS_MS
        shelf.prune(config.storage.limitGb * GIGABYTE, MIN_FREE, stale)
    }

    override fun close() {
        housekeeping.shutdownNow()
        synchronized(this) {
            workers.values.toList().parallelStream().forEach { it.close() }
            workers.clear()
        }
    }

    companion object {
        const val GIGABYTE = 1024L * 1024 * 1024
        private const val MIN_FREE = 5 * GIGABYTE
        private const val GIVE_UP_MS = 3 * 60_000L

        /** Clips are cut from the last few minutes, so those are always there. */
        private const val KEPT_FOR_CLIPS_MS = 10 * 60_000L
    }
}

/** Keeps something that stays in view from making clip after clip and alert after alert. Times are in milliseconds. */
class Pace {
    /** By camera, and separately for mere motion, which must not get in the way of the person that causes it. */
    private val nextClip = HashMap<Pair<String, Boolean>, Long>()
    private val nextAlert = HashMap<Pair<String, Boolean>, Long>()

    /** Whether a detection is worth an alert, or null if it is not even worth a clip. */
    fun take(camera: Camera, onlyMotion: Boolean, now: Long): Boolean? {
        val alert = camera.alerts.on && now >= next(nextAlert, camera, onlyMotion)
        // While a clip is being recorded, only an alert is worth another one.
        if (!alert && now < next(nextClip, camera, onlyMotion)) return null
        if (alert) nextAlert[camera.id to onlyMotion] = now + camera.alerts.wait * 1_000L
        nextClip[camera.id to onlyMotion] = now + (camera.record.length + camera.record.wait) * 1_000L
        return alert
    }

    private fun next(times: Map<Pair<String, Boolean>, Long>, camera: Camera, onlyMotion: Boolean): Long {
        val objects = times[camera.id to false] ?: 0
        return if (onlyMotion) maxOf(objects, times[camera.id to true] ?: 0) else objects
    }
}
