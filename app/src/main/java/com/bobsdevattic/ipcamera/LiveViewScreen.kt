package com.bobsdevattic.ipcamera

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

    val view = LocalView.current
    DisposableEffect(view) {
        view.keepScreenOn = true
        onDispose { view.keepScreenOn = false }
    }

    Box(Modifier.fillMaxSize()) {
        CameraVideo(camera, stream, Modifier.fillMaxSize(), muted = muted)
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
