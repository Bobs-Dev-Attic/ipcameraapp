package com.bobsdevattic.ipcamera

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.text.format.Formatter
import android.widget.Toast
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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val WHEN = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
private const val THUMBNAIL_WIDTH = 320
private const val RELOAD_MS = 5_000L
private const val MEGABYTE = 1024L * 1024L

/** Shows the clips and photos that detections on all cameras saved on this phone. */
@Composable
fun SavedScreen(
    cameras: List<Camera>,
    onEdit: (Camera) -> Unit,
    onSaveClips: (Camera) -> Unit,
    onBack: () -> Unit,
) {
    var open by remember { mutableStateOf<OpenClip?>(null) }
    // Kept here, so that looking at a clip does not reset it.
    var filter by remember { mutableStateOf(ClipFilter()) }
    open?.let { item ->
        SavedViewer(item.file, cameras.find { it.id == item.file.cameraId }, item.others, onOpen = { open = item.copy(file = it) }) { open = null }
        return
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Text("Saved clips", style = MaterialTheme.typography.headlineMedium)
        }
        SavedList(cameras, null, filter, { filter = it }, onEdit, onSaveClips) { open = it }
    }
}

/** A file that is open, and those it was chosen from. */
data class OpenClip(val file: SavedFile, val others: List<SavedFile>)

/** Plays a clip or shows a photo that was saved on this phone. */
@Composable
fun SavedViewer(
    item: SavedFile,
    camera: Camera?,
    others: List<SavedFile> = emptyList(),
    onOpen: (SavedFile) -> Unit = {},
    actions: @Composable () -> Unit = {},
    onClose: () -> Unit,
) {
    BackHandler(onBack = onClose)
    val save = rememberGallerySave()
    val title = "${item.label}, ${item.time.format(WHEN)}"
    if (item.isClip) {
        val tape by produceState<Tape?>(null, item) {
            value = null
            value = withContext(Dispatchers.IO) { fileTape(item.file, durationOf(item.file)) }
        }
        val clips = remember(others) { others.filter { it.isClip }.sortedBy { it.time } }
        fun neighbor(later: Boolean): SavedFile? {
            val index = clips.indexOf(item)
            return if (index < 0) null else clips.getOrNull(if (later) index + 1 else index - 1)
        }
        val context = LocalContext.current.applicationContext
        tape?.let {
            RecordingPlayer(
                camera ?: Camera(name = "", host = ""),
                it,
                title,
                moments = emptyList(),
                onClose = onClose,
                onNeighbor = if (clips.size < 2) null else { later ->
                    val other = neighbor(later)
                    if (other != null) onOpen(other)
                    else Toast.makeText(context, if (later) "This is the newest clip" else "This is the oldest clip", Toast.LENGTH_SHORT).show()
                },
            ) {
                actions()
                IconAction(R.drawable.ic_download, "Save to Gallery", tint = Color.White) { save(item, camera?.name) }
            }
        }
    } else {
        PhotoViewer(item.file, title, onSave = { save(item, camera?.name) }, onClose)
    }
}

/** Copies a file to the Gallery and says how that went. The name is the camera's. */
@Composable
private fun rememberGallerySave(): (SavedFile, String?) -> Unit {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    return { item, name ->
        if (!busy) {
            busy = true
            scope.launch {
                // Finished even if the screen is closed, so that no half a file is left.
                val result = withContext(NonCancellable + Dispatchers.IO) { saveToGallery(context, item, name) }
                busy = false
                Toast.makeText(context, result, Toast.LENGTH_LONG).show()
            }
        }
    }
}

/** Lists what is saved on this phone, from [only] one camera or from all, and says what each camera saves. */
@Composable
fun SavedList(
    cameras: List<Camera>,
    only: Camera?,
    filter: ClipFilter,
    onFilter: (ClipFilter) -> Unit,
    onEdit: (Camera) -> Unit,
    onSaveClips: (Camera) -> Unit,
    onOpen: (OpenClip) -> Unit,
) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SavedFiles(context.applicationContext) }
    var saved by remember { mutableStateOf<List<SavedFile>?>(null) }
    var deleting by remember { mutableStateOf<SavedFile?>(null) }
    val save = rememberGallerySave()

    suspend fun load() {
        saved = withContext(Dispatchers.IO) { store.list().filter { only == null || it.cameraId == only.id } }
    }
    LaunchedEffect(only?.id) {
        // Background recording may add clips while the list is open.
        while (true) {
            load()
            delay(RELOAD_MS)
        }
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text("Delete this ${if (item.isClip) "clip" else "photo"} from ${item.time.format(WHEN)}?") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        withContext(Dispatchers.IO) { item.file.delete() }
                        load()
                    }
                }) { IconLabel(R.drawable.ic_delete, "Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { IconLabel(R.drawable.ic_close, "Keep") }
            },
        )
    }

    val list = saved
    val shown = remember(list, filter) { filter.apply(list.orEmpty()) }
    LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        items(if (only == null) cameras else listOf(only), key = { it.id }) { camera ->
            val used = remember(list) { list.orEmpty().filter { it.cameraId == camera.id }.sumOf { it.file.length() } }
            SavingState(camera, used, named = only == null, onEdit, onSaveClips)
        }
        item {
            when {
                list == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                list.isEmpty() -> Text("Nothing saved on this phone yet.")
                else -> Column {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        val size = remember(shown) {
                            Formatter.formatShortFileSize(context, shown.sumOf { it.file.length() })
                        }
                        val count = if (filter.count == 0) "${list.size} saved" else "${shown.size} of ${list.size} shown"
                        Text("$count, $size", Modifier.weight(1f), style = MaterialTheme.typography.bodySmall)
                        FilterButton(filter, list, if (only == null) cameras else emptyList(), onFilter)
                    }
                    if (shown.isEmpty()) Text("Nothing matches these filters.")
                }
            }
        }
        items(shown, key = { it.file.path }) { item ->
            Card(Modifier.fillMaxWidth().clickable { onOpen(OpenClip(item, shown)) }, border = BorderStroke(1.dp, DetectColor)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Thumbnail(item)
                    Column(Modifier.weight(1f).padding(8.dp)) {
                        Text(item.label.replaceFirstChar { it.uppercase() }, color = DetectColor)
                        val name = cameras.find { it.id == item.cameraId }?.name
                        if (only == null) {
                            Text(name ?: "Deleted camera", style = MaterialTheme.typography.bodySmall)
                        }
                        Text(item.time.format(WHEN), style = MaterialTheme.typography.bodySmall)
                        Row {
                            if (item.isClip) IconAction(R.drawable.ic_play_arrow, "Play") { onOpen(OpenClip(item, shown)) }
                            IconAction(R.drawable.ic_download, "Save to Gallery") { save(item, name) }
                            IconAction(R.drawable.ic_share, "Share") { share(context, item) }
                            IconAction(R.drawable.ic_delete, "Delete") { deleting = item }
                        }
                    }
                }
            }
        }
    }
}

