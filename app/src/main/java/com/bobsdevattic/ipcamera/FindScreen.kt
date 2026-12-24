package com.bobsdevattic.ipcamera

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlin.coroutines.cancellation.CancellationException

@Composable
fun FindScreen(cameras: List<Camera>, onPick: (FoundCamera) -> Unit, onBack: () -> Unit) {
    var round by remember { mutableIntStateOf(0) }
    val found = remember { mutableStateMapOf<String, FoundCamera>() }
    var searching by remember { mutableStateOf(true) }
    var problem by remember { mutableStateOf<String?>(null) }
    var searched by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(round) {
        found.clear()
        problem = null
        searched = null
        searching = true
        try {
            val network = localNetwork()
            if (network == null) {
                problem = "Connect to the Wi-Fi network the cameras are on, then search again."
            } else {
                val own = network.address.hostAddress.orEmpty()
                val hosts = subnetHosts(own, network.prefix)
                searched = "This phone is $own. Searching ${hosts.firstOrNull()} to ${hosts.lastOrNull()}."
                findCameras(network).collect {
                    // A reply without a name must not erase one already known.
                    if (it.name != null || it.host !in found) found[it.host] = it
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = "Search failed: ${e.message}"
        }
        searching = false
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Text("Find cameras", style = MaterialTheme.typography.headlineMedium)
        if (searching) LinearProgressIndicator(Modifier.fillMaxWidth())
        searched?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        problem?.let { Text(it) }
        if (!searching && problem == null && found.isEmpty()) {
            Text("No cameras found. Cameras plugged into a recorder's PoE ports are not visible here.")
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(found.values.sortedBy { it.host.substringAfterLast('.').toIntOrNull() }, key = { it.host }) {
                val added = cameras.any { camera -> camera.host == it.host }
                Card(Modifier.fillMaxWidth().clickable { onPick(it) }) {
                    Column(Modifier.padding(16.dp)) {
                        Text(it.name ?: "Video device", style = MaterialTheme.typography.titleMedium)
                        Text(
                            if (added) "${it.host} · already added" else it.host,
                            style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
            }
        }
        TextButton(enabled = !searching, onClick = { round++ }) { Text("Search again") }
        TextButton(onClick = onBack) { Text("Back") }
    }
}
