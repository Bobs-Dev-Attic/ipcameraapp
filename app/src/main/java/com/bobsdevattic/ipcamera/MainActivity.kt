package com.bobsdevattic.ipcamera

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    /** The alert that was tapped, until it is shown. */
    private var alert by mutableStateOf<AlertTarget?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) alert = AlertTarget.from(intent)
        enableEdgeToEdge()
        setContent {
            MaterialTheme(colorScheme = darkColorScheme()) {
                Surface {
                    var report by remember { mutableStateOf(CrashReports.unseen(applicationContext)) }
                    var updating by remember { mutableStateOf(false) }
                    val crash = report
                    if (crash == null) {
                        App(alert) { alert = null }
                    } else if (updating) {
                        val updater = remember { Updater(applicationContext) }
                        BackHandler { updating = false }
                        UpdateScreen(updater, onBack = { updating = false })
                    } else {
                        CrashScreen(crash, onUpdates = { updating = true }) {
                            CrashReports.dismiss(applicationContext, crash)
                            report = null
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        AlertTarget.from(intent)?.let { alert = it }
    }
}

private enum class Screen { LIST, EDIT, LIVE, UPDATES, FIND, RECORDINGS, SAVED, CRASH, ALERT, PC }

@Composable
private fun App(alert: AlertTarget?, onAlertShown: () -> Unit) {
    val context = LocalContext.current
    val store = remember { CameraStore(context.applicationContext) }
    val updater = remember { Updater(context.applicationContext) }
    var cameras by remember { mutableStateOf(store.load()) }
    var screen by rememberSaveable { mutableStateOf(Screen.LIST) }
    var selectedId by rememberSaveable { mutableStateOf<String?>(null) }
    /** Whether the page on screen was opened from the full-screen view. */
    var fromLive by rememberSaveable { mutableStateOf(false) }
    // What Find cameras picked, to fill in the Add camera page.
    var foundHost by rememberSaveable { mutableStateOf("") }
    var foundName by rememberSaveable { mutableStateOf<String?>(null) }
    val selected = cameras.find { it.id == selectedId }

    fun update(newList: List<Camera>) {
        cameras = newList
        store.save(newList)
        Watch.sync(context, newList)
        Pc.sync(newList)
    }

    // Corrects a camera whose video turned out to be another brand's. The edit page holds its own copy, so wait for it.
    val learned = Connections.learned.toMap()
    if (learned.isNotEmpty() && screen != Screen.EDIT) {
        LaunchedEffect(learned) {
            update(cameras.map { camera -> learned[camera.id]?.let { camera.copy(brand = it) } ?: camera })
            Connections.learned.clear()
        }
    }

    fun saveClips(camera: Camera) = update(cameras.map { if (it.id == camera.id) it.savingDetections() else it })

    fun open(target: Screen, camera: Camera?) {
        fromLive = target != Screen.LIST && (fromLive || screen == Screen.LIVE)
        selectedId = camera?.id
        screen = target
    }

    /** Back to the full-screen view if that is where the page was opened, else to the list. */
    fun back() {
        val live = selected.takeIf { fromLive && screen != Screen.LIVE }
        open(Screen.LIST, null)
        if (live != null) open(Screen.LIVE, live)
    }

    fun detect(camera: Camera, on: Boolean) =
        update(cameras.map { if (it.id == camera.id) it.copy(detect = on) else it })

    fun listen(camera: Camera, on: Boolean) =
        update(cameras.map { if (it.id == camera.id) it.copy(sounds = it.sounds.copy(on = on)) else it })

    fun motion(camera: Camera, on: Boolean) =
        update(cameras.map { if (it.id == camera.id) it.copy(motion = it.motion.copy(on = on)) else it })

    fun alert(camera: Camera, on: Boolean) =
        update(cameras.map { if (it.id == camera.id) it.withAlerts(on) else it })

    fun background(camera: Camera, on: Boolean) =
        update(cameras.map { if (it.id == camera.id) it.withBackground(on) else it })

    // Also brings background recording back after it was stopped from its notification.
    LifecycleStartEffect(Unit) {
        Watch.sync(context, cameras)
        Pc.sync(cameras)
        PcAlertService.sync(context)
        onStopOrDispose { }
    }

    /** What an alert was about. */
    var alertFile by remember { mutableStateOf<SavedFile?>(null) }
    var alertEvent by remember { mutableStateOf<ServerEvent?>(null) }
    if (alert != null) {
        LaunchedEffect(alert) {
            val camera = cameras.find { it.id == alert.cameraId }
            // While the clip is still being recorded there is none, and the live view shows the most.
            val event = alert.event?.let { id ->
                withContext(Dispatchers.IO) { runCatching { Pc.client?.event(id) }.getOrNull() }?.takeIf { it.clip }
            }
            val file = alert.time?.takeIf { alert.event == null }?.let { time ->
                withContext(Dispatchers.IO) {
                    SavedFiles(context.applicationContext).list()
                        .showing(alert.cameraId, time, camera?.record?.length ?: 0)
                }
            }
            open(Screen.LIST, null)
            alertFile = file
            alertEvent = event
            if (file != null || event != null) open(Screen.ALERT, camera) else if (camera != null) open(Screen.LIVE, camera)
            onAlertShown()
        }
    }

    BackHandler(enabled = screen != Screen.LIST) { back() }

    when {
        screen == Screen.EDIT -> CameraEditScreen(
            camera = selected,
            foundHost = foundHost,
            foundName = foundName,
            onSave = { camera ->
                // What was just saved is newer than what was learned before.
                Connections.learned.remove(camera.id)
                update(
                    if (selected == null) cameras + camera
                    else cameras.map { if (it.id == camera.id) camera else it },
                )
                back()
            },
            onDelete = {
                update(cameras.filterNot { it.id == selectedId })
                open(Screen.LIST, null)
            },
            onCancel = ::back,
        )

        screen == Screen.LIVE && selected != null -> LiveViewScreen(
            camera = selected,
            onBack = { open(Screen.LIST, null) },
            onEdit = { open(Screen.EDIT, it) },
            onRecordings = { open(Screen.RECORDINGS, it) },
            onDetect = ::detect,
            onListen = ::listen,
            onMotion = ::motion,
            onAlert = ::alert,
            onBackground = ::background,
        )

        screen == Screen.RECORDINGS && selected != null -> RecordingsScreen(
            camera = selected,
            onEdit = { open(Screen.EDIT, it) },
            onSaveClips = ::saveClips,
            onBack = ::back,
        )

        screen == Screen.ALERT && alertFile != null -> alertFile?.let {
            SavedViewer(it, selected) { open(Screen.LIST, null) }
        }

        screen == Screen.ALERT && alertEvent != null -> alertEvent?.let {
            PcClipViewer(it, selected) { open(Screen.LIST, null) }
        }

        screen == Screen.PC -> PcScreen(
            cameras = cameras,
            onChange = { camera -> update(cameras.map { if (it.id == camera.id) camera else it }) },
            onBack = { open(Screen.LIST, null) },
        )

        screen == Screen.SAVED -> SavedScreen(
            cameras = cameras,
            onEdit = { open(Screen.EDIT, it) },
            onSaveClips = ::saveClips,
            onBack = { open(Screen.LIST, null) },
        )

        screen == Screen.CRASH -> CrashScreen(
            report = remember { CrashReports.last(context) }.orEmpty(),
            onUpdates = { open(Screen.UPDATES, null) },
            onContinue = { open(Screen.LIST, null) },
        )

        screen == Screen.UPDATES -> UpdateScreen(updater, onBack = { open(Screen.LIST, null) })

        screen == Screen.FIND -> FindScreen(
            cameras = cameras,
            onPick = {
                foundHost = it.host
                foundName = it.name
                open(Screen.EDIT, null)
            },
            onBack = { open(Screen.LIST, null) },
        )

        else -> CameraListScreen(
            updater = updater,
            onUpdates = { open(Screen.UPDATES, null) },
            onSaved = { open(Screen.SAVED, null) },
            onPc = { open(Screen.PC, null) },
            onCrash = { open(Screen.CRASH, null) },
            cameras = cameras,
            onAdd = {
                foundHost = ""
                foundName = null
                open(Screen.EDIT, null)
            },
            onFind = { open(Screen.FIND, null) },
            onView = { open(Screen.LIVE, it) },
            onEdit = { open(Screen.EDIT, it) },
            onRecordings = { open(Screen.RECORDINGS, it) },
            onDetect = ::detect,
            onListen = ::listen,
            onMotion = ::motion,
            onAlert = ::alert,
            onBackground = ::background,
            onReorder = ::update,
        )
    }
}
