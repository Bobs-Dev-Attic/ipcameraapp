package com.bobsdevattic.ipcamera

import android.os.Handler
import android.os.Looper
import androidx.annotation.DrawableRes
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.io.Closeable
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.TimeUnit

/**
 * Sends one camera's moves in the order they were asked for, off the main thread. Whatever happens,
 * a move is followed by a stop.
 */
class PtzControls(
    val ptz: Ptz,
    /** Gets what to tell the user, on any thread. */
    private val onProblem: (String) -> Unit,
) : Closeable {
    private val worker = Executors.newSingleThreadScheduledExecutor()

    /** Marks one press of a button. */
    private class Press(val move: PtzMove)

    @Volatile
    private var press: Press? = null

    fun hold(move: PtzMove) {
        val new = Press(move)
        press = new
        val asked = System.nanoTime()
        work("move") {
            // On a slow connection, do not catch up on moves from before.
            if (press !== new && System.nanoTime() - asked > LATE_NS) return@work
            go(new)
        }
    }

    private fun go(current: Press) {
        try {
            ptz.start(current.move)
        } catch (e: Exception) {
            // The camera may have understood even though its answer was lost.
            runCatching { ptz.stop() }
            throw e
        }
        // Cameras stop by themselves after a while.
        worker.schedule({ if (press === current) attempt("move") { go(current) } }, RENEW_S, TimeUnit.SECONDS)
    }

    fun release() {
        if (press == null) return
        press = null
        work("stop") {
            repeat(STOP_TRIES - 1) { if (runCatching { ptz.stop() }.isSuccess) return@work }
            ptz.stop()
        }
    }

    /** A short move, for screen readers, which cannot hold a button. */
    fun nudge(move: PtzMove) {
        hold(move)
        Handler(Looper.getMainLooper()).postDelayed(::release, NUDGE_MS)
    }

    fun goTo(preset: PtzPreset) = work("go there") { ptz.goTo(preset) }

    /** Gives null to [onResult] if they could not be read. */
    fun presets(onResult: (List<PtzPreset>?) -> Unit) = work("list its positions") {
        var found: List<PtzPreset>? = null
        try {
            found = ptz.presets()
        } finally {
            onResult(found)
        }
    }

    /** A position with the same name is replaced. */
    fun save(name: String, onSaved: () -> Unit) = work("save the position") {
        ptz.save(name, ptz.presets().find { it.name.equals(name, ignoreCase = true) })
        onSaved()
    }

    private fun work(what: String, task: () -> Unit) {
        try {
            worker.execute { attempt(what, task) }
        } catch (_: RejectedExecutionException) {
            // Closed in the meantime.
        }
    }

    private fun attempt(what: String, task: () -> Unit) {
        try {
            task()
        } catch (e: Exception) {
            onProblem("The camera could not $what: ${e.message ?: e.javaClass.simpleName}")
        }
    }

    /** Stops the camera first. */
    override fun close() {
        release()
        work("log out") { ptz.close() }
        worker.shutdown()
    }

    private companion object {
        const val LATE_NS = 1_000_000_000L
        const val RENEW_S = 5L
        const val STOP_TRIES = 3
        const val NUDGE_MS = 400L
    }
}

/** Arrows and zoom buttons that move the camera for as long as they are held. */
@Composable
fun PtzPad(controls: PtzControls, camera: Camera, modifier: Modifier = Modifier) {
    var showPresets by remember { mutableStateOf(false) }

    @Composable
    fun Hold(move: PtzMove, @DrawableRes icon: Int) =
        HoldButton(controls, move, move.flipped(camera.flipHorizontal, camera.flipVertical), icon)

    Row(
        modifier.padding(16.dp),
        horizontalArrangement = Arrangement.spacedBy(24.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (controls.ptz.canMove) {
            Column(horizontalAlignment = Alignment.CenterHorizontally) {
                Hold(PtzMove.UP, R.drawable.ic_keyboard_arrow_up)
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Hold(PtzMove.LEFT, R.drawable.ic_chevron_left)
                    Box(Modifier.size(56.dp), contentAlignment = Alignment.Center) {
                        if (controls.ptz.hasPresets) {
                            IconAction(R.drawable.ic_bookmark, "Saved positions", tint = Color.White) {
                                showPresets = true
                            }
                        }
                    }
                    Hold(PtzMove.RIGHT, R.drawable.ic_chevron_right)
                }
                Hold(PtzMove.DOWN, R.drawable.ic_keyboard_arrow_down)
            }
        }
        if (controls.ptz.canZoom) {
            Column(verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Hold(PtzMove.ZOOM_IN, R.drawable.ic_zoom_in)
                Hold(PtzMove.ZOOM_OUT, R.drawable.ic_zoom_out)
            }
        }
    }
    if (showPresets) PresetsDialog(controls) { showPresets = false }
}

