package com.bobsdevattic.ipcamera

import android.net.TrafficStats
import android.os.Process
import android.os.SystemClock
import androidx.annotation.OptIn
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer

/** A snapshot of a playing stream. Null means the value is not known yet. */
data class StreamStats(
    val resolution: String? = null,
    val videoCodec: String? = null,
    val audioCodec: String? = null,
    val framesPerSecond: Int? = null,
    val kilobitsPerSecond: Long? = null,
    val droppedFrames: Int? = null,
    val reconnects: Int = 0,
)

/** Turns the player's running totals into rates between one call and the next. */
class StatsSampler {
    private var time = 0L
    private var frames = 0
    private var bytes = 0L

    @OptIn(UnstableApi::class)
    fun sample(player: ExoPlayer, reconnects: Int): StreamStats {
        val now = SystemClock.elapsedRealtime()
        val counters = player.videoDecoderCounters?.apply { ensureUpdated() }
        val rendered = counters?.renderedOutputBufferCount ?: 0
        // Android counts traffic per app, so this is the stream plus anything else the app is loading.
        val received = TrafficStats.getUidRxBytes(Process.myUid())
        val elapsed = now - time
        val measured = time != 0L && elapsed > 0
        val video = player.videoFormat
        val stats = StreamStats(
            resolution = video?.takeIf { it.width > 0 }?.let { "${it.width} × ${it.height}" },
            videoCodec = video?.sampleMimeType?.substringAfter('/'),
            audioCodec = player.audioFormat?.sampleMimeType?.substringAfter('/'),
            framesPerSecond = if (measured) ((rendered - frames) * 1000L / elapsed).toInt() else null,
            kilobitsPerSecond = if (measured && received >= 0) (received - bytes) * 8 / elapsed else null,
            droppedFrames = counters?.droppedBufferCount,
            reconnects = reconnects,
        )
        time = now
        frames = rendered
        bytes = received
        return stats
    }
}
