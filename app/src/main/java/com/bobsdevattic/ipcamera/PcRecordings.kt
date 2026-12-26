package com.bobsdevattic.ipcamera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.IOException
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)
private val WHEN = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
private const val HOUR_MS = 60 * 60_000L
private const val RELOAD_MS = 10_000L

/** What the PC recorded of [camera] on one day: detections, or everything by the hour. */
@Composable
fun PcRecordings(
    camera: Camera,
    day: LocalDate,
    everything: Boolean,
    onEverything: (Boolean) -> Unit,
    onOpen: (ServerEvent) -> Unit,
    onPlay: (List<ServerSegment>) -> Unit,
) {
    val client = Pc.client ?: return
    val scope = rememberCoroutineScope()
    var events by remember(day) { mutableStateOf<List<ServerEvent>?>(null) }
    var hours by remember(day) { mutableStateOf<List<List<ServerSegment>>?>(null) }
    var problem by remember(day) { mutableStateOf<String?>(null) }
    var deleting by remember { mutableStateOf<ServerEvent?>(null) }
    var round by remember { mutableIntStateOf(0) }

    LaunchedEffect(client, day, everything, round) {
        val from = millis(day.atStartOfDay())
        val to = millis(day.plusDays(1).atStartOfDay())
        while (true) {
            try {
                withContext(Dispatchers.IO) {
                    if (everything) hours = together(client.segments(camera.id, from, to), HOUR_MS).reversed()
                    else events = client.events(camera.id, from, to)
                }
                problem = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = if (e is NotPaired || e is WrongServer) e.message else "The PC does not answer. Is it on, and is this phone at home?"
            }
            delay(RELOAD_MS)
        }
    }

    deleting?.let { event ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text("Delete this detection from ${event.localTime.format(WHEN)} on the PC?") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { client.deleteEvent(event.id) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            problem = e.message
                        }
                        round++
                    }
                }) { IconLabel(R.drawable.ic_delete, "Delete") }
            },
            dismissButton = { TextButton(onClick = { deleting = null }) { IconLabel(R.drawable.ic_close, "Keep") } },
        )
    }

    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        FilterChip(selected = !everything, onClick = { onEverything(false) }, label = { Text("Detections") })
        FilterChip(selected = everything, onClick = { onEverything(true) }, label = { Text("Around the clock") })
    }
    problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    val list: List<Any>? = if (everything) hours else events
    if (list == null && problem == null) LinearProgressIndicator(Modifier.fillMaxWidth())
    if (list?.isEmpty() == true) Text(if (everything) "Nothing recorded on this day." else "Nothing detected on this day.")
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (everything) {
            items(hours.orEmpty(), key = { it.first().start }) { hour ->
                Card(Modifier.fillMaxWidth().clickable { onPlay(hour) }) {
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) {
                            Text("${localTime(hour.first().start).format(TIME)} – ${localTime(hour.last().end).format(TIME)}")
                            val minutes = hour.sumOf { it.end - it.start } / 60_000
                            Text(if (minutes < 1) "less than a minute" else "$minutes min", style = MaterialTheme.typography.bodySmall)
                        }
                        Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = "Play")
                    }
                }
            }
        } else {
            items(events.orEmpty(), key = { it.id }) { event ->
                Card(Modifier.fillMaxWidth().clickable { onOpen(event) }, border = BorderStroke(1.dp, DetectColor)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        EventPhoto(client, event, Modifier.width(112.dp).aspectRatio(16f / 9f))
                        Column(Modifier.weight(1f).padding(8.dp)) {
                            Text(event.message.replaceFirstChar { it.uppercase() }, color = DetectColor)
                            val state = (if (event.seconds > 0) ", ${event.seconds} s in view" else "") +
                                if (event.clip) "" else ", photo only so far"
                            Text(event.localTime.format(TIME) + state, style = MaterialTheme.typography.bodySmall)
                        }
                        IconAction(R.drawable.ic_delete, "Delete") { deleting = event }
                    }
                }
            }
        }
    }
}

