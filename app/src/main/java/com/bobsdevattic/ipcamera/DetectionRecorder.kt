package com.bobsdevattic.ipcamera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.DecoderReuseEvaluation
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.Renderer
import androidx.media3.exoplayer.audio.AudioRendererEventListener
import androidx.media3.exoplayer.audio.AudioSink
import androidx.media3.exoplayer.audio.MediaCodecAudioRenderer
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Hands the camera's compressed video and sound, on their way to the decoder, to recorders. */
@OptIn(UnstableApi::class)
class StreamTap {
    interface Listener {
        fun onFormat(format: Format)
        fun onFrame(frame: Frame)
        fun onSoundFormat(format: Format) = Unit
        fun onSound(frame: Frame) = Unit
    }

    private var format: Format? = null
    private var soundFormat: Format? = null
    private val listeners = mutableListOf<Listener>()

    @Synchronized
    fun attach(newListener: Listener) {
        listeners.add(newListener)
        format?.let(newListener::onFormat)
        soundFormat?.let(newListener::onSoundFormat)
    }

    @Synchronized
    fun detach(oldListener: Listener) {
        listeners.remove(oldListener)
    }

    @Synchronized
    private fun onFormat(newFormat: Format) {
        format = newFormat
        listeners.forEach { it.onFormat(newFormat) }
    }

    @Synchronized
    private fun onBuffer(buffer: DecoderInputBuffer) {
        if (listeners.isEmpty()) return
        val data = buffer.data?.duplicate() ?: return
        if (!data.hasRemaining()) return
        val bytes = try {
            ByteArray(data.remaining())
        } catch (_: OutOfMemoryError) {
            // Starting over frees what the recorder holds.
            format?.let { same -> listeners.forEach { it.onFormat(same) } }
            return
        }
        data.get(bytes)
        val frame = Frame(bytes, buffer.timeUs, buffer.isKeyFrame)
        listeners.forEach { it.onFrame(frame) }
    }

    @Synchronized
    private fun onSoundFormat(newFormat: Format) {
        soundFormat = newFormat
        listeners.forEach { it.onSoundFormat(newFormat) }
    }

    @Synchronized
    private fun onSoundBuffer(buffer: DecoderInputBuffer) {
        if (listeners.isEmpty()) return
        val data = buffer.data?.duplicate() ?: return
        if (!data.hasRemaining()) return
        val bytes = ByteArray(data.remaining())
        data.get(bytes)
        val frame = Frame(bytes, buffer.timeUs, key = true)
        listeners.forEach { it.onSound(frame) }
    }

    /** Makes players whose video and sound pass through this tap. If [silent], the sound is not played at all. */
    fun renderers(context: Context, silent: Boolean): DefaultRenderersFactory = object : DefaultRenderersFactory(context) {
        override fun buildVideoRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            eventHandler: Handler,
            eventListener: VideoRendererEventListener,
            allowedVideoJoiningTimeMs: Long,
            out: ArrayList<Renderer>,
        ) {
            val builder = MediaCodecVideoRenderer.Builder(context)
                .setCodecAdapterFactory(codecAdapterFactory)
                .setMediaCodecSelector(mediaCodecSelector)
                .setAllowedJoiningTimeMs(allowedVideoJoiningTimeMs)
                .setEnableDecoderFallback(enableDecoderFallback)
                .setEventHandler(eventHandler)
                .setEventListener(eventListener)
                .setMaxDroppedFramesToNotify(MAX_DROPPED_VIDEO_FRAME_COUNT_TO_NOTIFY)
            out.add(object : MediaCodecVideoRenderer(builder) {
                override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
                    formatHolder.format?.let(::onFormat)
                    return super.onInputFormatChanged(formatHolder)
                }

                override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
                    onBuffer(buffer)
                    super.onQueueInputBuffer(buffer)
                }
            })
        }

        override fun buildAudioRenderers(
            context: Context,
            extensionRendererMode: Int,
            mediaCodecSelector: MediaCodecSelector,
            enableDecoderFallback: Boolean,
            audioSink: AudioSink,
            eventHandler: Handler,
            eventListener: AudioRendererEventListener,
            out: ArrayList<Renderer>,
        ) {
            if (silent) {
                out.add(SilentSound(::onSoundFormat, ::onSoundBuffer))
                return
            }
            out.add(object : MediaCodecAudioRenderer(
                context,
                codecAdapterFactory,
                mediaCodecSelector,
                enableDecoderFallback,
                eventHandler,
                eventListener,
                audioSink,
            ) {
                override fun onInputFormatChanged(formatHolder: FormatHolder): DecoderReuseEvaluation? {
                    formatHolder.format?.let(::onSoundFormat)
                    return super.onInputFormatChanged(formatHolder)
                }

                override fun onQueueInputBuffer(buffer: DecoderInputBuffer) {
                    onSoundBuffer(buffer)
                    super.onQueueInputBuffer(buffer)
                }
            })
        }
    }
}

