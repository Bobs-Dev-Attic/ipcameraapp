package com.bobsdevattic.ipcamera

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
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView

@Composable
fun LiveViewScreen(camera: Camera, onBack: () -> Unit, onRecordings: () -> Unit) {
    var stream by rememberSaveable { mutableStateOf(camera.liveStream) }
    var muted by rememberSaveable { mutableStateOf(!camera.soundOn) }

    var detect by rememberSaveable { mutableStateOf(camera.detect) }

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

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
            detect = detect,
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
        if (zoom.scale > 1f) {
            TextButton(
                onClick = { zoom = Zoom() },
                modifier = Modifier.align(Alignment.BottomCenter).safeDrawingPadding(),
            ) { IconLabel(R.drawable.ic_zoom_out_map, "%.1f×".format(zoom.scale)) }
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
                R.drawable.ic_center_focus_strong,
                if (detect) "Turn object detection off" else "Turn object detection on",
                tint = if (detect) DetectColor else Color.White,
            ) { detect = !detect }
            IconAction(
                if (muted) R.drawable.ic_volume_off else R.drawable.ic_volume_up,
                if (muted) "Turn sound on" else "Turn sound off",
                tint = Color.White,
            ) { muted = !muted }
            if (camera.hasRecordings) {
                IconAction(R.drawable.ic_video_library, "Recordings", tint = Color.White, onClick = onRecordings)
            }
        }
    }
}
