package com.bobsdevattic.ipcamera

import kotlin.math.abs

/**
 * Tells whether something moves in the picture, which takes far less work than finding objects.
 * It looks at the brightness of [CELLS_X] by [CELLS_Y] cells. Cells that hardly ever rest, such as
 * the clock many cameras draw over the picture, stop counting after a minute or so. Motion far from the [zone]
 * does not count either.
 */
class MotionGate(zone: Zone = Zone()) {
    private val counts = BooleanArray(CELLS_X * CELLS_Y, zone::isNear)

    /** What each cell normally looks like. It slowly follows the picture. */
    private var usual: FloatArray? = null

    /** How often each cell changes, from 0 to 1. */
    private val restless = FloatArray(CELLS_X * CELLS_Y)

    /** Takes the next picture of [WIDTH] by [HEIGHT] pixels, as colors. The first one counts as motion. */
    fun moved(pixels: IntArray): Boolean {
        val cells = brightness(pixels)
        val before = usual ?: run {
            usual = cells
            return true
        }
        var moved = false
        for (i in cells.indices) {
            val changed = abs(cells[i] - before[i]) > MIN_CHANGE
            if (changed && counts[i] && restless[i] < MAX_RESTLESS) moved = true
            restless[i] += ((if (changed) 1f else 0f) - restless[i]) * LEARNING
            before[i] += (cells[i] - before[i]) * FOLLOWING
        }
        return moved
    }

    private fun brightness(pixels: IntArray): FloatArray {
        val cells = FloatArray(CELLS_X * CELLS_Y)
        for (y in 0 until HEIGHT) for (x in 0 until WIDTH) {
            val color = pixels[y * WIDTH + x]
            val light = 0.3f * (color shr 16 and 0xFF) + 0.59f * (color shr 8 and 0xFF) + 0.11f * (color and 0xFF)
            cells[y / CELL * CELLS_X + x / CELL] += light / (CELL * CELL)
        }
        return cells
    }

    companion object {
        private const val CELL = 5
        private const val CELLS_X = Zone.COLUMNS
        private const val CELLS_Y = Zone.ROWS
        const val WIDTH = CELLS_X * CELL
        const val HEIGHT = CELLS_Y * CELL

        /** Out of 255. Noise and compression stay below this once a cell is averaged. */
        private const val MIN_CHANGE = 10f
        private const val MAX_RESTLESS = 0.3f
        private const val LEARNING = 1 / 120f
        private const val FOLLOWING = 0.25f
    }
}