/** What the recorder is doing, for showing over the picture. */
data class RecorderStatus(
    val recording: Boolean = false,
    val problem: String? = null,
    /** Something to know that does not keep it from recording. */
    val note: String? = null,
)

/** Saves a clip or photo on this phone, and sends an alert, when the wanted objects or sounds are detected. */
@OptIn(UnstableApi::class)
class DetectionRecorder(
    private val context: Context,
    private val camera: Camera,
    private val tap: StreamTap,
    private val onStatus: (RecorderStatus) -> Unit,
) : StreamTap.Listener {
    private val settings = camera.record
    private val files = SavedFiles(context.applicationContext)
    private val wanted = settings.groups.flatMap { it.names }.toSet()
    private val stillObjects = StillObjects()
    private val lineWatch = if (camera.wires.isEmpty()) null else LineWatch(camera)
    private val main = Handler(Looper.getMainLooper())

    /** Files are written here, so that a slow disk never holds up the video. */
    private val worker = Executors.newSingleThreadExecutor()
    private var format: Format? = null
    private var soundFormat: Format? = null
    private var nextPhoto = 0L
    private var reported = RecorderStatus()
    private val clips = ClipBuffer(settings.before, settings.length, settings.wait, ::openClip)

    init {
        if (settings.mode == RecordMode.CLIP) tap.attach(this)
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

    override fun onSound(frame: Frame) {
        if (settings.sound) work { clips.addSound(frame) }
    }

    override fun onFrame(frame: Frame) = work { clips.add(frame) }

    /** Call with what was found in each frame, also if that is nothing. [picture] is the full frame, the right way up. */
    fun onDetected(found: Found, picture: () -> Bitmap?) {
        // Also follows what is outside the zone, to know what moves when it comes in.
        val objects = found.counting + found.outside
        val now = SystemClock.elapsedRealtime()
        val counting = when {
            // What crosses a line moves, so there is no need to look for what stays still.
            lineWatch != null -> lineWatch.crossed(objects, now)
            settings.ignoreStill -> stillObjects.active(objects, now).filter(camera::watches)
            else -> found.counting
        }
        val names = counting.map { it.name }.filter { wanted.isEmpty() || it in wanted }.distinct()
        if (names.isNotEmpty()) react(names, picture, names.joinToString() + if (lineWatch != null) " crossed a line" else "")
    }

    /** Call when enough of the picture changed. */
    fun onMotion(picture: () -> Bitmap?) = react(listOf(MotionSettings.LABEL), picture, MotionSettings.LABEL)

    /** Call with the sounds that were recognised. */
    fun onHeard(sounds: List<Heard>, picture: () -> Bitmap?) {
        val words = sounds.map { it.group.word }
        if (words.isNotEmpty()) react(words, picture, "heard ${words.joinToString()}")
    }

    @Synchronized
    private fun react(names: List<String>, picture: () -> Bitmap?, message: String) {
        var taken: Bitmap? = null
        val once = { taken ?: picture().also { taken = it } }
        if (Alerts.isDue(context, camera)) {
            val photo = once()
            if (photo != null && Alerts.take(context, camera)) work { Alerts.send(context, camera, message, photo) }
        }
        if (settings.mode != RecordMode.OFF) save(names, once)
    }

    private fun save(names: List<String>, picture: () -> Bitmap?) {
        val label = names.take(3).joinToString("+")
        if (settings.mode == RecordMode.CLIP) {
            work {
                if (!clips.ready) throw IOException("no complete video has arrived from the camera yet")
                clips.trigger(label)
            }
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (now < nextPhoto) return
        val photo = picture() ?: return
        nextPhoto = now + settings.wait.coerceAtLeast(MIN_PHOTO_WAIT) * 1_000L
        work { files.savePhoto(photo, camera, label) }
    }

    /** Finishes a running clip. */
    fun close() {
        tap.detach(this)
        work { clips.reset() }
        worker.shutdown()
    }

    private fun work(task: () -> Unit) {
        val save = Runnable {
            val problem = try {
                task()
                null
            } catch (e: Exception) {
                "Could not save: ${e.message ?: e.javaClass.simpleName}"
            } catch (_: OutOfMemoryError) {
                runCatching { clips.reset() }
                "Could not save: not enough memory"
            }
            report(problem)
        }
        try {
            worker.execute(save)
        } catch (_: RejectedExecutionException) {
            // Closed in the meantime.
        }
    }

    private fun report(problem: String?) {
        // A problem stays up until a clip works again.
        val status = RecorderStatus(clips.recording, problem ?: reported.problem.takeUnless { clips.recording })
        if (status == reported) return
        reported = status
        main.post { onStatus(status) }
    }

    private fun openClip(label: String): ClipWriter? {
        val video = format ?: return null
        return files.startClip(video, camera, label, soundFormat.takeIf { clips.hasSound })
    }

    private companion object {
        const val MIN_PHOTO_WAIT = 5
    }
}

private fun SavedFiles.checkSpace() {
    if (isAlmostFull) throw IOException("this phone is almost out of storage")
}

/** Saves [picture] and returns the file. */
fun SavedFiles.savePhoto(picture: Bitmap, camera: Camera, label: String): SavedFile? {
    checkSpace()
    val pending = start(camera.id, label, "jpg")
    try {
        pending.part.outputStream().use { picture.compress(Bitmap.CompressFormat.JPEG, 90, it) }
        return pending.keep(camera.record.limitMb)
    } catch (e: IOException) {
        pending.discard()
        throw e
    }
}

/** Starts a clip of video in [format], with [sound] if that is possible. [onKept] gets the finished file. */
@OptIn(UnstableApi::class)
fun SavedFiles.startClip(
    format: Format,
    camera: Camera,
    label: String,
    sound: Format? = null,
    onKept: (SavedFile?) -> Unit = {},
): ClipWriter {
    checkSpace()
    val pending = start(camera.id, label, "mp4")
    return Mp4Clip(pending, muxerFormat(format), camera.record.limitMb, sound?.let(::clipSound), onKept)
}

/** Wraps the frames in an MP4 file without converting them. */
private class Mp4Clip(
    private val pending: SavedFiles.Pending,
    format: MediaFormat,
    private val limitMb: Int,
    private val sound: ClipSound?,
    private val onKept: (SavedFile?) -> Unit,
) : ClipWriter {
    private val muxer = MediaMuxer(pending.part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val track: Int
    private val info = MediaCodec.BufferInfo()
    private var lastUs = -1L
    private var failure: Exception? = null
    private val soundTrack: Int
    private var lastSoundUs = -1L
    private var soundFailed = false
    private val soundSink = ClipSound.Sink { data, timeUs ->
        lastSoundUs = maxOf(timeUs, lastSoundUs + 1)
        info.set(data.position(), data.remaining(), lastSoundUs, MediaCodec.BUFFER_FLAG_KEY_FRAME)
        muxer.writeSampleData(soundTrack, data, info)
    }

    init {
        try {
            track = muxer.addTrack(format)
            soundTrack = sound?.let { muxer.addTrack(it.format) } ?: -1
            muxer.start()
        } catch (e: Exception) {
            sound?.release()
            muxer.release()
            pending.discard()
            throw e
        }
    }

    override fun writeSound(frame: Frame, timeUs: Long) {
        if (failure == null && !soundFailed) keepGoing { sound?.add(frame.data, timeUs, soundSink) }
    }

    /** A problem with the sound must not cost the video. */
    private fun keepGoing(task: () -> Unit) = try {
        task()
    } catch (e: Exception) {
        Log.w("Mp4Clip", "Sound stopped: ${e.javaClass.simpleName}")
        soundFailed = true
    }

    override fun write(frame: Frame, timeUs: Long) {
        if (failure != null) return
        // The file needs times that always go up.
        lastUs = maxOf(timeUs, lastUs + 1)
        info.set(0, frame.data.size, lastUs, if (frame.key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
        try {
            muxer.writeSampleData(track, ByteBuffer.wrap(frame.data), info)
        } catch (e: Exception) {
            failure = e
        }
    }

    override fun finish() {
        val kept = try {
            failure?.let { throw it }
            if (sound != null) {
                if (!soundFailed) keepGoing { sound.finish(soundSink) }
                // The file is refused if one of its tracks is empty.
                if (lastSoundUs < 0) soundSink.write(ByteBuffer.wrap(ByteArray(2)), 0)
            }
            muxer.stop()
            pending.keep(limitMb)
        } catch (e: Exception) {
            pending.discard()
            throw e
        } finally {
            sound?.release()
            muxer.release()
        }
        onKept(kept)
    }
}

/** Describes the video for the MP4 file. H.265 needs its three headers joined into one. */
@OptIn(UnstableApi::class)
private fun muxerFormat(format: Format): MediaFormat {
    if (format.sampleMimeType != MimeTypes.VIDEO_H265 || format.initializationData.size < 2) {
        return MediaFormatUtil.createMediaFormatFromFormat(format)
    }
    val joined = format.initializationData.fold(ByteArray(0)) { all, part -> all + part }
    return MediaFormatUtil.createMediaFormatFromFormat(
        format.buildUpon().setInitializationData(listOf(joined)).build(),
    )
}
