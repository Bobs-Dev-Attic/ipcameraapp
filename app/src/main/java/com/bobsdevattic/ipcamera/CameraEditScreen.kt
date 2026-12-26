package com.bobsdevattic.ipcamera

import android.Manifest
import android.annotation.SuppressLint
import android.content.Intent
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.ui.platform.LocalContext
import androidx.core.net.toUri
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.material3.AlertDialog
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.PrimaryTabRow
import androidx.compose.material3.Slider
import androidx.compose.material3.Switch
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch
import kotlin.math.abs
import kotlin.math.roundToInt

private enum class EditTab(val title: String) { CONNECTION("Connection"), SETTINGS("Settings"), DETECT("Detect"), STATS("Stats") }

private val BUFFER_CHOICES = listOf("Low delay" to 500, "Balanced" to 1_000, "Smooth" to 2_000)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun CameraEditScreen(
    camera: Camera?,
    foundHost: String,
    foundName: String?,
    onSave: (Camera) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    val initial = remember(camera) { camera ?: Camera(name = "", host = foundHost, brand = CameraBrand.guess(foundName)) }
    // Edits live here, above the tabs, so switching tabs keeps them.
    var draft by remember { mutableStateOf(initial) }
    var port by remember { mutableStateOf(initial.port.toString()) }
    var channel by remember { mutableStateOf(initial.channel.toString()) }
    var webPort by remember { mutableStateOf(initial.webPort.toString()) }
    var tab by rememberSaveable { mutableStateOf(EditTab.CONNECTION) }

    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val webPortNumber = webPort.toIntOrNull()?.takeIf { it in 1..65535 }
    val channelNumber = channel.toIntOrNull()?.takeIf { it >= 1 }
    val hostValid = draft.host.isNotBlank() && draft.host.trim().none { it.isWhitespace() || it in "/@?#" }
    val fallbackName = foundName.takeIf { camera == null } ?: "Camera ${draft.host.trim()}".trim()
    val valid = hostValid && portNumber != null &&
        webPortNumber != null && channelNumber != null
    // A camera that is not saved yet has nothing to measure.
    val tabs = if (camera == null) EditTab.entries - EditTab.STATS else EditTab.entries

    /** What was typed, as a camera. Only for when it is valid. */
    fun complete() = draft.copy(
        name = draft.name.trim().ifEmpty { fallbackName },
        host = draft.host.trim(),
        port = portNumber!!,
        webPort = webPortNumber!!,
        username = draft.username.trim(),
        channel = channelNumber!!,
        customPath = draft.customPath.trim(),
    )

    var choosingZone by remember { mutableStateOf(false) }
    if (choosingZone && valid) {
        ZoneScreen(
            remember { complete() },
            onDone = { zone, wires ->
                draft = draft.copy(zone = zone, wires = wires)
                choosingZone = false
            },
            onCancel = { choosingZone = false },
        )
        return
    }

    var confirmDelete by remember { mutableStateOf(false) }
    if (confirmDelete) {
        AlertDialog(
            onDismissRequest = { confirmDelete = false },
            text = { Text("Delete ${initial.name} from this app?") },
            confirmButton = {
                TextButton(onClick = onDelete) {
                    IconLabel(R.drawable.ic_delete, "Delete")
                }
            },
            dismissButton = {
                TextButton(onClick = { confirmDelete = false }) { IconLabel(R.drawable.ic_close, "Keep") }
            },
        )
    }

    Column(Modifier.fillMaxSize().safeDrawingPadding()) {
        Text(
            if (camera == null) "Add camera" else camera.name,
            style = MaterialTheme.typography.headlineMedium,
            modifier = Modifier.padding(16.dp),
        )
        PrimaryTabRow(selectedTabIndex = tabs.indexOf(tab).coerceAtLeast(0)) {
            tabs.forEach {
                Tab(selected = tab == it, onClick = { tab = it }, text = { Text(it.title) })
            }
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when (tab) {
                EditTab.CONNECTION -> ConnectionTab(
                    draft = draft,
                    fallbackName = fallbackName,
                    port = port,
                    channel = channel,
                    onDraft = { draft = it },
                    onPort = { port = it },
                    webPort = webPort,
                    onWebPort = { webPort = it },
                    onChannel = { channel = it },
                    // Auto-detect needs an address; the other fields have usable defaults.
                    toDetect = draft.copy(
                        host = draft.host.trim(),
                        username = draft.username.trim(),
                        port = portNumber ?: Camera.DEFAULT_PORT,
                        channel = channelNumber ?: 1,
                    ).takeIf { hostValid },
                    onDetected = { result ->
                        draft = draft.copy(
                            brand = result.brand,
                            customPath = result.customPath,
                            liveStream = result.liveStream,
                        )
                        port = result.port.toString()
                    },
                )
                EditTab.SETTINGS -> SettingsTab(draft) { draft = it }
                EditTab.DETECT -> DetectTab(draft, onZone = { choosingZone = true }.takeIf { valid }) { draft = it }
                EditTab.STATS -> if (camera != null) StatsTab(camera)
            }
        }
        Row(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            if (camera != null) {
                IconAction(R.drawable.ic_delete, "Delete camera", tint = MaterialTheme.colorScheme.error) {
                    confirmDelete = true
                }
            }
            IconAction(R.drawable.ic_close, "Cancel", onClick = onCancel)
            Button(
                enabled = valid,
                modifier = Modifier.weight(1f),
                onClick = { onSave(complete()) },
            ) { IconLabel(R.drawable.ic_check, "Save") }
        }
    }
}

