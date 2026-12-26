package com.bobsdevattic.ipcamera

import androidx.media3.datasource.DefaultDataSource
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView

/**
 * Plays one recording, trying each of its addresses in turn. [controls] replace the usual pause and
 * seek controls, and a tap on the picture hides them.
 */
@OptIn(UnstableApi::class)
@Composable
fun RecordingPlayer(
    camera: Camera,
    recording: Recording,
    title: String,
    onClose: () -> Unit,
    /** Where to read it, if not from the camera. */
    from: (() -> MediaSource)? = null,
    controls: (@Composable (player: Player, modifier: Modifier) -> Unit)? = null,
) {
    val context = LocalContext.current
    var choice by remember(recording) { mutableIntStateOf(0) }
    var position by remember(recording) { mutableLongStateOf(0L) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var showControls by remember { mutableStateOf(true) }

    LifecycleStartEffect(recording, choice) {
        error = null
        buffering = true
        val item = MediaItem.fromUri(recording.urls.getOrElse(choice) { "" })
        val source = if (from != null) {
            from()
        } else if (recording.urls[choice].startsWith("rtsp")) {
            RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(15_000).createMediaSource(item)
        } else {
            // The camera can take a while to prepare a file.
            val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(10_000).setReadTimeoutMs(30_000)
            ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context, http)).createMediaSource(item)
        }
        var ended = false
        val thread = PlaybackThread {
            if (!ended) {
                buffering = false
                error = "The camera sent something unexpected, so playback stopped."
            }
        }.apply { start() }
        val exo = ExoPlayer.Builder(context).setPlaybackLooper(thread.looper).build()
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
            }

            override fun onPlayerError(playbackError: PlaybackException) {
                buffering = false
                if (choice < recording.urls.lastIndex) choice++
                // Only the code is shown, because the full message can hold the address and login.
                else if (from != null) error = "This recording could not be played (${playbackError.errorCodeName})."
                else error = "This recording could not be played. There may be nothing recorded at this time, or " +
                    "the camera may not allow playback. (${playbackError.errorCodeName})"
            }
        })
        exo.setMediaSource(source, position)
        exo.playWhenReady = true
        exo.prepare()
        player = exo

        onStopOrDispose {
            position = exo.currentPosition
            player = null
            ended = true
            exo.release()
            thread.quitSafely()
        }
    }

    KeepScreenOn()

    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding(), contentAlignment = Alignment.Center) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                (LayoutInflater.from(it).inflate(R.layout.player_view, null) as PlayerView).apply {
                    useController = controls == null
                    // Flip the picture but not the controls.
                    videoSurfaceView?.scaleX = if (camera.flipHorizontal) -1f else 1f
                    videoSurfaceView?.scaleY = if (camera.flipVertical) -1f else 1f
                }
            },
            update = { it.player = player },
        )
        if (controls != null) {
            // On a layer of its own, because the player view takes the touches below it.
            Box(
                Modifier.fillMaxSize().clickable(
                    interactionSource = null,
                    indication = null,
                    onClickLabel = if (showControls) "Hide controls" else "Show controls",
                ) { showControls = !showControls },
            )
        }
        val problem = error
        if (problem != null) {
            Text(problem, Modifier.padding(24.dp), color = Color.White, textAlign = TextAlign.Center)
        } else if (buffering && controls == null) {
            CircularProgressIndicator()
        }
        Row(
            Modifier.align(Alignment.TopStart).padding(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            IconAction(R.drawable.ic_arrow_back, "Back to recordings", tint = Color.White, onClick = onClose)
            Text(title, color = Color.White)
        }
        val active = player
        if (controls != null && active != null && problem == null && showControls) {
            controls(active, Modifier.align(Alignment.BottomCenter))
        }
    }
}
