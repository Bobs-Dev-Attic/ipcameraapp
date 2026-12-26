package com.bobsdevattic.ipcamera

import android.graphics.Bitmap
import android.graphics.BitmapFactory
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
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.FilterChip
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

private val WHEN = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT)

/** The faces and license plates that the PC kept. */
@Composable
fun SightingsScreen(client: ServerClient, onBack: () -> Unit) {
    BackHandler(onBack = onBack)
    val scope = rememberCoroutineScope()
    var kind by rememberSaveable { mutableStateOf(ServerSighting.FACE) }
    var search by rememberSaveable { mutableStateOf("") }
    var list by remember(kind) { mutableStateOf<List<ServerSighting>?>(null) }
    var problem by remember { mutableStateOf<String?>(null) }
    var shown by remember { mutableStateOf<ServerSighting?>(null) }
    var round by remember { mutableIntStateOf(0) }

    LaunchedEffect(client, kind, search, round) {
        // Not for every letter that is typed.
        if (list != null) delay(300)
        while (true) {
            try {
                list = withContext(Dispatchers.IO) { client.sightings(kind, if (kind == ServerSighting.PLATE) search else "") }
                problem = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = e.message ?: "The PC does not answer."
            }
            delay(10_000)
        }
    }

    shown?.let { sighting ->
        AlertDialog(
            onDismissRequest = { shown = null },
            title = { if (sighting.text.isNotEmpty()) Text(sighting.text) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    SightingPhoto(client, sighting, Modifier.fillMaxWidth().aspectRatio(if (sighting.text.isEmpty()) 1f else 2f))
                    Text("${sighting.camera}, ${sighting.localTime.format(WHEN)}")
                }
            },
            confirmButton = { TextButton(onClick = { shown = null }) { IconLabel(R.drawable.ic_check, "Close") } },
            dismissButton = {
                TextButton(onClick = {
                    shown = null
                    scope.launch {
                        try {
                            withContext(Dispatchers.IO) { client.deleteSighting(sighting.id) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            problem = e.message
                        }
                        round++
                    }
                }) { IconLabel(R.drawable.ic_delete, "Delete") }
            },
        )
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Text("Faces and plates", style = MaterialTheme.typography.headlineMedium)
        }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            FilterChip(selected = kind == ServerSighting.FACE, onClick = { kind = ServerSighting.FACE }, label = { Text("Faces") })
            FilterChip(selected = kind == ServerSighting.PLATE, onClick = { kind = ServerSighting.PLATE }, label = { Text("License plates") })
        }
        if (kind == ServerSighting.PLATE) {
            OutlinedTextField(
                value = search,
                onValueChange = { search = it },
                label = { Text("Search a plate") },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.Characters, autoCorrectEnabled = false),
                modifier = Modifier.fillMaxWidth(),
            )
        }
        problem?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        val known = list
        if (known == null && problem == null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (known?.isEmpty() == true) {
            Text(
                if (kind == ServerSighting.PLATE && search.isNotBlank()) "No plate matches."
                else "Nothing yet. Switch this on for each camera on the PC's page, under Detection.",
            )
        }
        LazyVerticalGrid(
            GridCells.Adaptive(140.dp),
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            items(known.orEmpty(), key = { it.id }) { sighting ->
                Column(Modifier.clickable { shown = sighting }) {
                    SightingPhoto(client, sighting, Modifier.fillMaxWidth().aspectRatio(if (sighting.text.isEmpty()) 1f else 2f))
                    if (sighting.text.isNotEmpty()) Text(sighting.text, style = MaterialTheme.typography.titleMedium)
                    Text("${sighting.camera}, ${sighting.localTime.format(WHEN)}", style = MaterialTheme.typography.bodySmall)
                }
            }
        }
    }
}

@Composable
private fun SightingPhoto(client: ServerClient, sighting: ServerSighting, modifier: Modifier) {
    val picture by produceState<Bitmap?>(null, sighting.id) {
        value = withContext(Dispatchers.IO) {
            runCatching { client.sightingPhoto(sighting.id).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        }
    }
    val name = sighting.text.ifEmpty { "Face" }
    Box(modifier.background(Color.Black)) {
        picture?.let { Image(it.asImageBitmap(), contentDescription = name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit) }
    }
}
