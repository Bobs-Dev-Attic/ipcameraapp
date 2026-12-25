package com.bobsdevattic.ipcamera

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.painterResource
import android.Manifest
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.annotation.DrawableRes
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex

private const val PREVIEW_DETECT_RATE = 2

@Composable
fun CameraListScreen(
    updater: Updater,
    onUpdates: () -> Unit,
    onSaved: () -> Unit,
    onCrash: () -> Unit,
    cameras: List<Camera>,
    onAdd: () -> Unit,
    onFind: () -> Unit,
    onView: (Camera) -> Unit,
    onEdit: (Camera) -> Unit,
    onRecordings: (Camera) -> Unit,
    onDetect: (Camera, Boolean) -> Unit,
    onBackground: (Camera, Boolean) -> Unit,
    onReorder: (List<Camera>) -> Unit,
) {
    val context = LocalContext.current
    var layout by remember { mutableStateOf(CameraLayout.load(context)) }
    var batterySaver by remember { mutableStateOf(false) }
    if (batterySaver) BatterySaverDialog(cameras) { batterySaver = false }
    val hasCrash = remember { CrashReports.last(context) != null }
    // Without this permission it still runs, but its notification is hidden.
    val askToNotify = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {}
    val background = { camera: Camera, on: Boolean ->
        onBackground(camera, on)
        if (on && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            askToNotify.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
        val saves = camera.withBackground(true).record.mode.label.lowercase()
        val said = if (on) "Detects and saves a $saves with the app closed" else "Detection with the app closed is off"
        Toast.makeText(context, "${camera.name}: $said", Toast.LENGTH_LONG).show()
    }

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
            if (cameras.isNotEmpty()) {
                IconAction(layout.icon, "Layout: ${layout.label}. Tap for ${layout.next.label}") {
                    layout = layout.next
                    CameraLayout.save(context, layout)
                }
            }
            MoreMenu(
                "Menu",
                listOfNotNull(
                    MenuAction(R.drawable.ic_add, "Add camera", onClick = onAdd),
                    MenuAction(R.drawable.ic_travel_explore, "Find cameras", onClick = onFind),
                    MenuAction(R.drawable.ic_photo_library, "Saved clips", onClick = onSaved),
                    MenuAction(R.drawable.ic_battery_saver, "Battery saver") { batterySaver = true },
                    MenuAction(R.drawable.ic_system_update, "App updates", onClick = onUpdates),
                    MenuAction(R.drawable.ic_share, "Last crash report", onClick = onCrash).takeIf { hasCrash },
                ),
            )
        }
        if (cameras.isEmpty()) {
            Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                Text("No cameras yet. Use the menu at the top right to find or add one.")
            }
        } else {
            CameraGrid(cameras, layout, Modifier.weight(1f), onReorder, onView) { camera ->
                cameraActions(camera, onEdit, onRecordings, onDetect, background)
            }
        }
        updater.status?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
    }
}

