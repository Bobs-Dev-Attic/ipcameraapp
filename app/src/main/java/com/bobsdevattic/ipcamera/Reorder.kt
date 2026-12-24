package com.bobsdevattic.ipcamera

import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.lazy.grid.LazyGridItemInfo
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.toOffset

/** This list with the item at [from] moved to [to]. The list itself if either is out of range. */
fun <T> List<T>.moved(from: Int, to: Int): List<T> =
    if (from == to || from !in indices || to !in indices) this
    else toMutableList().apply { add(to, removeAt(from)) }

/** Press and hold, then drag, to reorder a grid whose item keys are camera ids. */
class Reorder(private val grid: LazyGridState) {
    /** The camera being dragged. */
    var dragged by mutableStateOf<String?>(null)
        private set

    /** The cameras in the order to show, which changes while dragging. */
    var cameras by mutableStateOf(emptyList<Camera>())
        private set

    private var saved: List<Camera>? = null

    /** Takes over the [latest] saved list whenever it has changed. */
    fun show(latest: List<Camera>) {
        if (latest === saved) return
        saved = latest
        cameras = latest
    }

    private var finger by mutableStateOf(Offset.Zero)

    /** Where in the item the finger took hold. */
    private var grip = Offset.Zero

    /** The item last swapped with. Items differ in height, so it may still be under the finger. */
    private var passed: Any? = null

    /** How far to draw the dragged item from its place in the grid. */
    fun shift(): Offset {
        val item = items.find { it.key == dragged } ?: return Offset.Zero
        return finger - grip - item.offset.toOffset()
    }

    private val items get() = grid.layoutInfo.visibleItemsInfo

    private fun itemAt(position: Offset): LazyGridItemInfo? = items.find {
        val at = position - it.offset.toOffset()
        at.x >= 0 && at.y >= 0 && at.x < it.size.width && at.y < it.size.height
    }

    private fun start(position: Offset): Boolean {
        if (cameras.size < 2) return false
        val item = itemAt(position) ?: return false
        finger = position
        grip = position - item.offset.toOffset()
        passed = null
        dragged = item.key as? String
        return dragged != null
    }

    private fun swap() {
        val over = itemAt(finger)?.key
        if (over == null || over == dragged) passed = null
        if (over == null || over == dragged || over == passed) return
        val from = cameras.indexOfFirst { it.id == dragged }
        val to = cameras.indexOfFirst { it.id == over }
        if (from < 0 || to < 0) return
        passed = over
        // Otherwise the grid follows the first item to its new place.
        grid.requestScrollToItem(grid.firstVisibleItemIndex, grid.firstVisibleItemScrollOffset)
        cameras = cameras.moved(from, to)
    }

    /** Scrolls while the finger is held near the top or bottom. Runs until cancelled. */
    suspend fun scrollAtEdges() {
        while (true) {
            withFrameNanos { }
            val height = grid.layoutInfo.viewportSize.height
            val edge = height / 8f
            val step = when {
                finger.y < edge -> finger.y - edge
                finger.y > height - edge -> finger.y - (height - edge)
                else -> continue
            }.coerceIn(-edge, edge) / 8
            if (grid.dispatchRawDelta(step) != 0f) swap()
        }
    }

    fun modifier(onStart: () -> Unit, onDone: (List<Camera>) -> Unit): Modifier = Modifier.pointerInput(this) {
        fun finish() {
            if (dragged == null) return
            dragged = null
            onDone(cameras)
        }
        detectDragGesturesAfterLongPress(
            onDragStart = { if (start(it)) onStart() },
            onDrag = { change, _ ->
                if (dragged != null) {
                    change.consume()
                    finger = change.position
                    swap()
                }
            },
            onDragEnd = ::finish,
            onDragCancel = ::finish,
        )
    }
}
