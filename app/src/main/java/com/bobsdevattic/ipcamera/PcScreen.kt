package com.bobsdevattic.ipcamera

import android.Manifest
import android.os.Build
import android.text.format.Formatter
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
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
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val DOWNLOADS = "https://github.com/Bobs-Dev-Attic/ipcameraapp/releases/latest"

/** Connects this phone with the server on a Windows PC, and says which cameras the PC records. */
@Composable
fun PcScreen(cameras: List<Camera>, onChange: (Camera) -> Unit, onBack: () -> Unit) {
    var sightings by rememberSaveable { mutableStateOf(false) }
    val client = Pc.client
    if (sightings && client != null) {
        SightingsScreen(client) { sightings = false }
        return
    }
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            IconAction(R.drawable.ic_arrow_back, "Back", onClick = onBack)
            Text("Windows server", style = MaterialTheme.typography.headlineMedium)
        }
        if (client == null) PairForm() else Connected(client, cameras, onChange) { sightings = true }
    }
}

@Composable
private fun PairForm() {
    val scope = rememberCoroutineScope()
    var host by rememberSaveable { mutableStateOf("") }
    var code by rememberSaveable { mutableStateOf("") }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf<String?>(null) }

    fun run(task: suspend () -> Unit) {
        busy = true
        message = null
        scope.launch {
            try {
                task()
            } catch (e: CancellationException) {
                throw e
            } catch (e: java.net.ConnectException) {
                message = "Nothing answers at this address. Check that the PC is on and on the same network."
            } catch (e: java.net.SocketTimeoutException) {
                message = "Nothing answers at this address. Check that the PC is on and on the same network."
            } catch (e: Exception) {
                message = e.message ?: "That did not work."
            }
            busy = false
        }
    }

    Text(
        "A PC that is always on can record all cameras around the clock and do the detection. This phone then uses " +
            "almost no battery for it, and gets the alerts from the PC.",
    )
    Text("1. On the PC, install IPCameraServer-Setup.exe from")
    Text(DOWNLOADS, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.bodySmall)
    Text("2. On its page, choose Connect a phone, and enter what it shows:")
    OutlinedTextField(
        value = host,
        onValueChange = { host = it },
        label = { Text("Address of the PC") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Uri, autoCorrectEnabled = false),
        trailingIcon = {
            IconAction(R.drawable.ic_search, "Find the PC", enabled = !busy) {
                run {
                    val found = withContext(Dispatchers.IO) { findServers() }
                    if (found.isNotEmpty()) host = found.first()
                    message = when (found.size) {
                        0 -> "No PC with the server was found on this Wi-Fi."
                        1 -> null
                        else -> "Several were found: ${found.joinToString()}"
                    }
                }
            }
        },
        modifier = Modifier.fillMaxWidth(),
    )
    OutlinedTextField(
        value = code,
        onValueChange = { code = it },
        label = { Text("Code") },
        placeholder = { Text("XXXX-XXXX-XXXX") },
        singleLine = true,
        keyboardOptions = KeyboardOptions(
            capitalization = KeyboardCapitalization.Characters,
            keyboardType = KeyboardType.Password,
            autoCorrectEnabled = false,
        ),
        modifier = Modifier.fillMaxWidth(),
    )
    if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
    message?.let { Text(it, color = MaterialTheme.colorScheme.error) }
    Button(
        enabled = !busy && host.isNotBlank() && Pairing.isComplete(code),
        onClick = {
            run {
                val link = withContext(Dispatchers.IO) { ServerClient.pair(host.trim(), code, "${Build.MANUFACTURER} ${Build.MODEL}") }
                Pc.connect(link)
            }
        },
    ) { IconLabel(R.drawable.ic_check, "Connect") }
}

