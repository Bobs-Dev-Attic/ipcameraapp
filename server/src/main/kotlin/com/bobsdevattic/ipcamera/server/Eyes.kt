package com.bobsdevattic.ipcamera.server

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Found
import com.bobsdevattic.ipcamera.MAX_FOUND
import com.bobsdevattic.ipcamera.MotionGate
import com.bobsdevattic.ipcamera.anchors
import com.bobsdevattic.ipcamera.decode
import com.bobsdevattic.ipcamera.sorted
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.ByteArrayOutputStream
import java.nio.FloatBuffer
import javax.imageio.ImageIO

/** One picture from a camera, the way the camera sends it. */
class Picture(val image: BufferedImage) {
    constructor(width: Int, height: Int, blueGreenRed: ByteArray) : this(BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)) {
        blueGreenRed.copyInto((image.raster.dataBuffer as DataBufferByte).data)
    }

    /** Stretched to another size, and turned if [camera] says so. */
    fun drawn(width: Int, height: Int, camera: Camera? = null): BufferedImage {
        val target = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        val left = if (camera?.flipHorizontal == true) width else 0
        val top = if (camera?.flipVertical == true) height else 0
        target.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(image, left, top, width - left, height - top, 0, 0, image.width, image.height, null)
            dispose()
        }
        return target
    }

    fun jpeg(camera: Camera): ByteArray =
        ByteArrayOutputStream().also { ImageIO.write(drawn(image.width, image.height, camera), "jpg", it) }.toByteArray()

    /** What [MotionGate] looks at. */
    fun small(): IntArray = drawn(MotionGate.WIDTH, MotionGate.HEIGHT).pixels()
}

private fun BufferedImage.pixels(): IntArray = getRGB(0, 0, width, height, null, 0, width)

/** Finds objects with the phone's more accurate model, in a form that suits a PC. All cameras share one. */
class Eyes(threads: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4)) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val session: OrtSession = OrtSession.SessionOptions().use {
        it.setIntraOpNumThreads(threads)
        environment.createSession(resource("efficientdet_lite2.onnx"), it)
    }
    private val names = resource("labels.txt").toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
    private val anchors = anchors(SIZE)
    private val input = session.inputNames.first()

    /** One at a time, because each already uses several processor cores. */
    @Synchronized
    fun look(picture: Picture, camera: Camera): Found {
        val pixels = picture.drawn(SIZE, SIZE, camera).pixels()
        val values = FloatArray(pixels.size * 3)
        pixels.forEachIndexed { index, color ->
            values[index * 3] = ((color shr 16 and 0xFF) - 127.5f) / 127.5f
            values[index * 3 + 1] = ((color shr 8 and 0xFF) - 127.5f) / 127.5f
            values[index * 3 + 2] = ((color and 0xFF) - 127.5f) / 127.5f
        }
        val shape = longArrayOf(1, SIZE.toLong(), SIZE.toLong(), 3)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape).use { tensor ->
            session.run(mapOf(input to tensor)).use { result ->
                // The two outputs are told apart by size: one value per name, or four box offsets.
                val outputs = result.map { it.value as OnnxTensor }.associateBy { it.info.shape[2] }
                val wanted = camera.detectGroups.flatMap { it.names }.toSet()
                val objects = decode(
                    outputs.getValue(names.size.toLong()).values(),
                    outputs.getValue(4L).values(),
                    anchors,
                    names,
                    camera.detectThreshold,
                    if (camera.zone.isEverything) camera.detectMax else MAX_FOUND,
                    wanted,
                )
                return camera.sorted(objects)
            }
        }
    }

    private fun OnnxTensor.values(): FloatArray = floatBuffer.let { buffer -> FloatArray(buffer.remaining()).also(buffer::get) }

    override fun close() = session.close()

    private companion object {
        const val SIZE = 448
    }
}

fun resource(name: String): ByteArray =
    checkNotNull(Eyes::class.java.getResourceAsStream("/$name")) { "$name is missing" }.use { it.readBytes() }
