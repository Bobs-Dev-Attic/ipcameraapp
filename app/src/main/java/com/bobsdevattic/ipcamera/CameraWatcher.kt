package com.bobsdevattic.ipcamera

import androidx.media3.common.C
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.Tracks
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import java.util.concurrent.atomic.AtomicReference

/**
 * Streams one camera without showing it, detects objects, sounds and motion and records them. It reconnects after
 * failures until [stop]. Use it from the main thread.
 */
@OptIn(UnstableApi::class)
class CameraWatcher(
    private val context: Context,
    val camera: Camera,
    /** Look for objects only while something moves. */
    val onlyMotion: Boolean,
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
    private var reader: FrameReader? = null

    /** The size of the camera's pictures. */
    @Volatile
    private var pictureSize = VideoSize(1920, 1080)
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
    private val motion = MotionGate(counts = camera.zone::isNear)
    private var movedAt = 0L
    private val trigger = if (camera.motion.on) MotionTrigger(camera.motion, camera.zone) else null
    private var nextMotionLook = 0L

    @Volatile
    private var detectionFailed = false

    /** Sounds that the next picture is to be saved for. */
    private val heard = AtomicReference<List<Heard>?>()
    private var soundProblem: String? = null
    private val listener = if (camera.sounds.active) {
        SoundListener(context, camera.sounds, tap, heard::set) {
            soundProblem = it
            changed()
        }
    } else {
        null
    }

    init {
        connect()
        main.postDelayed(::checkAlive, CHECK_MS)
    }

    fun stop() {
        stopped = true
        main.removeCallbacksAndMessages(null)
        disconnect()
        listener?.close()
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
        if (!stopped) onChange(state, recorderStatus.copy(note = soundProblem))
    }

    private fun connect() {
        if (Connections.isRejected(camera)) {
            set("login rejected, edit the camera")
            return
        }
        lastFrame = SystemClock.elapsedRealtime()
        val stream = if (camera.record.hd) StreamType.MAIN else StreamType.SUB
        var opened: LivePlayer? = null
        opened = cameraPlayer(context, camera, stream, variant, tap, if (camera.needsSound) Sound.RECORDED else Sound.NONE) {
            if (opened != null && opened === player && !retryPending) retry()
        }
        val created = opened.exo
        created.addListener(object : Player.Listener {
            override fun onTracksChanged(tracks: Tracks) {
                val video = tracks.groups.firstOrNull { it.isSelected && it.type == C.TRACK_TYPE_VIDEO }
                    ?.getTrackFormat(0) ?: return
                if (video.width > 0 && video.height > 0) pictureSize = VideoSize(video.width, video.height)
                if (reader == null) created.setVideoSurface(openReader().surface)
            }

            override fun onVideoSizeChanged(videoSize: VideoSize) {
                if (videoSize.width > 0 && videoSize.height > 0) pictureSize = videoSize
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
        reader?.close()
        reader = null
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

    private fun openReader(): FrameReader = FrameReader(frames, ::look) {
        lastFrame = SystemClock.elapsedRealtime()
        fail(it)
    }.also { reader = it }

    /** Runs for every frame, so that the decoder always gets its buffers back. */
    private fun look(source: FrameReader) {
        if (stopped) return
        val now = SystemClock.elapsedRealtime()
        lastFrame = now
        heard.getAndSet(null)?.let { sounds ->
            try {
                recorder.onHeard(sounds) { pictureSize.let { bitmap(source, it.width, it.height) } }
            } catch (e: Exception) {
                fail(e)
            } catch (_: OutOfMemoryError) {
                // There may be room for the next one.
            }
        }
        if (trigger != null && now >= nextMotionLook) {
            nextMotionLook = now + MotionSettings.INTERVAL_MS
            try {
                if (trigger.look(small(source)).triggered) {
                    recorder.onMotion { pictureSize.let { bitmap(source, it.width, it.height) } }
                }
            } catch (e: Exception) {
                fail(e)
            } catch (_: OutOfMemoryError) {
                // There may be room for the next one.
            }
        }
        if (!camera.detect || detectionFailed || now < nextLook) return
        nextLook = now + 1_000L / camera.detectRate.coerceAtMost(BACKGROUND_DETECT_RATE)
        try {
            if (onlyMotion && !moving(source, now)) return
            val active = detector ?: Detector(context, camera.detectModel).also { detector = it }
            val size = active.model.inputSize
            recorder.onDetected(active.look(bitmap(source, size, size), camera)) { pictureSize.let { bitmap(source, it.width, it.height) } }
        } catch (e: Exception) {
            fail(e)
        } catch (_: OutOfMemoryError) {
            // Skip this picture. There may be room for the next one.
        }
    }

    /** Stays true for a few seconds after a movement, for what stops in view. */
    private fun moving(source: FrameReader, now: Long): Boolean {
        if (motion.moved(small(source))) movedAt = now
        return now - movedAt < MOTION_HOLD_MS
    }

    /** The picture as the camera sends it, small enough for [MotionGate]. */
    private fun small(source: FrameReader): IntArray {
        val small = source.bitmap(MotionGate.WIDTH, MotionGate.HEIGHT, flipHorizontal = false, flipVertical = false)
        val pixels = IntArray(MotionGate.WIDTH * MotionGate.HEIGHT)
        small.getPixels(pixels, 0, MotionGate.WIDTH, 0, 0, MotionGate.WIDTH, MotionGate.HEIGHT)
        small.recycle()
        return pixels
    }

    private fun fail(e: Exception) {
        if (stopped || detectionFailed) return
        detectionFailed = true
        main.post { set("detection failed: ${e.message ?: e.javaClass.simpleName}") }
    }

    private fun bitmap(source: FrameReader, width: Int, height: Int) =
        source.bitmap(width, height, camera.flipHorizontal, camera.flipVertical)

    companion object {
        const val WATCHING = "watching"
        private const val BACKGROUND_DETECT_RATE = 2
        private const val MOTION_HOLD_MS = 5_000L
        private const val FIRST_RETRY_MS = 3_000L
        private const val LAST_RETRY_MS = 60_000L
        private const val CHECK_MS = 15_000L
        private const val SILENCE_MS = 30_000L
    }
}
