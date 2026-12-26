package com.bobsdevattic.ipcamera

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.ui.unit.dp
import android.content.res.Configuration
import android.os.Handler
import android.os.Looper
import android.widget.Toast
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import androidx.compose.foundation.background
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier

private val RecordColor = Color(0xFFFF5252)

@Composable
fun LiveViewScreen(
    camera: Camera,
    onBack: () -> Unit,
    onEdit: (Camera) -> Unit,
    onRecordings: (Camera) -> Unit,
    onDetect: (Camera, Boolean) -> Unit,
    onListen: (Camera, Boolean) -> Unit,
    onMotion: (Camera, Boolean) -> Unit,
    onAlert: (Camera, Boolean) -> Unit,
    onBackground: (Camera, Boolean) -> Unit,
) {
    var stream by rememberSaveable { mutableStateOf(camera.liveStream) }
    var muted by rememberSaveable { mutableStateOf(!camera.soundOn) }

    val capture = remember { LiveCapture() }
    val actions = rememberCameraActions(onEdit, onRecordings, onDetect, onListen, onMotion, onAlert, onBackground)

    val controls = rememberPtzControls(camera, capture.hasPlayed)
    var showPad by rememberSaveable { mutableStateOf(false) }

    KeepScreenOn()

    var zoom by remember { mutableStateOf(Zoom()) }

    Box(Modifier.fillMaxSize().clipToBounds()) {
        CameraVideo(
            camera,
            stream,
            Modifier.fillMaxSize(),
            videoModifier = Modifier.graphicsLayer {
                scaleX = zoom.scale
                scaleY = zoom.scale
                translationX = zoom.x
                translationY = zoom.y
            },
            muted = muted,
            detect = camera.detect,
            capture = capture,
        )
        // Gestures go on a layer of their own, above the player view and below the buttons.
        Box(
            Modifier
                .fillMaxSize()
                .onSizeChanged { zoom = Zoom() }
                .pointerInput(Unit) {
                    detectTransformGestures { centroid, pan, factor, _ ->
                        zoom = zoom.transform(
                            factor,
                            centroid.x - size.width / 2f,
                            centroid.y - size.height / 2f,
                            pan.x,
                            pan.y,
                            size.width.toFloat(),
                            size.height.toFloat(),
                        )
                    }
                }
                .pointerInput(Unit) {
                    detectTapGestures(onDoubleTap = { tap ->
                        zoom = if (zoom.scale > 1f) {
                            Zoom()
                        } else {
                            Zoom().transform(
                                3f,
                                tap.x - size.width / 2f,
                                tap.y - size.height / 2f,
                                0f,
                                0f,
                                size.width.toFloat(),
                                size.height.toFloat(),
                            )
                        }
                    })
                },
        )
        // Beside the picture's middle when the phone is held sideways, below the picture otherwise.
        val sideways = LocalConfiguration.current.orientation == Configuration.ORIENTATION_LANDSCAPE
        Column(
            Modifier
                .align(if (sideways && showPad) Alignment.BottomEnd else Alignment.BottomCenter)
                .safeDrawingPadding(),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            if (zoom.scale > 1f) {
                TextButton(onClick = { zoom = Zoom() }) {
                    IconLabel(R.drawable.ic_zoom_out_map, "%.1f×".format(zoom.scale))
                }
            }
            if (controls != null && showPad) PtzPad(controls, camera)
        }
        Row(
            Modifier
                .align(Alignment.TopCenter)
                .safeDrawingPadding()
                .background(Color.Black.copy(alpha = 0.4f), CircleShape),
        ) {
            IconAction(R.drawable.ic_arrow_back, "Back", tint = Color.White, onClick = onBack)
            if (camera.customPath.isBlank()) {
                val hd = stream == StreamType.MAIN
                IconAction(
                    if (hd) R.drawable.ic_hd else R.drawable.ic_sd,
                    if (hd) "Showing HD. Switch to SD" else "Showing SD. Switch to HD",
                    tint = Color.White,
                ) { stream = if (hd) StreamType.SUB else StreamType.MAIN }
            }
            IconAction(
                if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up,
                if (muted) "Turn sound on" else "Turn sound off",
                tint = Color.White,
            ) { muted = !muted }
            IconAction(R.drawable.ic_photo_camera, "Save screenshot", tint = Color.White) { capture.screenshot() }
            IconAction(
                if (capture.recording) R.drawable.ic_stop else R.drawable.ic_fiber_manual_record,
                if (capture.recording) "Stop recording" else "Record",
                tint = RecordColor,
            ) { capture.toggleRecording() }
            if (controls != null) {
                IconAction(
                    R.drawable.ic_open_with,
                    if (showPad) "Hide move controls" else "Move camera",
                    tint = if (showPad) DetectColor else Color.White,
                ) { showPad = !showPad }
            }
            MoreMenu("Menu for ${camera.name}", actions(camera, true), tint = Color.White)
        }
        if (capture.recording) RecordingTime(Modifier.align(Alignment.TopCenter))
    }
}

/** Looks for motors once the camera has [played], and returns null while there are none. */
@Composable
private fun rememberPtzControls(camera: Camera, played: Boolean): PtzControls? {
    val app = LocalContext.current.applicationContext
    var controls by remember { mutableStateOf<PtzControls?>(null) }
    // Started and stopped with the screen, so that the camera never goes on moving without it.
    LifecycleStartEffect(camera.connection, camera.webPort, camera.ptz, played) {
        val search = lifecycleScope.launch {
            if (!camera.ptz || !played) return@launch
            val brand = Connections.learned[camera.id] ?: camera.brand
            val ptz = withContext(Dispatchers.IO) { PtzCameras.find(camera, brand) } ?: return@launch
            val main = Handler(Looper.getMainLooper())
            controls = PtzControls(ptz) { problem ->
                main.post { Toast.makeText(app, problem, Toast.LENGTH_LONG).show() }
            }
        }
        onStopOrDispose {
            search.cancel()
            controls?.close()
            controls = null
        }
    }
    return controls
}

/** Counts from when it appears, below the row of buttons and the detection count. */
@Composable
private fun RecordingTime(modifier: Modifier) {
    var seconds by remember { mutableIntStateOf(0) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(1_000)
            seconds++
        }
    }
    Text(
        "● REC %d:%02d".format(seconds / 60, seconds % 60),
        color = RecordColor,
        modifier = modifier
            .safeDrawingPadding()
            .padding(top = 88.dp)
            .background(Color.Black.copy(alpha = 0.6f), CircleShape)
            .padding(horizontal = 12.dp, vertical = 4.dp),
    )
}
