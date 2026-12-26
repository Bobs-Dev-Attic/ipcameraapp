package com.bobsdevattic.ipcamera

import android.os.SystemClock
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.rememberUpdatedState
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.delay

/** Watches what [view] shows for changes, for as long as this is shown. [onReading] gets null if there is no picture. */
@OptIn(UnstableApi::class)
@Composable
fun MotionLoop(camera: Camera, view: PlayerView?, player: Player?, onReading: (MotionReading?) -> Unit) {
    val report by rememberUpdatedState(onReading)
    LaunchedEffect(camera.motion, camera.zone, view, player) {
        report(null)
        if (view == null || player == null) return@LaunchedEffect
        val trigger = MotionTrigger(camera.motion, camera.zone)
        val pixels = IntArray(MotionGate.WIDTH * MotionGate.HEIGHT)
        while (true) {
            val start = SystemClock.elapsedRealtime()
            val surface = view.videoSurfaceView as? TextureView
            val small = if (player.playbackState == Player.STATE_READY) {
                surface?.getBitmap(MotionGate.WIDTH, MotionGate.HEIGHT)
            } else {
                null
            }
            if (small == null) {
                report(null)
            } else {
                small.getPixels(pixels, 0, MotionGate.WIDTH, 0, 0, MotionGate.WIDTH, MotionGate.HEIGHT)
                small.recycle()
                report(trigger.look(pixels))
            }
            delay((MotionSettings.INTERVAL_MS - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(10))
        }
    }
}
