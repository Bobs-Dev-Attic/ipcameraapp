package com.bobsdevattic.ipcamera

import androidx.media3.common.C
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageFormat
import android.media.Image
import android.media.ImageReader
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi

/**
 * Streams one camera without showing it, detects objects and records them. It reconnects after
 * failures until [stop]. Use it from the main thread.
 */
@OptIn(UnstableApi::class)
class CameraWatcher(
    private val context: Context,
    val camera: Camera,
    private val onChange: (state: String, recorder: RecorderStatus) -> Unit,
) {
    private val main = Handler(Looper.getMainLooper())
    private val thread = HandlerThread("watch").apply { start() }
    private val frames = Handler(thread.looper)
    private val tap = StreamTap()
    private var state = "connecting"
    private var recorderStatus = RecorderStatus()
    private val recorder = DetectionRecorder(context, camera, tap) {
        recorderStatus = it
        changed()
    }
    private var player: LivePlayer? = null
    private var reader: ImageReader? = null
    private var variant = Connections.variant(camera)
    private var failures = 0

    @Volatile
    private var stopped = false
    private var retryPending = false

    @Volatile
    private var lastFrame = 0L

    // Used only on the frames thread.
    private var detector: Detector? = null
    private var nextLook = 0L

    @Volatile
    private var detectionFailed = false

    init {
        connect()
        main.postDelayed(::checkAlive, CHECK_MS)
    }

    fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        disconnect()
        recorder.close()
        frames.post {
            detector?.close()
            detector = null
        }
        thread.quitSafely()
    }

    private fun set(newState: String) {
        if (state == newState) return
        state = newState
        changed()
    }

    private fun changed() {
        if (!stopped) onChange(state, recorderStatus)
    }

    private fun connect() {
        if (Connections.isRejected(camera)) {
            set("login rejected, edit the camera")
            return
        }
        lastFrame = SystemClock.elapsedRealtime()
        val stream = if (camera.record.hd) StreamType.MAIN else StreamType.SUB
        var opened: LivePlayer? = null
        opened = cameraPlayer(context, camera, stream, variant, tap, sound = false) {
            if (opened != null && opened === player && !retryPending) retry()
        }
        val created = opened.exo
        created.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val video = tracks.groups.firstOrNull { it.isSelected && it.type == C.TRACK_TYPE_VIDEO }
                    ?.getTrackFormat(0) ?: return
                if (reader == null) created.setVideoSurface(openReader(video.width, video.height).surface)
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_READY) {
                    failures = 0
                    Connections.worked(camera, variant)
                    if (!detectionFailed) set(WATCHING)
                }
                if (playbackState == Player.STATE_ENDED) retry()
            }

            override fun onPlayerError(error: PlaybackException) {
                variant = Connections.failed(camera, variant, error.cameraStatus())
                retry()
            }
        })
        player = opened
        created.prepare()
    }

    private fun disconnect() {
        player?.release()
        player = null
        val old = reader ?: return
        reader = null
        // Closed where its images are used, so that none is in use.
        frames.post { old.close() }
    }

    private fun retry() {
        if (stopped) return
        // Released later, because this may be running inside one of the player's own callbacks.
        val delay = (FIRST_RETRY_MS shl failures.coerceAtMost(5)).coerceAtMost(LAST_RETRY_MS)
        failures++
        retryPending = true
        set("reconnecting")
        main.removeCallbacks(reconnect)
        main.postDelayed(reconnect, delay)
    }

    private val reconnect = Runnable {
        retryPending = false
        disconnect()
        connect()
    }

    /** A lost network does not always end the stream, so watch for pictures too. */
    private fun checkAlive() {
        val silent = SystemClock.elapsedRealtime() - lastFrame > SILENCE_MS
        if (player != null && silent && !retryPending) retry()
        main.postDelayed(::checkAlive, CHECK_MS)
    }

    private fun openReader(width: Int, height: Int): ImageReader {
        val created = ImageReader.newInstance(
            width.takeIf { it > 0 } ?: 1920,
            height.takeIf { it > 0 } ?: 1080,
            ImageFormat.YUV_420_888,
            4,
        )
        created.setOnImageAvailableListener({ source ->
            try {
                source.acquireLatestImage()?.use(::look)
            } catch (e: RuntimeException) {
                // Some decoders hand out pictures in a form of their own that cannot be read.
                lastFrame = SystemClock.elapsedRealtime()
                fail(e)
            }
        }, frames)
        reader = created
        return created
    }

    /** Runs for every frame, so that the decoder always gets its buffers back. */
    private fun look(image: Image) {
        if (stopped) return
        val now = SystemClock.elapsedRealtime()
        lastFrame = now
        if (detectionFailed || now < nextLook) return
        nextLook = now + 1_000L / camera.detectRate.coerceAtMost(BACKGROUND_DETECT_RATE)
        try {
            val active = detector ?: Detector(context, camera.detectModel).also { detector = it }
            val size = active.model.inputSize
            val picture = image.toYuv()
            val wanted = camera.detectGroups.flatMap { it.names }.toSet()
            val objects = active.detect(bitmap(picture, size, size), camera.detectThreshold, camera.detectMax, wanted)
            recorder.onDetected(objects) { bitmap(picture, picture.width, picture.height) }
        } catch (e: Exception) {
            fail(e)
        } catch (_: OutOfMemoryError) {
            // Skip this picture. There may be room for the next one.
        }
    }

    private fun fail(e: Exception) {
        if (stopped || detectionFailed) return
        detectionFailed = true
        main.post { set("detection failed: ${e.message ?: e.javaClass.simpleName}") }
    }

    private fun bitmap(picture: YuvImage, width: Int, height: Int): Bitmap {
        val pixels = IntArray(width * height)
        picture.toArgb(pixels, width, height, camera.flipHorizontal, camera.flipVertical)
        return Bitmap.createBitmap(pixels, width, height, Bitmap.Config.ARGB_8888)
    }

    companion object {
        const val WATCHING = "watching"
        private const val BACKGROUND_DETECT_RATE = 2
        private const val FIRST_RETRY_MS = 3_000L
        private const val LAST_RETRY_MS = 60_000L
        private const val CHECK_MS = 15_000L
        private const val SILENCE_MS = 30_000L
    }
}

private fun Image.toYuv(): YuvImage {
    val (y, u, v) = planes.map { Plane(it.buffer, it.rowStride, it.pixelStride) }
    val crop = cropRect
    return YuvImage(y, u, v, crop.left, crop.top, crop.width(), crop.height())
}
