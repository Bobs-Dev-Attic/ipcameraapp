package com.bobsdevattic.ipcamera

import androidx.compose.ui.Alignment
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
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.util.concurrent.atomic.AtomicInteger
import kotlin.coroutines.cancellation.CancellationException

@Composable
fun FindScreen(cameras: List<Camera>, onPick: (FoundCamera) -> Unit, onBack: () -> Unit) {
    val own = remember { localNetwork()?.address?.hostAddress }
    var text by rememberSaveable { mutableStateOf(own?.substringBeforeLast('.')?.plus(".x") ?: "192.168.x.x") }
    // Null searches this network; anything else is a range the user asked for.
    var requested by remember { mutableStateOf<AddressRange?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var searching by remember { mutableStateOf(true) }
    var stopped by remember { mutableStateOf(false) }
    var total by remember { mutableIntStateOf(0) }
    var checked by remember { mutableIntStateOf(0) }
    var searched by remember { mutableStateOf<String?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    val found = remember { mutableStateMapOf<String, FoundCamera>() }
    val range = parseRange(text)

    fun start(target: AddressRange?) {
        requested = target
        stopped = false
        searching = true
        round++
    }

    LaunchedEffect(round, stopped) {
        // Stopping keeps what has been found so far.
        if (stopped) {
            searching = false
            return@LaunchedEffect
        }
        found.clear()
        problem = null
        searched = null
        total = 0
        checked = 0
        searching = true
        try {
            val counter = AtomicInteger()
            val target = requested
            val network = if (target == null) localNetwork() else null
            val results = when {
                target != null -> {
                    total = target.size
                    searched = "Searching $target."
                    searchRange(target, counter)
                }
                network != null -> {
                    val address = network.address.hostAddress.orEmpty()
                    val hosts = subnetHosts(address, network.prefix)
                    total = hosts.size
                    searched = "This phone is $address. Searching ${hosts.firstOrNull()} to ${hosts.lastOrNull()}."
                    findCameras(network, counter)
                }
                else -> null
            }
            if (results == null) {
                problem = "Connect to the Wi-Fi network the cameras are on, or enter a range."
            } else {
                val progress = launch {
                    while (true) {
                        checked = counter.get()
                        delay(500)
                    }
                }
                results.collect {
                    // A reply without a name must not erase one already known.
                    if (it.name != null || it.host !in found) found[it.host] = it
                }
                progress.cancel()
                checked = counter.get()
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            problem = "Search failed: ${e.message}"
        }
        searching = false
    }

    // A large range takes minutes, and the search ends if the screen sleeps.
    val view = LocalView.current
    DisposableEffect(searching) {
        view.keepScreenOn = searching
        onDispose { view.keepScreenOn = false }
    }

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Text("Find cameras", style = MaterialTheme.typography.headlineMedium)
        }
        OutlinedTextField(
            value = text,
            onValueChange = { text = it },
            label = { Text("Address range") },
            supportingText = {
                Text(
                    if (range == null) "Private addresses only, e.g. 192.168.x.x or 192.168.1.10-50"
                    else "${range.size} addresses" + if (range.size > 4_096) ", this takes a few minutes" else "",
                )
            },
            isError = range == null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
            modifier = Modifier.fillMaxWidth(),
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Button(enabled = range != null, onClick = { start(range) }) {
                IconLabel(R.drawable.ic_search, "Search range")
            }
            if (searching) {
                TextButton(onClick = { stopped = true }) { IconLabel(R.drawable.ic_stop, "Stop") }
            } else {
                TextButton(onClick = { start(null) }) {
                    IconLabel(R.drawable.ic_refresh, "This network")
                }
            }
        }
        if (searching && total > 0) {
            LinearProgressIndicator(progress = { checked.toFloat() / total }, modifier = Modifier.fillMaxWidth())
        }
        searched?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
        if (total > 0) Text("Checked $checked of $total", style = MaterialTheme.typography.bodySmall)
        problem?.let { Text(it) }
        if (!searching && problem == null && found.isEmpty()) {
            Text("No cameras found. Cameras plugged into a recorder's PoE ports are not visible here.")
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(found.values.sortedBy { parseAddress(it.host) }, key = { it.host }) {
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
    }
}
