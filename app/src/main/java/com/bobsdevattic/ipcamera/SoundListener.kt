package com.bobsdevattic.ipcamera

import android.content.Context
import android.media.AudioFormat
import android.media.MediaCodec
import android.media.MediaFormat
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.OptIn
import androidx.media3.common.Format
import androidx.media3.common.MimeTypes
import androidx.media3.common.util.MediaFormatUtil
import androidx.media3.common.util.UnstableApi
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException

/**
 * Recognises sounds in what passes through [tap], on its own thread. Both callbacks come on the
 * main thread. [onProblem] gets null when a problem is over.
 */
@OptIn(UnstableApi::class)
class SoundListener(
    context: Context,
    private val settings: SoundSettings,
    private val tap: StreamTap,
    private val onHeard: (List<Heard>) -> Unit,
    private val onProblem: (String?) -> Unit,
) : StreamTap.Listener {
    private val context = context.applicationContext
    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()

    /** Sound that the worker has not got to yet. Also the lock for itself. */
    private val waiting = ArrayDeque<Frame>()

    // Used only on the worker thread.
    private var classifier: SoundClassifier? = null
    private var decoder: SoundDecoder? = null
    private var broken = false
    private val window = SoundWindow(SoundClassifier.SIZE, SoundClassifier.RATE, ::classify)

    @Volatile
    private var closed = false
    private var problem: String? = null
    private val silent = Runnable { tell("the camera sends no sound") }

    init {
        tap.attach(this)
    }

    /** The video has started, so the sound should too. */
    override fun onFormat(format: Format) {
        main.postDelayed(silent, NO_SOUND_MS)
    }

    override fun onFrame(frame: Frame) = Unit

    override fun onSoundFormat(format: Format) {
        main.removeCallbacks(silent)
        work {
            decoder?.release()
            decoder = null
            window.reset()
            decoder = soundDecoder(format)
            tell(if (decoder == null) "this kind of sound is not supported" else null)
        }
    }

    override fun onSound(frame: Frame) {
        main.removeCallbacks(silent)
        val first = synchronized(waiting) {
            waiting.addLast(frame)
            waiting.size == 1
        }
        if (first) work(::catchUp)
    }

    private fun catchUp() {
        val (frames, behind) = synchronized(waiting) {
            val late = waiting.last().timeUs - waiting.first().timeUs > MAX_BEHIND_US
            // A phone that cannot keep up skips to the present, instead of falling further behind.
            val taken = if (late) listOf(waiting.last()) else waiting.toList()
            waiting.clear()
            taken to late
        }
        if (behind) window.reset()
        val active = decoder ?: return
        frames.forEach { active.decode(it.data, window::add) }
    }

    fun close() {
        closed = true
        tap.detach(this)
        main.removeCallbacksAndMessages(null)
        try {
            worker.execute {
                decoder?.release()
                classifier?.close()
            }
        } catch (_: RejectedExecutionException) {
            // Closed before.
        }
        worker.shutdown()
    }

    private fun classify(samples: FloatArray) {
        if (closed || decibels(samples) <= settings.ignore.decibels) return
        val active = classifier ?: SoundClassifier(context).also { classifier = it }
        val found = heard(active.classify(samples), active.names, settings.wanted)
        if (found.isNotEmpty()) main.post { if (!closed) onHeard(found) }
    }

    private fun work(task: () -> Unit) {
        try {
            worker.execute {
                if (closed || broken) return@execute
                try {
                    task()
                } catch (e: Exception) {
                    Log.w("SoundListener", "Stopped: ${e.javaClass.simpleName}")
                    broken = true
                    tell("sound detection failed: ${e.message ?: e.javaClass.simpleName}")
                }
            }
        } catch (_: RejectedExecutionException) {
            // Closed in the meantime.
        }
    }

    private fun tell(text: String?) {
        main.post {
            if (closed || text == problem) return@post
            problem = text
            onProblem(text)
        }
    }

    private companion object {
        const val NO_SOUND_MS = 15_000L

        const val MAX_BEHIND_US = 3_000_000L
    }
}

/** Google's YAMNet model, which gives a score to each of 521 kinds of sound. Use it from one thread. */
private class SoundClassifier(context: Context) {
    val names = context.assets.open("sound_labels.txt").bufferedReader().use { it.readLines() }
    private val interpreter = context.assets.openFd("yamnet.tflite").use { file ->
        FileInputStream(file.fileDescriptor).use { stream ->
            val bytes = stream.channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)
            Interpreter(bytes, Interpreter.Options().setNumThreads(1))
        }
    }
    private val input = ByteBuffer.allocateDirect(SIZE * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    private val output = ByteBuffer.allocateDirect(names.size * Float.SIZE_BYTES).order(ByteOrder.nativeOrder())
    private val scores = FloatArray(names.size)

    fun classify(samples: FloatArray): FloatArray {
        input.asFloatBuffer().put(samples)
        output.rewind()
        interpreter.run(input, output)
        output.rewind()
        output.asFloatBuffer().get(scores)
        return scores
    }

    fun close() = interpreter.close()

    companion object {
        const val RATE = 16_000

        /** Just under a second. */
        const val SIZE = 15_600
    }
}