/** Shows on black as well as on a bright picture. */
private val ButtonColor = Color(0xB3404040)

/** [move] is what it looks like in the picture, and [sent] what the camera is told. */
@Composable
private fun HoldButton(controls: PtzControls, move: PtzMove, sent: PtzMove, @DrawableRes icon: Int) {
    var held by remember { mutableStateOf(false) }
    Box(
        Modifier
            .size(56.dp)
            .clip(CircleShape)
            .background(if (held) MaterialTheme.colorScheme.primary else ButtonColor)
            .pointerInput(controls, sent) {
                awaitEachGesture {
                    awaitFirstDown()
                    held = true
                    controls.hold(sent)
                    try {
                        waitForUpOrCancellation()
                    } finally {
                        held = false
                        controls.release()
                    }
                }
            }
            .semantics {
                role = Role.Button
                contentDescription = move.label
                onClick {
                    controls.nudge(sent)
                    true
                }
            },
        contentAlignment = Alignment.Center,
    ) {
        Icon(
            painterResource(icon),
            contentDescription = null,
            Modifier.size(32.dp),
            tint = if (held) MaterialTheme.colorScheme.onPrimary else Color.White,
        )
    }
}

@Composable
private fun PresetsDialog(controls: PtzControls, onClose: () -> Unit) {
    val main = remember { Handler(Looper.getMainLooper()) }
    var loading by remember { mutableStateOf(true) }
    var presets by remember { mutableStateOf<List<PtzPreset>?>(null) }
    var name by remember { mutableStateOf("") }
    val wanted = name.trim()

    LaunchedEffect(controls) {
        controls.presets { found ->
            main.post {
                presets = found
                loading = false
            }
        }
    }

    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Saved positions") },
        text = {
            Column {
                Column(Modifier.heightIn(max = 260.dp).verticalScroll(rememberScrollState())) {
                    presets.orEmpty().forEach { preset ->
                        Text(
                            preset.name,
                            Modifier
                                .fillMaxWidth()
                                .clickable(role = Role.Button) {
                                    controls.goTo(preset)
                                    onClose()
                                }
                                .padding(vertical = 14.dp),
                        )
                    }
                }
                when {
                    loading -> Text("Asking the camera…")
                    presets == null -> Text("The camera did not list its positions.")
                    presets.orEmpty().isEmpty() -> Text("None are saved in this camera yet.")
                }
                if (controls.ptz.canSave) {
                    OutlinedTextField(
                        name,
                        { name = it.take(MAX_NAME) },
                        Modifier.fillMaxWidth().padding(top = 8.dp),
                        label = { Text("Name for where it points now") },
                        singleLine = true,
                    )
                }
            }
        },
        confirmButton = {
            if (controls.ptz.canSave) {
                val replaces = presets.orEmpty().any { it.name.equals(wanted, ignoreCase = true) }
                TextButton(
                    onClick = { controls.save(wanted) { main.post(onClose) } },
                    enabled = wanted.isNotEmpty() && presets != null,
                ) { Text(if (replaces) "Replace" else "Save") }
            }
        },
        dismissButton = { TextButton(onClick = onClose) { Text("Close") } },
    )
}

/** What Reolink cameras accept. */
private const val MAX_NAME = 31
