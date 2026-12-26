package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Detected
import com.bobsdevattic.ipcamera.Found
import com.bobsdevattic.ipcamera.Judge
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.MotionTrigger
import com.bobsdevattic.ipcamera.ObjectGroup
import com.bobsdevattic.ipcamera.ServerCamera
import com.bobsdevattic.ipcamera.SoundWindow
import com.bobsdevattic.ipcamera.StreamType
import java.awt.image.BufferedImage
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Where a camera's detections go. */
interface CameraNews {
    /** Returns the number of the event it made, or null if it is too early for another one. */
    fun onDetected(camera: Camera, names: List<String>, message: String, picture: Picture): Long?

    /** What caused an event is gone. */
    fun onFollowed(eventId: Long, seconds: Int, path: String)

    fun onCloseup(camera: Camera, closeup: Closeup)
}

/** Records one camera, looks at its pictures and listens to its sound, until [close]. It reconnects after failures. */
class CameraWorker(
    /** The settings from the app or the page. */
    val source: Camera,
    val look: CameraLook,
    private val ffmpeg: Ffmpeg,
    private val senses: Senses,
    val library: Library,
    private val news: CameraNews,
) : AutoCloseable {
    private val camera = look.applyTo(source)

    @Volatile
    private var closed = false

    /** The camera refused the login. It is left alone until its settings change, because cameras lock the account. */
    @Volatile
    private var rejected = false

    @Volatile
    private var recordState = CONNECTING

    @Volatile
    private var watchState = CONNECTING

    @Volatile
    private var listenState = CONNECTING

    /** The newest picture and when it came, for the photo of a sound. */
    @Volatile
    private var seen: Pair<Picture, Long>? = null

    /** The objects in the newest picture that was looked at, and when that was. */
    @Volatile
    private var shown: Pair<Found, Long>? = null

    /** The spelling of the path that the camera understood last. */
    @Volatile
    private var known = 0

    /** Whether to ask for the sound without the video. */
    private var soundAlone = true
    private val watches = camera.detect || camera.motion.on || look.closeUp
    private val listens = camera.sounds.active
    private val processes = AtomicReference<List<Process>>(emptyList())
    private val threads = listOfNotNull(
        keepGoing("record", { recordState = it }) { first -> record(first) },
        if (watches || listens) keepGoing("watch", { watchState = it }) { first -> watch(first) } else null,
        if (listens) keepGoing("listen", { listenState = it }) { first -> listen(first) } else null,
    )

    val state: ServerCamera
        get() = ServerCamera(
            camera.id,
            camera.name,
            when {
                rejected -> "login rejected, correct the user name or password"
                recordState != WORKING -> recordState
                else -> {
                    val detects = watches && watchState == WORKING || listens && listenState == WORKING
                    "recording" + (if (detects) " and detecting" else "") +
                        (if (watches && watchState != WORKING) ", but video detection is $watchState" else "") +
                        (if (listens && listenState != WORKING) ", sound detection: $listenState" else "")
                }
            },
            recording = !rejected && recordState == WORKING,
            detecting = !rejected && (watches || listens) && (!watches || watchState == WORKING) &&
                (!listens || listenState == WORKING),
        )

    /** Runs [work] again and again. It gets the number of the path spelling to start with, and returns the one that worked. */
    private fun keepGoing(name: String, set: (String) -> Unit, work: (Int) -> Int): Thread = thread(name = "$name ${camera.id.take(8)}") {
        var spelling = 0
        var failures = 0
        while (!closed && !rejected) {
            val started = System.nanoTime()
            try {
                spelling = work(spelling)
                set("reconnecting")
            } catch (_: InterruptedException) {
                return@thread
            } catch (e: WrongPath) {
                spelling = e.next
                set(e.message.orEmpty())
            } catch (e: IOException) {
                set("not reachable, trying again")
            } catch (e: Exception) {
                log("${camera.name}: $name failed", e)
                set("$name failed: ${e.javaClass.simpleName}")
            }
            // What went well for a while deserves a quick new try.
            if (System.nanoTime() - started > 60_000_000_000) failures = 0
            try {
                if (!closed && !rejected) Thread.sleep((3_000L shl failures.coerceAtMost(4)))
            } catch (_: InterruptedException) {
                return@thread
            }
            failures++
        }
    }

    private class WrongPath(val next: Int, message: String = "no such stream, trying another path") : IOException(message)

    private class Stream(val url: String, val codec: String?, val sound: Boolean, val spelling: Int)

    /** Finds out whether the camera has the stream before handing it to ffmpeg. */
    private fun open(stream: StreamType, spelling: Int): Stream {
        val answer = camera.ask(stream, spelling)
        when (answer.status) {
            200 -> return Stream(camera.rtspUrl(stream, spelling), answer.codec, answer.sound, spelling)
            401, 403 -> {
                rejected = true
                throw IOException("login rejected")
            }
            else -> throw WrongPath(spelling + 1)
        }
    }

    private fun run(process: Process, use: (Process) -> Unit) {
        processes.updateAndGet { it + process }
        try {
            // It may have been closed while the program started.
            if (!closed) use(process)
        } finally {
            Ffmpeg.stop(process)
            processes.updateAndGet { it - process }
        }
    }

    private fun record(spelling: Int): Int {
        val stream = open(StreamType.MAIN, spelling)
        known = spelling
        val folder = library.folder(camera.id)
        // The size of the file says little: a dark, still scene hardly makes it grow.
        val aliveAt = AtomicLong(System.nanoTime())
        val frames = AtomicLong()
        val process = ffmpeg.record(
            stream.url,
            stream.codec,
            camera.record.sound,
            folder,
            ::noteError,
            onFrames = {
                if (it > frames.getAndSet(it)) {
                    aliveAt.set(System.nanoTime())
                    if (!closed) recordState = WORKING
                }
            },
        ) { library.add(camera.id, it) }
        run(process) {
            while (process.isAlive && !closed && System.nanoTime() - aliveAt.get() < SILENCE_NS) Thread.sleep(500)
        }
        // The last file is not in ffmpeg's list if it had to be ended.
        newest(folder)
            ?.let { if (Library.isWhole(it)) library.add(camera.id, it) else it.delete() }
        return stream.spelling
    }

    private fun watch(first: Int): Int {
        // The light stream has all the detail that finding objects takes, but faces and plates need more. Not every
        // camera has both.
        val kinds = when {
            camera.customPath.isNotBlank() -> listOf(StreamType.MAIN)
            look.closeUp -> listOf(StreamType.MAIN, StreamType.SUB)
            else -> listOf(StreamType.SUB, StreamType.MAIN)
        }
        val count = camera.spellings.size
        val stream = open(kinds[(first / count) % kinds.size], first)
        val (width, height) = ffmpeg.size(stream.url) ?: throw IOException("no video")
        val shownWidth = minOf(width, if (look.closeUp) CLOSE_UP_WIDTH else MOST_WIDTH) / 2 * 2
        val shownHeight = (height * shownWidth / width) / 2 * 2
        val times = LinkedBlockingQueue<Long>()
        val process = ffmpeg.pictures(stream.url, shownWidth, shownHeight, if (watches) RATE else 1, times::add, ::noteError)
        val latest = AtomicReference<Pair<Picture, Long>?>()
        val reader = thread(name = "pictures", isDaemon = true) {
            // Read at once even if the last ones are still being looked at, or the camera would have to wait.
            runCatching {
                val input = DataInputStream(process.inputStream)
                while (true) {
                    val data = ByteArray(shownWidth * shownHeight * 3)
                    input.readFully(data)
                    val now = System.currentTimeMillis()
                    val time = times.poll(1, TimeUnit.SECONDS)?.takeIf { now - it in 0..MOST_DELAY_MS } ?: now
                    latest.set(Picture(shownWidth, shownHeight, data) to time)
                }
            }
        }
        val watcher = Watcher()
        val motion = if (camera.motion.on) MotionTrigger(camera.motion, camera.zone) else null
        val pause = 1_000L / camera.detectRate.coerceIn(1, RATE) - SLACK_MS
        var nextLook = 0L
        var nextMotion = 0L
        run(process) {
            var seenAt = System.nanoTime()
            while (!closed) {
                val (picture, time) = latest.getAndSet(null) ?: (null to 0L)
                if (picture == null) {
                    if (!reader.isAlive || System.nanoTime() - seenAt > SILENCE_NS) break
                    Thread.sleep(10)
                    continue
                }
                watchState = WORKING
                seenAt = System.nanoTime()
                seen = picture to seenAt
                val now = seenAt / 1_000_000
                if (motion != null && now >= nextMotion) {
                    nextMotion = now + MotionSettings.INTERVAL_MS - SLACK_MS
                    if (motion.look(picture.small()).triggered) news.onDetected(camera, listOf(MotionSettings.LABEL), MotionSettings.LABEL, picture)
                }
                if ((camera.detect || look.closeUp) && now >= nextLook) {
                    nextLook = now + pause
                    watcher.look(picture, now, time)
                }
            }
        }
        watcher.end()
        return stream.spelling
    }

    /** Looks for objects, follows them and decides which make an event. */
    private inner class Watcher {
        private val judge = Judge(camera)
        private val tracker = Tracker()
        private val portraits = if (look.closeUp) Portraits(camera, look, senses.closeups) { news.onCloseup(camera, it) } else null

        private val names = look.kinds ?: camera.detectGroups.flatMap { it.names }.toSet()

        /** Close-ups need people and vehicles, even if those are not to make events. */
        private val sought = if (names.isEmpty()) {
            names
        } else {
            names + listOfNotNull(ObjectGroup.PEOPLE.takeIf { look.faces }, ObjectGroup.VEHICLES.takeIf { look.plates }).flatMap { it.names }
        }
        private val marks = MarkWriter(library.marks, camera.id)
        private var lastNow = 0L

        /** [time] is when the picture came, by the clock. */
        fun look(picture: Picture, now: Long, time: Long) {
            lastNow = now
            val all = senses.eyes.look(picture, camera, sought)
            val step = tracker.update(all.counting + all.outside, now)
            // Without what is only another name for the same object.
            shown = Found(all.counting.filter(step.seen::containsKey), all.outside.filter(step.seen::containsKey)) to System.nanoTime()
            step.ended.forEach(::ended)
            quietly { marks.see(step.seen.values.toSet(), time) }
            if (camera.detect) report(picture, Found(all.counting.filter(::wanted), all.outside.filter(::wanted)), step, now)
            portraits?.look(picture, all.counting.mapNotNull { step.seen[it] }, now)
        }

        private fun wanted(seen: Detected) = names.isEmpty() || seen.name in names

        private fun report(picture: Picture, found: Found, step: Tracker.Step, now: Long) {
            val counting = judge.objects(found, now)
            val new = if (look.follow && camera.wires.isEmpty()) {
                // One that is seen only once was probably a mistake.
                counting.filter { seen -> step.seen[seen].let { it != null && it.eventId == null && it.hits > 1 } }
            } else {
                counting
            }
            if (new.isEmpty()) return
            val called = new.map { it.name }.distinct()
            // If it is too early for another event, this is tried again while the object is there.
            val id = news.onDetected(camera, called, judge.describe(called), picture) ?: return
            // The others in the picture are in the same clip.
            counting.filter { it.name in called }.mapNotNull { step.seen[it] }.filter { it.eventId == null }.forEach { it.eventId = id }
        }

        private fun ended(track: Track) {
            portraits?.ended(track, lastNow)
            marks.ended(track)
            track.eventId?.let { news.onFollowed(it, ((track.lastAt - track.firstAt) / 1_000).toInt(), track.pathText()) }
        }

        fun end() {
            tracker.end().forEach(::ended)
            quietly { marks.save(System.currentTimeMillis()) }
        }

        /** If the disk is gone, that is found out and told elsewhere. */
        private fun quietly(write: () -> Unit) {
            try {
                write()
            } catch (_: IOException) {
            }
        }
    }

    private fun listen(first: Int): Int {
        // Cameras lock the account after a few wrong logins, so one try has to be enough to find out.
        while (recordState != WORKING) {
            if (closed || rejected) return first
            Thread.sleep(500)
        }
        // The recording's stream, unless only the other one has sound.
        val kinds = if (camera.customPath.isBlank()) listOf(StreamType.MAIN, StreamType.SUB) else listOf(StreamType.MAIN)
        val count = camera.spellings.size
        val kind = first / count
        val stream = open(kinds[kind % kinds.size], first)
        if (!stream.sound) throw WrongPath((kind + 1) * count, "the camera sends no sound")
        val process = ffmpeg.sound(stream.url, soundAlone, ::noteError)
        val aliveAt = AtomicLong(System.nanoTime())
        var any = false
        val reader = thread(name = "sound", isDaemon = true) {
            val window = SoundWindow(senses.ears.size, Ears.RATE) { samples ->
                val sounds = senses.ears.listen(samples, camera.sounds).map { it.group.word }
                if (sounds.isNotEmpty() && !closed) news.onDetected(camera, sounds, "heard ${sounds.joinToString()}", photo())
            }
            try {
                val input = DataInputStream(process.inputStream)
                val data = ByteArray(Ears.RATE / 5 * 2)
                while (true) {
                    input.readFully(data)
                    any = true
                    aliveAt.set(System.nanoTime())
                    if (!closed) listenState = WORKING
                    window.add(samples(data), Ears.RATE)
                }
            } catch (_: IOException) {
                // The stream ended.
            } catch (e: Exception) {
                log("${camera.name}: listening failed", e)
            }
        }
        run(process) {
            while (reader.isAlive && !closed && System.nanoTime() - aliveAt.get() < SILENCE_NS) Thread.sleep(500)
        }
        if (!any) soundAlone = !soundAlone
        return stream.spelling
    }

    /** What the camera shows now, or null if nothing is looking at its video. */
    fun preview(): ByteArray? =
        seen?.takeIf { System.nanoTime() - it.second < PREVIEW_NS }?.first?.jpeg(Area.ALL, camera, PREVIEW_SIZE)

    /** What is in the picture now, or null if nobody is looking. */
    fun objects(): Found? = shown?.takeIf { System.nanoTime() - it.second < FRESH_NS }?.first

    /** Opens the camera's video for the page. Fails if the camera cannot be reached or has refused the login. */
    fun live(sharp: Boolean): Process {
        if (rejected) throw IOException("The camera refused the login.")
        val kinds = when {
            camera.customPath.isNotBlank() -> listOf(StreamType.MAIN)
            sharp -> listOf(StreamType.MAIN, StreamType.SUB)
            else -> listOf(StreamType.SUB, StreamType.MAIN)
        }
        for (kind in kinds) for (spelling in camera.spellings.indices.sortedBy { it != known % camera.spellings.size }) {
            try {
                return ffmpeg.live(open(kind, spelling).url, camera, sharp)
            } catch (_: WrongPath) {
                // Another one may do.
            }
        }
        throw IOException("The camera has no such stream.")
    }

    private fun photo(): Picture = seen?.takeIf { System.nanoTime() - it.second < FRESH_NS }?.first
        ?: Picture(BufferedImage(640, 360, BufferedImage.TYPE_3BYTE_BGR))

    /** By name, which is by time. There can be tens of thousands of files. */
    private fun newest(folder: File): File? = folder.list()?.filter { it.endsWith(".mp4") }?.maxOrNull()?.let { File(folder, it) }

    private var lastError = ""

    /** Notes a problem once, without the camera's address and login. */
    private fun noteError(line: String) {
        // The number after the @ is another one each time.
        val clean = redact(line).replace(Regex(" @ 0x[0-9a-f]+"), "")
        if (clean == lastError) return
        lastError = clean
        log("${camera.name}: $clean")
    }

    override fun close() {
        closed = true
        threads.forEach { it.interrupt() }
        processes.get().map { thread { Ffmpeg.stop(it) } }.forEach { it.join() }
        threads.forEach { it.join(10_000) }
    }

    companion object {
        private const val MOST_DELAY_MS = 20_000L
        /** Turns bytes, the lower one of each pair first, into samples from -1 to 1. */
        fun samples(data: ByteArray) = FloatArray(data.size / 2) {
            ((data[it * 2 + 1].toInt() shl 8) or (data[it * 2].toInt() and 0xFF)) / 32_768f
        }

        private const val CONNECTING = "connecting"
        private const val WORKING = "working"

        /** Pictures looked at per second, at most. */
        private const val RATE = 4

        /** Pictures never come exactly on time. */
        private const val SLACK_MS = 100L
        private const val MOST_WIDTH = 960
        private const val CLOSE_UP_WIDTH = 2560
        private const val SILENCE_NS = 40_000_000_000L
        private const val FRESH_NS = 10_000_000_000L
        private const val PREVIEW_NS = 30_000_000_000L
        private const val PREVIEW_SIZE = 480
    }
}
