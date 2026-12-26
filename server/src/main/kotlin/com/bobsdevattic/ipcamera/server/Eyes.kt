package com.bobsdevattic.ipcamera.server

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Detected
import com.bobsdevattic.ipcamera.Found
import com.bobsdevattic.ipcamera.MAX_FOUND
import com.bobsdevattic.ipcamera.MotionGate
import com.bobsdevattic.ipcamera.anchors
import com.bobsdevattic.ipcamera.decode
import com.bobsdevattic.ipcamera.sorted
import java.awt.Color
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import java.awt.image.DataBufferByte
import java.io.ByteArrayOutputStream
import java.nio.FloatBuffer
import javax.imageio.ImageIO
import kotlin.math.exp

/** One picture from a camera, the way the camera sends it. */
class Picture(val image: BufferedImage) {
    constructor(width: Int, height: Int, blueGreenRed: ByteArray) : this(BufferedImage(width, height, BufferedImage.TYPE_3BYTE_BGR)) {
        blueGreenRed.copyInto((image.raster.dataBuffer as DataBufferByte).data)
    }

    /** Stretched to another size, and turned if [camera] says so. */
    fun drawn(width: Int, height: Int, camera: Camera? = null): BufferedImage = stretch(Area.ALL, width, height, camera)

    /** The same for a [part] of the picture as the app shows it. */
    fun stretch(part: Area, width: Int, height: Int, camera: Camera? = null): BufferedImage =
        BufferedImage(width, height, BufferedImage.TYPE_INT_RGB).also { draw(it, part, 0, 0, width, height, camera) }

    private fun draw(target: BufferedImage, part: Area, x: Int, y: Int, width: Int, height: Int, camera: Camera?) {
        val across = camera?.flipHorizontal == true
        val down = camera?.flipVertical == true
        fun left(value: Float) = Math.round(value * image.width)
        fun top(value: Float) = Math.round(value * image.height)
        target.createGraphics().run {
            setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR)
            drawImage(
                image, x, y, x + width, y + height,
                left(if (across) 1 - part.left else part.left), top(if (down) 1 - part.top else part.top),
                left(if (across) 1 - part.right else part.right), top(if (down) 1 - part.bottom else part.bottom), null,
            )
            dispose()
        }
    }

    /** Scales a [part] to fit without changing its shape. The rest is gray, as the models are used to. */
    fun fit(part: Area, width: Int, height: Int, camera: Camera, centered: Boolean = false): Fitted {
        val partWidth = ((part.right - part.left) * image.width).coerceAtLeast(1f)
        val partHeight = ((part.bottom - part.top) * image.height).coerceAtLeast(1f)
        val scale = minOf(width / partWidth, height / partHeight)
        val shownWidth = Math.round(partWidth * scale).coerceIn(1, width)
        val shownHeight = Math.round(partHeight * scale).coerceIn(1, height)
        val x = if (centered) (width - shownWidth) / 2 else 0
        val y = if (centered) (height - shownHeight) / 2 else 0
        val target = BufferedImage(width, height, BufferedImage.TYPE_INT_RGB)
        target.createGraphics().run {
            color = Color(114, 114, 114)
            fillRect(0, 0, width, height)
            dispose()
        }
        draw(target, part, x, y, shownWidth, shownHeight, camera)
        return Fitted(target, part, x, y, shownWidth, shownHeight)
    }

    /** A [part] as a JPEG file, not larger than [most] pixels to a side. */
    fun jpeg(part: Area, camera: Camera, most: Int): ByteArray {
        val width = ((part.right - part.left) * image.width).coerceAtLeast(1f)
        val height = ((part.bottom - part.top) * image.height).coerceAtLeast(1f)
        val scale = minOf(1f, most / maxOf(width, height))
        val drawn = stretch(part, Math.round(width * scale).coerceAtLeast(1), Math.round(height * scale).coerceAtLeast(1), camera)
        return ByteArrayOutputStream().also { ImageIO.write(drawn, "jpg", it) }.toByteArray()
    }

    fun jpeg(camera: Camera): ByteArray = jpeg(Area.ALL, camera, MOST_PHOTO)

    /** What [MotionGate] looks at. */
    fun small(): IntArray = drawn(MotionGate.WIDTH, MotionGate.HEIGHT).colors()

    private companion object {
        const val MOST_PHOTO = 1280
    }
}

fun BufferedImage.colors(): IntArray = getRGB(0, 0, width, height, null, 0, width)

/** Red, green and blue one after the other, or the other way around, each multiplied by [scale]. */
fun BufferedImage.planes(scale: Float, blueFirst: Boolean = false): FloatArray {
    val pixels = colors()
    val values = FloatArray(pixels.size * 3)
    val red = if (blueFirst) 2 * pixels.size else 0
    val blue = if (blueFirst) 0 else 2 * pixels.size
    for (i in pixels.indices) {
        val color = pixels[i]
        values[red + i] = (color shr 16 and 0xFF) * scale
        values[pixels.size + i] = (color shr 8 and 0xFF) * scale
        values[blue + i] = (color and 0xFF) * scale
    }
    return values
}

