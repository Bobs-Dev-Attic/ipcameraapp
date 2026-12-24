package com.bobsdevattic.ipcamera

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
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

@Composable
fun CameraListScreen(
    updater: Updater,
    onUpdates: () -> Unit,
    cameras: List<Camera>,
    onAdd: () -> Unit,
    onView: (Camera) -> Unit,
    onEdit: (Camera) -> Unit,
) {
    // Only runs on this screen, so an install never interrupts a live view.
    LaunchedEffect(Unit) { updater.checkOnLaunch() }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Column {
            Text("Cameras", style = MaterialTheme.typography.headlineMedium)
            Text(versionLabel, style = MaterialTheme.typography.bodySmall)
        }
        if (cameras.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No cameras yet. Add one to start watching.")
            }
        } else {
            // Only the cards on screen play, each on the lighter sub stream.
            LazyVerticalGrid(
                columns = GridCells.Adaptive(300.dp),
                modifier = Modifier.weight(1f),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                items(cameras, key = { it.id }) { camera ->
                    Card(Modifier.fillMaxWidth().clickable { onView(camera) }) {
                        if (camera.preview) Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                            CameraVideo(camera, StreamType.SUB, Modifier.fillMaxSize(), preview = true)
                            // The player view would otherwise swallow taps meant for the card.
                            Box(Modifier.matchParentSize().clickable { onView(camera) })
                        }
                        Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                            Column(Modifier.weight(1f)) {
                                Text(camera.name, style = MaterialTheme.typography.titleMedium)
                                Text(camera.host, style = MaterialTheme.typography.bodySmall)
                            }
                            TextButton(onClick = { onEdit(camera) }) { Text("Edit") }
                        }
                    }
                }
            }
        }
        updater.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        TextButton(onClick = onUpdates) { Text("App updates") }
        Button(onClick = onAdd, modifier = Modifier.fillMaxWidth()) { Text("Add camera") }
    }
}
