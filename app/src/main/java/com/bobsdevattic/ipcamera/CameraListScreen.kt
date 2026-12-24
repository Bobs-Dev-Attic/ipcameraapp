package com.bobsdevattic.ipcamera

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

private const val PREVIEW_DETECT_RATE = 2

@Composable
fun CameraListScreen(
    updater: Updater,
    onUpdates: () -> Unit,
    onSaved: () -> Unit,
    cameras: List<Camera>,
    onAdd: () -> Unit,
    onFind: () -> Unit,
    onView: (Camera) -> Unit,
    onEdit: (Camera) -> Unit,
    onRecordings: (Camera) -> Unit,
    onDetect: (Camera, Boolean) -> Unit,
) {
    // Only runs on this screen, so an install never interrupts a live view.
    LaunchedEffect(Unit) { updater.checkOnLaunch() }
    KeepScreenOn(cameras.any { it.preview && it.records && !it.watched })

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text("Cameras", style = MaterialTheme.typography.headlineMedium)
                Text(versionLabel, style = MaterialTheme.typography.bodySmall)
            }
            Box {
                var open by remember { mutableStateOf(false) }
                IconAction(R.drawable.ic_more, "Menu") { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    listOf(
                        Triple(R.drawable.ic_add, "Add camera", onAdd),
                        Triple(R.drawable.ic_travel_explore, "Find cameras", onFind),
                        Triple(R.drawable.ic_photo_library, "Saved clips", onSaved),
                        Triple(R.drawable.ic_system_update, "App updates", onUpdates),
                    )
                        .forEach { (icon, label, action) ->
                            DropdownMenuItem(
                                text = { Text(label) },
                                leadingIcon = { Icon(painterResource(icon), contentDescription = null) },
                                onClick = {
                                    open = false
                                    action()
                                },
                            )
                        }
                }
            }
        }
        if (cameras.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No cameras yet. Use the menu at the top right to find or add one.")
            }
        } else {
                // Only the cards on screen play, normally on the lighter sub stream.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(300.dp),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(cameras, key = { it.id }) { camera ->
                    Card(Modifier.fillMaxWidth().clickable { onView(camera) }) {
                        if (camera.preview) Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                            CameraVideo(
                                // Several previews may run at once, so each looks at fewer frames.
                                camera.copy(detectRate = camera.detectRate.coerceAtMost(PREVIEW_DETECT_RATE)),
                                camera.previewStream,
                                Modifier.fillMaxSize(),
                                preview = true,
                                detect = camera.detect,
                            )
                            // The player view would otherwise swallow taps meant for the card.
                            Box(Modifier.matchParentSize().clickable { onView(camera) })
                        }
                        Row(
                            Modifier.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
                            verticalAlignment = Alignment.CenterVertically,
                        ) {
                            Column(Modifier.weight(1f)) {
                                Text(camera.name, style = MaterialTheme.typography.titleMedium)
                                Text(camera.host, style = MaterialTheme.typography.bodySmall)
                            }
                            if (camera.preview) {
                                IconAction(
                                    R.drawable.ic_center_focus_strong,
                                    if (camera.detect) "Turn object detection off" else "Turn object detection on",
                                    tint = if (camera.detect) DetectColor else null,
                                ) { onDetect(camera, !camera.detect) }
                            }
                            if (camera.hasRecordings) {
                                IconAction(R.drawable.ic_video_library, "Recordings") { onRecordings(camera) }
                            }
                            IconAction(R.drawable.ic_edit, "Edit camera") { onEdit(camera) }
                        }
                    }
                }
            }
        }
        updater.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}
