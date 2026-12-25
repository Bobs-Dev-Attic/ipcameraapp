package com.bobsdevattic.ipcamera

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.Format
import androidx.media3.common.util.UnstableApi
import java.io.IOException
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Lets the buttons of the full-screen view record the video that [CameraVideo] shows. */
class LiveCapture {
    var recording by mutableStateOf(false)

    /** Whether video has arrived, which also means that the login is right. */
    var hasPlayed by mutableStateOf(false)

    /** Set by [CameraVideo] while there is video. */
    var recorder: LiveRecorder? = null
    var picture: () -> Bitmap? = { null }

    fun toggleRecording() {
        if (recording) recorder?.stop() else recorder?.start()
    }

    fun screenshot() {
        recorder?.photo(picture)
    }
}

/**
 * Records and photographs one camera by hand. Files go where detections are saved, and are copied
 * to the Gallery, which the storage limit does not reach. Use it from the main thread.
 */
@OptIn(UnstableApi::class)
class LiveRecorder(
    context: Context,
    private val camera: Camera,
    private val tap: StreamTap,
    private val onRecording: (Boolean) -> Unit,
    /** Gets what to tell the user. */
    private val onMessage: (String) -> Unit,
) : StreamTap.Listener {
    private val context = context.applicationContext
    private val files = SavedFiles(this.context)
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private var format: Format? = null
    private var soundFormat: Format? = null
    private var reported = false

    // Without this buffer a recording could only start at the camera's next key frame, seconds later.
    // The second before also tells whether the camera sends sound.
    private val clips = ClipBuffer(before = 1, length = LONGEST_S, wait = 0, ::openClip)

    init {
        tap.attach(this)
    }

    override fun onFormat(format: Format) = work {
        clips.reset()
        this.format = format
    }

    override fun onSoundFormat(format: Format) = work {
        val before = soundFormat
        // A file cannot change to another kind of sound.
        if (before != null && before != format) clips.stop()
        soundFormat = format
    }

    override fun onSound(frame: Frame) = work { clips.addSound(frame) }

    override fun onFrame(frame: Frame) = work {
        clips.add(frame)
        // Stop while there is still room to finish the file.
        if (frame.key && clips.recording && files.isAlmostFull) {
            clips.stop()
            tell("Recording stopped: this phone is almost out of storage")
        }
    }

    fun start() = work {
        if (!clips.ready) throw IOException("no video has arrived from the camera yet")
        clips.trigger(SavedFile.RECORDING)
    }

    fun stop() = work { clips.stop() }

    fun photo(picture: () -> Bitmap?) {
        val photo = try {
            picture()
        } catch (_: OutOfMemoryError) {
            return tell("Could not save: not enough memory")
        }
        if (photo == null) return tell("Could not save: there is no picture yet")
        work { keep(files.savePhoto(photo, camera, SavedFile.SCREENSHOT)) }
    }

    /** Finishes and keeps a running recording. */
    fun close() {
        tap.detach(this)
        work { clips.reset() }
        worker.shutdown()
    }

    private fun work(task: () -> Unit) {
        val run = Runnable {
            try {
                task()
            } catch (e: Exception) {
                tell("Could not save: ${e.message ?: e.javaClass.simpleName}")
            } catch (_: OutOfMemoryError) {
                runCatching { clips.reset() }
                tell("Could not save: not enough memory")
            }
            val recording = clips.recording
            if (recording != reported) {
                reported = recording
                main.post { onRecording(recording) }
            }
        }
        try {
            worker.execute(run)
        } catch (_: RejectedExecutionException) {
            // Closed in the meantime.
        }
    }

    private fun openClip(label: String): ClipWriter? {
        val video = format ?: return null
        return files.startClip(video, camera, label, soundFormat.takeIf { clips.hasSound }, ::keep)
    }

    private fun keep(item: SavedFile?) {
        val what = if (item?.isClip == true) "Recording" else "Screenshot"
        tell("$what: ${if (item == null) "could not be saved" else saveToGallery(context, item, camera.name)}")
    }

    private fun tell(message: String) {
        main.post { onMessage(message) }
    }

    private companion object {
        /** Keeps the file within what every phone can write and share. */
        const val LONGEST_S = 30 * 60
    }
}
