package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.awt.Color
import java.awt.Font
import java.awt.RenderingHints
import java.awt.image.BufferedImage
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

class EyesTest {
    private val camera = Camera(name = "", host = "")

    /** A stop sign can be drawn, unlike people and cars. */
    private fun sign() = BufferedImage(640, 360, BufferedImage.TYPE_3BYTE_BGR).apply {
        createGraphics().run {
            setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON)
            color = Color(150, 190, 230)
            fillRect(0, 0, 640, 200)
            color = Color(90, 120, 70)
            fillRect(0, 200, 640, 160)
            color = Color.GRAY
            fillRect(434, 200, 12, 160)
            for ((radius, paint) in listOf(90 to Color.WHITE, 82 to Color(190, 20, 30))) {
                color = paint
                val corners = (0 until 8).map { PI / 8 + it * PI / 4 }
                fillPolygon(
                    corners.map { (440 + radius * cos(it)).toInt() }.toIntArray(),
                    corners.map { (130 + radius * sin(it)).toInt() }.toIntArray(),
                    8,
                )
            }
            color = Color.WHITE
            font = Font(Font.SANS_SERIF, Font.BOLD, 52)
            drawString("STOP", 440 - fontMetrics.stringWidth("STOP") / 2, 149)
            dispose()
        }
    }

    @Test
    fun `finds an object where it is`() = Eyes(ServerTest.models, 2).use { eyes ->
        for (model in ObjectModel.entries) {
            eyes.use(model)
            check(eyes)
        }
    }

    private fun check(eyes: Eyes) {
        val seen = eyes.look(Picture(sign()), camera).counting.first()
        assertEquals("stop sign", seen.name)
        assertEquals(440 / 640f, (seen.left + seen.right) / 2, 0.05f)
        assertEquals(130 / 360f, (seen.top + seen.bottom) / 2, 0.08f)
        // In a picture that the app shows turned, it is on the other side.
        val turned = eyes.look(Picture(sign()), camera.copy(flipHorizontal = true)).counting
        assertTrue(turned.all { (it.left + it.right) / 2 < 0.5f })
    }
}
