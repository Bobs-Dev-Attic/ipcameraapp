package com.bobsdevattic.ipcamera

import android.view.TextureView
import android.view.LayoutInflater
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.C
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

/**
 * Cameras whose login was refused since the app started. Previews leave them alone until they are
 * edited, because cameras lock the account after repeated failures.
 */
private val rejectedLogins = mutableSetOf<Camera>()

/** The path spelling that last played for each camera, so it is tried first. */
private val workingVariants = mutableMapOf<String, Int>()

/**
 * Plays one camera's live stream, reconnecting after failures. A [preview] has no sound and does
 * not retry a refused login.
 */
@OptIn(UnstableApi::class)
@Composable
fun CameraVideo(
    camera: Camera,
    stream: StreamType,
    modifier: Modifier = Modifier,
    /** Applied to the picture only, not to the status messages over it. */
    videoModifier: Modifier = Modifier,
    muted: Boolean = true,
    preview: Boolean = false,
    /** Draws boxes around the objects found in the picture. */
    detect: Boolean = false,
    /** Called once a second with what the player reports, when wanted. */
    onStats: ((StreamStats) -> Unit)? = null,
) {
    val context = LocalContext.current
    val connection = camera.connection
    val tap = remember { StreamTap() }
    var attempt by remember { mutableIntStateOf(0) }
    var variant by remember(connection) { mutableIntStateOf(workingVariants[camera.id] ?: 0) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var rejected by remember { mutableStateOf(false) }

    // The player only exists while this is visible, so the camera is not streamed in the background.
    LifecycleStartEffect(connection, stream, attempt) {
        // Clear the last failure so that the same one happening again schedules another retry.
        error = null
        rejected = false
        var exo: ExoPlayer? = null
        if (preview && connection in rejectedLogins) {
            buffering = false
            rejected = true
            error = "Login rejected. Edit the camera."
        } else {
            val loadControl = DefaultLoadControl.Builder()
                .setBufferDurationsMs(camera.bufferMs, camera.bufferMs * 4, camera.bufferMs / 2, camera.bufferMs)
                .build()
            val created = ExoPlayer.Builder(context, tap.renderers(context)).setLoadControl(loadControl).build()
            created.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        error = null
                        rejectedLogins.remove(connection)
                        workingVariants[camera.id] = variant
                    }
                    if (playbackState == Player.STATE_ENDED) error = "The camera ended the stream."
                }

                override fun onPlayerError(playbackError: PlaybackException) {
                    buffering = false
                    val status = rtspStatus(causes(playbackError))
                    rejected = status == 401
                    if (rejected) rejectedLogins.add(connection)
                    // The camera answered but refused the path: try its other spelling next time.
                    if (status != null && !rejected && camera.customPath.isBlank()) {
                        variant = (variant + 1) % camera.brand.variants
                    }
                    error = describe(playbackError, status)
                }
            })
            if (preview) {
                created.trackSelectionParameters = created.trackSelectionParameters.buildUpon()
                    .setTrackTypeDisabled(C.TRACK_TYPE_AUDIO, true)
                    .build()
            }
            val source = RtspMediaSource.Factory()
                .setForceUseRtpTcp(!camera.preferUdp)
                .setTimeoutMs(10_000)
                .createMediaSource(MediaItem.fromUri(camera.rtspUrl(stream, variant)))
            created.setMediaSource(source)
            created.volume = if (muted) 0f else 1f
            created.playWhenReady = true
            buffering = true
            created.prepare()
            exo = created
            player = created
        }

        onStopOrDispose {
            player = null
            exo?.release()
        }
    }

    LaunchedEffect(player, muted) { player?.volume = if (muted) 0f else 1f }

    if (onStats != null) {
        val report by rememberUpdatedState(onStats)
        LaunchedEffect(player) {
            val active = player ?: return@LaunchedEffect
            val sampler = StatsSampler()
            while (true) {
                report(sampler.sample(active, attempt))
                delay(1_000)
            }
        }
    }

    // Keep retrying after a failure, for example when Wi-Fi drops or the camera reboots.
    LaunchedEffect(error) {
        if (error != null && !rejected) {
            delay(RETRY_DELAY_MS)
            attempt++
        }
    }

    var playerView by remember { mutableStateOf<PlayerView?>(null) }
    var detections by remember { mutableStateOf<Detections?>(null) }
    var detectionProblem by remember { mutableStateOf<String?>(null) }
    var recorder by remember { mutableStateOf<DetectionRecorder?>(null) }
    var recorderStatus by remember { mutableStateOf(RecorderStatus()) }
    val recording = detect && camera.record.mode != RecordMode.OFF
    // A clip is finished as soon as this is no longer visible, because the video stops then too.
    LifecycleStartEffect(recording, camera.id, camera.record, camera.flipHorizontal, camera.flipVertical) {
        val active = if (recording) DetectionRecorder(context, camera, tap) { recorderStatus = it } else null
        recorder = active
        onStopOrDispose {
            recorder = null
            active?.close()
            recorderStatus = RecorderStatus()
        }
    }
    if (detect) {
        DetectionLoop(
            camera,
            playerView,
            player,
            onResult = {
                detections = it
                if (it != null) {
                    val size = player?.videoSize
                    recorder?.onDetected(
                        it.objects,
                        playerView?.videoSurfaceView as? TextureView,
                        size?.width ?: 0,
                        size?.height ?: 0,
                    )
                }
            },
            onFailure = { detectionProblem = it },
        )
    }

    Box(modifier.background(Color.Black), contentAlignment = Alignment.Center) {
        // Zoom moves the picture and the boxes together; flip applies to the picture alone.
        Box(videoModifier.fillMaxSize()) {
            AndroidView(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = if (camera.flipHorizontal) -1f else 1f
                    scaleY = if (camera.flipVertical) -1f else 1f
                },
                factory = {
                    (LayoutInflater.from(it).inflate(R.layout.player_view, null) as PlayerView)
                        .also { view -> playerView = view }
                },
                update = { it.player = player },
            )
            if (detect) detections?.let { DetectionBoxes(it) }
        }
        if (detect) {
            // A problem is always shown, even with the count hidden.
            val count = detections
                ?.takeIf { camera.detectCount != CountPosition.HIDDEN }
                ?.let { "${it.objects.size} found · ${it.milliseconds} ms" }
            val summary = listOfNotNull(
                "● REC".takeIf { recorderStatus.recording },
                detectionProblem ?: count,
                recorderStatus.problem,
            ).joinToString(" · ")
            if (summary.isNotEmpty()) {
                Text(
                    summary,
                    color = Color.White,
                    style = MaterialTheme.typography.bodySmall,
                    modifier = Modifier
                        .align(
                            when (camera.detectCount) {
                                CountPosition.TOP_LEFT, CountPosition.HIDDEN -> Alignment.TopStart
                                CountPosition.TOP_RIGHT -> Alignment.TopEnd
                                CountPosition.BOTTOM_LEFT -> Alignment.BottomStart
                                CountPosition.BOTTOM_RIGHT -> Alignment.BottomEnd
                            },
                        )
                        .safeDrawingPadding()
                        // In full screen the upper corners start below the row of buttons.
                        .padding(top = if (preview) 0.dp else 48.dp)
                        .padding(8.dp)
                        .background(Color.Black.copy(alpha = 0.4f), RoundedCornerShape(4.dp))
                        .padding(horizontal = 6.dp, vertical = 2.dp),
                )
            }
        }
        Column(Modifier.padding(16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            val message = error
            val style =
                if (preview) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyLarge
            if (message != null) {
                Text(message, color = Color.White, style = style, textAlign = TextAlign.Center)
                if (!rejected) Text("Retrying…", color = Color.Gray, style = style)
            } else if (buffering) {
                CircularProgressIndicator()
            }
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