/** What [camera] saves on this phone, with a button to start saving if it does not. */
@Composable
private fun SavingState(
    camera: Camera,
    used: Long,
    named: Boolean,
    onEdit: (Camera) -> Unit,
    onSaveClips: (Camera) -> Unit,
) {
    Column(Modifier.fillMaxWidth()) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                if (named) Text(camera.name)
                Text(savingState(camera), style = MaterialTheme.typography.bodySmall)
                if (camera.records || used > 0) {
                    Text(
                        "${used / MEGABYTE} of ${camera.record.limitMb} MB used. " +
                            "When full, new files replace the oldest.",
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            IconAction(R.drawable.ic_edit, "Edit camera") { onEdit(camera) }
        }
        if (!camera.records && !Pc.watches(camera.id)) {
            Button(onClick = { onSaveClips(camera) }) {
                IconLabel(R.drawable.ic_smartphone, "Save detections on this phone")
            }
        }
    }
}

/** Says whether detections on [camera] are saved, and if not, why. */
private fun savingState(camera: Camera): String {
    val what = if (camera.record.mode == RecordMode.PHOTO) "photos" else "video clips"
    return when {
        Pc.watches(camera.id) -> "The PC saves this camera's detections. This list has what the phone saved"
        camera.record.mode == RecordMode.OFF -> "Not saving: \"Save on this phone\" is set to Nothing"
        !camera.records -> "Not saving: detection is off"
        !camera.record.background -> "Saves $what while the camera is on screen"
        Watch.covers(camera) -> "Saves $what, also with the app closed (${Watch.states[camera.id]})"
        Watch.paused != null -> "Saves $what, also with the app closed (${Watch.paused})"
        else -> "Background recording is not working: ${Watch.states[camera.id] ?: "stopped"}"
    }
}

@Composable
private fun Thumbnail(item: SavedFile) {
    val picture by produceState<Bitmap?>(null, item) {
        value = withContext(Dispatchers.IO) { runCatching { thumbnail(item) }.getOrNull() }
    }
    Box(Modifier.width(112.dp).aspectRatio(16f / 9f).background(Color.Black)) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = null, modifier = Modifier.fillMaxSize()) }
    }
}

private fun durationOf(file: File): Long {
    val retriever = MediaMetadataRetriever()
    return try {
        retriever.setDataSource(file.path)
        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull() ?: 0
    } catch (_: RuntimeException) {
        // The player tells what is wrong with it.
        0
    } finally {
        retriever.release()
    }
}

private fun thumbnail(item: SavedFile): Bitmap? {
    if (!item.isClip) return decode(item.file, THUMBNAIL_WIDTH)
    val retriever = MediaMetadataRetriever()
    try {
        retriever.setDataSource(item.file.path)
        val frame = retriever.getFrameAtTime(0) ?: return null
        return Bitmap.createScaledBitmap(frame, THUMBNAIL_WIDTH, THUMBNAIL_WIDTH * frame.height / frame.width, true)
    } finally {
        retriever.release()
    }
}

/** Loads a photo no larger than needed to be at least [width] wide. */
private fun decode(file: File, width: Int): Bitmap? {
    val options = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    BitmapFactory.decodeFile(file.path, options)
    options.inSampleSize = (options.outWidth / width).coerceAtLeast(1)
    options.inJustDecodeBounds = false
    return BitmapFactory.decodeFile(file.path, options)
}

@Composable
private fun PhotoViewer(file: File, title: String, onSave: () -> Unit, onClose: () -> Unit) {
    val picture by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { decode(file, 1920) }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = title, modifier = Modifier.fillMaxSize()) }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back to saved clips", tint = Color.White, onClick = onClose)
            Text(title, Modifier.weight(1f), color = Color.White)
            IconAction(R.drawable.ic_download, "Save to Gallery", tint = Color.White, onClick = onSave)
        }
    }
}

private fun share(context: Context, item: SavedFile) {
    val uri = FileProvider.getUriForFile(context, "${context.packageName}.files", item.file)
    val send = Intent(Intent.ACTION_SEND)
        .setType(if (item.isClip) "video/mp4" else "image/jpeg")
        .putExtra(Intent.EXTRA_STREAM, uri)
        .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
    context.startActivity(Intent.createChooser(send, null))
}
