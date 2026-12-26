package com.bobsdevattic.ipcamera.server

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Detected
import com.bobsdevattic.ipcamera.ObjectGroup
import com.bobsdevattic.ipcamera.ServerSighting
import com.bobsdevattic.ipcamera.overlap
import java.awt.image.BufferedImage
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import kotlin.math.exp
import kotlin.math.sqrt

/** The text on a plate, and how sure the model is of its least readable character. */
data class Reading(val text: String, val sure: Float)

/**
 * Finds faces and reads license plates. It finds where a face is but not whose it is: nothing here can recognise a
 * person. All cameras share one, and each model is loaded when it is first needed.
 */
class Closeups(private val folder: ModelFolder) : AutoCloseable {
    private val environment = OrtEnvironment.getEnvironment()
    private val opened = mutableListOf<OrtSession>()
    private val faceModel by lazy { environment.open(resource("yunet.onnx")).also(opened::add) }
    private val plateModel by lazy { environment.open(folder.file("plates.onnx")).also(opened::add) }
    private val textModel by lazy { environment.open(folder.file("plate_text.onnx")).also(opened::add) }

    /** The best face in [part] of the picture. */
    @Synchronized
    fun face(picture: Picture, part: Area, camera: Camera): Detected? {
        val fitted = picture.fit(part, FACE_SIZE, FACE_SIZE, camera)
        val values = fitted.image.planes(1f, blueFirst = true)
        val shape = longArrayOf(1, 3, FACE_SIZE.toLong(), FACE_SIZE.toLong())
        val faces = mutableListOf<Detected>()
        OnnxTensor.createTensor(environment, FloatBuffer.wrap(values), shape).use { tensor ->
            faceModel.run(mapOf(faceModel.inputNames.first() to tensor)).use { result ->
                fun output(name: String) = (result.get(name).get() as OnnxTensor).values()
                for (stride in listOf(8, 16, 32)) {
                    val classes = output("cls_$stride")
                    val objects = output("obj_$stride")
                    val boxes = output("bbox_$stride")
                    val columns = FACE_SIZE / stride
                    for (cell in classes.indices) {
                        val score = sqrt(classes[cell].coerceIn(0f, 1f) * objects[cell].coerceIn(0f, 1f))
                        if (score < FACE_SCORE) continue
                        val x = (cell % columns + boxes[cell * 4]) * stride
                        val y = (cell / columns + boxes[cell * 4 + 1]) * stride
                        val width = exp(boxes[cell * 4 + 2]) * stride
                        val height = exp(boxes[cell * 4 + 3]) * stride
                        faces.add(fitted.shown("face", score, x - width / 2, y - height / 2, x + width / 2, y + height / 2))
                    }
                }
            }
        }
        return faces.maxByOrNull { it.score }
    }

    /** Finds a plate in [part] of the picture and reads it. */
    @Synchronized
    fun plate(picture: Picture, part: Area, camera: Camera): Pair<Detected, Reading>? {
        val fitted = picture.fit(part, PLATE_SIZE, PLATE_SIZE, camera, centered = true)
        val shape = longArrayOf(1, 3, PLATE_SIZE.toLong(), PLATE_SIZE.toLong())
        val best = OnnxTensor.createTensor(environment, FloatBuffer.wrap(fitted.image.planes(1 / 255f)), shape).use { tensor ->
            plateModel.run(mapOf(plateModel.inputNames.first() to tensor)).use { result ->
                // Each row: picture, left, top, right, bottom, kind, score.
                val rows = (result[0] as OnnxTensor).values()
                (0 until rows.size / 7).map { it * 7 }.filter { rows[it + 6] >= PLATE_SCORE }.maxByOrNull { rows[it + 6] }
                    ?.let { fitted.shown("plate", rows[it + 6], rows[it + 1], rows[it + 2], rows[it + 3], rows[it + 4]) }
            }
        } ?: return null
        if ((best.right - best.left) * picture.image.width < MIN_PLATE) return null
        return read(picture, best, camera)?.let { best to it }
    }

