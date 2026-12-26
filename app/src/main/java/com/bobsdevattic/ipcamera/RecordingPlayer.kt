package com.bobsdevattic.ipcamera

import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.LayoutInflater
import android.view.TextureView
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.annotation.OptIn
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.exoplayer.DefaultLoadControl
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.SeekParameters
import androidx.media3.exoplayer.rtsp.RtspMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val DAY = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)
private const val REFRESH_MS = 50L
private const val NEWS_MS = 30_000L
private const val BACK_BUFFER_MS = 10_000

/** What to play, and what is known about it. */
@OptIn(UnstableApi::class)
class Tape(
    val reel: Reel,
    /** Reads one of the files. The last number says which of the [ways] to try. */
    val source: (Context, ServerSegment, Int) -> MediaSource,
    val ways: Int = 1,
    /** Where to start. */
    val start: Long,
    /** Whether times are those of the clock, and not those since the start of a clip. */
    val clock: Boolean,
    /** Playing it backwards asks too much of cameras that send it bit by bit. */
    val canRewind: Boolean = true,
    /** Where objects were in a time, if the PC noted that. Otherwise the phone looks for them itself. */
    val marks: (suspend (from: Long, to: Long) -> RecordedMarks)? = null,
    /** Looks for what was recorded in the meantime. */
    val news: (suspend () -> Pair<List<ServerSegment>, List<Moment>>)? = null,
    /** Makes a file with a part of it. Blocks. */
    val cut: ((Context, from: Long, to: Long, everywhere: Boolean, onProgress: (Float) -> Unit) -> File)? = null,
    /** Whether a part can be converted to play everywhere. */
    val converts: Boolean = false,
    val missing: String = "It may have been deleted.",
)