/** Finds objects, with the phone's more accurate model or a stronger one. All cameras share one. */
class Eyes(
    private val folder: ModelFolder,
    private val threads: Int = (Runtime.getRuntime().availableProcessors() / 2).coerceIn(1, 4),
) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private var model = ObjectModel.STANDARD
    private var session = open(model)

    /** Also has gaps, for things the model was never taught. */
    private val names = resource("labels.txt").toString(Charsets.UTF_8).lines().filter { it.isNotEmpty() }
    private val taught = names.filter { it != "???" }
    private val anchors = anchors(SIZE)

    /** How long one picture takes lately, in milliseconds, or 0. */
    @Volatile
    var pace = 0f
        private set

    private fun open(model: ObjectModel) =
        if (model.file == null) environment.open(resource("efficientdet_lite2.onnx"), threads) else environment.open(folder.file(model.file), threads)

    @Synchronized
    fun use(new: ObjectModel) {
        if (new == model) return
        val opened = open(new)
        session.close()
        session = opened
        model = new
        pace = 0f
    }

    /** Looks for what is [wanted], or everything if that is empty. One at a time, because each already uses several processor cores. */
    @Synchronized
    fun look(picture: Picture, camera: Camera, wanted: Set<String> = camera.detectGroups.flatMap { it.names }.toSet()): Found {
        val start = System.nanoTime()
        val limit = if (camera.zone.isEverything) camera.detectMax else MAX_FOUND
        val objects = if (model == ObjectModel.STANDARD) standard(picture, camera, wanted, limit) else strong(picture, camera, wanted, limit)
        val took = (System.nanoTime() - start) / 1e6f
        pace = if (pace == 0f) took else pace * 0.9f + took * 0.1f
        return camera.sorted(objects)
    }

    private fun standard(picture: Picture, camera: Camera, wanted: Set<String>, limit: Int): List<Detected> {
        val pixels = picture.drawn(SIZE, SIZE, camera).colors()
        val values = FloatArray(pixels.size * 3)
        pixels.forEachIndexed { index, color ->
            values[index * 3] = ((color shr 16 and 0xFF) - 127.5f) / 127.5f
            values[index * 3 + 1] = ((color shr 8 and 0xFF) - 127.5f) / 127.5f
            values[index * 3 + 2] = ((color and 0xFF) - 127.5f) / 127.5f
        }
        val shape = longArrayOf(1, SIZE.toLong(), SIZE.toLong(), 3)
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { result ->
                // The two outputs are told apart by size: one value per name, or four box offsets.
                val outputs = result.map { it.value as OnnxTensor }.associateBy { it.info.shape[2] }
                return decode(
                    outputs.getValue(names.size.toLong()).values(),
                    outputs.getValue(4L).values(),
                    anchors,
                    names,
                    camera.detectThreshold,
                    limit,
                    wanted,
                )
            }
        }
    }

    private fun strong(picture: Picture, camera: Camera, wanted: Set<String>, limit: Int): List<Detected> {
        val fitted = picture.fit(Area.ALL, STRONG_SIZE, STRONG_SIZE, camera)
        val shape = longArrayOf(1, 3, STRONG_SIZE.toLong(), STRONG_SIZE.toLong())
        val rows = OnnxTensor.createTensor(environment, FloatBuffer.wrap(fitted.image.planes(1f, blueFirst = true)), shape).use { tensor ->
            session.run(mapOf(session.inputNames.first() to tensor)).use { (it[0] as OnnxTensor).values() }
        }
        val found = mutableListOf<Detected>()
        // Each row: middle, size, whether there is anything, and how much it looks like each thing.
        val length = 5 + taught.size
        var row = 0
        for (stride in listOf(8, 16, 32)) {
            val columns = STRONG_SIZE / stride
            for (cell in 0 until columns * columns) {
                val at = row++ * length
                if (rows[at + 4] < camera.detectThreshold) continue
                var best = -1
                var score = camera.detectThreshold
                for (index in taught.indices) {
                    val value = rows[at + 4] * rows[at + 5 + index]
                    if (value >= score && (wanted.isEmpty() || taught[index] in wanted)) {
                        best = index
                        score = value
                    }
                }
                if (best < 0) continue
                val x = (rows[at] + cell % columns) * stride
                val y = (rows[at + 1] + cell / columns) * stride
                val width = exp(rows[at + 2]) * stride
                val height = exp(rows[at + 3]) * stride
                found.add(fitted.shown(taught[best], score, x - width / 2, y - height / 2, x + width / 2, y + height / 2))
            }
        }
        return found.withoutDoubles(limit)
    }

    override fun close() = session.close()

    private companion object {
        const val SIZE = 448
        const val STRONG_SIZE = 640
    }
}

fun resource(name: String): ByteArray =
    checkNotNull(Eyes::class.java.getResourceAsStream("/$name")) { "$name is missing" }.use { it.readBytes() }
