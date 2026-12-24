package com.bobsdevattic.ipcamera

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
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
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val WHEN = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM)
private const val THUMBNAIL_WIDTH = 320

/** Shows the clips and photos that detections saved on this phone. */
@Composable
fun SavedScreen(cameras: List<Camera>, onEdit: (Camera) -> Unit, onBack: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val store = remember { SavedFiles(context.applicationContext) }
    var saved by remember { mutableStateOf<List<SavedFile>?>(null) }
    var open by remember { mutableStateOf<SavedFile?>(null) }
    var deleting by remember { mutableStateOf<SavedFile?>(null) }
    LaunchedEffect(Unit) { saved = withContext(Dispatchers.IO) { store.list() } }

    fun cameraOf(item: SavedFile) = cameras.find { it.id == item.cameraId }

    open?.let { item ->
        BackHandler { open = null }
        val title = "${item.label}, ${item.time.format(WHEN)}"
        if (item.isClip) {
            val recording = remember(item) {
                Recording(item.time, item.time, listOf(Uri.fromFile(item.file).toString()))
            }
            RecordingPlayer(cameraOf(item) ?: Camera(name = "", host = ""), recording, title) { open = null }
        } else {
            PhotoViewer(item.file, title) { open = null }
        }
        return
    }

    deleting?.let { item ->
        AlertDialog(
            onDismissRequest = { deleting = null },
            text = { Text("Delete this ${if (item.isClip) "clip" else "photo"} from ${item.time.format(WHEN)}?") },
            confirmButton = {
                TextButton(onClick = {
                    deleting = null
                    scope.launch {
                        saved = withContext(Dispatchers.IO) {
                            item.file.delete()
                            store.list()
                        }
                    }
                }) { IconLabel(R.drawable.ic_delete, "Delete") }
            },
            dismissButton = {
                TextButton(onClick = { deleting = null }) { IconLabel(R.drawable.ic_close, "Keep") }
            },
        )
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        val list = saved
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Column {
                Text("Saved clips", style = MaterialTheme.typography.headlineMedium)
                if (!list.isNullOrEmpty()) {
                    val size = remember(list) { Formatter.formatShortFileSize(context, list.sumOf { it.file.length() }) }
                    Text("${list.size} on this phone, $size", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
        if (list == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else if (list.isEmpty()) {
            Text("Nothing saved yet. What each camera saves is set on its Detect tab.")
        }
        LazyColumn(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(cameras, key = { it.id }) { camera ->
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(camera.name)
                        Text(savingState(camera), style = MaterialTheme.typography.bodySmall)
                    }
                    IconAction(R.drawable.ic_edit, "Edit camera") { onEdit(camera) }
                }
            }
            items(list.orEmpty(), key = { it.file.path }) { item ->
                Card(Modifier.fillMaxWidth().clickable { open = item }) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Thumbnail(item)
                        Column(Modifier.weight(1f).padding(8.dp)) {
                            Text(item.label.replaceFirstChar { it.uppercase() })
                            Text(cameraOf(item)?.name ?: "Deleted camera", style = MaterialTheme.typography.bodySmall)
                            Text(item.time.format(WHEN), style = MaterialTheme.typography.bodySmall)
                        }
                        IconAction(R.drawable.ic_share, "Share") { share(context, item) }
                        IconAction(R.drawable.ic_delete, "Delete") { deleting = item }
                    }
                }
            }
        }
    }
}

/** Says whether detections on [camera] are saved, and if not, why. */
private fun savingState(camera: Camera): String {
    val what = if (camera.record.mode == RecordMode.PHOTO) "photos" else "video clips"
    return when {
        camera.record.mode == RecordMode.OFF -> "Not saving: \"Save on this phone\" is set to Nothing"
        !camera.detect -> "Not saving: detection is off"
        !camera.record.background -> "Saves $what while the camera is on screen"
        Watch.covers(camera) -> "Saves $what, also with the app closed (${Watch.states[camera.id]})"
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
private fun PhotoViewer(file: File, title: String, onClose: () -> Unit) {
    val picture by produceState<Bitmap?>(null, file) {
        value = withContext(Dispatchers.IO) { decode(file, 1920) }
    }
    Box(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = title, modifier = Modifier.fillMaxSize()) }
        Row(Modifier.padding(8.dp), verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back to saved clips", tint = Color.White, onClick = onClose)
            Text(title, color = Color.White)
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
