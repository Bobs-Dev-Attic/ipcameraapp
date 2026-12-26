package com.bobsdevattic.ipcamera

import android.graphics.Bitmap
import kotlin.math.hypot

/**
 * The parts of the picture where objects do not count, as cells of a grid. It is kept the way the camera sends the
 * picture, so that it still fits after the picture is flipped in the app.
 */
data class Zone(val ignored: Set<Int> = emptySet()) {
    val isEverything: Boolean get() = ignored.isEmpty()
    val isNothing: Boolean get() = ignored.size == CELLS

    /** Whether the point counts. [x] and [y] are fractions of the picture's width and height. */
    fun watches(x: Float, y: Float): Boolean = cell((x * COLUMNS).toInt(), (y * ROWS).toInt()) !in ignored

    /** Ignores or watches the cells around a point. */
    fun painted(x: Float, y: Float, ignore: Boolean): Zone {
        val touched = (0 until CELLS).filter {
            hypot(it % COLUMNS + 0.5f - x * COLUMNS, it / COLUMNS + 0.5f - y * ROWS) <= BRUSH
        }
        return Zone(if (ignore) ignored + touched else ignored - touched.toSet())
    }

    /** Whether something that moves in this cell may matter: in the zone, or right beside it. */
    fun isNear(cell: Int): Boolean {
        if (isEverything) return true
        val column = cell % COLUMNS
        val row = cell / COLUMNS
        return (-1..1).any { dy -> (-1..1).any { dx -> cell(column + dx, row + dy) !in ignored } }
    }

    /** One character for each cell, to be read by [parse]. */
    fun text(): String =
        if (isEverything) "" else String(CharArray(CELLS) { if (it in ignored) IGNORED else WATCHED })

    companion object {
        const val COLUMNS = 32
        const val ROWS = 18
        const val CELLS = COLUMNS * ROWS
        private const val BRUSH = 1.3f
        private const val IGNORED = '0'
        private const val WATCHED = '1'

        val NOTHING = Zone((0 until CELLS).toSet())

        fun parse(text: String): Zone =
            if (text.length == CELLS) Zone(text.indices.filter { text[it] == IGNORED }.toSet()) else Zone()

        private fun cell(column: Int, row: Int) =
            row.coerceIn(0, ROWS - 1) * COLUMNS + column.coerceIn(0, COLUMNS - 1)
    }
}

/** The point of the camera's own picture that is shown at [x], [y], or the other way around. */
fun Camera.unflipped(x: Float, y: Float): Pair<Float, Float> =
    (if (flipHorizontal) 1 - x else x) to (if (flipVertical) 1 - y else y)

/** Whether [seen] is in the zone. That depends on where it touches the ground, not on how tall it is. */
fun Camera.watches(seen: Detected): Boolean {
    val (x, y) = unflipped((seen.left + seen.right) / 2, seen.bottom)
    return zone.watches(x, y)
}

/** What was found in a picture: the [counting] objects, and those [outside] the camera's zone. */
data class Found(val counting: List<Detected>, val outside: List<Detected>)

/** The most there can be in one picture, before the camera's own limit. */
private const val MAX_FOUND = 50

/** Looks for what [camera] is set to find. The limit is for each part, so that a busy street cannot hide the driveway. */
fun Detector.look(frame: Bitmap, camera: Camera): Found {
    val wanted = camera.detectGroups.flatMap { it.names }.toSet()
    val limit = if (camera.zone.isEverything) camera.detectMax else MAX_FOUND
    return camera.sorted(detect(frame, camera.detectThreshold, limit, wanted))
}

/** Splits [objects], which start with the surest. */
fun Camera.sorted(objects: List<Detected>): Found {
    val (counting, outside) = objects.partition(::watches)
    return Found(counting.take(detectMax), outside.take(detectMax))
}
