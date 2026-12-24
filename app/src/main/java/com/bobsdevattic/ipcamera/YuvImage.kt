package com.bobsdevattic.ipcamera

import java.nio.ByteBuffer

/** One part (brightness or color) of a decoded video frame. */
class Plane(val data: ByteBuffer, val rowStride: Int, val pixelStride: Int)

/** A decoded video frame as decoders produce it. The picture starts at [left], [top]. */
class YuvImage(
    private val y: Plane,
    private val u: Plane,
    private val v: Plane,
    private val left: Int,
    private val top: Int,
    val width: Int,
    val height: Int,
) {
    /** Fills [out] with the picture stretched to [toWidth] by [toHeight], as opaque ARGB colors. */
    fun toArgb(out: IntArray, toWidth: Int, toHeight: Int, flipHorizontal: Boolean, flipVertical: Boolean) {
        for (row in 0 until toHeight) {
            val shownRow = if (flipVertical) toHeight - 1 - row else row
            val sourceY = top + shownRow * height / toHeight
            val lineY = sourceY * y.rowStride
            val lineU = sourceY / 2 * u.rowStride
            val lineV = sourceY / 2 * v.rowStride
            for (column in 0 until toWidth) {
                val shownColumn = if (flipHorizontal) toWidth - 1 - column else column
                val sourceX = left + shownColumn * width / toWidth
                val light = 298 * ((y.data.get(lineY + sourceX * y.pixelStride).toInt() and 0xFF) - 16)
                val blue = (u.data.get(lineU + sourceX / 2 * u.pixelStride).toInt() and 0xFF) - 128
                val red = (v.data.get(lineV + sourceX / 2 * v.pixelStride).toInt() and 0xFF) - 128
                out[row * toWidth + column] = 0xFF shl 24 or
                    (channel(light + 409 * red) shl 16) or
                    (channel(light - 100 * blue - 208 * red) shl 8) or
                    channel(light + 516 * blue)
            }
        }
    }

    private fun channel(value: Int): Int = ((value + 128) shr 8).coerceIn(0, 255)
}