    private fun read(picture: Picture, plate: Detected, camera: Camera): Reading? {
        val pixels = picture.stretch(plate.area(), TEXT_WIDTH, TEXT_HEIGHT, camera).colors()
        val bytes = ByteBuffer.allocateDirect(pixels.size * 3)
        for (color in pixels) bytes.put((color shr 16).toByte()).put((color shr 8).toByte()).put(color.toByte())
        bytes.rewind()
        val shape = longArrayOf(1, TEXT_HEIGHT.toLong(), TEXT_WIDTH.toLong(), 3)
        val scores = OnnxTensor.createTensor(environment, bytes, shape, ai.onnxruntime.OnnxJavaType.UINT8).use { tensor ->
            textModel.run(mapOf(textModel.inputNames.first() to tensor)).use { (it[0] as OnnxTensor).values() }
        }
        return decodePlate(scores)
    }

    override fun close() = opened.forEach { it.close() }

    companion object {
        private const val FACE_SIZE = 640
        private const val FACE_SCORE = 0.7f
        private const val PLATE_SIZE = 384
        private const val PLATE_SCORE = 0.4f

        /** Narrower ones cannot be read, in pixels. */
        private const val MIN_PLATE = 40
        private const val TEXT_WIDTH = 128
        private const val TEXT_HEIGHT = 64
        private const val LETTERS = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZ_"

        /** Picks the likeliest letter for each place. The last letter means that the place is empty. */
        fun decodePlate(scores: FloatArray): Reading? {
            val best = scores.toList().chunked(LETTERS.length).map { place -> place.indices.maxBy { place[it] }.let { it to place[it] } }
            val used = best.filter { it.first != LETTERS.lastIndex }
            if (used.size < 3) return null
            return Reading(used.joinToString("") { LETTERS[it.first].toString() }, used.minOf { it.second })
        }
    }
}

/** Something seen up close, to be kept. */
class Closeup(val kind: String, val text: String, val picture: ByteArray, val eventId: Long?)

