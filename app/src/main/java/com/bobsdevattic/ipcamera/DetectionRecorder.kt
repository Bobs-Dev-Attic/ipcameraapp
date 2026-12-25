package com.bobsdevattic.ipcamera

import android.content.Context
import android.graphics.Bitmap
import android.media.MediaCodec
import android.media.MediaFormat
import android.media.MediaMuxer
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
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
import androidx.media3.exoplayer.mediacodec.MediaCodecSelector
import androidx.media3.exoplayer.video.MediaCodecVideoRenderer
import androidx.media3.exoplayer.video.VideoRendererEventListener
import java.io.IOException
import java.nio.ByteBuffer
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/** Hands the camera's compressed video, on its way to the decoder, to recorders. */
@OptIn(UnstableApi::class)
class StreamTap {
    interface Listener {
        fun onFormat(format: Format)
        fun onFrame(frame: Frame)
    }

    private var format: Format? = null
    private val listeners = mutableListOf<Listener>()

    @Synchronized
    fun attach(newListener: Listener) {
        listeners.add(newListener)
        format?.let(newListener::onFormat)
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

    /** Makes players whose video passes through this tap. */
    fun renderers(context: Context): DefaultRenderersFactory = object : DefaultRenderersFactory(context) {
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
    }
}

/** What the recorder is doing, for showing over the picture. */
data class RecorderStatus(val recording: Boolean = false, val problem: String? = null)

/** Saves a clip or photo on this phone when the wanted objects are detected. */
@OptIn(UnstableApi::class)
class DetectionRecorder(
    context: Context,
    private val camera: Camera,
    private val tap: StreamTap,
    private val onStatus: (RecorderStatus) -> Unit,
) : StreamTap.Listener {
    private val settings = camera.record
    private val files = SavedFiles(context.applicationContext)
    private val wanted = settings.groups.flatMap { it.names }.toSet()
    private val main = Handler(Looper.getMainLooper())

    /** Files are written here, so that a slow disk never holds up the video. */
    private val worker = Executors.newSingleThreadExecutor()
    private var format: Format? = null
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

    override fun onFrame(frame: Frame) = work { clips.add(frame) }

    /** Call with each frame's objects, always from the same thread. [picture] is the full frame, the right way up. */
    fun onDetected(objects: List<Detected>, picture: () -> Bitmap?) {
        val names = objects.map { it.name }.filter { wanted.isEmpty() || it in wanted }.distinct()
        if (names.isEmpty()) return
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
        return files.startClip(video, camera, label)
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

/** Starts a clip of video in [format]. [onKept] gets the finished file. */
@OptIn(UnstableApi::class)
fun SavedFiles.startClip(
    format: Format,
    camera: Camera,
    label: String,
    onKept: (SavedFile?) -> Unit = {},
): ClipWriter {
    checkSpace()
    return Mp4Clip(start(camera.id, label, "mp4"), muxerFormat(format), camera.record.limitMb, onKept)
}

/** Wraps the frames in an MP4 file without converting them. */
private class Mp4Clip(
    private val pending: SavedFiles.Pending,
    format: MediaFormat,
    private val limitMb: Int,
    private val onKept: (SavedFile?) -> Unit,
) : ClipWriter {
    private val muxer = MediaMuxer(pending.part.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
    private val track: Int
    private val info = MediaCodec.BufferInfo()
    private var lastUs = -1L
    private var failure: Exception? = null

    init {
        try {
            track = muxer.addTrack(format)
            muxer.start()
        } catch (e: Exception) {
            muxer.release()
            pending.discard()
            throw e
        }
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
            muxer.stop()
            pending.keep(limitMb)
        } catch (e: Exception) {
            pending.discard()
            throw e
        } finally {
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