/** Turns compressed sound into samples from -1 to 1, in one channel. */
private interface SoundDecoder {
    fun decode(data: ByteArray, onSamples: (samples: FloatArray, rate: Int) -> Unit)
    fun release() = Unit
}

/** Returns null for a kind of sound that cannot be decoded. */
@OptIn(UnstableApi::class)
private fun soundDecoder(format: Format): SoundDecoder? = when (format.sampleMimeType) {
    MimeTypes.AUDIO_MLAW -> PhoneDecoder(format, ::fromMuLaw)
    MimeTypes.AUDIO_ALAW -> PhoneDecoder(format, ::fromALaw)
    null -> null
    else -> try {
        CodecDecoder(format)
    } catch (e: IllegalArgumentException) {
        // Android has no decoder for it.
        null
    }
}

@OptIn(UnstableApi::class)
private class PhoneDecoder(format: Format, sample: (Byte) -> Short) : SoundDecoder {
    /** This runs for every sample all night, so each of the 256 possible ones is worked out once. */
    private val table = FloatArray(256) { sample(it.toByte()) / 32_768f }
    private val rate = format.sampleRate
    private val channels = format.channelCount.coerceAtLeast(1)

    override fun decode(data: ByteArray, onSamples: (FloatArray, Int) -> Unit) =
        onSamples(mixed(data.size / channels, channels) { table[data[it].toInt() and 0xFF] }, rate)
}

/** Averages the channels. */
private inline fun mixed(count: Int, channels: Int, sample: (Int) -> Float): FloatArray {
    val out = FloatArray(count)
    var at = 0
    for (i in 0 until count) {
        var sum = 0f
        repeat(channels) { sum += sample(at++) }
        out[i] = sum / channels
    }
    return out
}

/** Uses Android's own decoders, for AAC and the like. */
@OptIn(UnstableApi::class)
private class CodecDecoder(private val source: Format) : SoundDecoder {
    private val info = MediaCodec.BufferInfo()
    private var rate = source.sampleRate
    private var channels = source.channelCount.coerceAtLeast(1)
    private var floats = false

    // Android gives up on starting a decoder while the phone is very busy, so a second try can work.
    private val codec = try {
        start()
    } catch (e: IllegalStateException) {
        start()
    }

    private fun start(): MediaCodec {
        val codec = try {
            MediaCodec.createDecoderByType(checkNotNull(source.sampleMimeType))
        } catch (e: java.io.IOException) {
            throw IllegalArgumentException(e)
        }
        try {
            codec.configure(MediaFormatUtil.createMediaFormatFromFormat(source), null, null, 0)
            codec.start()
        } catch (e: RuntimeException) {
            codec.release()
            throw e
        }
        return codec
    }

    override fun decode(data: ByteArray, onSamples: (FloatArray, Int) -> Unit) {
        repeat(TRIES) {
            val index = codec.dequeueInputBuffer(WAIT_US)
            if (index >= 0) {
                checkNotNull(codec.getInputBuffer(index)).put(data)
                codec.queueInputBuffer(index, 0, data.size, 0, 0)
                drain(onSamples)
                return
            }
            // Its output has to be taken first.
            drain(onSamples)
        }
    }

    private fun drain(onSamples: (FloatArray, Int) -> Unit) {
        while (true) {
            val index = codec.dequeueOutputBuffer(info, 0)
            if (index == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (index == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                val format = codec.outputFormat
                rate = format.getInteger(MediaFormat.KEY_SAMPLE_RATE)
                channels = format.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
                floats = format.containsKey(MediaFormat.KEY_PCM_ENCODING) &&
                    format.getInteger(MediaFormat.KEY_PCM_ENCODING) == AudioFormat.ENCODING_PCM_FLOAT
            }
            if (index < 0) continue
            val samples = checkNotNull(codec.getOutputBuffer(index)).run {
                position(info.offset).limit(info.offset + info.size)
                slice().order(ByteOrder.nativeOrder())
            }
            val out = if (floats) {
                val values = samples.asFloatBuffer()
                mixed(values.remaining() / channels, channels) { values.get(it) }
            } else {
                val values = ShortArray(samples.remaining() / 2).also { samples.asShortBuffer().get(it) }
                mixed(values.size / channels, channels) { values[it] / 32_768f }
            }
            codec.releaseOutputBuffer(index, false)
            onSamples(out, rate)
        }
    }

    override fun release() = codec.release()

    private companion object {
        const val WAIT_US = 10_000L
        const val TRIES = 20
    }
}
