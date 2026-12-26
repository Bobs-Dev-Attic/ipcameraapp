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
import kotlin.math.ceil

/** Whether a change of the picture counts as a detection, whatever it is that changes. */
data class MotionSettings(
    val on: Boolean = false,
    /** The part of the picture that must change, from 0 to 1. */
    val size: Float = 0.01f,
    /** How much brighter or darker it must get, out of 255. */
    val strength: Int = 15,
    /** Leave out changes of the whole picture, as when the camera switches to night vision. */
    val ignoreWhole: Boolean = true,
) {
    companion object {
        /** From a cat far away to something right in front of the camera. */
        val SIZES = listOf(0.002f, 0.005f, 0.01f, 0.02f, 0.03f, 0.05f, 0.1f, 0.2f, 0.3f)
        val STRENGTHS = 5..60
        const val LABEL = "motion"

        /** Milliseconds between two looks at the picture. */
        const val INTERVAL_MS = 500L
    }
}

/** How much of the picture changed, from 0 to 1, and whether that was enough. */
data class MotionReading(val share: Float, val triggered: Boolean)

/** Decides which changes count. Give it small pictures like [MotionGate], every [MotionSettings.INTERVAL_MS]. */
class MotionTrigger(private val settings: MotionSettings, zone: Zone) {
    private val gate = MotionGate(settings.strength.toFloat()) { it !in zone.ignored }
    private val needed = ceil(settings.size * Zone.CELLS - 0.01f).toInt().coerceAtLeast(1)
    private var settling = 0

    fun look(pixels: IntArray): MotionReading {
        // The camera needs a moment to adjust to new light. Until then, each picture is the new normal.
        if (settling > 0) {
            settling--
            gate.restart()
        }
        val change = gate.look(pixels) ?: return NOTHING
        if (settings.ignoreWhole && change.everywhere > WHOLE * Zone.CELLS) {
            settling = SETTLE_LOOKS
            return NOTHING
        }
        return MotionReading(change.counting.toFloat() / Zone.CELLS, change.counting >= needed)
    }

    private companion object {
        val NOTHING = MotionReading(0f, false)
        const val WHOLE = 0.6f
        const val SETTLE_LOOKS = 6
    }
}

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