@Composable
private fun ConnectionTab(
    draft: Camera,
    fallbackName: String,
    port: String,
    channel: String,
    onDraft: (Camera) -> Unit,
    onPort: (String) -> Unit,
    webPort: String,
    onWebPort: (String) -> Unit,
    onChannel: (String) -> Unit,
    toDetect: Camera?,
    onDetected: (Camera) -> Unit,
) {
    var showPassword by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()
    var detecting by remember { mutableStateOf(false) }
    var outcome by remember { mutableStateOf<String?>(null) }
    Text(
        "On a Reolink camera, first turn RTSP on in its network settings (advanced, port settings). " +
            "If login fails with the right password, try one without special characters.",
        style = MaterialTheme.typography.bodySmall,
    )
    Field(
        "Name",
        draft.name,
        { onDraft(draft.copy(name = it)) },
        hint = "If left blank: $fallbackName".takeIf { draft.name.isBlank() },
    )
    Field("IP address or hostname", draft.host, { onDraft(draft.copy(host = it)) }, KeyboardType.Uri)
    Field("RTSP port", port, onPort, KeyboardType.Number)
    Field("Username", draft.username, { onDraft(draft.copy(username = it)) }, KeyboardType.Email)
    Field(
        "Password",
        draft.password,
        { onDraft(draft.copy(password = it)) },
        KeyboardType.Password,
        if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
        trailingIcon = {
            IconAction(
                if (showPassword) R.drawable.ic_visibility_off else R.drawable.ic_visibility,
                if (showPassword) "Hide password" else "Show password",
            ) { showPassword = !showPassword }
        },
    )
    Button(
        enabled = toDetect != null && !detecting,
        modifier = Modifier.fillMaxWidth(),
        onClick = {
            val target = toDetect ?: return@Button
            scope.launch {
                detecting = true
                outcome = null
                try {
                    val result = autoDetect(target)
                    onDetected(result.camera)
                    outcome = result.message
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    outcome = "The camera could not be checked: ${e.message ?: e.javaClass.simpleName}"
                } finally {
                    detecting = false
                }
            }
        },
    ) {
        IconLabel(
            R.drawable.ic_auto_fix_high,
            if (detecting) "Checking the camera…" else "Auto-detect settings",
        )
    }
    outcome?.let { Text(it) }
    Field("Web port (HTTP, for recordings and moving)", webPort, onWebPort, KeyboardType.Number)
    Field("Channel (1 unless connecting through an NVR)", channel, onChannel, KeyboardType.Number)
    Field(
        "Custom RTSP path (normally blank)",
        draft.customPath,
        { onDraft(draft.copy(customPath = it)) },
        KeyboardType.Uri,
    )
}

