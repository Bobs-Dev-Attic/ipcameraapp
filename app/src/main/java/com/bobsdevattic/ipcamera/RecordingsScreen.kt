package com.bobsdevattic.ipcamera

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import kotlin.concurrent.thread

private val TIME = DateTimeFormatter.ofLocalizedTime(FormatStyle.MEDIUM)
private val DAY = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM)

/** What detections on [camera] saved on this phone, and what is on its memory card, one day at a time. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RecordingsScreen(
    camera: Camera,
    onEdit: (Camera) -> Unit,
    onSaveClips: (Camera) -> Unit,
    onBack: () -> Unit,
) {
    var onCard by rememberSaveable { mutableStateOf(false) }
    // The card is only read once its tab has been opened.
    var cardWanted by remember { mutableStateOf(onCard) }
    var open by remember { mutableStateOf<SavedFile?>(null) }
    val source = remember(camera.connection, camera.webPort) { recordingSource(camera) }
    DisposableEffect(source) {
        // Logging out uses the network, and this screen's own coroutines are ending.
        onDispose { thread { source.close() } }
    }
    var day by remember { mutableStateOf(LocalDate.now()) }
    var round by remember { mutableIntStateOf(0) }
    var recordings by remember { mutableStateOf<List<Recording>>(emptyList()) }
    var loading by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var playing by remember { mutableStateOf<Recording?>(null) }
    // Each tab has its own, as the card knows much less about its recordings.
    var phoneFilter by remember { mutableStateOf(ClipFilter()) }
    var cardFilter by remember { mutableStateOf(ClipFilter()) }

    LaunchedEffect(source, day, round, cardWanted) {
        if (!cardWanted) return@LaunchedEffect
        loading = true
        message = null
        recordings = emptyList()
        try {
            recordings = withContext(Dispatchers.IO) { source.list(day) }
            if (recordings.isEmpty()) {
                message = "Nothing recorded on this day. If every day is empty, check that the camera has a " +
                    "memory card and that recording is on."
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: NoListing) {
            message = e.message
            if (camera.brand == CameraBrand.LOREX) recordings = hourSlots(camera, day, LocalDateTime.now())
        } catch (e: Exception) {
            message = e.message ?: "The recordings could not be loaded."
        }
        loading = false
    }

    open?.let {
        SavedViewer(it, camera) { open = null }
        return
    }

    playing?.let {
        BackHandler { playing = null }
        RecordingPlayer(
            camera,
            it,
            title = "${day.format(DAY)}, ${it.start.format(TIME)}",
            onClose = { playing = null },
        )
        return
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Column(Modifier.weight(1f)) {
                Text("Recordings", style = MaterialTheme.typography.headlineMedium)
                Text(camera.name, style = MaterialTheme.typography.bodySmall)
            }
            if (onCard) IconAction(R.drawable.ic_refresh, "Refresh", enabled = !loading) { round++ }
        }
        if (camera.hasRecordings) PrimaryTabRow(selectedTabIndex = if (onCard) 1 else 0) {
            Tab(
                selected = !onCard,
                onClick = { onCard = false },
                text = { Text("This phone") },
                icon = { Icon(painterResource(R.drawable.ic_smartphone), contentDescription = null) },
            )
            Tab(
                selected = onCard,
                onClick = {
                    onCard = true
                    cardWanted = true
                },
                text = { Text("Memory card") },
                icon = { Icon(painterResource(R.drawable.ic_sd), contentDescription = null) },
            )
        }
        if (!onCard) {
            SavedList(listOf(camera), camera, phoneFilter, { phoneFilter = it }, onEdit, onSaveClips) { open = it }
        } else {
            DayPicker(day) { day = it }
            if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
            message?.let { Text(it) }
            val shown = remember(recordings, cardFilter) {
                val matching = recordings.filter { cardFilter.matchesTime(it.start) }
                if (cardFilter.oldestFirst) matching.sortedBy { it.start } else matching.sortedByDescending { it.start }
            }
            if (recordings.isNotEmpty()) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    val count = if (cardFilter.count == 0) "${recordings.size}" else "${shown.size} of ${recordings.size}"
                    Text("$count recordings", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                    FilterButton(cardFilter, saved = null) { cardFilter = it }
                }
                if (shown.isEmpty()) Text("Nothing matches these filters.")
            }
            LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                items(shown, key = { it.start.toString() + it.end }) {
                    Card(Modifier.fillMaxWidth().clickable { playing = it }) {
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(painterResource(R.drawable.ic_sd), contentDescription = null)
                            Column(Modifier.weight(1f).padding(start = 16.dp)) {
                                Text("${it.start.format(TIME)} – ${it.end.format(TIME)}")
                                Text(duration(it), style = MaterialTheme.typography.bodySmall)
                            }
                            Icon(painterResource(R.drawable.ic_play_arrow), contentDescription = "Play")
                        }
                    }
                }
            }
        }
    }
}

private fun duration(recording: Recording): String {
    val seconds = Duration.between(recording.start, recording.end).seconds
    return if (seconds < 60) "$seconds s" else "${seconds / 60} min ${seconds % 60} s"
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun DayPicker(day: LocalDate, onDay: (LocalDate) -> Unit) {
    var choosing by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        IconAction(R.drawable.ic_chevron_left, "Day before") { onDay(day.minusDays(1)) }
        TextButton(onClick = { choosing = true }, modifier = Modifier.weight(1f)) {
            IconLabel(R.drawable.ic_calendar_month, day.format(DAY))
        }
        IconAction(R.drawable.ic_chevron_right, "Day after", enabled = day < LocalDate.now()) {
            onDay(day.plusDays(1))
        }
    }
    if (choosing) {
        PickDay(day, onDismiss = { choosing = false }) {
            onDay(it)
            choosing = false
        }
    }
}
