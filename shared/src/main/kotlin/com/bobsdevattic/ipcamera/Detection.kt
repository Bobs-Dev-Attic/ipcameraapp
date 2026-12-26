package com.bobsdevattic.ipcamera

import kotlin.math.ceil
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow

enum class DetectModel(val label: String, val file: String, val inputSize: Int) {
    FAST("Fast (Lite0)", "efficientdet_lite0_int8.tflite", 320),
    ACCURATE("Accurate (Lite2)", "efficientdet_lite2_int8.tflite", 448),
}

/** Sets of the model's object names that can be switched on together. */
enum class ObjectGroup(val label: String, val names: Set<String>) {
    PEOPLE("People", setOf("person")),
    VEHICLES("Vehicles", setOf("bicycle", "car", "motorcycle", "bus", "truck")),
    ANIMALS("Animals", setOf("bird", "cat", "dog", "horse", "sheep", "cow", "bear")),
    BAGS("Bags", setOf("backpack", "handbag", "suitcase")),
}

/** An object found in a frame. The edges are fractions of the frame's width and height. */
data class Detected(
    val name: String,
    val score: Float,
    val left: Float,
    val top: Float,
    val right: Float,
    val bottom: Float,
)

private const val MAX_OVERLAP = 0.5f

/**
 * The boxes an EfficientDet-Lite model measures its answers from, four numbers each:
 * center y, center x, height and width.
 */
fun anchors(inputSize: Int): FloatArray {
    val shapes = listOf(1.0f to 1.0f, 1.4f to 0.7f, 0.7f to 1.4f) // width, height
    val out = ArrayList<Float>()
    for (level in 3..7) {
        val stride = (1 shl level).toFloat()
        val cells = ceil(inputSize / stride).toInt()
        for (y in 0 until cells) for (x in 0 until cells) {
            for (octave in 0 until 3) {
                val base = 3f * stride * 2f.pow(octave / 3f)
                for ((width, height) in shapes) {
                    out.add((y + 0.5f) * stride / inputSize)
                    out.add((x + 0.5f) * stride / inputSize)
                    out.add(base * height / inputSize)
                    out.add(base * width / inputSize)
                }
            }
        }
    }
    return out.toFloatArray()
}

/**
 * Turns the model's raw output into objects: [scores] holds one value per name for each anchor,
 * and [boxes] four offsets per anchor. Overlapping boxes of the same name are reduced to the best.
 */
fun decode(
    scores: FloatArray,
    boxes: FloatArray,
    anchors: FloatArray,
    names: List<String>,
    threshold: Float,
    limit: Int,
    wanted: Set<String>,
): List<Detected> {
    val classes = names.size
    val candidates = ArrayList<Detected>()
    for (anchor in 0 until anchors.size / 4) {
        var best = -1
        var score = threshold
        for (index in 0 until classes) {
            val value = scores[anchor * classes + index]
            if (value >= score && (wanted.isEmpty() || names[index] in wanted)) {
                best = index
                score = value
            }
        }
        if (best < 0) continue
        val i = anchor * 4
        val y = boxes[i] * anchors[i + 2] + anchors[i]
        val x = boxes[i + 1] * anchors[i + 3] + anchors[i + 1]
        val height = exp(boxes[i + 2]) * anchors[i + 2]
        val width = exp(boxes[i + 3]) * anchors[i + 3]
        candidates.add(
            Detected(
                names[best],
                score,
                (x - width / 2).coerceIn(0f, 1f),
                (y - height / 2).coerceIn(0f, 1f),
                (x + width / 2).coerceIn(0f, 1f),
                (y + height / 2).coerceIn(0f, 1f),
            ),
        )
    }
    val kept = ArrayList<Detected>()
    for (candidate in candidates.sortedByDescending { it.score }) {
        if (kept.size >= limit) break
        if (kept.none { it.name == candidate.name && overlap(it, candidate) > MAX_OVERLAP }) kept.add(candidate)
    }
    return kept
}

/** Shared area divided by combined area. */
fun overlap(a: Detected, b: Detected): Float {
    val width = max(0f, min(a.right, b.right) - max(a.left, b.left))
    val height = max(0f, min(a.bottom, b.bottom) - max(a.top, b.top))
    val shared = width * height
    val total = (a.right - a.left) * (a.bottom - a.top) + (b.right - b.left) * (b.bottom - b.top) - shared
    return if (total > 0f) shared / total else 0f
}