@Composable
private fun SettingsTab(draft: Camera, onDraft: (Camera) -> Unit) {
    Toggle("Live preview in the camera list", draft.preview) { onDraft(draft.copy(preview = it)) }
    Toggle("Flip picture left to right", draft.flipHorizontal) { onDraft(draft.copy(flipHorizontal = it)) }
    Toggle("Flip picture upside down", draft.flipVertical) { onDraft(draft.copy(flipVertical = it)) }
    Toggle("Sound on in full screen", draft.soundOn) { onDraft(draft.copy(soundOn = it)) }
    Toggle("Move and zoom controls (PTZ)", draft.ptz) { onDraft(draft.copy(ptz = it)) }
    Text(
        "Shown in full screen if the camera has motors. If they are missing, turn on ONVIF in the camera's own " +
            "settings. Some cameras need a separate ONVIF user with the same name and password.",
        style = MaterialTheme.typography.bodySmall,
    )
    Toggle("Prefer UDP (try if video lags)", draft.preferUdp) { onDraft(draft.copy(preferUdp = it)) }
    if (draft.customPath.isBlank()) {
        Choice(
            "Full screen starts with",
            StreamType.entries.map { it.label to it },
            draft.liveStream,
        ) { onDraft(draft.copy(liveStream = it)) }
    }
    Choice("Buffering", BUFFER_CHOICES, draft.bufferMs) { onDraft(draft.copy(bufferMs = it)) }
}

@Composable
private fun DetectTab(draft: Camera, onZone: (() -> Unit)?, onDraft: (Camera) -> Unit) {
    Toggle("Detect objects", draft.detect) { onDraft(draft.copy(detect = it)) }
    Choice("Model", DetectModel.entries.map { it.label to it }, draft.detectModel) {
        onDraft(draft.copy(detectModel = it))
    }
    Text("Confidence needed: ${(draft.detectThreshold * 100).roundToInt()}%")
    Slider(
        value = draft.detectThreshold,
        onValueChange = { onDraft(draft.copy(detectThreshold = it)) },
        valueRange = 0.2f..0.8f,
    )
    Text("Most boxes at once: ${draft.detectMax}")
    Slider(
        value = draft.detectMax.toFloat(),
        onValueChange = { onDraft(draft.copy(detectMax = it.roundToInt())) },
        valueRange = 1f..20f,
    )
    Choice("Frames checked per second", listOf(1, 2, 5, 10).map { "$it" to it }, draft.detectRate) {
        onDraft(draft.copy(detectRate = it))
    }
    Choice("Show the count", CountPosition.entries.map { it.label to it }, draft.detectCount) {
        onDraft(draft.copy(detectCount = it))
    }
    Text("Look for (all off means everything)")
    ObjectGroup.entries.forEach { group ->
        Toggle(group.label, group in draft.detectGroups) { on ->
            onDraft(draft.copy(detectGroups = if (on) draft.detectGroups + group else draft.detectGroups - group))
        }
    }
    Text(
        "Previews check at most 2 frames per second. Detection runs on this phone. It uses more battery, especially with the accurate model.",
        style = MaterialTheme.typography.bodySmall,
    )
    ZoneFields(draft.zone, draft.wires.size, onZone)
    MotionFields(draft.motion) { onDraft(draft.copy(motion = it)) }
    SoundFields(draft.sounds) { onDraft(draft.copy(sounds = it)) }
    RecordSettingsFields(draft, onDraft)
}

