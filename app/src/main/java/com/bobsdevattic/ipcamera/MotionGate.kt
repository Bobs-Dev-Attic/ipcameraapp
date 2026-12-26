package com.bobsdevattic.ipcamera

import kotlin.math.abs

/**
 * Tells whether something moves in the picture, which takes far less work than finding objects.
 * It looks at the brightness of [CELLS_X] by [CELLS_Y] cells. Cells that hardly ever rest, such as
 * the clock many cameras draw over the picture, stop counting after a minute or so.
 */
class MotionGate(
    /** How much brighter or darker a cell must get, out of 255. */
    private val minChange: Float = MIN_CHANGE,
    /** Whether motion in the cell with this number counts. */
    counts: (Int) -> Boolean = { true },
) {
    /** How many cells changed, of those that count and of all. */
    data class Change(val counting: Int, val everywhere: Int)

    private val counts = BooleanArray(CELLS_X * CELLS_Y, counts)

    /** What each cell normally looks like. It slowly follows the picture. */
    private var usual: FloatArray? = null

    /** How often each cell changes, from 0 to 1. */
    private val restless = FloatArray(CELLS_X * CELLS_Y)

    /** Like [look], for whether anything moved. The first picture counts as motion. */
    fun moved(pixels: IntArray): Boolean = look(pixels)?.let { it.counting > 0 } ?: true

    /** Makes the next picture the usual one. */
    fun restart() {
        usual = null
    }

    /** Takes the next picture of [WIDTH] by [HEIGHT] pixels, as colors. Returns null for the first one. */
    fun look(pixels: IntArray): Change? {
        val cells = brightness(pixels)
        val before = usual ?: run {
            usual = cells
            return null
        }
        var counting = 0
        var everywhere = 0
        for (i in cells.indices) {
            val changed = abs(cells[i] - before[i]) > minChange
            if (changed) everywhere++
            if (changed && counts[i] && restless[i] < MAX_RESTLESS) counting++
            restless[i] += ((if (changed) 1f else 0f) - restless[i]) * LEARNING
            before[i] += (cells[i] - before[i]) * FOLLOWING
        }
        return Change(counting, everywhere)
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
