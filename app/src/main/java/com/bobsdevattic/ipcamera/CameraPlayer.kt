package com.bobsdevattic.ipcamera

import android.content.Context
import androidx.annotation.OptIn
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
    private val variants = mutableMapOf<String, Int>()

    fun isRejected(camera: Camera): Boolean = camera.connection in rejected

    fun variant(camera: Camera): Int = variants[camera.id] ?: 0

    fun worked(camera: Camera, variant: Int) {
        rejected.remove(camera.connection)
        variants[camera.id] = variant
    }

    /** Takes note of a failure, and returns the path spelling to try next. */
    fun failed(camera: Camera, variant: Int, status: Int?): Int {
        if (status == 401) rejected.add(camera.connection)
        // The camera answered but refused the path: try its other spelling next time.
        val refusedPath = status != null && status != 401 && camera.customPath.isBlank()
        return if (refusedPath) (variant + 1) % camera.brand.variants else variant
    }
}

/** Makes a player for a camera's live stream, ready to be prepared. */
@OptIn(UnstableApi::class)
fun cameraPlayer(
    context: Context,
    camera: Camera,
    stream: StreamType,
    variant: Int,
    tap: StreamTap,
    sound: Boolean,
): ExoPlayer {
    val loadControl = DefaultLoadControl.Builder()
        .setBufferDurationsMs(camera.bufferMs, camera.bufferMs * 4, camera.bufferMs / 2, camera.bufferMs)
        .build()
    val player = ExoPlayer.Builder(context, tap.renderers(context)).setLoadControl(loadControl).build()
    if (!sound) {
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
    return player
}

/** The RTSP status behind a playback failure, if the camera sent one. */
fun PlaybackException.cameraStatus(): Int? =
    rtspStatus(generateSequence<Throwable>(this) { it.cause }.mapNotNull { it.message }.joinToString("\n"))
