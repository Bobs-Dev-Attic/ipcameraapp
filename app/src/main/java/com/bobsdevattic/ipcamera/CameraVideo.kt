package com.bobsdevattic.ipcamera

import android.graphics.Bitmap
import android.widget.Toast
import androidx.compose.runtime.SideEffect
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
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.VideoSize
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay
import kotlin.math.roundToInt

private const val RETRY_DELAY_MS = 3_000L
private const val HEARD_SHOWN_MS = 4_000L

/** How long to wait for video. The player itself waits forever if a slow camera misses its time limit. */
private const val NO_VIDEO_MS = 25_000L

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
    /** For recording and taking pictures by hand, when wanted. */
    capture: LiveCapture? = null,
    /** Called once a second with what the player reports, when wanted. */
    onStats: ((StreamStats) -> Unit)? = null,
    /** Called with the width of the picture divided by its height, once that is known. */
    onAspect: ((Float) -> Unit)? = null,
) {
    val context = LocalContext.current
    val connection = camera.connection
    val tap = remember { StreamTap() }
    val sound = when {
        !preview -> Sound.PLAYED
        camera.needsSound -> Sound.RECORDED
        else -> Sound.NONE
    }
    var attempt by remember { mutableIntStateOf(0) }
    var variant by remember(connection) { mutableIntStateOf(Connections.variant(camera)) }
    var player by remember { mutableStateOf<ExoPlayer?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var rejected by remember { mutableStateOf(false) }

    // The player only exists while this is visible, so the camera is not streamed in the background.
    LifecycleStartEffect(connection, stream, sound, attempt) {
        // Clear the last failure so that the same one happening again schedules another retry.
        error = null
        rejected = false
        var live: LivePlayer? = null
        if (preview && Connections.isRejected(camera)) {
            buffering = false
            rejected = true
            error = "Login rejected. Edit the camera."
        } else {
            val opened = cameraPlayer(context, camera, stream, variant, tap, sound) {
                // Not after this player has been replaced.
                if (live != null) {
                    buffering = false
                    error = "The camera sent something unexpected."
                }
            }
            val created = opened.exo
            live = opened
            created.addListener(object : Player.Listener {
                override fun onPlaybackStateChanged(playbackState: Int) {
                    buffering = playbackState == Player.STATE_BUFFERING
                    if (playbackState == Player.STATE_READY) {
                        error = null
                        Connections.worked(camera, variant)
                        capture?.hasPlayed = true
                    }
                    if (playbackState == Player.STATE_ENDED) error = "The camera ended the stream."
                }

                override fun onVideoSizeChanged(videoSize: VideoSize) {
                    if (videoSize.width == 0 || videoSize.height == 0) return
                    onAspect?.invoke(videoSize.width * videoSize.pixelWidthHeightRatio / videoSize.height)
                }

                override fun onPlayerError(playbackError: PlaybackException) {
                    buffering = false
                    val status = playbackError.cameraStatus()
                    rejected = status == 401
                    variant = Connections.failed(camera, variant, status)
                    error = describe(playbackError, status)
                }
            })
            created.volume = if (muted) 0f else 1f
            buffering = true
            created.prepare()
            player = created
        }

        onStopOrDispose {
            player = null
            live?.release()
            live = null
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

    LaunchedEffect(player, buffering) {
        if (player == null || !buffering) return@LaunchedEffect
        delay(NO_VIDEO_MS)
        error = "No video arrives from the camera."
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
    // Background recording also covers the time the app is open, unless it is in trouble.
    val watched = Watch.covers(camera)
    val recording = (detect || camera.sounds.active || camera.motion.on) && (camera.record.mode != RecordMode.OFF || camera.alerts.on) && !watched
    val saving = if (watched) Watch.status[camera.id] ?: RecorderStatus() else recorderStatus
    // A clip is finished as soon as this is no longer visible, because the video stops then too.
    LifecycleStartEffect(recording, camera.id, camera.record, camera.alerts, camera.zone, camera.wires, camera.flipHorizontal, camera.flipVertical) {
        val active = if (recording) DetectionRecorder(context, camera, tap) { recorderStatus = it } else null
        recorder = active
        onStopOrDispose {
            recorder = null
            active?.close()
            recorderStatus = RecorderStatus()
        }
    }
    var heard by remember { mutableStateOf<List<Heard>>(emptyList()) }
    var soundProblem by remember { mutableStateOf<String?>(null) }
    // Previews leave it to the background recording. In full screen it is shown what is heard.
    val listening = camera.sounds.active && !(preview && watched)
    /** The whole picture as it is shown, without the zoom. */
    fun picture(): Bitmap? {
        val size = player?.videoSize ?: return null
        val view = playerView?.videoSurfaceView as? TextureView
        if (view == null || size.width == 0) return null
        return view.getBitmap(size.width, size.height)
            ?.let { frame -> flipped(frame, camera.flipHorizontal, camera.flipVertical) }
    }
    LifecycleStartEffect(listening, camera.id, camera.sounds) {
        val active = if (listening) {
            SoundListener(
                context,
                camera.sounds,
                tap,
                onHeard = {
                    heard = it
                    recorder?.onHeard(it, ::picture)
                },
                onProblem = { soundProblem = it },
            )
        } else {
            null
        }
        onStopOrDispose {
            active?.close()
            heard = emptyList()
            soundProblem = null
        }
    }
    LaunchedEffect(heard) {
        delay(HEARD_SHOWN_MS)
        heard = emptyList()
    }
    if (capture != null) {
        LifecycleStartEffect(capture, camera.id) {
            val app = context.applicationContext
            val active = LiveRecorder(app, camera, tap, { capture.recording = it }) {
                Toast.makeText(app, it, Toast.LENGTH_LONG).show()
            }
            capture.recorder = active
            onStopOrDispose {
                capture.recorder = null
                // Also keeps what was recorded so far.
                active.close()
            }
        }
        SideEffect { capture.picture = ::picture }
    }
    var motion by remember { mutableStateOf<MotionReading?>(null) }
    if (camera.motion.on && !(preview && watched)) {
        MotionLoop(camera, playerView, player) {
            motion = it
            if (it?.triggered == true) recorder?.onMotion(::picture)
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
                    recorder?.onDetected(it.found, ::picture)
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
            if (detect) detections?.let { DetectionBoxes(it, camera.takeUnless { preview }) }
        }
        if (detect || camera.sounds.active || camera.motion.on) {
            // A problem is always shown, even with the count hidden.
            val count = detections
                ?.takeIf { camera.detectCount != CountPosition.HIDDEN }
                ?.let { "${it.found.counting.size} found · ${it.milliseconds} ms" }
            val summary = listOfNotNull(
                "● REC".takeIf { saving.recording },
                (detectionProblem ?: count).takeIf { detect },
                // Helps to choose the settings.
                motion?.takeIf { camera.motion.on && !preview }
                    ?.let { "%.1f%% changed%s".format(it.share * 100, if (it.triggered) " ✓" else "") },
                heard.firstOrNull()?.let { "heard ${it.group.word} ${(it.score * 100).roundToInt()}%" },
                soundProblem ?: saving.note,
                saving.problem,
                if (camera.watched && !watched) "background: ${Watch.states[camera.id] ?: "stopped"}" else null,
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
