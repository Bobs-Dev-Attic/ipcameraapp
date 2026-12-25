package com.bobsdevattic.ipcamera

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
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
import androidx.compose.foundation.lazy.grid.itemsIndexed
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.material3.Card
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    onReorder: (List<Camera>) -> Unit,
) {
    val context = LocalContext.current
    var layout by remember { mutableStateOf(CameraLayout.load(context)) }
    val hasCrash = remember { CrashReports.last(context) != null }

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
            Box {
                var open by remember { mutableStateOf(false) }
                IconAction(R.drawable.ic_more, "Menu") { open = true }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    listOfNotNull(
                        Triple(R.drawable.ic_add, "Add camera", onAdd),
                        Triple(R.drawable.ic_travel_explore, "Find cameras", onFind),
                        Triple(R.drawable.ic_photo_library, "Saved clips", onSaved),
                        Triple(R.drawable.ic_system_update, "App updates", onUpdates),
                        Triple(R.drawable.ic_share, "Last crash report", onCrash).takeIf { hasCrash },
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
            CameraGrid(cameras, layout, Modifier.weight(1f), onReorder, onView) { camera ->
                CameraFooter(camera, layout, onEdit, onRecordings, onDetect)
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
    footer: @Composable (Camera) -> Unit,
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
                    Box(Modifier.matchParentSize().clickable(onClickLabel = "View ${camera.name}", onClick = view))
                }
                if (layout.footer) {
                    footer(camera)
                } else if (!camera.preview) {
                    // With its preview off there is no video, so the name stands in for it.
                    Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f), contentAlignment = Alignment.Center) {
                        Text(camera.name)
                    }
                }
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

@Composable
private fun CameraFooter(
    camera: Camera,
    layout: CameraLayout,
    onEdit: (Camera) -> Unit,
    onRecordings: (Camera) -> Unit,
    onDetect: (Camera, Boolean) -> Unit,
) {
    val actions: @Composable () -> Unit = {
        if (camera.preview) {
            IconAction(
                R.drawable.ic_center_focus_strong,
                if (camera.detect) "Turn object detection off" else "Turn object detection on",
                tint = if (camera.detect) DetectColor else null,
            ) { onDetect(camera, !camera.detect) }
        }
        IconAction(R.drawable.ic_video_library, "Recordings") { onRecordings(camera) }
        IconAction(R.drawable.ic_edit, "Edit camera") { onEdit(camera) }
    }
    if (layout == CameraLayout.GRID) {
        // Too narrow for the name and the buttons side by side.
        Text(
            camera.name,
            Modifier.padding(start = 12.dp, top = 8.dp, end = 12.dp),
            style = MaterialTheme.typography.titleSmall,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) { actions() }
        return
    }
    Row(
        Modifier.padding(start = 16.dp, top = 8.dp, end = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f)) {
            Text(camera.name, style = MaterialTheme.typography.titleMedium)
            Text(camera.host, style = MaterialTheme.typography.bodySmall)
        }
        actions()
    }
}