/** Where in the picture objects count. [onChoose] is null while there is no address to get a picture from. */
@Composable
private fun ZoneFields(zone: Zone, lines: Int, onChoose: (() -> Unit)?) {
    Text("Detection zone and trip wires", style = MaterialTheme.typography.titleMedium)
    Text(
        when {
            zone.isEverything -> "Objects count in the whole picture. Leave out a street or sidewalk if it gives too many clips."
            zone.isNothing -> "The whole picture is ignored, so no object counts."
            else -> "${(zone.ignored.size * 100f / Zone.CELLS).roundToInt().coerceIn(1, 99)}% of the picture is ignored."
        },
    )
    if (lines > 0) Text("Objects count only when they cross ${if (lines == 1) "the line" else "one of the $lines lines"}.")
    Button(enabled = onChoose != null, modifier = Modifier.fillMaxWidth(), onClick = { onChoose?.invoke() }) {
        IconLabel(R.drawable.ic_edit, "Paint a zone or draw lines")
    }
}

/** Whether any change of the picture counts, and how large it must be. */
@Composable
private fun MotionFields(motion: MotionSettings, onChange: (MotionSettings) -> Unit) {
    Text("Motion", style = MaterialTheme.typography.titleMedium)
    Toggle("Detect any change of the picture", motion.on) { onChange(motion.copy(on = it)) }
    if (!motion.on) return
    val sizes = MotionSettings.SIZES
    Text("Part of the picture that must change: ${"%.1f".format(motion.size * 100).removeSuffix(".0")}%")
    Slider(
        value = sizes.indices.minBy { abs(sizes[it] - motion.size) }.toFloat(),
        onValueChange = { onChange(motion.copy(size = sizes[it.roundToInt()])) },
        valueRange = 0f..sizes.lastIndex.toFloat(),
        steps = sizes.size - 2,
    )
    Text("Difference in brightness needed: ${motion.strength}")
    Slider(
        value = motion.strength.toFloat(),
        onValueChange = { onChange(motion.copy(strength = it.roundToInt())) },
        valueRange = MotionSettings.STRENGTHS.first.toFloat()..MotionSettings.STRENGTHS.last.toFloat(),
    )
    Toggle("Ignore changes of the whole picture, like night vision", motion.ignoreWhole) {
        onChange(motion.copy(ignoreWhole = it))
    }
    Text(
        "Move the sliders left to notice more, and right to be left alone. Full screen shows how much of the picture " +
            "changed, with a ✓ when it is enough. Whatever moves counts, such as branches, shadows and rain. " +
            "Object detection need not be on; if it is, either one starts a recording.",
        style = MaterialTheme.typography.bodySmall,
    )
}

/** Which sounds to recognise, and how easily. */
@Composable
private fun SoundFields(sounds: SoundSettings, onChange: (SoundSettings) -> Unit) {
    Text("Sounds", style = MaterialTheme.typography.titleMedium)
    Toggle("Detect sounds", sounds.on) { onChange(sounds.copy(on = it)) }
    if (!sounds.on) return
    SoundGroup.entries.forEach { group ->
        val sensitivity = sounds.wanted[group]
        Toggle(group.label, sensitivity != null) { on ->
            onChange(sounds.copy(wanted = if (on) sounds.wanted + (group to Sensitivity.MEDIUM) else sounds.wanted - group))
        }
        if (sensitivity != null) {
            Choice("${group.label}: sensitivity", Sensitivity.entries.map { it.label to it }, sensitivity) {
                onChange(sounds.copy(wanted = sounds.wanted + (group to it)))
            }
        }
    }
    Choice("Ignore sounds that are", Quiet.entries.map { it.label to it }, sounds.ignore) {
        onChange(sounds.copy(ignore = it))
    }
    Text(
        "The camera must have a microphone, with audio turned on in its own settings. Full screen shows what is " +
            "heard and how sure that is, which helps to choose. A high sensitivity finds more, and is wrong more " +
            "often. Sounds are recognised on this phone and sent nowhere.",
        style = MaterialTheme.typography.bodySmall,
    )
}

