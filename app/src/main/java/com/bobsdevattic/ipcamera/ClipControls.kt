package com.bobsdevattic.ipcamera

import android.media.MediaExtractor
import android.media.MediaFormat
import android.text.format.DateUtils
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Slider
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.media3.common.Player
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import java.io.File

private const val REWIND_MS = 5_000L
private const val REFRESH_MS = 50L

/** Play, rewind, frame advance and save buttons for a clip on this phone, with a position slider. */
@Composable
fun ClipControls(player: Player, file: File, modifier: Modifier, onSave: () -> Unit) {
    var position by remember(player) { mutableLongStateOf(player.currentPosition) }
    var duration by remember(player) { mutableLongStateOf(0L) }
    var playing by remember(player) { mutableStateOf(true) }
    val frames by produceState(emptyList<Long>(), file) {
        value = withContext(Dispatchers.IO) { runCatching { frameTimes(file) }.getOrDefault(emptyList()) }
    }
    fun refresh() {
        position = player.currentPosition
        duration = player.duration.coerceAtLeast(0)
        playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
    }
    LaunchedEffect(player) {
        while (true) {
            refresh()
            delay(REFRESH_MS)
        }
    }
    val next = nextFrame(frames, position)

    Column(modifier.fillMaxWidth().background(Color.Black.copy(alpha = 0.5f)).padding(horizontal = 16.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(DateUtils.formatElapsedTime(position / 1_000), color = Color.White)
            Slider(
                value = position.coerceIn(0, duration).toFloat(),
                onValueChange = {
                    player.seekTo(it.toLong())
                    refresh()
                },
                valueRange = 0f..duration.coerceAtLeast(1).toFloat(),
                modifier = Modifier.weight(1f),
            )
            Text(DateUtils.formatElapsedTime(duration / 1_000), color = Color.White)
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceEvenly) {
            IconAction(R.drawable.ic_replay_5, "Rewind 5 seconds", tint = Color.White) {
                player.seekTo((player.currentPosition - REWIND_MS).coerceAtLeast(0))
                refresh()
            }
            IconAction(
                if (playing) R.drawable.ic_pause else R.drawable.ic_play_arrow,
                if (playing) "Pause" else "Play",
                tint = Color.White,
            ) {
                if (playing) {
                    player.pause()
                } else {
                    if (player.playbackState == Player.STATE_ENDED) player.seekTo(0)
                    player.play()
                }
                refresh()
            }
            IconAction(
                R.drawable.ic_skip_next,
                "Next frame",
                enabled = next != null,
                tint = if (next != null) Color.White else Color.Gray,
            ) {
                player.pause()
                nextFrame(frames, player.currentPosition)?.let(player::seekTo)
                refresh()
            }
            IconAction(R.drawable.ic_download, "Save to Gallery", tint = Color.White, onClick = onSave)
        }
    }
}

/** The first of [frames] after [position], all in milliseconds. */
fun nextFrame(frames: List<Long>, position: Long): Long? = frames.firstOrNull { it > position }

/** When each picture of a video shows, in milliseconds, rounded down so that seeking there finds it. */
private fun frameTimes(file: File): List<Long> {
    val extractor = MediaExtractor()
    try {
        extractor.setDataSource(file.path)
        val track = (0 until extractor.trackCount).firstOrNull {
            extractor.getTrackFormat(it).getString(MediaFormat.KEY_MIME).orEmpty().startsWith("video/")
        } ?: return emptyList()
        extractor.selectTrack(track)
        val times = mutableListOf<Long>()
        while (extractor.sampleTime >= 0) {
            times += extractor.sampleTime / 1_000
            if (!extractor.advance()) break
        }
        return times.sorted()
    } finally {
        extractor.release()
    }
}
