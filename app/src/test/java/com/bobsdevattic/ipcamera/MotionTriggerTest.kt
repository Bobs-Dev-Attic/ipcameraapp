package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MotionTriggerTest {
    private val pixel = MotionGate.WIDTH / Zone.COLUMNS

    /** A grey picture with a lighter box, [wide] by [high] cells, that starts in the cell at [x], 4. */
    private fun picture(x: Int = 0, wide: Int = 0, high: Int = 0, light: Int = 90, box: Int = 130) =
        IntArray(MotionGate.WIDTH * MotionGate.HEIGHT) {
            val column = it % MotionGate.WIDTH / pixel
            val row = it / MotionGate.WIDTH / pixel
            val value = if (column in x until x + wide && row in 4 until 4 + high) box else light
            value shl 16 or (value shl 8) or value
        }

    private fun trigger(settings: MotionSettings = MotionSettings(on = true), zone: Zone = Zone()) =
        MotionTrigger(settings, zone).also { trigger -> repeat(5) { assertFalse(trigger.look(picture()).triggered) } }

    @Test
    fun theSizeNeededIsAdjustable() {
        val small = picture(10, wide = 2, high = 4)
        val reading = trigger(MotionSettings(size = 0.01f)).look(small)
        assertTrue(reading.triggered)
        assertEquals(8f / Zone.CELLS, reading.share, 0.0001f)
        assertFalse(trigger(MotionSettings(size = 0.02f)).look(small).triggered)
        assertTrue(trigger(MotionSettings(size = 0.02f)).look(picture(10, wide = 4, high = 4)).triggered)
        // One cell is the least there is.
        assertTrue(trigger(MotionSettings(size = 0.002f)).look(picture(10, wide = 2, high = 1)).triggered)
    }

    @Test
    fun theStrengthNeededIsAdjustable() {
        val faint = picture(10, wide = 4, high = 4, box = 110)
        assertTrue(trigger(MotionSettings(strength = 15)).look(faint).triggered)
        assertFalse(trigger(MotionSettings(strength = 30)).look(faint).triggered)
    }

    @Test
    fun changesOutsideTheZoneDoNotCount() {
        val left = Zone((0 until Zone.CELLS).filter { it % Zone.COLUMNS < Zone.COLUMNS / 2 }.toSet())
        assertFalse(trigger(zone = left).look(picture(4, wide = 4, high = 4)).triggered)
        assertTrue(trigger(zone = left).look(picture(20, wide = 4, high = 4)).triggered)
    }

    @Test
    fun nightVisionIsNoMotionButWhatMovesAfterwardsIs() {
        val trigger = trigger()
        // It takes some pictures to get to the new brightness.
        for (light in listOf(200, 160, 145, 140, 140, 140, 140, 140, 140)) {
            assertFalse(trigger.look(picture(light = light)).triggered)
        }
        assertTrue(trigger.look(picture(10, wide = 4, high = 4, light = 140, box = 60)).triggered)
        assertTrue(trigger(MotionSettings(ignoreWhole = false)).look(picture(light = 200)).triggered)
    }

    @Test
    fun aPictureThatStaysChangedStopsCounting() {
        val trigger = trigger()
        val changed = picture(10, wide = 4, high = 4)
        assertTrue(trigger.look(changed).triggered)
        repeat(10) { trigger.look(changed) }
        assertFalse(trigger.look(changed).triggered)
    }

    @Test
    fun motionAloneIsEnoughToRecord() {
        val camera = Camera(name = "", host = "", motion = MotionSettings(on = true))
        assertFalse(camera.records)
        assertTrue(camera.savingDetections().records)
        assertFalse(camera.savingDetections().detect)
        assertFalse(camera.withAlerts(true).detect)
        assertTrue(camera.withAlerts(true).reacts)
        assertTrue(camera.withBackground(true).watched)
    }
}