/** Plays the cameras on screen, normally on the lighter sub stream. */
@Composable
private fun CameraGrid(
    cameras: List<Camera>,
    layout: CameraLayout,
    modifier: Modifier,
    onReorder: (List<Camera>) -> Unit,
    onView: (Camera) -> Unit,
    actions: (Camera) -> List<MenuAction>,
) {
    val grid = rememberLazyGridState()
    val reorder = remember(grid) { Reorder(grid) }
    reorder.show(cameras)
    val haptics = LocalHapticFeedback.current
    val done by rememberUpdatedState(onReorder)
    // The touch code outlives a recomposition, so it calls whatever onReorder is current.
    val dragging = remember(reorder) {
        reorder.modifier({ haptics.performHapticFeedback(HapticFeedbackType.LongPress) }) { done(it) }
    }
    if (reorder.dragged != null) LaunchedEffect(reorder) { reorder.scrollAtEdges() }

    val gap = if (layout.footer) 8.dp else 4.dp
    LazyVerticalGrid(
        columns = GridCells.Adaptive(layout.minWidth.dp),
        modifier = modifier.then(dragging),
        state = grid,
        horizontalArrangement = Arrangement.spacedBy(gap),
        verticalArrangement = Arrangement.spacedBy(gap),
        userScrollEnabled = reorder.dragged == null,
    ) {
        itemsIndexed(reorder.cameras, key = { _, camera -> camera.id }) { index, camera ->
            val held = reorder.dragged == camera.id
            // Letting go after a long press is the end of a drag, not a tap.
            val view = { if (reorder.dragged == null) onView(camera) }
            Card(
                Modifier
                    .then(if (held) Modifier.zIndex(1f) else Modifier.animateItem())
                    .graphicsLayer {
                        if (reorder.dragged == camera.id) {
                            val shift = reorder.shift()
                            translationX = shift.x
                            translationY = shift.y
                            alpha = 0.85f
                        }
                    }
                    .fillMaxWidth()
                    .semantics { customActions = moves(reorder.cameras, index, onReorder) }
                    .clickable(onClick = view),
            ) {
                val menu = "Menu for ${camera.name}"
                if (camera.preview || !layout.footer) Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f)) {
                    if (camera.preview) {
                        CameraVideo(
                            // Several previews may run at once, so each looks at fewer frames.
                            camera.copy(detectRate = camera.detectRate.coerceAtMost(PREVIEW_DETECT_RATE)),
                            camera.previewStream,
                            Modifier.fillMaxSize(),
                            preview = true,
                            detect = camera.detect,
                        )
                    } else {
                        // With its preview off there is no video, so the name stands in for it.
                        Text(camera.name, Modifier.align(Alignment.Center))
                    }
                    // The player view would otherwise swallow taps meant for the card.
                    Box(Modifier.matchParentSize().clickable(onClickLabel = "View ${camera.name}", onClick = view))
                    if (!layout.footer) {
                        // Out of the way of the detection count.
                        val corner =
                            if (camera.detectCount == CountPosition.BOTTOM_RIGHT) Alignment.TopEnd else Alignment.BottomEnd
                        MoreMenu(
                            menu,
                            actions(camera),
                            Modifier.align(corner).background(Color.Black.copy(alpha = 0.4f), CircleShape),
                            tint = Color.White,
                        )
                    }
                }
                if (layout.footer) CameraFooter(camera, layout) { MoreMenu(menu, actions(camera)) }
            }
        }
    }
}

/** Reordering for people who use a screen reader and cannot drag. */
private fun moves(cameras: List<Camera>, index: Int, onReorder: (List<Camera>) -> Unit) = buildList {
    fun add(label: String, to: Int) {
        if (to in cameras.indices) add(
            CustomAccessibilityAction(label) {
                onReorder(cameras.moved(index, to))
                true
            },
        )
    }
    add("Move earlier", index - 1)
    add("Move later", index + 1)
}

/** The name of [camera] with its [menu], in one row for every layout that has a footer. */
@Composable
private fun CameraFooter(camera: Camera, layout: CameraLayout, menu: @Composable () -> Unit) {
    val small = layout == CameraLayout.GRID
    Row(
        Modifier.padding(start = if (small) 12.dp else 16.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(vertical = if (small) 0.dp else 8.dp)) {
            Text(
                camera.name,
                style = if (small) MaterialTheme.typography.titleSmall else MaterialTheme.typography.titleMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (!small) Text(camera.host, style = MaterialTheme.typography.bodySmall)
        }
        menu()
    }
}

/** What can be done with one camera. */
private fun cameraActions(
    camera: Camera,
    onEdit: (Camera) -> Unit,
    onRecordings: (Camera) -> Unit,
    onDetect: (Camera, Boolean) -> Unit,
    onBackground: (Camera, Boolean) -> Unit,
): List<MenuAction> = listOfNotNull(
    MenuAction(
        R.drawable.ic_center_focus_strong,
        if (camera.detect) "Turn object detection off" else "Turn object detection on",
        if (camera.detect) DetectColor else null,
    ) { onDetect(camera, !camera.detect) }.takeIf { camera.preview },
    MenuAction(
        R.drawable.ic_smartphone,
        if (camera.watched) "Turn closed-app detection off" else "Turn closed-app detection on",
        if (camera.watched) DetectColor else null,
    ) { onBackground(camera, !camera.watched) },
    MenuAction(R.drawable.ic_video_library, "Recordings") { onRecordings(camera) },
    MenuAction(R.drawable.ic_edit, "Edit camera") { onEdit(camera) },
)

private class MenuAction(
    @param:DrawableRes val icon: Int,
    val label: String,
    val tint: Color? = null,
    val onClick: () -> Unit,
)

/** Three dots that open a menu. */
@Composable
private fun MoreMenu(label: String, actions: List<MenuAction>, modifier: Modifier = Modifier, tint: Color? = null) {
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
