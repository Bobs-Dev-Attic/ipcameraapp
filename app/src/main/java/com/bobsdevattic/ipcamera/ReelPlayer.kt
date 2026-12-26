package com.bobsdevattic.ipcamera

import androidx.annotation.OptIn
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

/** Moves [player] through the files of [reel] by the time of the clock. Use it from the main thread. */
@Stable
@OptIn(UnstableApi::class)
class ReelPlayer(val player: ExoPlayer, val reel: Reel, private val scope: CoroutineScope) {
    var now by mutableLongStateOf(0L)
        private set
    var playing by mutableStateOf(true)
        private set
    var rewinding by mutableStateOf(false)
        private set
    var speed by mutableStateOf(1f)
        private set

    /** The time of the picture on screen within its file, and how long pictures are apart. */
    @Volatile
    private var shownUs = 0L

    @Volatile
    private var frameUs = 40_000L
    private var moving: Job? = null
    private var wanted: Long? = null

    init {
        player.setVideoFrameMetadataListener { timeUs, _, _, _ ->
            val step = timeUs - shownUs
            // Longer steps are pictures that were lost, and at a high speed some are left out.
            if (step in 5_000..500_000 && speed <= 1f) frameUs = minOf(step, frameUs * 3 / 2)
            shownUs = timeUs
        }
    }

    fun refresh() {
        if (player.duration != C.TIME_UNSET) reel.measure(player.currentMediaItemIndex, player.duration)
        // While it stands still, the time of the picture is more exact than where it was asked to go.
        val still = !player.playWhenReady && player.playbackState == Player.STATE_READY
        now = wanted ?: reel.timeOf(player.currentMediaItemIndex, if (still) shownUs / 1_000 else player.currentPosition).coerceAtMost(reel.end)
        playing = player.playWhenReady && player.playbackState != Player.STATE_ENDED
    }

    private fun go(index: Int, position: Long) {
        // After an error it has to be started again.
        if (player.playbackState == Player.STATE_IDLE) player.prepare()
        player.seekTo(index, position)
    }

    fun seek(time: Long) {
        stop()
        val (index, position) = reel.find(time)
        go(index, position)
        refresh()
    }

    fun toggle() {
        val back = rewinding
        stop()
        if (playing || back) {
            player.pause()
        } else {
            if (player.playbackState == Player.STATE_ENDED) seek(if (reel.pieces.size > 1) reel.end - 10_000 else reel.start)
            player.play()
        }
        refresh()
    }

    fun changeSpeed(to: Float) {
        speed = to
        player.setPlaybackSpeed(to)
    }

    /** Ends what goes on by itself: rewinding, or following a finger. */
    private fun stop() {
        moving?.cancel()
        moving = null
        wanted = null
        rewinding = false
    }

    fun close() = stop()

    private suspend fun arrive(most: Long = 3_000) {
        withTimeoutOrNull(most) {
            while (player.playbackState == Player.STATE_BUFFERING) delay(10)
        }
    }

    /** Players cannot run backwards, so this jumps back in small steps. */
    fun rewind() {
        if (rewinding) {
            stop()
            return
        }
        stop()
        player.pause()
        rewinding = true
        moving = scope.launch {
            var at = reel.timeOf(player.currentMediaItemIndex, player.currentPosition)
            var last = System.nanoTime()
            while (at > reel.start) {
                delay(STEP_MS)
                arrive()
                val time = System.nanoTime()
                at -= ((time - last) / 1_000_000 * maxOf(1f, speed)).toLong().coerceAtMost(MOST_BACK_MS)
                last = time
                val index = reel.pieces.indices.lastOrNull { reel.piece(it).start <= at } ?: 0
                // Skips what was not recorded.
                at = at.coerceIn(reel.piece(index).start, reel.piece(index).end - 200)
                go(index, at - reel.piece(index).start)
            }
            rewinding = false
        }
    }

    /** Shows the picture at [time] as soon as it can, while a finger moves on. Then it plays on, if it did before. */
    fun follow(time: Long) {
        wanted = time.coerceIn(reel.start, reel.end)
        now = wanted ?: time
        if (moving?.isActive == true && !rewinding) return
        rewinding = false
        moving?.cancel()
        val resume = player.playWhenReady
        player.pause()
        moving = scope.launch {
            var done: Long? = null
            var still = 0
            while (still < STILL_STEPS) {
                val target = wanted ?: break
                if (target == done) {
                    still++
                } else {
                    still = 0
                    done = target
                    val (index, position) = reel.find(target)
                    go(index, position)
                    arrive()
                }
                delay(STEP_MS)
            }
            wanted = null
            if (resume) player.play()
        }
    }

    /** Shows the next picture, or the one before. */
    fun step(forward: Boolean) {
        if (moving?.isActive == true && !rewinding) return
        stop()
        player.pause()
        moving = scope.launch {
            arrive()
            val from = shownUs
            val index = player.currentMediaItemIndex
            val length = player.duration.takeIf { it != C.TIME_UNSET } ?: Long.MAX_VALUE
            suspend fun show(position: Long): Boolean {
                go(index, position)
                arrive()
                return shownUs != from
            }
            if (forward) {
                // The player shows the first picture that is not before the position.
                val next = from / 1_000 + 1
                if ((next >= length || !show(next)) && index + 1 < reel.pieces.size) go(index + 1, 0)
            } else if (from < frameUs / 2) {
                if (index > 0) go(index - 1, (reel.piece(index - 1).run { end - start } - 150).coerceAtLeast(0))
            } else {
                for (tries in 1..6) {
                    if (show(((from - frameUs * tries - frameUs / 2) / 1_000).coerceAtLeast(0))) break
                }
            }
            refresh()
        }
    }

    private companion object {
        const val STEP_MS = 40L
        const val STILL_STEPS = 10
        const val MOST_BACK_MS = 10_000L
    }
}
