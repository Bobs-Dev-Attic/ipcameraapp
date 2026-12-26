package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Judge
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.MotionTrigger
import com.bobsdevattic.ipcamera.ServerCamera
import com.bobsdevattic.ipcamera.StreamType
import java.io.DataInputStream
import java.io.File
import java.io.IOException
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference
import kotlin.concurrent.thread

/** Records one camera and looks at its pictures, until [close]. It reconnects after failures. */
class CameraWorker(
    val camera: Camera,
    private val ffmpeg: Ffmpeg,
    private val eyes: Eyes,
    private val library: Library,
    private val onDetected: (Camera, names: List<String>, message: String, Picture) -> Unit,
) : AutoCloseable {
    @Volatile
    private var closed = false

    /** The camera refused the login. It is left alone until its settings change, because cameras lock the account. */
    @Volatile
    private var rejected = false

    @Volatile
    private var recordState = CONNECTING

    @Volatile
    private var watchState = CONNECTING
    private val processes = AtomicReference<List<Process>>(emptyList())
    private val threads = listOfNotNull(
        keepGoing("record", { recordState = it }) { first -> record(first) },
        if (camera.detect || camera.motion.on) keepGoing("watch", { watchState = it }) { first -> watch(first) } else null,
    )
    private val watches get() = threads.size > 1

    val state: ServerCamera
        get() = ServerCamera(
            camera.id,
            camera.name,
            when {
                rejected -> "login rejected, edit the camera in the app"
                recordState != WORKING -> recordState
                watches && watchState != WORKING -> "recording, but detection is $watchState"
                else -> "recording" + if (watches) " and detecting" else ""
            },
            recording = !rejected && recordState == WORKING,
            detecting = !rejected && watches && watchState == WORKING,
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

    private class WrongPath(val next: Int) : IOException("no such stream, trying another path")

    private class Stream(val url: String, val codec: String?, val spelling: Int)

    /** Finds out whether the camera has the stream before handing it to ffmpeg. */
    private fun open(stream: StreamType, spelling: Int): Stream {
        val answer = camera.ask(stream, spelling)
        when (answer.status) {
            200 -> return Stream(camera.rtspUrl(stream, spelling), answer.codec, spelling)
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
        // The light stream has all the detail the model can use. Not every camera has one.
        val kinds = if (camera.customPath.isBlank()) StreamType.entries.reversed() else listOf(StreamType.MAIN)
        val count = camera.spellings.size
        val stream = open(kinds[(first / count) % kinds.size], first)
        val (width, height) = ffmpeg.size(stream.url) ?: throw IOException("no video")
        val shownWidth = minOf(width, MOST_WIDTH) / 2 * 2
        val shownHeight = (height * shownWidth / width) / 2 * 2
        val process = ffmpeg.pictures(stream.url, shownWidth, shownHeight, RATE, ::noteError)
        val latest = AtomicReference<Picture?>()
        val reader = thread(name = "pictures", isDaemon = true) {
            // Read at once even if the last ones are still being looked at, or the camera would have to wait.
            runCatching {
                val input = DataInputStream(process.inputStream)
                while (true) {
                    val data = ByteArray(shownWidth * shownHeight * 3)
                    input.readFully(data)
                    latest.set(Picture(shownWidth, shownHeight, data))
                }
            }
        }
        val judge = Judge(camera)
        val motion = if (camera.motion.on) MotionTrigger(camera.motion, camera.zone) else null
        val pause = 1_000L / camera.detectRate.coerceIn(1, RATE) - SLACK_MS
        var nextLook = 0L
        var nextMotion = 0L
        run(process) {
            var seenAt = System.nanoTime()
            while (!closed) {
                val picture = latest.getAndSet(null)
                if (picture == null) {
                    if (!reader.isAlive || System.nanoTime() - seenAt > SILENCE_NS) break
                    Thread.sleep(10)
                    continue
                }
                watchState = WORKING
                seenAt = System.nanoTime()
                val now = seenAt / 1_000_000
                if (motion != null && now >= nextMotion) {
                    nextMotion = now + MotionSettings.INTERVAL_MS - SLACK_MS
                    if (motion.look(picture.small()).triggered) onDetected(camera, listOf(MotionSettings.LABEL), MotionSettings.LABEL, picture)
                }
                if (camera.detect && now >= nextLook) {
                    nextLook = now + pause
                    val names = judge.counting(eyes.look(picture, camera), now)
                    if (names.isNotEmpty()) onDetected(camera, names, judge.describe(names), picture)
                }
            }
        }
        return stream.spelling
    }

    /** By name, which is by time. There can be tens of thousands of files. */
    private fun newest(folder: File): File? = folder.list()?.filter { it.endsWith(".mp4") }?.maxOrNull()?.let { File(folder, it) }

    private var lastError = ""

    /** Notes a problem once, without the camera's address and login. */
    private fun noteError(line: String) {
        val clean = redact(line)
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

    private companion object {
        const val CONNECTING = "connecting"
        const val WORKING = "working"

        /** Pictures looked at per second, at most. */
        const val RATE = 4

        /** Pictures never come exactly on time. */
        const val SLACK_MS = 100L
        const val MOST_WIDTH = 960
        const val SILENCE_NS = 40_000_000_000L
    }
}
