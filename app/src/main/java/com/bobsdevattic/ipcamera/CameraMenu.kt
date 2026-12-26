package com.bobsdevattic.ipcamera

import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource

/**
 * What can be done with one camera, for its menu. Object detection is only offered where the
 * video is shown.
 */
@Composable
fun rememberCameraActions(
    onEdit: (Camera) -> Unit,
    onRecordings: (Camera) -> Unit,
    onDetect: (Camera, Boolean) -> Unit,
    onListen: (Camera, Boolean) -> Unit,
    onMotion: (Camera, Boolean) -> Unit,
    onAlert: (Camera, Boolean) -> Unit,
    onBackground: (Camera, Boolean) -> Unit,
): (camera: Camera, showsVideo: Boolean) -> List<MenuAction> {
    val context = LocalContext.current
    // Without this permission background detection still runs, but its notification and the alerts are hidden.
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    fun askToNotify() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) launcher.launch(Manifest.permission.POST_NOTIFICATIONS)
    }
    val alert = { camera: Camera, on: Boolean ->
        onAlert(camera, on)
        if (on) askToNotify()
        val said = when {
            !on -> "Alerts are off"
            camera.withAlerts(true).watched -> "Sends an alert with a photo when something is detected"
            else -> "Sends alerts while the camera is on screen. For more, turn on closed-app detection"
        }
        Toast.makeText(context, "${camera.name}: $said", Toast.LENGTH_LONG).show()
    }
    val background = { camera: Camera, on: Boolean ->
        onBackground(camera, on)
        if (on) askToNotify()
        val mode = camera.withBackground(true).record.mode
        val does = if (mode == RecordMode.OFF) "sends alerts" else "saves a ${mode.label.lowercase()}"
        val said = if (on) "Detects and $does with the app closed" else "Detection with the app closed is off"
        Toast.makeText(context, "${camera.name}: $said", Toast.LENGTH_LONG).show()
    }
    return { camera, showsVideo ->
        listOfNotNull(
            MenuAction(
                R.drawable.ic_center_focus_strong,
                if (camera.detect) "Turn object detection off" else "Turn object detection on",
                if (camera.detect) DetectColor else null,
            ) { onDetect(camera, !camera.detect) }.takeIf { showsVideo },
            MenuAction(
                R.drawable.ic_hearing,
                if (camera.sounds.on) "Turn sound detection off" else "Turn sound detection on",
                if (camera.sounds.on) DetectColor else null,
            ) { onListen(camera, !camera.sounds.on) }.takeIf { showsVideo },
            MenuAction(
                R.drawable.ic_directions_run,
                if (camera.motion.on) "Turn motion detection off" else "Turn motion detection on",
                if (camera.motion.on) DetectColor else null,
            ) { onMotion(camera, !camera.motion.on) }.takeIf { showsVideo },
            MenuAction(
                R.drawable.ic_notifications,
                if (camera.alerts.on) "Turn alerts off" else "Turn alerts on",
                if (camera.alerts.on) DetectColor else null,
            ) { alert(camera, !camera.alerts.on) },
            MenuAction(
                R.drawable.ic_smartphone,
                if (camera.watched) "Turn closed-app detection off" else "Turn closed-app detection on",
                if (camera.watched) DetectColor else null,
            ) { background(camera, !camera.watched) }.takeUnless { Pc.watches(camera.id) },
            MenuAction(R.drawable.ic_video_library, "Recordings") { onRecordings(camera) },
            MenuAction(R.drawable.ic_edit, "Edit camera") { onEdit(camera) },
        )
    }
}

class MenuAction(
    @param:DrawableRes val icon: Int,
    val label: String,
    val tint: Color? = null,
    val onClick: () -> Unit,
)

/** Three dots that open a menu. */
@Composable
fun MoreMenu(label: String, actions: List<MenuAction>, modifier: Modifier = Modifier, tint: Color? = null) {
    Box(modifier) {
        var open by remember { mutableStateOf(false) }
        IconAction(R.drawable.ic_more, label, tint = tint) { open = true }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            actions.forEach { action ->
                DropdownMenuItem(
                    text = { Text(action.label) },
                    leadingIcon = {
                        Icon(
                            painterResource(action.icon),
                            contentDescription = null,
                            tint = action.tint ?: LocalContentColor.current,
                        )
                    },
                    onClick = {
                        open = false
                        action.onClick()
                    },
                )
            }
        }
    }
}
