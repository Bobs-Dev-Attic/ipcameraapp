package com.bobsdevattic.ipcamera

import android.media.MediaCodec
import android.media.MediaCodecInfo
import android.media.MediaFormat
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import androidx.media3.extractor.AacUtil
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Turns a camera's sound into the AAC that MP4 files hold. [Sink] gets each piece with its time. */
interface ClipSound {
    fun interface Sink {
        fun write(data: ByteBuffer, timeUs: Long)
    }

    val format: MediaFormat
    fun add(data: ByteArray, timeUs: Long, sink: Sink)

    /** Delivers what is left. */
    fun finish(sink: Sink)
    fun release()
}

/** Returns null for sound that cannot be saved, so that the clip is made without it. */
@OptIn(UnstableApi::class)
fun clipSound(format: Format): ClipSound? = try {
    when (format.sampleMimeType) {
        MimeTypes.AUDIO_AAC ->
            if (format.initializationData.isEmpty()) null else ReadySound(MediaFormatUtil.createMediaFormatFromFormat(format))
        MimeTypes.AUDIO_MLAW -> PhoneSound(format, ::fromMuLaw)
        MimeTypes.AUDIO_ALAW -> PhoneSound(format, ::fromALaw)
        else -> null
    }
} catch (e: Exception) {
    Log.w("ClipSound", "No sound: ${e.javaClass.simpleName}")
    null
}

/** Sound that the camera already sends as AAC. */
private class ReadySound(override val format: MediaFormat) : ClipSound {
    override fun add(data: ByteArray, timeUs: Long, sink: ClipSound.Sink) = sink.write(ByteBuffer.wrap(data), timeUs)
    override fun finish(sink: ClipSound.Sink) = Unit
    override fun release() = Unit
}

/** Converts G.711, the telephone sound that many cameras send and MP4 files cannot hold. */
@OptIn(UnstableApi::class)
private class PhoneSound(source: Format, private val decode: (Byte) -> Short) : ClipSound {
    private val rate = source.sampleRate
    private val channels = source.channelCount
    private val info = MediaCodec.BufferInfo()
    override val format: MediaFormat = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
        setByteBuffer("csd-0", ByteBuffer.wrap(AacUtil.buildAacLcAudioSpecificConfig(rate, channels)))
    }
    // Android gives up on starting an encoder while the phone is very busy, so a second try can work.
    private val encoder = try {
        startEncoder()
    } catch (e: IllegalStateException) {
        startEncoder()
    }

    private fun startEncoder(): MediaCodec {
        val wanted = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, rate, channels).apply {
            setInteger(MediaFormat.KEY_AAC_PROFILE, MediaCodecInfo.CodecProfileLevel.AACObjectLC)
            setInteger(MediaFormat.KEY_BIT_RATE, BIT_RATE * channels)
        }
        val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_AAC)
        try {
            codec.configure(wanted, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
            codec.start()
        } catch (e: IllegalStateException) {
            codec.release()
            throw e
        }
        return codec
    }

    override fun add(data: ByteArray, timeUs: Long, sink: ClipSound.Sink) {
        var done = 0
        while (done < data.size) {
            done += offer(data, done, timeUs + done / channels * 1_000_000L / rate, 0)
            drain(sink)
        }
    }

    /** Hands the encoder what fits, and returns how many samples that was. */
    private fun offer(data: ByteArray, from: Int, timeUs: Long, flags: Int): Int {
        val index = encoder.dequeueInputBuffer(WAIT_US)
        // Its output has to be taken first.
        if (index < 0) return 0
        val buffer = checkNotNull(encoder.getInputBuffer(index)).order(ByteOrder.nativeOrder())
        val count = minOf(data.size - from, buffer.remaining() / 2)
        for (i in from until from + count) buffer.putShort(decode(data[i]))
        encoder.queueInputBuffer(index, 0, count * 2, timeUs, flags)
        return count
    }

    /** Returns whether the last piece came out. */
    private fun drain(sink: ClipSound.Sink, waitUs: Long = 0): Boolean {
        while (true) {
            val index = encoder.dequeueOutputBuffer(info, waitUs)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return false
            if (index < 0) continue
            val isSound = info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0
            if (isSound && info.size > 0) {
                val data = checkNotNull(encoder.getOutputBuffer(index))
                data.position(info.offset).limit(info.offset + info.size)
                sink.write(data, info.presentationTimeUs)
            }
            encoder.releaseOutputBuffer(index, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) return true
        }
    }

    override fun finish(sink: ClipSound.Sink) {
        var ended = false
        repeat(TRIES) {
            if (!ended) {
                val index = encoder.dequeueInputBuffer(WAIT_US)
                if (index >= 0) {
                    encoder.queueInputBuffer(index, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM)
                    ended = true
                }
            }
            if (drain(sink, WAIT_US)) return
        }
    }

    override fun release() = encoder.release()

    private companion object {
        const val BIT_RATE = 32_000
        const val WAIT_US = 10_000L
        const val TRIES = 100
    }
}

/** One sample of G.711 µ-law. */
fun fromMuLaw(code: Byte): Short {
    val bits = code.toInt().inv() and 0xFF
    val size = ((bits and 0x0F shl 3) + 0x84 shl (bits and 0x70 shr 4)) - 0x84
    return (if (bits and 0x80 != 0) -size else size).toShort()
}

/** One sample of G.711 A-law. */
fun fromALaw(code: Byte): Short {
    val bits = code.toInt() xor 0x55 and 0xFF
    val part = bits and 0x70 shr 4
    val low = bits and 0x0F shl 4
    val size = if (part == 0) low + 8 else low + 0x108 shl part - 1
    return (if (bits and 0x80 != 0) size else -size).toShort()
}
