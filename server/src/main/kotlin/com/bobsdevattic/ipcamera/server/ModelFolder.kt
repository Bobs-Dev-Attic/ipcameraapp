package com.bobsdevattic.ipcamera.server

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtLoggingLevel
import ai.onnxruntime.OrtSession
import java.io.File
import java.io.IOException

/** The large models, which come as files. */
class ModelFolder(private val folder: File) {
    fun file(name: String): File =
        File(folder, name).also { if (!it.isFile) throw IOException("$name is missing. Install the server again.") }
}

private fun options(threads: Int) = OrtSession.SessionOptions().apply {
    setIntraOpNumThreads(threads)
    // Some models have leftovers from their training, which it would list each time.
    setSessionLogLevel(OrtLoggingLevel.ORT_LOGGING_LEVEL_ERROR)
}

fun OrtEnvironment.open(file: File, threads: Int = 1): OrtSession = options(threads).use { createSession(file.path, it) }

fun OrtEnvironment.open(model: ByteArray, threads: Int = 1): OrtSession = options(threads).use { createSession(model, it) }

fun OnnxTensor.values(): FloatArray = floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also(buffer::get) }