/** What to save on this phone when something is detected. */
@Composable
private fun RecordSettingsFields(draft: Camera, onDraft: (Camera) -> Unit) {
    val record = draft.record
    fun change(new: RecordSettings) = onDraft(draft.copy(record = new))

    Text("When something is detected", style = MaterialTheme.typography.titleMedium)
    AlertFields(draft, onDraft)
    Choice("Save on this phone", RecordMode.entries.map { it.label to it }, record.mode) {
        // Nothing can be saved without detection.
        val detect = draft.detect || (it != RecordMode.OFF && !draft.detects)
        onDraft(draft.copy(record = record.copy(mode = it), detect = detect))
    }
    if (record.mode == RecordMode.OFF && !draft.alerts.on) return
    Text("Objects that count (all off means anything detected). Motion and the sounds chosen above always count")
    ObjectGroup.entries.forEach { group ->
        Toggle(group.label, group in record.groups) { on ->
            change(record.copy(groups = if (on) record.groups + group else record.groups - group))
        }
    }
    Toggle("Ignore what stays still, like parked cars", record.ignoreStill) { change(record.copy(ignoreStill = it)) }
    if (record.ignoreStill) {
        Text(
            "A car counts when it arrives or leaves, but not while it is parked. The same goes for other objects. " +
                "People count as still after a minute in one place.",
            style = MaterialTheme.typography.bodySmall,
        )
    }
    if (record.mode != RecordMode.OFF) SavingFields(draft, ::change)
    BackgroundFields(record.background) { change(record.copy(background = it)) }
    Text(
        (
            if (record.background) {
                "A notification shows while this runs, and its Stop button lasts until you next open the app. " +
                    "The phone must be on the camera's network. This uses noticeably more battery, so keep the " +
                    "phone charging when you can. "
            } else {
                "This works while the camera is on screen, so the Cameras page then keeps the screen on. " +
                    "In full screen, the stream being shown is saved. "
            }
            ) + "Find the clips under Saved clips in the menu.",
        style = MaterialTheme.typography.bodySmall,
    )
}

/** Whether to send alerts, and how often. */
@Composable
private fun AlertFields(draft: Camera, onDraft: (Camera) -> Unit) {
    val context = LocalContext.current
    var allowed by remember { mutableStateOf(true) }
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed = Alerts.areAllowed(context)
    }
    LifecycleResumeEffect(Unit) {
        allowed = Alerts.areAllowed(context)
        onPauseOrDispose { }
    }
    Toggle("Send an alert with a photo", draft.alerts.on) {
        onDraft(draft.withAlerts(it))
        if (it && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ask.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    if (!draft.alerts.on) return
    if (!allowed) {
        Text("Android does not let this app show notifications.")
        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                context.startActivity(
                    Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                        .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName),
                )
            },
        ) { IconLabel(R.drawable.ic_notifications, "Allow notifications") }
    }
    Choice(
        "Wait before the next alert",
        listOf("30 s" to 30, "1 min" to 60, "5 min" to 300, "15 min" to 900),
        draft.alerts.wait,
    ) { onDraft(draft.copy(alerts = draft.alerts.copy(wait = it))) }
    Text(
        "Set quiet hours in the menu of the Cameras page.",
        style = MaterialTheme.typography.bodySmall,
    )
}

