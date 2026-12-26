package com.bobsdevattic.ipcamera

import android.content.Context
import android.graphics.Bitmap
import org.tensorflow.lite.Interpreter
import java.io.Closeable
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.channels.FileChannel

/** Runs a detection model on the phone. Not safe to use from two threads at once. */
class Detector(context: Context, val model: DetectModel) : Closeable {
    private val names = context.assets.open("labels.txt").bufferedReader().use { it.readLines() }
    private val anchors = anchors(model.inputSize)
    private val interpreter = context.assets.openFd(model.file).use { file ->
        FileInputStream(file.fileDescriptor).use { stream ->
            val bytes = stream.channel.map(FileChannel.MapMode.READ_ONLY, file.startOffset, file.declaredLength)
            Interpreter(bytes, Interpreter.Options().setNumThreads(4))
        }
    }

    private val pixels = IntArray(model.inputSize * model.inputSize)
    private val input = buffer(pixels.size * 3)
    private val count = anchors.size / 4

    // The two outputs are told apart by size: one value per name, or four box offsets.
    private val boxIndex = if (interpreter.getOutputTensor(0).shape()[2] == 4) 0 else 1
    private val scoreOutput = buffer(count * names.size * Float.SIZE_BYTES)
    private val boxOutput = buffer(count * 4 * Float.SIZE_BYTES)
    private val scores = FloatArray(count * names.size)
    private val boxes = FloatArray(count * 4)

    /** [frame] must be square, with the model's input size. */
    fun detect(frame: Bitmap, threshold: Float, limit: Int, wanted: Set<String>): List<Detected> {
        frame.getPixels(pixels, 0, frame.width, 0, 0, frame.width, frame.height)
        input.rewind()
        for (pixel in pixels) {
            input.put((pixel shr 16).toByte())
            input.put((pixel shr 8).toByte())
            input.put(pixel.toByte())
        }
        input.rewind()
        scoreOutput.rewind()
        boxOutput.rewind()
        interpreter.runForMultipleInputsOutputs(
            arrayOf<Any>(input),
            mapOf<Int, Any>(boxIndex to boxOutput, 1 - boxIndex to scoreOutput),
        )
        scoreOutput.rewind()
        scoreOutput.asFloatBuffer().get(scores)
        boxOutput.rewind()
        boxOutput.asFloatBuffer().get(boxes)
        return decode(scores, boxes, anchors, names, threshold, limit, wanted)
    }

    override fun close() = interpreter.close()

    private fun buffer(size: Int): ByteBuffer = ByteBuffer.allocateDirect(size).order(ByteOrder.nativeOrder())
}

/** Looks for what [camera] is set to find. The limit is for each part, so that a busy street cannot hide the driveway. */
fun Detector.look(frame: Bitmap, camera: Camera): Found {
    val wanted = camera.detectGroups.flatMap { it.names }.toSet()
    val limit = if (camera.zone.isEverything) camera.detectMax else MAX_FOUND
    return camera.sorted(detect(frame, camera.detectThreshold, limit, wanted))
}