@Composable
private fun EventPhoto(client: ServerClient, event: ServerEvent, modifier: Modifier) {
    val picture by produceState<Bitmap?>(null, event.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { client.photo(event.id).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        }
    }
    Box(modifier.background(Color.Black)) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize()) }
    }
}

/** Plays what the PC recorded around the clock on [day], beginning at [time]. */
@Composable
fun PcDayPlayer(camera: Camera, day: LocalDate, time: Long, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    var ready by remember(day, time) { mutableStateOf<Pair<Tape, List<Moment>>?>(null) }
    var problem by remember(day, time) { mutableStateOf<String?>(null) }
    LaunchedEffect(day, time) {
        val client = Pc.client
        val from = millis(day.atStartOfDay())
        val to = millis(day.plusDays(1).atStartOfDay())
        suspend fun load(client: ServerClient) = withContext(Dispatchers.IO) {
            client.segments(camera.id, from, to).sortedBy { it.start } to
                client.events(camera.id, from, to).map { Moment(it.time, it.label) }
        }
        try {
            if (client == null) throw IOException("This phone is not connected to a PC.")
            val (pieces, moments) = load(client)
            if (pieces.none { it.end > time }) throw IOException("The PC has no recording around the clock of this time. A new part is ready every minute.")
            ready = Tape(
                Reel(pieces, endsExact = true),
                source = { _, piece, _ -> pcSource(client, camera.id, piece) },
                start = time,
                clock = true,
                marks = { start, end -> withContext(Dispatchers.IO) { RecordedMarks(client.marks(camera.id, start, end)) } },
                news = if (day == LocalDate.now()) ({ load(client) }) else null,
                cut = { context, start, end, everywhere, onProgress ->
                    passingFile(context).also { Pc.export(camera.id, start, end, everywhere, it, onProgress) }
                },
                converts = true,
                missing = "The PC may be off, or it was deleted.",
            ) to moments
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = if (Pc.client == null || e is NotPaired || e is WrongServer || e.message?.startsWith("The PC") == true) e.message
            else "The PC does not answer. Is it on, and is this phone at home?"
        }
    }
    val (tape, moments) = ready ?: run {
        Column(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(8.dp)) {
            IconAction(R.drawable.ic_arrow_back, "Back", tint = Color.White, onClick = onClose)
            val said = problem
            if (said != null) Text(said, Modifier.padding(16.dp), color = Color.White) else LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        return
    }
    RecordingPlayer(camera, tape, camera.name, moments, onClose)
}

/** Fetches the clip of [event] from the PC and plays it like one that this phone saved. Without a clip, it shows the photo. */
@Composable
fun PcClipViewer(event: ServerEvent, camera: Camera?, onClose: () -> Unit) {
    BackHandler(onBack = onClose)
    val client = Pc.client
    var inRecording by remember(event.id) { mutableStateOf(false) }
    if (inRecording && camera != null) {
        PcDayPlayer(camera, event.localTime.toLocalDate(), event.time - LEAD_MS) { inRecording = false }
        return
    }
    var file by remember(event.id) { mutableStateOf<SavedFile?>(null) }
    var progress by remember(event.id) { mutableFloatStateOf(0f) }
    var problem by remember(event.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(event.id) {
        if (!event.clip) return@LaunchedEffect
        try {
            file = withContext(Dispatchers.IO) { Pc.download(event) { progress = it } }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = e.message ?: "The clip could not be loaded."
        }
    }
    file?.let {
        SavedViewer(it, camera, actions = {
            if (camera != null) IconAction(R.drawable.ic_schedule, "Show in the recording", tint = Color.White) { inRecording = true }
        }, onClose = onClose)
        return
    }
    Column(
        Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding().padding(8.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", tint = Color.White, onClick = onClose)
            Text("${event.message}, ${event.localTime.format(WHEN)}", color = Color.White)
        }
        if (client != null) EventPhoto(client, event, Modifier.fillMaxWidth().aspectRatio(16f / 9f))
        val said = problem
        when {
            said != null -> Text(said, color = MaterialTheme.colorScheme.error)
            event.clip -> {
                Text("Loading the clip from the PC", color = Color.White)
                LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
            }
            else -> Text("The clip will be ready in a minute or two.", color = Color.White)
        }
    }
}
