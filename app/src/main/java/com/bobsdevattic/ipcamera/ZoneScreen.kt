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
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlin.math.ceil
import kotlin.math.roundToInt

private val IgnoredColor = Color(0x99B3261E)

private enum class Tool(val label: String) { IGNORE("Ignore"), WATCH("Watch"), LINE("Draw a line") }

/** Lets the user paint over the parts of [camera]'s picture where objects do not count, and draw lines to cross. */
@Composable
fun ZoneScreen(camera: Camera, onDone: (Zone, List<TripWire>) -> Unit, onCancel: () -> Unit) {
    var zone by remember { mutableStateOf(camera.zone) }
    var wires by remember { mutableStateOf(camera.wires) }
    var tool by remember { mutableStateOf(Tool.IGNORE) }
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
                ZonePainter(
                    camera,
                    zone,
                    wires,
                    drawing = tool == Tool.LINE,
                    onPaint = { x, y -> zone = zone.painted(x, y, ignore = tool == Tool.IGNORE) },
                    onWire = { if (wires.size < TripWire.MOST) wires = wires + it },
                )
            }
        }
    }
    val controls: @Composable (Modifier) -> Unit = { modifier ->
        Column(modifier, verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                when {
                    tool != Tool.LINE -> "Paint over the picture with your finger"
                    wires.size < TripWire.MOST -> "Drag across the picture to draw a line"
                    else -> "There can be ${TripWire.MOST} lines. Delete one to draw another"
                },
            )
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Tool.entries.forEach {
                    FilterChip(selected = tool == it, onClick = { tool = it }, label = { Text(it.label) })
                }
            }
            if (tool == Tool.LINE) {
                WireFields(wires) { wires = it }
            } else {
                FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedButton(onClick = { zone = Zone.NOTHING; tool = Tool.WATCH }) { Text("Ignore everything") }
                    OutlinedButton(onClick = { zone = Zone(); tool = Tool.IGNORE }) { Text("Watch everything") }
                }
            }
            Text(
                if (tool == Tool.LINE) {
                    "With a line, objects count only when they cross it, not when they are just in view. The arrows " +
                        "show which way counts. Put it where people and cars stay in view for a second or more on " +
                        "both sides. Motion and sounds do not need to cross a line."
                } else {
                    "Objects in the red parts save nothing and send no alerts. What matters is where an object touches " +
                        "the ground: the bottom of its box. Boxes are green if an object is in the zone, and gray if not. " +
                        "Motion detection leaves out the red parts too. Sounds count wherever they come from."
                },
                style = MaterialTheme.typography.bodySmall,
            )
            if (zone.isNothing) {
                Text("Now paint the parts to watch. Until then, no object counts.", color = MaterialTheme.colorScheme.error)
            }
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                IconAction(R.drawable.ic_close, "Cancel", onClick = onCancel)
                Button(modifier = Modifier.weight(1f), onClick = { onDone(zone, wires) }) {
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
                    if (tool == Tool.LINE) "Trip wires" else "Detection zone",
                    style = MaterialTheme.typography.headlineMedium,
                    modifier = Modifier.padding(16.dp),
                )
                picture(Modifier.fillMaxWidth())
                controls(Modifier.verticalScroll(rememberScrollState()).padding(16.dp))
            }
        }
    }
}

/** The direction of each line, and a button to delete it. */
@Composable
private fun WireFields(wires: List<TripWire>, onChange: (List<TripWire>) -> Unit) {
    wires.forEachIndexed { index, wire ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("${index + 1}")
            FlowRow(Modifier.weight(1f), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                CrossingWay.entries.forEach { way ->
                    FilterChip(
                        selected = wire.way == way,
                        onClick = { onChange(wires.mapIndexed { i, it -> if (i == index) it.copy(way = way) else it }) },
                        label = { Text(way.label) },
                    )
                }
            }
            IconAction(R.drawable.ic_delete, "Delete line ${index + 1}") {
                onChange(wires.filterIndexed { i, _ -> i != index })
            }
        }
    }
}

