package com.bobsdevattic.ipcamera

import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.runtime.remember
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.Text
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
import androidx.compose.ui.unit.dp

@Composable
fun LiveViewScreen(camera: Camera, onBack: () -> Unit) {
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
            ) { Text("%.1f× · Reset".format(zoom.scale)) }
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
            TextButton(onClick = { detect = !detect }) { Text(if (detect) "Detect: on" else "Detect: off") }
            TextButton(onClick = { muted = !muted }) { Text(if (muted) "Unmute" else "Mute") }
        }
    }
}
