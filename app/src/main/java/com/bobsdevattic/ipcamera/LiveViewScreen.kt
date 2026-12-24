package com.bobsdevattic.ipcamera

import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

private const val RETRY_DELAY_MS = 3_000L

@OptIn(UnstableApi::class)
@Composable
fun LiveViewScreen(camera: Camera, onBack: () -> Unit) {
    val context = LocalContext.current
    var stream by rememberSaveable { mutableStateOf(StreamType.SUB) }
    var muted by rememberSaveable { mutableStateOf(true) }
    var attempt by remember { mutableIntStateOf(0) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var rejected by remember { mutableStateOf(false) }

    // The player only exists while the screen is visible, so the camera is not streamed in the background.
    LifecycleStartEffect(camera, stream, attempt) {
        val loadControl = DefaultLoadControl.Builder()
            .setBufferDurationsMs(500, 2_000, 250, 500)
            .build()
        val exo = ExoPlayer.Builder(context).setLoadControl(loadControl).build()
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) error = null
                if (playbackState == Player.STATE_ENDED) error = "The camera ended the stream."
            }

            override fun onPlayerError(playbackError: PlaybackException) {
                buffering = false
                val status = rtspStatus(causes(playbackError))
                rejected = status == 401
                error = describe(playbackError, status)
            }
        })
        val source = RtspMediaSource.Factory()
            .setForceUseRtpTcp(true)
            .setTimeoutMs(10_000)
            .createMediaSource(MediaItem.fromUri(camera.rtspUrl(stream)))
        exo.setMediaSource(source)
        exo.volume = if (muted) 0f else 1f
        exo.playWhenReady = true
        buffering = true
        // Clear the last failure so that the same one happening again schedules another retry.
        error = null
        rejected = false
        exo.prepare()
        player = exo

        onStopOrDispose {
            player = null
            exo.release()
        }
    }

    LaunchedEffect(player, muted) { player?.volume = if (muted) 0f else 1f }

    // Keep retrying after a failure, for example when Wi-Fi drops or the camera reboots.
    // A rejected login is not retried: cameras lock the account after repeated failures.
    LaunchedEffect(error) {
        if (error != null && !rejected) {
            delay(RETRY_DELAY_MS)
            attempt++
        }
    }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        AndroidView(
            modifier = Modifier.fillMaxSize(),
            factory = {
                (LayoutInflater.from(it).inflate(R.layout.player_view, null) as PlayerView)
            },
            update = { it.player = player },
        )
        Column(Modifier.align(Alignment.Center).padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val message = error
            if (message != null) {
                Text(message, color = Color.White)
                if (!rejected) Text("Retrying…", color = Color.Gray)
            } else if (buffering) {
                CircularProgressIndicator()
            }
        }
        Row(
            Modifier.align(Alignment.TopCenter).safeDrawingPadding(),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            TextButton(onClick = onBack) { Text("Back") }
            if (camera.customPath.isBlank()) {
                TextButton(onClick = {
                    stream = if (stream == StreamType.SUB) StreamType.MAIN else StreamType.SUB
                }) { Text(stream.label) }
            }
            TextButton(onClick = { muted = !muted }) { Text(if (muted) "Unmute" else "Mute") }
        }
    }
}

private fun causes(error: PlaybackException): String =
    generateSequence<Throwable>(error) { it.cause }.mapNotNull { it.message }.joinToString("\n")

/** Turns a playback failure into advice, without echoing the URL, which holds the password. */
private fun describe(error: PlaybackException, status: Int?): String = when {
    status == 401 -> "The camera rejected the username or password. Go back and edit the camera."
    status == 404 -> "The camera has no stream at this path or channel."
    error.errorCode == PlaybackException.ERROR_CODE_DECODING_FAILED ||
        error.errorCode == PlaybackException.ERROR_CODE_DECODING_FORMAT_UNSUPPORTED ->
        "This phone could not decode the video. Try the sub stream, or set the camera to H.264."
    else -> "Could not connect. Check the IP address and port, and that this phone is on the camera's network. " +
        "(${error.errorCodeName})"
}