/** How clips and photos are saved. */
@Composable
private fun SavingFields(draft: Camera, change: (RecordSettings) -> Unit) {
    val record = draft.record
    if (record.mode == RecordMode.CLIP) {
        Choice("Seconds before the detection", listOf(0, 5, 10).map { "$it" to it }, record.before) {
            change(record.copy(before = it))
        }
        Choice("Seconds after the detection", listOf(10, 20, 30, 60).map { "$it" to it }, record.length) {
            change(record.copy(length = it))
        }
        Toggle("Save sound with the video", record.sound) { change(record.copy(sound = it)) }
    }
    Choice(
        "Wait before saving again",
        listOf("None" to 0, "10 s" to 10, "30 s" to 30, "1 min" to 60, "5 min" to 300)
            .filter { it.second > 0 || record.mode == RecordMode.CLIP },
        if (record.mode == RecordMode.CLIP) record.wait else record.wait.coerceAtLeast(10),
    ) { change(record.copy(wait = it)) }
    if (draft.customPath.isBlank()) {
        Toggle("Save in HD (uses more battery)", record.hd) { change(record.copy(hd = it)) }
    }
    Choice(
        "Storage for this camera (when full, new files replace the oldest)",
        listOf("500 MB" to 500, "1 GB" to 1024, "2 GB" to 2048, "5 GB" to 5120),
        record.limitMb,
    ) { change(record.copy(limitMb = it)) }
}

/** The switch for recording with the app closed, and the two permissions that go with it. */
@SuppressLint("BatteryLife") // Watching cameras with the screen off is what the exemption is for.
@Composable
private fun BackgroundFields(on: Boolean, onChange: (Boolean) -> Unit) {
    // Without this permission it still runs, but its notification is hidden.
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    Toggle("Keep going when the app is closed", on) {
        onChange(it)
        if (it && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }
    if (on) UnrestrictedBattery()
}

/** Offers to let the app run when it is not on screen, if Android may stop it. */
@Composable
fun UnrestrictedBattery() {
    val context = LocalContext.current
    var unrestricted by remember { mutableStateOf(true) }
    LifecycleResumeEffect(Unit) {
        unrestricted = context.getSystemService(PowerManager::class.java)
            .isIgnoringBatteryOptimizations(context.packageName)
        onPauseOrDispose { }
    }
    if (!unrestricted) {
        Text("Android may stop this to save battery unless you allow it to run unrestricted.")
        Button(
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                context.startActivity(
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        "package:${context.packageName}".toUri(),
                    ),
                )
            },
        ) { IconLabel(R.drawable.ic_check, "Allow unrestricted battery use") }
    }
}

@Composable
private fun StatsTab(camera: Camera) {
    var stream by rememberSaveable { mutableStateOf(StreamType.SUB) }
    var stats by remember(stream) { mutableStateOf(StreamStats()) }
    if (camera.customPath.isBlank()) {
        Choice("Stream", StreamType.entries.map { it.label to it }, stream) { stream = it }
    }
    CameraVideo(
        camera,
        stream,
        Modifier.fillMaxWidth().aspectRatio(16f / 9f),
        detect = camera.detect,
        onStats = { stats = it },
    )
    Stat("Resolution", stats.resolution)
    Stat("Video codec", stats.videoCodec)
    Stat("Audio codec", stats.audioCodec)
    Stat("Frames per second", stats.framesPerSecond?.toString())
    Stat("Data received", stats.kilobitsPerSecond?.let { "$it kbit/s" })
    Stat("Dropped frames", stats.droppedFrames?.toString())
    Stat("Reconnects", stats.reconnects.toString())
    Text("Measured with the saved settings.", style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun Stat(label: String, value: String?) {
    Row(Modifier.fillMaxWidth()) {
        Text(label, Modifier.weight(1f))
        Text(value ?: "—")
    }
}

@Composable
fun Toggle(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Text(label, Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onChange)
    }
}

@Composable
private fun <T> Choice(label: String, options: List<Pair<String, T>>, selected: T, onSelect: (T) -> Unit) {
    Text(label)
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        options.forEach { (text, value) ->
            FilterChip(selected = value == selected, onClick = { onSelect(value) }, label = { Text(text) })
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
    trailingIcon: (@Composable () -> Unit)? = null,
    hint: String? = null,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        visualTransformation = visualTransformation,
        trailingIcon = trailingIcon,
        supportingText = hint?.let { { Text(it) } },
        modifier = Modifier.fillMaxWidth(),
    )
}
