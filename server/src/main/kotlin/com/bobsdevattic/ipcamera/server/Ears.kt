package com.bobsdevattic.ipcamera.server

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.bobsdevattic.ipcamera.Heard
import com.bobsdevattic.ipcamera.SoundSettings
import com.bobsdevattic.ipcamera.decibels
import com.bobsdevattic.ipcamera.heard
import java.nio.FloatBuffer

/** Recognises sounds with the same model as the phone. All cameras share one. */
class Ears : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(1)
        environment.createSession(resource("yamnet.onnx"), it)
    }
    private val names = resource("sound_labels.txt").toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
    private val input = session.inputNames.first()

    /** Looks for what [settings] want in [SIZE] samples from -1 to 1, [RATE] of them per second. */
    @Synchronized
    fun listen(samples: FloatArray, settings: SoundSettings): List<Heard> {
        if (decibels(samples) <= settings.ignore.decibels) return emptyList()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(samples), longArrayOf(SIZE.toLong())).use { tensor ->
            session.run(mapOf(input to tensor)).use { result ->
                val scores = FloatArray(names.size)
                (result[0] as OnnxTensor).floatBuffer.get(scores)
                return heard(scores, names, settings.wanted)
            }
        }
    }

    override fun close() = session.close()

    companion object {
        const val RATE = 16_000

        /** Just under a second. */
        const val SIZE = 15_600
    }
}
