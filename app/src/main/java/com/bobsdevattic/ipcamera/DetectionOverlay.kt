package com.bobsdevattic.ipcamera

import android.graphics.Bitmap
import android.graphics.Matrix
import android.os.SystemClock
import android.view.TextureView
import androidx.annotation.OptIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** What was found in the latest frame, and the size of the picture it was found in. */
data class Detections(val found: Found, val picture: IntSize, val milliseconds: Long)

/**
 * Looks at frames from [view] as often as the camera's settings ask, for as long as this is shown.
 * [onResult] gets null when there is nothing to draw, and [onFailure] a message if it cannot run.
 */
@OptIn(UnstableApi::class)
@Composable
fun DetectionLoop(
    camera: Camera,
    view: PlayerView?,
    player: Player?,
    onResult: (Detections?) -> Unit,
    onFailure: (String) -> Unit,
) {
    val context = LocalContext.current
    val zone by rememberUpdatedState(camera.zone)
    // Painting a zone must not load the model again and again.
    LaunchedEffect(camera.copy(zone = Zone(), wires = emptyList()), view, player) {
        onResult(null)
        if (view == null || player == null) return@LaunchedEffect
        var detector: Detector? = null
        try {
            withContext(Dispatchers.Default) { detector = Detector(context.applicationContext, camera.detectModel) }
            val active = detector ?: return@LaunchedEffect
            val size = active.model.inputSize
            val interval = 1_000L / camera.detectRate
            while (true) {
                val start = SystemClock.elapsedRealtime()
                val surface = view.videoSurfaceView as? TextureView
                val frame = if (player.playbackState == Player.STATE_READY) surface?.getBitmap(size, size) else null
                if (surface == null || frame == null) {
                    onResult(null)
                } else {
                    val picture = IntSize(surface.width, surface.height)
                    val found = withContext(Dispatchers.Default) {
                        // Detect on the picture as shown, so a flipped camera is seen the right way up.
                        val upright = flipped(frame, camera.flipHorizontal, camera.flipVertical)
                        active.look(upright, camera.copy(zone = zone))
                    }
                    onResult(Detections(found, picture, SystemClock.elapsedRealtime() - start))
                }
                delay((interval - (SystemClock.elapsedRealtime() - start)).coerceAtLeast(10))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            onFailure("Detection failed: ${e.message}")
        } catch (_: OutOfMemoryError) {
            onFailure("Detection stopped: not enough memory")
        } finally {
            detector?.close()
        }
    }
}

fun flipped(frame: Bitmap, horizontal: Boolean, vertical: Boolean): Bitmap {
    if (!horizontal && !vertical) return frame
    val matrix = Matrix().apply { setScale(if (horizontal) -1f else 1f, if (vertical) -1f else 1f) }
    return Bitmap.createBitmap(frame, 0, 0, frame.width, frame.height, matrix, false)
}

/** Marks detected objects, and the buttons that turn detection on. */
val DetectColor = Color(0xFF6EE7A0)

/** Marks objects outside the camera's zone. */
private val OutsideColor = Color(0xFFB0B0B0)

/** Draws boxes over a picture that is centered in this canvas, and the lines of [lined], if any. */
@Composable
fun DetectionBoxes(detections: Detections, lined: Camera? = null) {
    val measurer = rememberTextMeasurer()
    val style = TextStyle(color = Color.Black, fontSize = 12.sp)
    Canvas(Modifier.fillMaxSize()) {
        val picture = detections.picture
        if (picture.width == 0 || picture.height == 0) return@Canvas
        // Fitted anew, because the phone may have been turned since.
        val fit = minOf(size.width / picture.width, size.height / picture.height)
        val width = picture.width * fit
        val height = picture.height * fit
        val origin = Offset((size.width - width) / 2, (size.height - height) / 2)
        if (lined != null) translate(origin.x, origin.y) { drawWires(lined, lined.wires, Size(width, height), measurer) }
        fun draw(it: Detected, color: Color) {
            val corner = origin + Offset(it.left * width, it.top * height)
            drawRect(
                color,
                corner,
                Size((it.right - it.left) * width, (it.bottom - it.top) * height),
                style = Stroke(2.dp.toPx()),
            )
            val text = measurer.measure(if (it.score > 0) " ${it.name} ${(it.score * 100).toInt()}% " else " ${it.name} ", style.copy(background = color))
            drawText(
                text,
                topLeft = Offset(
                    corner.x.coerceIn(0f, (size.width - text.size.width).coerceAtLeast(0f)),
                    (corner.y - text.size.height).coerceAtLeast(0f),
                ),
            )
        }
        detections.found.outside.forEach { draw(it, OutsideColor) }
        detections.found.counting.forEach { draw(it, DetectColor) }
    }
}