@Composable
private fun Connected(client: ServerClient, cameras: List<Camera>, onChange: (Camera) -> Unit, onSightings: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var state by remember(client) { mutableStateOf<ServerState?>(null) }
    var problem by remember(client) { mutableStateOf<String?>(null) }
    var round by remember { mutableIntStateOf(0) }
    var changing by remember { mutableStateOf<String?>(null) }
    var leaving by remember { mutableStateOf(false) }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}

    LaunchedEffect(client, round) {
        while (true) {
            try {
                state = withContext(Dispatchers.IO) { client.state() }
                problem = null
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                problem = if (e is NotPaired || e is WrongServer) e.message else "The PC does not answer. Is it on, and is this phone at home?"
            }
            delay(5_000)
        }
    }

    if (leaving) {
        AlertDialog(
            onDismissRequest = { leaving = false },
            text = { Text("Disconnect from ${client.link.name}? The PC goes on recording, but this phone no longer sees it.") },
            confirmButton = {
                TextButton(onClick = {
                    leaving = false
                    Pc.disconnect()
                }) { IconLabel(R.drawable.ic_close, "Disconnect") }
            },
            dismissButton = { TextButton(onClick = { leaving = false }) { IconLabel(R.drawable.ic_check, "Stay") } },
        )
    }

    val known = state
    Text("Connected to ${client.link.name}", color = MaterialTheme.colorScheme.primary)
    if (known != null) {
        val used = Formatter.formatShortFileSize(context, known.usedBytes)
        val limit = Formatter.formatShortFileSize(context, known.limitBytes)
        Text("Version ${known.version}, $used of $limit used", style = MaterialTheme.typography.bodySmall)
        if (known.version != BuildConfig.VERSION_NAME) {
            Text(
                "This app is version ${BuildConfig.VERSION_NAME}. If something does not work, install the newest version on both.",
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
    (problem ?: known?.problem)?.let { Text(it, color = MaterialTheme.colorScheme.error) }

    Text("Recorded by the PC", style = MaterialTheme.typography.titleMedium)
    if (cameras.isEmpty()) Text("Add a camera to the app first.")
    for (camera in cameras) {
        Column {
            Toggle(camera.name, Pc.watches(camera.id)) { on ->
                if (changing == null) {
                    changing = camera.id
                    scope.launch {
                        val handed = if (on) camera.onPc() else camera
                        try {
                            withContext(Dispatchers.IO) { Pc.setWatched(handed, on) }
                            if (on) onChange(handed)
                            if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
                            }
                            round++
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            problem = e.message ?: "The PC does not answer."
                        }
                        changing = null
                    }
                }
            }
            val doing = known?.cameras?.find { it.id == camera.id }?.state
            if (changing == camera.id) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
            } else if (Pc.watches(camera.id)) {
                val alerts = if (camera.alerts.on) "alerts on" else "alerts off, see the camera's menu"
                Text(listOfNotNull(doing, alerts).joinToString(" · "), style = MaterialTheme.typography.bodySmall)
            }
        }
    }
    Text(
        "The PC gets the camera's address, password and detection settings, and learns when you change them. It looks for " +
            "objects, motion and sounds, whichever are on for the camera. The phone itself then no longer saves or sends " +
            "alerts for these cameras. If you take a camera back, turn closed-app detection on again in its menu.",
        style = MaterialTheme.typography.bodySmall,
    )

    Text("Faces and license plates", style = MaterialTheme.typography.titleMedium)
    Text(
        "The PC can keep a picture of each visitor's face and read license plates. Switch it on for each camera on the PC's " +
            "page, under Detection. Stronger models for objects and sounds are there too.",
        style = MaterialTheme.typography.bodySmall,
    )
    TextButton(onClick = onSightings) { IconLabel(R.drawable.ic_photo_library, "Show faces and plates") }

    Text("Alerts", style = MaterialTheme.typography.titleMedium)
    Toggle("Also with the app closed", Pc.alerts) { Pc.receiveAlerts(it) }
    Text(
        (PcAlertService.state?.let { "Now: $it. " } ?: "") +
            "Alerts arrive while this phone can reach the PC: on your home Wi-Fi, or through a VPN. Quiet hours apply.",
        style = MaterialTheme.typography.bodySmall,
    )
    if (Pc.alerts) UnrestrictedBattery()
    TextButton(onClick = { leaving = true }) { IconLabel(R.drawable.ic_close, "Disconnect from the PC") }
}
