package com.bobsdevattic.ipcamera

import androidx.annotation.OptIn
import androidx.media3.common.C
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.UnstableApi
import androidx.media3.decoder.DecoderInputBuffer
import androidx.media3.exoplayer.BaseRenderer
import androidx.media3.exoplayer.FormatHolder
import androidx.media3.exoplayer.RendererCapabilities

/**
 * Takes the place of the player's sound output where clips are saved but nothing is to be heard. It
 * passes the sound on as the camera sent it, so nothing is decoded and the phone's speaker stays off.
 */
@OptIn(UnstableApi::class)
class SilentSound(
    private val onFormat: (Format) -> Unit,
    private val onBuffer: (DecoderInputBuffer) -> Unit,
) : BaseRenderer(C.TRACK_TYPE_AUDIO) {
    private val holder = FormatHolder()
    private val buffer = DecoderInputBuffer(DecoderInputBuffer.BUFFER_REPLACEMENT_MODE_NORMAL)
    private var readUs = Long.MIN_VALUE
    private var ended = false
    private var sampleRate = 0

    override fun getName() = "SilentSound"

    override fun supportsFormat(format: Format): Int = RendererCapabilities.create(
        if (MimeTypes.isAudio(format.sampleMimeType)) C.FORMAT_HANDLED else C.FORMAT_UNSUPPORTED_TYPE,
    )

    override fun render(positionUs: Long, elapsedRealtimeUs: Long) {
        while (!ended && readUs < positionUs + AHEAD_US) {
            holder.clear()
            buffer.clear()
            when (readSource(holder, buffer, 0)) {
                C.RESULT_FORMAT_READ -> holder.format?.let {
                    sampleRate = it.sampleRate
                    onFormat(it)
                }
                C.RESULT_BUFFER_READ -> {
                    if (buffer.isEndOfStream) {
                        ended = true
                        return
                    }
                    buffer.timeUs = withoutWrap(buffer.timeUs, positionUs, sampleRate)
                    readUs = buffer.timeUs
                    buffer.flip()
                    onBuffer(buffer)
                }
                else -> return
            }
        }
    }

    override fun onPositionReset(positionUs: Long, joining: Boolean, sampleStreamIsResetToKeyFrame: Boolean) {
        readUs = Long.MIN_VALUE
        ended = false
    }

    /** The video never waits for the sound. */
    override fun isReady() = true

    override fun isEnded() = ended

    private companion object {
        /** About as far as the video decoder reads ahead. */
        const val AHEAD_US = 500_000L
    }
}

/**
 * Cameras count time in 32 bits. If the first sound is slightly older than the start the camera
 * announced, the player takes it for one that is a whole round of that counter later.
 */
fun withoutWrap(timeUs: Long, positionUs: Long, sampleRate: Int): Long {
    if (sampleRate <= 0) return timeUs
    val roundUs = (1L shl 32) * 1_000_000 / sampleRate
    return if (timeUs - positionUs > roundUs / 2) timeUs - roundUs else timeUs
}