/** Plays [tape] with all controls. A tap on the picture hides them. */
@OptIn(UnstableApi::class)
@Composable
fun RecordingPlayer(
    camera: Camera,
    tape: Tape,
    title: String,
    moments: List<Moment>,
    onClose: () -> Unit,
    /** Goes to the clip before or after, where each detection is one of its own. */
    onNeighbor: ((later: Boolean) -> Unit)? = null,
    actions: @Composable () -> Unit = {},
) {
    BackHandler(onBack = onClose)
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val reel = tape.reel
    var way by remember(tape) { mutableIntStateOf(0) }
    var at by remember(tape) { mutableLongStateOf(tape.start) }
    var active by remember { mutableStateOf<ReelPlayer?>(null) }
    var buffering by remember { mutableStateOf(true) }
    var error by remember { mutableStateOf<String?>(null) }
    var showControls by remember { mutableStateOf(true) }
    var zoom by remember { mutableStateOf(Zoom()) }
    var view by remember { mutableStateOf<PlayerView?>(null) }
    var newMoments by remember(tape) { mutableStateOf<List<Moment>?>(null) }
    var showObjects by remember { mutableStateOf(tape.marks != null) }

    LifecycleStartEffect(tape, way) {
        error = null
        buffering = true
        var ended = false
        val thread = PlaybackThread {
            if (!ended) {
                buffering = false
                error = "The camera sent something unexpected, so playback stopped."
            }
        }.apply { start() }
        val exo = ExoPlayer.Builder(context)
            .setPlaybackLooper(thread.looper)
            // Stepping back a little then needs nothing from the camera or PC.
            .setLoadControl(DefaultLoadControl.Builder().setBackBuffer(BACK_BUFFER_MS, true).build())
            .setSeekParameters(SeekParameters.EXACT)
            .build()
        exo.addListener(object : Player.Listener {
            override fun onPlaybackStateChanged(playbackState: Int) {
                buffering = playbackState == Player.STATE_BUFFERING
                if (playbackState == Player.STATE_READY) error = null
            }

            override fun onPlayerError(playbackError: PlaybackException) {
                buffering = false
                if (way < tape.ways - 1) way++
                // Only the code is shown, because the full message can hold the address and login.
                else error = "This recording could not be played. ${tape.missing} (${playbackError.errorCodeName})"
            }
        })
        val (index, position) = reel.find(at)
        exo.setMediaSources(reel.pieces.map { tape.source(context, it, way) }, index, position)
        exo.playWhenReady = true
        exo.prepare()
        val created = ReelPlayer(exo, reel, scope)
        active = created

        onStopOrDispose {
            created.refresh()
            at = created.now
            active = null
            ended = true
            created.close()
            exo.release()
            thread.quitSafely()
        }
    }

    LaunchedEffect(active) {
        while (true) {
            active?.refresh()
            delay(REFRESH_MS)
        }
    }

    LaunchedEffect(tape, active) {
        val news = tape.news ?: return@LaunchedEffect
        val player = active?.player ?: return@LaunchedEffect
        while (true) {
            delay(NEWS_MS)
            val (pieces, found) = try {
                news()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                continue
            }
            newMoments = found
            player.addMediaSources(reel.add(pieces).map { tape.source(context, it, way) })
        }
    }

    // What the PC noted, or what this phone sees in the picture now.
    var marks by remember(tape) { mutableStateOf<RecordedMarks?>(null) }
    var seen by remember(tape) { mutableStateOf<Detections?>(null) }
    val noted = tape.marks
    if (showObjects && noted != null) {
        val piece by remember(active) { derivedStateOf { active?.let { reel.piece(reel.find(it.now).first).start } } }
        LaunchedEffect(tape, piece) {
            val start = piece ?: return@LaunchedEffect
            val end = reel.piece(reel.find(start).first).end
            try {
                marks = noted(start - 15_000, end + 15_000)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                marks = null
            }
        }
    } else if (showObjects) {
        DetectionLoop(camera, view, active?.player, onResult = { seen = it }) {
            showObjects = false
            Toast.makeText(context.applicationContext, it, Toast.LENGTH_LONG).show()
        }
    }

    fun photo() {
        val size = active?.player?.videoSize ?: return
        val time = active?.now ?: return
        val surface = view?.videoSurfaceView as? TextureView
        val app = context.applicationContext
        val picture: Bitmap? = try {
            if (surface == null || size.width == 0) null
            else surface.getBitmap(size.width, size.height)?.let { flipped(it, camera.flipHorizontal, camera.flipVertical) }
        } catch (_: OutOfMemoryError) {
            null
        }
        scope.launch {
            val said = withContext(NonCancellable + Dispatchers.IO) {
                try {
                    val whole = if (tape.clock) localTime(time) else java.time.LocalDateTime.now()
                    picture?.let { SavedFiles(app).savePhoto(it, camera, SavedFile.SCREENSHOT, whole) }?.let { saveToGallery(app, it, camera.name) }
                } catch (e: Exception) {
                    e.message
                }
            }
            Toast.makeText(app, "Photo: ${said ?: "could not be saved"}", Toast.LENGTH_LONG).show()
        }
    }

    KeepScreenOn()

    Box(Modifier.fillMaxSize().background(Color.Black).clipToBounds(), contentAlignment = Alignment.Center) {
        // Zoom moves the picture and the boxes together; flip applies to the picture alone.
        Box(
            Modifier.fillMaxSize().graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.x
                translationY = zoom.y
            },
        ) {
            AndroidView(
                modifier = Modifier.fillMaxSize().graphicsLayer {
                    scaleX = if (camera.flipHorizontal) -1f else 1f
                    scaleY = if (camera.flipVertical) -1f else 1f
                },
                factory = {
                    (LayoutInflater.from(it).inflate(R.layout.player_view, null) as PlayerView)
                        .also { created -> view = created }
                },
                update = { it.player = active?.player },
            )
            if (showObjects) {
                if (noted == null) seen?.let { DetectionBoxes(it) } else NotedBoxes(marks, active, view)
            }
        }
        Box(
            Modifier.fillMaxSize()
                .onSizeChanged { zoom = Zoom() }
                .semantics {
                    onClick(if (showControls) "Hide controls" else "Show controls") {
                        showControls = !showControls
                        true
                    }
                }
                .pointerInput(Unit) {
                    detectTransformGestures { center, pan, factor, _ ->
                        zoom = zoom.transform(
                            factor, center.x - size.width / 2f, center.y - size.height / 2f, pan.x, pan.y,
                            size.width.toFloat(), size.height.toFloat(),
                        )
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(
                        // While it is loading there are no buttons yet, and the tap was meant for one.
                        onTap = { if (active != null) showControls = !showControls },
                        onDoubleTap = {
                            zoom = if (zoom.scale > 1f) Zoom() else Zoom().transform(
                                3f, it.x - size.width / 2f, it.y - size.height / 2f, 0f, 0f,
                                size.width.toFloat(), size.height.toFloat(),
                            )
                        },
                    )
                },
        )
        val problem = error
        if (problem != null) {
            Text(problem, Modifier.padding(24.dp), color = Color.White, textAlign = TextAlign.Center)
        } else if (buffering && active?.rewinding != true) {
            CircularProgressIndicator()
        }
        val playing = active
        if (showControls) {
            Row(
                Modifier.align(Alignment.TopStart).fillMaxWidth().background(Color.Black.copy(alpha = 0.4f)).safeDrawingPadding().padding(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                IconAction(R.drawable.ic_arrow_back, "Back to recordings", tint = Color.White, onClick = onClose)
                val day by remember(playing) { derivedStateOf { localTime(playing?.now ?: at).toLocalDate() } }
                Text(if (tape.clock) "$title, ${day.format(DAY)}" else title, Modifier.weight(1f), color = Color.White)
                actions()
            }
            if (playing != null) {
                PlayerControls(
                    playing,
                    tape,
                    camera,
                    newMoments ?: moments,
                    Modifier.align(Alignment.BottomCenter),
                    zoom = zoom.scale,
                    onWhole = { zoom = Zoom() },
                    showObjects = showObjects,
                    onShowObjects = {
                        showObjects = it
                        seen = null
                    },
                    onPhoto = ::photo,
                    onNeighbor = onNeighbor,
                )
            }
        }
    }
}

/** Kept apart, because the time changes all the while. */
@OptIn(UnstableApi::class)
@Composable
private fun NotedBoxes(marks: RecordedMarks?, playing: ReelPlayer?, view: PlayerView?) {
    val surface = view?.videoSurfaceView
    if (marks == null || playing == null || surface == null) return
    val boxes = marks.at(playing.now)
    if (boxes.isEmpty()) return
    DetectionBoxes(Detections(Found(boxes, emptyList()), IntSize(surface.width, surface.height), 0))
}

/** Plays a recording on the camera's memory card. */
@OptIn(UnstableApi::class)
fun cardTape(recording: Recording): Tape {
    val piece = ServerSegment(millis(recording.start), millis(recording.end))
    val streamed = recording.urls.any { it.startsWith("rtsp") }
    return Tape(
        Reel(listOf(piece)),
        source = { context, _, way ->
            val url = recording.urls[way]
            val item = MediaItem.fromUri(url)
            if (url.startsWith("rtsp")) {
                RtspMediaSource.Factory().setForceUseRtpTcp(true).setTimeoutMs(15_000).createMediaSource(item)
            } else {
                // The camera can take a while to prepare a file.
                val http = DefaultHttpDataSource.Factory().setConnectTimeoutMs(10_000).setReadTimeoutMs(30_000)
                ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context, http)).createMediaSource(item)
            }
        },
        ways = recording.urls.size,
        start = piece.start,
        clock = true,
        canRewind = !streamed,
        cut = if (streamed) null else { context, from, to, _, onProgress ->
            val whole = passingFile(context)
            try {
                loadRecording(recording.urls, whole, onProgress)
                passingFile(context).also { cutVideo(whole, it, from - piece.start, to - piece.start) }
            } finally {
                whole.delete()
            }
        },
        missing = "There may be nothing recorded at this time, or the camera may not allow playback.",
    )
}

/** Plays a clip on this phone. */
@OptIn(UnstableApi::class)
fun fileTape(file: File, durationMs: Long) = Tape(
    Reel(listOf(ServerSegment(0, durationMs.coerceAtLeast(1_000)))),
    source = { context, _, _ ->
        ProgressiveMediaSource.Factory(DefaultDataSource.Factory(context)).createMediaSource(MediaItem.fromUri(Uri.fromFile(file)))
    },
    start = 0,
    clock = false,
    cut = { context, from, to, _, _ -> passingFile(context).also { cutVideo(file, it, from, to) } },
)
