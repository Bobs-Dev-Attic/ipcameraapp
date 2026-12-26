package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Found
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.ServerCamera
import com.bobsdevattic.ipcamera.ServerEvent
import com.bobsdevattic.ipcamera.ServerSighting
import java.io.File
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/** What all cameras share to make sense of pictures and sound. */
class Senses(val eyes: Eyes, val ears: Ears, val closeups: Closeups) : AutoCloseable {
    override fun close() {
        eyes.close()
        ears.close()
        closeups.close()
    }
}

/**
 * Runs a [CameraWorker] for each camera, makes clips of what they detect, keeps the disk from filling up and passes on
 * copies and emails.
 */
class Engine(
    private val config: Config,
    private val ffmpeg: Ffmpeg,
    private val senses: Senses,
    private val rclone: Rclone,
    outboxFile: File,
    private val minFree: Long = MIN_FREE,
) : AutoCloseable {
    private class Pending(val event: ServerEvent, val from: Long, val to: Long)

    private val workers = LinkedHashMap<String, CameraWorker>()
    private val pending = mutableListOf<Pending>()

    private val pace = Pace()
    private val housekeeping = Executors.newSingleThreadScheduledExecutor()

    private val sweeping = Executors.newSingleThreadScheduledExecutor()

    val exports = Exports(File(outboxFile.absoluteFile.parentFile, "exports"), ffmpeg)
    private val watched = ConcurrentHashMap.newKeySet<Process>()

    val outbox = Outbox(outboxFile) { local, name -> config.cloud.let { rclone.copy(local, it.folder, name, it.megabits) } }
    val mailer = Mailer({ config.mail }, ::find)
    private val troubles = Troubles { text, now ->
        log(text)
        mailer.onNote(text, now)
    }

    @Volatile
    var shelves = openShelves()
        private set

    /** What the user should know about, or null. */
    val problem: String?
        get() = listOfNotNull(
            shelves.problem,
            outbox.problem?.takeIf { config.cloud.on }?.let { "Copying to the cloud fails: $it" },
            mailer.problem?.let { "Emails cannot be sent: $it" },
        ).joinToString(" ").ifEmpty { null }

    fun start() {
        ffmpeg.endLeftovers()
        shelves.check()
        shelves.problem?.let { log(it) }
        useModels()
        sync()
        housekeeping.scheduleWithFixedDelay({ quietly("clips") { makeClips() } }, 5, 5, TimeUnit.SECONDS)
        housekeeping.scheduleWithFixedDelay({ quietly("checking") { check() } }, 5, 5, TimeUnit.SECONDS)
        housekeeping.scheduleWithFixedDelay({ quietly("cleaning up") { prune() } }, 10, 30, TimeUnit.SECONDS)
        // These wait for the internet, which must not hold up the rest.
        sweeping.scheduleWithFixedDelay({ quietly("email") { mailer.tick(System.currentTimeMillis()) } }, 5, 5, TimeUnit.SECONDS)
        sweeping.scheduleWithFixedDelay({ quietly("cleaning up the cloud") { deleteOldCopies() } }, 10, 12 * 60, TimeUnit.MINUTES)
    }

    private fun openShelves() = Shelves({ config.storage }, minFree, ::onRecording)

    private fun find(eventId: Long): Pair<ServerEvent, File>? {
        val library = shelves.holding(eventId) ?: return null
        return library.event(eventId)?.let { it to library.photo(eventId) }
    }

    /** Goes to the spare folder or back if necessary, and notices what does not work. */
    private fun check() {
        val shelves = shelves
        val moved = shelves.check()
        if (moved) sync()
        val now = System.currentTimeMillis()
        troubles.update("Storage", shelves.problem, 0, now)
        troubles.update("Copies to the cloud", outbox.problem?.takeIf { config.cloud.on }, HOUR_MS, now)
        for (camera in states()) {
            // If there is no folder, that is the trouble, and not every camera.
            if (shelves.active != null) troubles.update(camera.name, camera.state.takeIf { !camera.recording }, CAMERA_PATIENCE_MS, now)
        }
    }

    private fun onRecording(cameraId: String, file: File, start: Long) {
        if (!config.cloud.on || !config.cloud.recordings) return
        val name = config.cameras.find { it.id == cameraId }?.name ?: return
        outbox.add(file, Outbox.nameFor("Recordings", start, name, "mp4"), later = true)
    }

    private fun copyEvent(event: ServerEvent, file: File, type: String) {
        if (config.cloud.on && config.cloud.detections) {
            outbox.add(file, Outbox.nameFor("Detections", event.time, "${event.camera}, ${event.message}", type))
        }
    }

    private fun deleteOldCopies() {
        val cloud = config.cloud
        if (!cloud.on || cloud.keepDays == 0) return
        for (kind in listOf("Detections", "Faces", "Plates", "Recordings")) {
            // A folder that was never needed is not there.
            runCatching { rclone.deleteOld(cloud.folder, kind, cloud.keepDays) }
        }
    }

    /** Fails and changes nothing if the service cannot be used. [secrets] are the passwords that were entered. */
    fun changeCloud(new: CloudSettings, secrets: Map<String, String>) {
        val old = config.cloud
        val same = new.kind == old.kind && new.values == old.values
        if (new.on) rclone.connect(new.kind, new.values, secrets, new.folder, same)
        config.changeCloud(new)
        // What waits was meant for the old place, whoever that belongs to.
        if (!new.on || !same) outbox.clear() else outbox.hurry()
    }

    fun forgetCloud() {
        config.changeCloud(CloudSettings())
        outbox.clear()
        rclone.forget()
    }

    fun changeMail(new: MailSettings) {
        config.changeMail(new)
        mailer.reset()
    }

    private fun quietly(what: String, task: () -> Unit) = try {
        task()
    } catch (e: Exception) {
        log("$what failed", e)
    }

    /** Makes the workers match the settings. */
    @Synchronized
    fun sync() {
        val shelf = shelves.active
        val wanted = if (shelf == null) emptyMap() else config.cameras.associateBy { it.id }
        val stopped = workers.filter { (id, worker) -> wanted[id] != worker.source || config.detection.of(id) != worker.look || worker.library !== shelf }
        workers.keys.removeAll(stopped.keys)
        stopped.values.toList().parallelStream().forEach { it.close() }
        if (shelf == null) return
        for ((id, camera) in wanted) {
            if (id !in workers) workers[id] = CameraWorker(camera, config.detection.of(id), ffmpeg, senses, shelf, news)
        }
    }

    private fun useModels() = try {
        senses.eyes.use(config.detection.objects)
        senses.ears.use(config.detection.sounds)
        modelProblem = null
    } catch (e: Exception) {
        // The ones in use go on.
        modelProblem = e.message ?: "The model could not be loaded."
        log("loading a model failed", e)
    }

    /** Why the chosen models are not in use. */
    @Volatile
    var modelProblem: String? = null
        private set

    /** How long the objects in one picture take, in milliseconds, or 0. */
    val pictureMs: Float get() = senses.eyes.pace

    @Synchronized
    fun changeDetection(new: DetectionSettings) {
        val old = config.detection
        config.changeDetection(new)
        if (new.sounds != old.sounds) {
            // They cut the sound to the length that the model wants.
            workers.values.toList().parallelStream().forEach { it.close() }
            workers.clear()
        }
        if (new.objects != old.objects || new.sounds != old.sounds || modelProblem != null) useModels()
        sync()
    }

    fun changeStorage(new: StorageSettings) {
        val old = config.storage
        // Tried first, so that a mistyped folder does not end the recording.
        if (new.folder != old.folder) Shelves.tryFolder(File(new.folder))
        if (new.spare != old.spare && new.spare.isNotEmpty()) Shelves.tryFolder(File(new.spare))
        val moved = new.folder != old.folder || new.spare != old.spare || shelves.active == null
        config.changeStorage(new)
        if (!moved) return
        synchronized(this) {
            workers.values.toList().parallelStream().forEach { it.close() }
            workers.clear()
            synchronized(pending) { pending.clear() }
            shelves = openShelves().also { it.check() }
        }
        sync()
    }

    /** What a camera shows now, as a small JPEG, if its video is being looked at. */
    fun preview(cameraId: String): ByteArray? = synchronized(this) { workers[cameraId] }?.preview()

    /** What is in the camera's picture now, or null if nobody is looking for objects there. */
    fun objects(cameraId: String): Found? = synchronized(this) { workers[cameraId] }?.objects()

    /** Passes on the camera's video until [send] fails, because the browser is gone, or the camera does not come back. */
    fun live(cameraId: String, sharp: Boolean, send: (ByteArray, Int) -> Unit) {
        var failures = 0
        while (failures < LIVE_TRIES) {
            // After a change of settings there is another one.
            val worker = synchronized(this) { workers[cameraId] } ?: throw IOException("The camera is not in use.")
            var any = false
            try {
                val process = worker.live(sharp)
                watched += process
                try {
                    val buffer = ByteArray(256 * 1024)
                    while (true) {
                        val count = process.inputStream.read(buffer)
                        if (count < 0) break
                        any = true
                        try {
                            send(buffer, count)
                        } catch (e: IOException) {
                            throw Left(e)
                        }
                    }
                } finally {
                    process.destroyForcibly()
                    watched -= process
                }
            } catch (_: Left) {
                return
            } catch (e: IOException) {
                if (failures == LIVE_TRIES - 1) throw e
            }
            failures = if (any) 1 else failures + 1
            Thread.sleep(1_000L * failures)
        }
    }

    private class Left(cause: IOException) : Exception(cause)

    /** Changes a camera and what the PC does with it in one step. */
    @Synchronized
    fun changeCamera(camera: Camera, look: CameraLook) {
        config.putCamera(camera)
        changeDetection(config.detection.let { it.copy(cameras = it.cameras + (camera.id to look)) })
    }

    /** Flags a plate, so that it alerts whenever it is seen, or changes its note. */
    @Synchronized
    fun flagPlate(text: String, note: String) {
        val detection = config.detection
        val others = detection.flaggedPlates.filterKeys { !DetectionSettings.samePlate(it, text) }
        config.changeDetection(detection.copy(flaggedPlates = others + (text to note)))
        shelves.flag(true) { it.kind == ServerSighting.PLATE && DetectionSettings.samePlate(it.text, text) }
    }

    @Synchronized
    fun unflagPlate(text: String) {
        val detection = config.detection
        config.changeDetection(detection.copy(flaggedPlates = detection.flaggedPlates.filterKeys { !DetectionSettings.samePlate(it, text) }))
        shelves.flag(false) { it.kind == ServerSighting.PLATE && DetectionSettings.samePlate(it.text, text) }
    }

    /** Connects to a camera anew, even if it has refused the login before. */
    @Synchronized
    fun restart(cameraId: String) {
        workers.remove(cameraId)?.close()
        sync()
    }

    @Synchronized
    fun states(): List<ServerCamera> = config.cameras.map { camera ->
        workers[camera.id]?.state ?: ServerCamera(camera.id, camera.name, "not recording", recording = false, detecting = false)
    }

    private val news = object : CameraNews {
        override fun onDetected(camera: Camera, names: List<String>, message: String, picture: Picture) =
            keep(camera, names, message, picture)

        override fun onFollowed(eventId: Long, seconds: Int, path: String) {
            shelves.holding(eventId)?.changeEvent(eventId) {
                val paths = listOf(it.path, path).filter(String::isNotEmpty)
                it.copy(seconds = maxOf(it.seconds, seconds), path = paths.joinToString(";"))
            }
        }

        override fun onCloseup(camera: Camera, closeup: Closeup) {
            val shelf = shelves.active ?: return
            val isPlate = closeup.kind == ServerSighting.PLATE
            val flagged = if (isPlate) config.detection.flagged(closeup.text) else null
            val look = config.detection.of(camera.id)
            val alert = when {
                flagged != null -> "flagged plate ${closeup.text}" + if (flagged.second.isEmpty()) "" else " (${flagged.second})"
                isPlate && look.alertPlates -> "plate ${closeup.text}"
                !isPlate && look.alertFaces -> "face"
                else -> null
            }
            val now = System.currentTimeMillis()
            val event = alert?.let { addEvent(shelf, camera, listOf(if (isPlate) "license plate" else "face"), it, closeup.picture, true, now) }
            val sighting = shelf.sightings.add(closeup.picture) { id ->
                ServerSighting(id, closeup.kind, camera.id, camera.name, now, closeup.text, closeup.eventId ?: event?.id ?: 0, flagged != null)
            }
            log("${camera.name}: kept a ${closeup.kind}")
            if (config.cloud.on && config.cloud.sightings) {
                val kind = if (closeup.kind == ServerSighting.PLATE) "Plates" else "Faces"
                outbox.add(shelf.sightings.photo(sighting.id), Outbox.nameFor(kind, sighting.time, "${camera.name} ${closeup.text}", "jpg"))
            }
            if (closeup.text.isEmpty() || closeup.eventId == null) return
            shelves.holding(closeup.eventId)?.changeEvent(closeup.eventId) { it.copy(message = "${it.message}, plate ${closeup.text}") }
        }
    }

    /** Returns the new event's number, or null if it is too early for another one. */
    private fun keep(camera: Camera, names: List<String>, message: String, picture: Picture): Long? {
        val shelf = shelves.active ?: return null
        val now = System.currentTimeMillis()
        val alert = synchronized(pending) { pace.take(camera, names == listOf(MotionSettings.LABEL), now) } ?: return null
        return addEvent(shelf, camera, names, message, picture.jpeg(camera), alert, now).id
    }

    private fun addEvent(shelf: Library, camera: Camera, names: List<String>, message: String, photo: ByteArray, alert: Boolean, now: Long): ServerEvent {
        val event = synchronized(pending) {
            shelf.addEvent(photo) { id ->
                ServerEvent(id, camera.id, camera.name, now, names.take(3).joinToString(), message, alert)
            }.also { pending.add(Pending(it, now - camera.record.before * 1_000L, now + camera.record.length * 1_000L)) }
        }
        log("${camera.name}: ${event.message}")
        // Before the clip, which takes a while: the photo should be safe even if the PC is stolen.
        copyEvent(event, shelf.photo(event.id), "jpg")
        mailer.onEvent(event, names, now)
        return event
    }

    /** Cuts the clips whose recordings are complete. */
    private fun makeClips() {
        val shelf = shelves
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
            val library = shelf.holding(clip.event.id) ?: continue
            quietly("a clip") {
                ffmpeg.cut(files, clip.from, clip.to, library.clip(clip.event.id))
                library.clipReady(clip.event.id)
                library.event(clip.event.id)?.let { copyEvent(it, library.clip(it.id), "mp4") }
            }
        }
    }

    private fun prune() {
        val now = System.currentTimeMillis()
        shelves.prune(now, KEPT_FOR_CLIPS_MS)
        shelves.pruneMarks(now)
        shelves.deleteSightingsBefore(now - config.detection.keepDays * Shelves.DAY_MS)
    }

    override fun close() {
        housekeeping.shutdownNow()
        sweeping.shutdownNow()
        rclone.cancelSignIn()
        watched.forEach { it.destroyForcibly() }
        synchronized(this) {
            workers.values.toList().parallelStream().forEach { it.close() }
            workers.clear()
        }
        // Last, so that it still notes the recordings that have just ended.
        outbox.close()
    }

    companion object {
        const val GIGABYTE = 1024L * 1024 * 1024
        private const val MIN_FREE = 5 * GIGABYTE
        private const val LIVE_TRIES = 4
        private const val HOUR_MS = 3_600_000L
        private const val CAMERA_PATIENCE_MS = 5 * 60_000L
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
