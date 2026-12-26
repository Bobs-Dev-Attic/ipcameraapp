package com.bobsdevattic.ipcamera.server

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.bobsdevattic.ipcamera.Heard
import com.bobsdevattic.ipcamera.SoundSettings
import com.bobsdevattic.ipcamera.decibels
import com.bobsdevattic.ipcamera.heard
import java.nio.FloatBuffer
import java.nio.LongBuffer

/** Recognises sounds, with the phone's model or a stronger one. All cameras share one. */
class Ears(private val folder: ModelFolder) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private var model = SoundModel.STANDARD
    private var session: OrtSession = open(model)
    private var names = names(model)

    /** How many samples to listen to at once. Change the model only while nobody listens. */
    val size: Int get() = if (model == SoundModel.STANDARD) SIZE else STRONG_SIZE

    private fun open(model: SoundModel) =
        if (model.file == null) environment.open(resource("yamnet.onnx")) else environment.open(folder.file(model.file))

    private fun names(model: SoundModel): List<String> {
        val lines = resource(if (model == SoundModel.STANDARD) "sound_labels.txt" else "sound_labels_strong.txt")
        return lines.toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
    }

    @Synchronized
    fun use(new: SoundModel) {
        if (new == model) return
        val opened = open(new)
        session.close()
        session = opened
        names = names(new)
        model = new
    }

    /** Looks for what [settings] want in [size] samples from -1 to 1, [RATE] of them per second. */
    @Synchronized
    fun listen(samples: FloatArray, settings: SoundSettings): List<Heard> {
        if (decibels(samples) <= settings.ignore.decibels) return emptyList()
        return heard(if (model == SoundModel.STANDARD) standard(samples) else strong(samples), names, settings.wanted)
    }

    private fun standard(samples: FloatArray): FloatArray =
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), longArrayOf(samples.size.toLong())).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { (it[0] as OnnxTensor).values() }
        }

    private fun strong(samples: FloatArray): FloatArray {
        val values = Fbank.of(samples)
        val frames = values.size / Fbank.BINS.toLong()
        val shape = longArrayOf(1, frames, Fbank.BINS.toLong())
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape).use { sound ->
            OnnxTensor.createTensor(environment, LongBuffer.wrap(longArrayOf(frames)), longArrayOf(1)).use { length ->
                return session.run(mapOf("x" to sound, "x_lens" to length)).use { (it[0] as OnnxTensor).values() }
            }
        }
    }

    override fun close() = session.close()

    companion object {
        const val RATE = 16_000

        /** Just under a second. */
        const val SIZE = 15_600
        private const val STRONG_SIZE = 2 * RATE
    }
}