/** Picks the best face of each person and the best reading of each vehicle's plate at one camera. Not thread safe. */
class Portraits(
    private val camera: Camera,
    private val look: CameraLook,
    private val closeups: Closeups,
    private val onSeen: (Closeup) -> Unit,
) {
    private class Notes {
        var firstAt = 0L
        var worth = 0f
        var picture: ByteArray? = null
        val readings = HashMap<String, Float>()
        val counts = HashMap<String, Int>()
        var misses = 0
        var nextTry = 0L
        var done = false
    }

    private val notes = HashMap<Track, Notes>()
    private val lastPlates = HashMap<String, Long>()

    fun look(picture: Picture, tracks: Collection<Track>, now: Long) {
        // The largest are the nearest.
        val near = tracks.sortedByDescending { (it.box.right - it.box.left) * (it.box.bottom - it.box.top) }
        if (look.faces) near.filter { it.kind == ObjectGroup.PEOPLE }.take(MOST).forEach { face(picture, it, now) }
        if (look.plates) near.filter { it.kind == ObjectGroup.VEHICLES && it.name != "bicycle" }.take(MOST).forEach { plate(picture, it, now) }
    }

    private fun due(note: Notes, now: Long) = !note.done && now >= note.nextTry

    private fun missed(note: Notes, now: Long) {
        // Someone who walks away, or a parked car seen from the side, needs no hurry.
        if (++note.misses > 10) note.nextTry = now + 2_000
    }

    private fun face(picture: Picture, track: Track, now: Long) {
        val note = notes.getOrPut(track) { Notes() }
        if (!due(note, now)) return
        val box = track.box
        val height = box.bottom - box.top
        val head = Area(box.left, box.top - height * 0.05f, box.right, box.top + height * 0.6f).grown(0.1f, 0f)
        val face = closeups.face(picture, head, camera)
        val width = if (face == null) 0f else (face.right - face.left) * picture.image.width
        if (face == null || width < MIN_FACE) {
            missed(note, now)
        } else {
            if (note.picture == null) note.firstAt = now
            // A larger face shows more, but a clear small one beats a blurred large one.
            val worth = face.score * face.score * width.coerceAtMost(200f)
            if (worth > note.worth * 1.1f) {
                note.worth = worth
                note.picture = picture.jpeg(face.area().grown(0.5f, 0.5f), camera, MOST_PIXELS)
            }
        }
        if (note.picture != null && now - note.firstAt >= DECIDE_MS) finish(track, note, now)
    }

    private fun plate(picture: Picture, track: Track, now: Long) {
        val note = notes.getOrPut(track) { Notes() }
        if (!due(note, now)) return
        val found = closeups.plate(picture, track.box.area().grown(0.03f, 0.03f), camera)
        if (found == null) {
            missed(note, now)
        } else {
            val (box, reading) = found
            if (note.picture == null) note.firstAt = now
            note.readings.merge(reading.text, reading.sure, Float::plus)
            note.counts.merge(reading.text, 1, Int::plus)
            if (reading.sure > note.worth) {
                note.worth = reading.sure
                note.picture = picture.jpeg(box.area().grown(0.3f, 0.8f), camera, MOST_PIXELS)
            }
        }
        if (note.picture != null && now - note.firstAt >= DECIDE_MS) finish(track, note, now)
    }

    /** Call this when [track] is over. */
    fun ended(track: Track, now: Long) {
        notes.remove(track)?.let { if (!it.done) finish(track, it, now) }
    }

    private fun finish(track: Track, note: Notes, now: Long) {
        note.done = true
        val picture = note.picture ?: return
        note.picture = null
        var text = ""
        if (track.kind == ObjectGroup.VEHICLES) {
            val best = note.readings.maxBy { it.value }
            val count = note.counts.getValue(best.key)
            // One doubtful reading is worse than none.
            val sureness = best.value / count
            if (sureness < if (count > 1) 0.5f else 0.8f) return
            text = best.key
            lastPlates.values.removeAll { now - it > SAME_PLATE_MS }
            if (lastPlates.put(text, now) != null) return
        }
        onSeen(Closeup(if (text.isEmpty()) ServerSighting.FACE else ServerSighting.PLATE, text, picture, track.eventId))
    }

    private companion object {
        /** Looked at in one picture, so that a crowd does not hold everything up. */
        const val MOST = 4

        /** Time to get a better look. */
        const val DECIDE_MS = 6_000L
        const val SAME_PLATE_MS = 10 * 60_000L

        /** In pixels. */
        const val MIN_FACE = 28f
        const val MOST_PIXELS = 400
    }
}

/** A part of the picture as the app shows it, in fractions. */
data class Area(val left: Float, val top: Float, val right: Float, val bottom: Float) {
    /** Larger by fractions of its width and height on each side, but not beyond the picture. */
    fun grown(x: Float, y: Float): Area {
        val width = (right - left) * x
        val height = (bottom - top) * y
        return Area(
            (left - width).coerceIn(0f, 1f),
            (top - height).coerceIn(0f, 1f),
            (right + width).coerceIn(0f, 1f),
            (bottom + height).coerceIn(0f, 1f),
        )
    }

    companion object {
        val ALL = Area(0f, 0f, 1f, 1f)
    }
}

fun Detected.area() = Area(left, top, right, bottom)

/** Part of a picture, scaled into a square without changing its shape. */
class Fitted(val image: BufferedImage, private val part: Area, private val x: Int, private val y: Int, private val width: Int, private val height: Int) {
    /** Turns pixels of [image] into fractions of the whole picture. */
    fun shown(name: String, score: Float, left: Float, top: Float, right: Float, bottom: Float): Detected {
        fun across(value: Float) = (part.left + (value - x) / width * (part.right - part.left)).coerceIn(0f, 1f)
        fun down(value: Float) = (part.top + (value - y) / height * (part.bottom - part.top)).coerceIn(0f, 1f)
        return Detected(name, score, across(left), down(top), across(right), down(bottom))
    }
}

/** Keeps the best of overlapping boxes with the same name. */
fun List<Detected>.withoutDoubles(limit: Int): List<Detected> {
    val kept = mutableListOf<Detected>()
    for (box in sortedByDescending { it.score }) {
        if (kept.size >= limit) break
        if (kept.none { it.name == box.name && overlap(it, box) > 0.45f }) kept.add(box)
    }
    return kept
}
