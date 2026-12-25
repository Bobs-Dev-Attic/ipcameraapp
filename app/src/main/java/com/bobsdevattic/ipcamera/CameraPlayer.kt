package com.bobsdevattic.ipcamera

import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import android.os.Process
import android.util.Log
import androidx.annotation.OptIn
import androidx.compose.runtime.mutableStateMapOf
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource

/** What was learned about each camera's connection since the app started. Main thread only. */
object Connections {
    /**
     * Cameras whose login was refused. Previews and background recording leave them alone until
     * they are edited, because cameras lock the account after repeated failures.
     */
    private val rejected = mutableSetOf<Camera>()

    /** The path spelling that last played for each camera, so it is tried first. */
    private val spellings = mutableMapOf<String, Spelling>()

    /** Brands that turned out to be another than the camera's settings say, by camera, until those are corrected. */
    val learned = mutableStateMapOf<String, CameraBrand>()

    fun isRejected(camera: Camera): Boolean = camera.connection in rejected

    fun variant(camera: Camera): Int = camera.spellings.indexOf(spellings[camera.id]).coerceAtLeast(0)

    fun worked(camera: Camera, variant: Int) {
        rejected.remove(camera.connection)
        if (camera.customPath.isNotBlank()) return
        val spelling = camera.spellings[variant]
        spellings[camera.id] = spelling
        if (spelling.brand != camera.brand) learned[camera.id] = spelling.brand
    }

    /** Takes note of a failure, and returns the path spelling to try next. */
    fun failed(camera: Camera, variant: Int, status: Int?): Int {
        if (status == 401) rejected.add(camera.connection)
        // The camera answered but refused the path: try its other spelling next time.
        val refusedPath = status != null && status != 401 && camera.customPath.isBlank()
        return if (refusedPath) (variant + 1) % camera.spellings.size else variant
    }
}

/**
 * The thread a player works on. The player's own thread would take the whole app down when a camera
 * sends a control message that the RTSP code does not expect. This one calls [onFailure] instead,
 * on the main thread, and the player is of no more use than after any other error.
 */
class PlaybackThread(private val onFailure: () -> Unit) : HandlerThread("playback", Process.THREAD_PRIORITY_AUDIO) {
    private val main = Handler(Looper.getMainLooper())

    override fun run() {
        try {
            super.run()
        } catch (e: RuntimeException) {
            recover(e)
        } catch (e: OutOfMemoryError) {
            recover(e)
        }
    }

    /** Goes on running, because releasing the player still needs its thread. */
    private fun recover(first: Throwable) {
        var error: Throwable? = first
        while (error != null) {
            Log.w("PlaybackThread", "Playback failed: ${CrashReports.redact(error.toString())}")
            main.post(onFailure)
            error = try {
                Looper.loop()
                null
            } catch (e: RuntimeException) {
                e
            } catch (e: OutOfMemoryError) {
                e
            }
        }
    }
}

/** A live player with the thread it runs on. */
class LivePlayer(val exo: ExoPlayer, private val thread: PlaybackThread) {
    fun release() {
        exo.release()
        thread.quitSafely()
    }
}

/** What a player does with the camera's sound. */
enum class Sound {
    /** Leaves it out of the stream. */
    NONE,

    /** Only hands it to recorders. */
    RECORDED,
    PLAYED,
}

/** Makes a player for a camera's live stream, ready to be prepared. */
@OptIn(UnstableApi::class)
fun cameraPlayer(
    context: Context,
    camera: Camera,
    stream: StreamType,
    variant: Int,
    tap: StreamTap,
    sound: Sound,
    onFailure: () -> Unit,
): LivePlayer {
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(camera.bufferMs, camera.bufferMs * 4, camera.bufferMs / 2, camera.bufferMs)
        .build()
    val thread = PlaybackThread(onFailure).apply { start() }
    val player = ExoPlayer.Builder(context, tap.renderers(context, silent = sound != Sound.PLAYED))
        .setLoadControl(loadControl)
        .setPlaybackLooper(thread.looper)
        .build()
    if (sound == Sound.NONE) {
        player.trackSelectionParameters = player.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
            .build()
    }
    val source = RtspMediaSource.Factory()
        .setForceUseRtpTcp(!camera.preferUdp)
        .setTimeoutMs(10_000)
        .createMediaSource(MediaItem.fromUri(camera.rtspUrl(stream, variant)))
    player.setMediaSource(source)
    player.playWhenReady = true
    return LivePlayer(player, thread)
}

/** The RTSP status behind a playback failure, if the camera sent one. */
fun PlaybackException.cameraStatus(): Int? =
    rtspStatus(generateSequence<Throwable>(this) { it.cause }.mapNotNull { it.message }.joinToString("\n"))
