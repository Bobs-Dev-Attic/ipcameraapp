package com.bobsdevattic.ipcamera

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import java.time.ZoneId
import java.time.Instant

private val COLORS = listOf(
    Regex("flagged|plate|face") to Color(0xFFFF80AB),
    Regex("person") to DetectColor,
    Regex("car|truck|bus|motorcycle|bicycle") to Color(0xFF80D8FF),
    Regex("dog|cat|bird|horse|cow|sheep|bear") to Color(0xFFFFD54F),
    Regex("motion") to Color(0xFF8F8999),
)
private val OtherColor = Color(0xFFD0BCFF)
private const val SHORTEST_MS = 5_000f

/** Seconds that marks can be apart. */
private val STEPS = listOf(1, 2, 5, 10, 30, 60, 300, 600, 1_800, 3_600, 7_200, 21_600).map { it * 1_000L }

/**
 * What was recorded, with the current time in the middle. It is dragged to another time, and two fingers change how
 * much of it shows. A tap goes there.
 */
@Composable
fun Timeline(
    playing: ReelPlayer,
    moments: List<Moment>,
    cut: Pair<Long?, Long?>?,
    /** How a time is written. */
    write: (Long) -> String,
    /** Whether the times are those of a clock, so that marks belong on its full minutes. */
    clock: Boolean,
) {
    val reel = playing.reel
    var shown by rememberSaveable(clock) { mutableFloatStateOf((reel.end - reel.start).toFloat().coerceIn(SHORTEST_MS, 20 * 60_000f)) }
    val longest by rememberUpdatedState((reel.end - reel.start).toFloat().coerceAtLeast(SHORTEST_MS) * 1.1f)
    val measurer = rememberTextMeasurer(32)
    val offset = remember { if (clock) ZoneId.systemDefault().rules.getOffset(Instant.ofEpochMilli(reel.start)).totalSeconds * 1_000L else 0L }
    // The time is only read where it is drawn, so that nothing else is done again while it runs.
    Canvas(
        Modifier.fillMaxWidth().height(56.dp)
            .semantics {
                val now = playing.now
                contentDescription = "Timeline"
                stateDescription = write(now)
                progressBarRangeInfo = ProgressBarRangeInfo(
                    (now - reel.start).toFloat().coerceIn(0f, (reel.end - reel.start).toFloat()),
                    0f..(reel.end - reel.start).toFloat(),
                )
                setProgress {
                    playing.seek(reel.start + it.toLong())
                    true
                }
            }
            .pointerInput(playing) {
                detectTransformGestures { _, pan, zoom, _ ->
                    shown = (shown / zoom).coerceIn(SHORTEST_MS, longest)
                    if (pan.x != 0f) playing.follow(playing.now - (pan.x / size.width * shown).toLong())
                }
            }
            .pointerInput(playing) {
                detectTapGestures { playing.seek(playing.now + ((it.x / size.width - 0.5f) * shown).toLong()) }
            },
    ) {
        val now = playing.now
        val from = now - (shown / 2).toLong()
        val to = now + (shown / 2).toLong()
        fun x(time: Long) = (time - from) / shown * size.width
        val top = 22.dp.toPx()
        val bar = 22.dp.toPx()
        clipRect {
            val step = STEPS.firstOrNull { it / shown * size.width > 64.dp.toPx() } ?: STEPS.last()
            var tick = Math.floorDiv(from + offset, step) * step - offset
            while (tick <= to) {
                if (tick >= reel.start - step && (clock || tick >= 0)) {
                    drawLine(Color.Gray, Offset(x(tick), top - 5.dp.toPx()), Offset(x(tick), top + bar), 1.dp.toPx())
                    val text = measurer.measure(write(tick), TextStyle(color = Color.LightGray, fontSize = 11.sp))
                    drawText(text, topLeft = Offset(x(tick) - text.size.width / 2f, 0f))
                }
                tick += step
            }
            for (index in reel.pieces.indices) {
                val piece = reel.piece(index)
                if (piece.end < from || piece.start > to) continue
                drawRect(Color(0xFF6B6478), Offset(x(piece.start), top), Size((piece.end - piece.start) / shown * size.width + 1, bar))
            }
            for (moment in moments) {
                if (moment.time !in from..to) continue
                val color = COLORS.firstOrNull { it.first.containsMatchIn(moment.label) }?.second ?: OtherColor
                drawRect(color, Offset(x(moment.time) - 1.5.dp.toPx(), top), Size(3.dp.toPx(), bar))
            }
            if (cut != null) {
                val left = x(cut.first ?: cut.second ?: now)
                val right = x(cut.second ?: maxOf(now, cut.first ?: now))
                drawRect(Color(0x66FFFFFF), Offset(left, top - 3.dp.toPx()), Size((right - left).coerceAtLeast(2f), bar + 6.dp.toPx()))
            }
            drawLine(Color.White, Offset(size.width / 2, top - 6.dp.toPx()), Offset(size.width / 2, size.height), 2.dp.toPx())
        }
    }
}