/**
 * Shows [zone] and [wires] over the picture. [onPaint] gets the touched points of the camera's own picture, or if
 * [drawing], [onWire] gets each finished line.
 */
@Composable
private fun ZonePainter(
    camera: Camera,
    zone: Zone,
    wires: List<TripWire>,
    drawing: Boolean,
    onPaint: (x: Float, y: Float) -> Unit,
    onWire: (TripWire) -> Unit,
) {
    val paint by rememberUpdatedState(onPaint)
    val finish by rememberUpdatedState(onWire)
    var unfinished by remember { mutableStateOf<TripWire?>(null) }
    val measurer = rememberTextMeasurer()
    Canvas(
        Modifier.fillMaxSize().pointerInput(camera.flipHorizontal, camera.flipVertical, drawing) {
            fun place(at: Offset) = camera.unflipped(
                (at.x / size.width).coerceIn(0f, 1f),
                (at.y / size.height).coerceIn(0f, 1f),
            )
            fun touch(at: Offset) {
                val (x, y) = place(at)
                paint(x, y)
            }
            if (drawing) {
                awaitEachGesture {
                    val down = awaitFirstDown()
                    down.consume()
                    val (x, y) = place(down.position)
                    var wire = TripWire(x, y, x, y)
                    while (true) {
                        val change = awaitPointerEvent().changes.find { it.id == down.id } ?: break
                        change.consume()
                        val (endX, endY) = place(change.position)
                        wire = wire.copy(endX = endX, endY = endY)
                        unfinished = wire
                        if (!change.pressed) break
                    }
                    unfinished = null
                    if (wire.length >= TripWire.SHORTEST) finish(wire)
                }
                return@pointerInput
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
        drawWires(camera, wires + listOfNotNull(unfinished), size, measurer)
    }
}

private val WireColor = Color(0xFFFFD54F)

/** Draws [camera]'s [wires] over a picture of [picture] pixels, with their numbers and arrows for the ways that count. */
fun DrawScope.drawWires(camera: Camera, wires: List<TripWire>, picture: Size, measurer: TextMeasurer) {
    fun shown(x: Float, y: Float): Offset {
        val (left, top) = camera.unflipped(x, y)
        return Offset(left * picture.width, top * picture.height)
    }
    val stroke = 3.dp.toPx()
    wires.forEachIndexed { index, wire ->
        val start = shown(wire.startX, wire.startY)
        val end = shown(wire.endX, wire.endY)
        val along = (end - start) / (end - start).getDistance().coerceAtLeast(1f)
        val middle = (start + end) / 2f
        drawLine(WireColor, start, end, stroke, StrokeCap.Round)
        // Straight away from the line, on its positive side.
        val across = Offset(-along.y, along.x).let {
            val (x, y) = camera.unflipped((middle.x + it.x) / picture.width, (middle.y + it.y) / picture.height)
            if (wire.side(x, y) < 0) -it else it
        }
        fun arrow(way: Offset) {
            val tip = middle + way * 22.dp.toPx()
            val wing = 7.dp.toPx()
            drawLine(WireColor, middle, tip, stroke, StrokeCap.Round)
            drawLine(WireColor, tip, tip - way * wing + along * wing, stroke, StrokeCap.Round)
            drawLine(WireColor, tip, tip - way * wing - along * wing, stroke, StrokeCap.Round)
        }
        if (wire.way != CrossingWay.BACK) arrow(across)
        if (wire.way != CrossingWay.FORWARD) arrow(-across)
        val number = measurer.measure(" ${index + 1} ", TextStyle(Color.Black, 12.sp, background = WireColor))
        drawText(
            number,
            topLeft = Offset(
                (start.x - number.size.width / 2).coerceIn(0f, (picture.width - number.size.width).coerceAtLeast(0f)),
                (start.y - number.size.height / 2).coerceIn(0f, (picture.height - number.size.height).coerceAtLeast(0f)),
            ),
        )
    }
}
