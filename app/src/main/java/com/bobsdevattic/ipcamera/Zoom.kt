package com.bobsdevattic.ipcamera

const val MAX_ZOOM = 8f

/** A digital zoom: [scale] about the view's center, then moved by ([x], [y]) pixels. */
data class Zoom(val scale: Float = 1f, val x: Float = 0f, val y: Float = 0f) {
    /**
     * Applies a gesture. The focus is measured from the view's center, and the picture point under
     * it stays under it. The picture cannot be dragged past its edges.
     */
    fun transform(
        factor: Float,
        focusX: Float,
        focusY: Float,
        panX: Float,
        panY: Float,
        width: Float,
        height: Float,
    ): Zoom {
        val next = (scale * factor).coerceIn(1f, MAX_ZOOM)
        val ratio = next / scale
        val limitX = width * (next - 1f) / 2f
        val limitY = height * (next - 1f) / 2f
        return Zoom(
            next,
            (focusX - (focusX - x) * ratio + panX).coerceIn(-limitX, limitX),
            (focusY - (focusY - y) * ratio + panY).coerceIn(-limitY, limitY),
        )
    }
}
