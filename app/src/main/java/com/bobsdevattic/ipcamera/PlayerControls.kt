package com.bobsdevattic.ipcamera

import android.text.format.DateUtils
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)
private val SPEEDS = listOf(0.25f, 0.5f, 1f, 2f, 4f, 8f)
private const val JUMP_MS = 10_000L

/** A detection is shown from a little before. */
const val LEAD_MS = 3_000L

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun PlayerControls(
    playing: ReelPlayer,
    tape: Tape,
    camera: Camera,
    moments: List<Moment>,
    modifier: Modifier,
    zoom: Float,
    onWhole: () -> Unit,
    showObjects: Boolean,
    onShowObjects: (Boolean) -> Unit,
    onPhoto: () -> Unit,
    onNeighbor: ((later: Boolean) -> Unit)?,
) {
    val reel = tape.reel
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var kind by remember(tape) { mutableStateOf<String?>(null) }
    var cutting by remember(tape) { mutableStateOf(false) }
    var from by remember(tape) { mutableStateOf<Long?>(null) }
    var to by remember(tape) { mutableStateOf<Long?>(null) }
    var everywhere by remember { mutableStateOf(false) }
    var saving by remember { mutableStateOf(false) }
    var progress by remember { mutableFloatStateOf(0f) }
    var toldAt by remember { mutableLongStateOf(0L) }

    fun write(time: Long) = if (tape.clock) localTime(time).format(TIME) else DateUtils.formatElapsedTime(time / 1_000)
    fun tell(text: String) = Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    val kinds = remember(moments) { moments.flatMap { it.label.split(", ") }.filter { it.isNotBlank() }.distinct().sorted() }
    val wanted = remember(moments, kind) { moments.filter { kind == null || kind in it.label.split(", ") } }
    fun jump(later: Boolean) {
        if (onNeighbor != null) return onNeighbor(later)
        val moment = wanted.beside(playing.now, later, LEAD_MS)
        if (moment != null) {
            playing.seek(moment.time - LEAD_MS)
            playing.player.play()
        } else if (System.currentTimeMillis() - toldAt > 3_000) {
            toldAt = System.currentTimeMillis()
            tell(if (later) "There is no later detection here" else "There is no earlier detection here")
        }
    }

    fun save(cut: (android.content.Context, Long, Long, Boolean, (Float) -> Unit) -> java.io.File, start: Long, end: Long) {
        saving = true
        progress = 0f
        scope.launch {
            // Finished even if the screen is closed.
            val said = withContext(NonCancellable + Dispatchers.IO) {
                try {
                    val file = cut(context, start, end, everywhere) { progress = it }
                    try {
                        val time = if (tape.clock) localTime(start) else LocalDateTime.now()
                        val length = "${(end - start + 500) / 1_000} s"
                        saveToGallery(context, SavedFile(file, camera.id, time, "clip $length"), camera.name)
                    } finally {
                        file.delete()
                    }
                } catch (e: NotPaired) {
                    e.message
                } catch (e: Exception) {
                    "The clip could not be saved: ${e.message ?: e.javaClass.simpleName}"
                } catch (_: OutOfMemoryError) {
                    "The clip could not be saved: not enough memory"
                }
            }
            saving = false
            tell(said.orEmpty())
        }
    }

    Column(
        // A tap beside a button must not reach the picture, where it would hide all this.
        modifier.fillMaxWidth().pointerInput(Unit) { detectTapGestures { } }.background(Color.Black.copy(alpha = 0.6f)).safeDrawingPadding().padding(horizontal = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Clock(playing, ::write)
            if (zoom > 1f) TextButton(onClick = onWhole) { IconLabel(R.drawable.ic_zoom_out_map, "%.1f×".format(zoom)) }
        }
        Timeline(playing, wanted, if (cutting) from to to else null, ::write, tape.clock)
        val moves = @Composable {
            val canJump = onNeighbor != null || moments.isNotEmpty()
            val tint = if (canJump) Color.White else Color.Gray
            if (tape.canRewind) {
                IconAction(R.drawable.ic_fast_rewind, "Rewind", tint = if (playing.rewinding) DetectColor else Color.White) { playing.rewind() }
            }
            // A clip that is played alone is itself the detection.
            val jumps = onNeighbor != null || tape.clock
            if (jumps) IconAction(R.drawable.ic_skip_previous, "Detection before", enabled = canJump, tint = tint) { jump(false) }
            IconAction(R.drawable.ic_replay_10, "Back 10 seconds", tint = Color.White) { playing.seek(maxOf(reel.start, playing.now - JUMP_MS)) }
            val going = playing.playing || playing.rewinding
            IconAction(if (going) R.drawable.ic_pause else R.drawable.ic_play_arrow, if (going) "Pause" else "Play", tint = Color.White) {
                playing.toggle()
            }
            IconAction(R.drawable.ic_forward_10, "Forward 10 seconds", tint = Color.White) { playing.seek(playing.now + JUMP_MS) }
            if (jumps) IconAction(R.drawable.ic_skip_next, "Next detection", enabled = canJump, tint = tint) { jump(true) }
        }
        val tools = @Composable {
            IconAction(R.drawable.ic_chevron_left, "Picture before", tint = Color.White) { playing.step(false) }
            IconAction(R.drawable.ic_chevron_right, "Next picture", tint = Color.White) { playing.step(true) }
            Choice("${speedText(playing.speed)}×", SPEEDS.map { "${speedText(it)}×" }) { playing.changeSpeed(SPEEDS[it]) }
            if (kinds.size > 1) Choice(kind ?: "All", listOf("All") + kinds) { kind = if (it == 0) null else kinds[it - 1] }
            IconAction(
                if (showObjects) R.drawable.ic_visibility else R.drawable.ic_visibility_off,
                if (showObjects) "Stop marking objects" else "Mark objects",
                tint = if (showObjects) DetectColor else Color.White,
            ) { onShowObjects(!showObjects) }
            IconAction(R.drawable.ic_photo_camera, "Save photo", tint = Color.White, onClick = onPhoto)
            if (tape.cut != null) {
                IconAction(R.drawable.ic_content_cut, "Save a part", tint = if (cutting) DetectColor else Color.White) {
                    cutting = !cutting
                }
            }
        }
        BoxWithConstraints(contentAlignment = Alignment.Center) {
            // Side by side on a phone held sideways, where there is little height left for the picture.
            if (maxWidth >= 700.dp) {
                FlowRow(horizontalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
                    moves()
                    tools()
                }
            } else {
                Column(horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) { moves() }
                    FlowRow(horizontalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) { tools() }
                }
            }
        }
        val cut = tape.cut
        if (cutting && cut != null) {
            FlowRow(horizontalArrangement = Arrangement.Center, itemVerticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = {
                    from = playing.now
                    if ((to ?: Long.MAX_VALUE) <= playing.now) to = null
                }) { Text(from?.let { "Start ${write(it)}" } ?: "Set start") }
                TextButton(onClick = {
                    to = playing.now
                    if ((from ?: Long.MIN_VALUE) >= playing.now) from = null
                }) { Text(to?.let { "End ${write(it)}" } ?: "Set end") }
                if (tape.converts) {
                    FilterChip(selected = everywhere, onClick = { everywhere = !everywhere }, label = { Text("Plays everywhere", color = Color.White) })
                }
                // A single recording is short enough to save whole.
                val single = reel.pieces.size == 1
                val start = from ?: reel.start.takeIf { single }
                val end = to ?: reel.end.takeIf { single }
                TextButton(onClick = { if (start != null && end != null) save(cut, start, end) }, enabled = !saving && start != null && end != null) {
                    IconLabel(R.drawable.ic_download, "Save")
                }
            }
        }
        if (saving) {
            Text(if (progress > 0) "Saving the clip" else "Preparing the clip", color = Color.White)
            if (progress > 0) LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
    }
}

/** Kept apart, because the time changes all the while. */
@Composable
private fun Clock(playing: ReelPlayer, write: (Long) -> String) {
    val going = playing.playing || playing.rewinding
    val text by remember(playing, going) {
        derivedStateOf {
            val tenth = Math.floorMod(playing.now, 1_000L) / 100
            if (going) write(playing.now) else "${write(playing.now)} (.$tenth)"
        }
    }
    Text(text, color = Color.White)
}

private fun speedText(speed: Float) = when (speed) {
    0.25f -> "¼"
    0.5f -> "½"
    else -> "${speed.toInt()}"
}

@Composable
private fun Choice(chosen: String, all: List<String>, onChoose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        TextButton(onClick = { open = true }) { Text("$chosen ▾", color = Color.White) }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            all.forEachIndexed { index, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = {
                    open = false
                    onChoose(index)
                })
            }
        }
    }
}
