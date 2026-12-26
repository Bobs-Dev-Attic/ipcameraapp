package com.bobsdevattic.ipcamera

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.ceil
import kotlin.math.roundToInt

private val IgnoredColor = Color(0x99B3261E)

/** Lets the user paint over the parts of [camera]'s picture where objects do not count. */
@Composable
fun ZoneScreen(camera: Camera, onDone: (Zone) -> Unit, onCancel: () -> Unit) {
    var zone by remember { mutableStateOf(camera.zone) }
    var ignore by remember { mutableStateOf(true) }
    var aspect by remember { mutableFloatStateOf(16f / 9f) }
    BackHandler(onBack = onCancel)
    KeepScreenOn()

    val picture: @Composable (Modifier) -> Unit = { modifier ->
        Box(modifier, contentAlignment = Alignment.Center) {
            Box(Modifier.aspectRatio(aspect)) {
                CameraVideo(
                    // Shows which objects count, but saves and sends nothing.
                    camera.copy(
                        zone = zone,
                        detectRate = camera.detectRate.coerceAtMost(2),
                        detectCount = CountPosition.HIDDEN,
                        sounds = SoundSettings(),
                        motion = MotionSettings(),
                        record = RecordSettings(),
                        alerts = AlertSettings(),
                    ),
                    StreamType.SUB,
                    Modifier.fillMaxSize(),
                    preview = true,
                    detect = true,
                    onAspect = { aspect = it },
                )
                ZonePainter(camera, zone) { x, y -> zone = zone.painted(x, y, ignore) }
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Paint over the picture with your finger")
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilterChip(selected = ignore, onClick = { ignore = true }, label = { Text("Ignore") })
                FilterChip(selected = !ignore, onClick = { ignore = false }, label = { Text("Watch") })
            }
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = { zone = Zone.NOTHING; ignore = false }) { Text("Ignore everything") }
                OutlinedButton(onClick = { zone = Zone(); ignore = true }) { Text("Watch everything") }
            }
            Text(
                "Objects in the red parts save nothing and send no alerts. What matters is where an object touches " +
                    "the ground: the bottom of its box. Boxes are green if an object is in the zone, and gray if not. " +
                    "Motion detection leaves out the red parts too. Sounds count wherever they come from.",
                style = MaterialTheme.typography.bodySmall,
            )
            if (zone.isNothing) {
                Text("Now paint the parts to watch. Until then, no object counts.", color = MaterialTheme.colorScheme.error)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconAction(R.drawable.ic_close, "Cancel", onClick = onCancel)
                Button(modifier = Modifier.weight(1f), onClick = { onDone(zone) }) {
                    IconLabel(R.drawable.ic_check, "Done")
                }
            }
        }
    }

    BoxWithConstraints(Modifier.fillMaxSize().safeDrawingPadding()) {
        if (maxWidth > maxHeight) {
            Row(Modifier.fillMaxSize()) {
                picture(Modifier.weight(1f).align(Alignment.CenterVertically))
                controls(Modifier.width(260.dp).verticalScroll(rememberScrollState()).padding(16.dp))
            }
        } else {
            Column(Modifier.fillMaxSize()) {
                Text(
                    "Detection zone",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(16.dp),
                )
                picture(Modifier.fillMaxWidth().weight(1f, fill = false))
                controls(Modifier.padding(16.dp))
            }
        }
    }
}

/** Shows [zone] over the picture. [onPaint] gets the touched points of the camera's own picture. */
@Composable
private fun ZonePainter(camera: Camera, zone: Zone, onPaint: (x: Float, y: Float) -> Unit) {
    val paint by rememberUpdatedState(onPaint)
    Canvas(
        Modifier.fillMaxSize().pointerInput(camera.flipHorizontal, camera.flipVertical) {
            fun touch(at: Offset) {
                val (x, y) = camera.unflipped(at.x / size.width, at.y / size.height)
                paint(x, y)
            }
            awaitEachGesture {
                val down = awaitFirstDown()
                down.consume()
                var last = down.position
                touch(last)
                while (true) {
                    val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                    if (!change.pressed) break
                    change.consume()
                    // A quick finger skips cells, so fill the way it went.
                    val way = change.position - last
                    val steps = ceil(way.getDistance() / (size.width / Zone.COLUMNS).coerceAtLeast(1)).roundToInt()
                    for (step in 1..steps) touch(last + way * (step.toFloat() / steps))
                    last = change.position
                }
            }
        },
    ) {
        val width = size.width / Zone.COLUMNS
        val height = size.height / Zone.ROWS
        zone.ignored.forEach {
            val column = it % Zone.COLUMNS
            val row = it / Zone.COLUMNS
            val shownColumn = if (camera.flipHorizontal) Zone.COLUMNS - 1 - column else column
            val shownRow = if (camera.flipVertical) Zone.ROWS - 1 - row else row
            drawRect(IgnoredColor, Offset(shownColumn * width, shownRow * height), Size(width, height))
        }
    }
}
