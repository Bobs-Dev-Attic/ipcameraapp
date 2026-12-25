package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDateTime
import java.time.LocalTime

class AlertsTest {
    private val noon = LocalDateTime.of(2026, 12, 25, 12, 0, 0)

    private fun saved(second: Long, label: String = "person", extension: String = "mp4", camera: String = "door") =
        SavedFile(File("$second.$extension"), camera, noon.plusSeconds(second), label)

    @Test
    fun quietHoursMayPassMidnight() {
        val quiet = QuietHours(on = true, from = LocalTime.of(22, 0), to = LocalTime.of(7, 0))
        assertTrue(quiet.isQuiet(LocalTime.of(23, 30)))
        assertTrue(quiet.isQuiet(LocalTime.of(6, 59)))
        assertFalse(quiet.isQuiet(LocalTime.of(7, 0)))
        assertFalse(quiet.copy(on = false).isQuiet(LocalTime.of(23, 30)))
    }

    @Test
    fun findsTheClipThatWasRunning() {
        val files = listOf(saved(0), saved(40), saved(90))
        assertEquals(files[1], files.showing("door", noon.plusSeconds(55), 20))
        assertEquals(files[1], files.showing("door", noon.plusSeconds(40).plusNanos(900_000_000), 20))
    }

    @Test
    fun findsNoClipThatHadEndedOrIsFromElsewhere() {
        val files = listOf(saved(0), saved(40, camera = "yard"), saved(40, label = SavedFile.RECORDING))
        assertNull(files.showing("door", noon.plusSeconds(41), 20))
    }

    @Test
    fun findsThePhotoOfTheAlert() {
        val files = listOf(saved(0, extension = "jpg"), saved(31, extension = "jpg"))
        assertEquals(files[1], files.showing("door", noon.plusSeconds(30), 20))
        assertNull(files.showing("door", noon.plusSeconds(20), 20))
    }

    @Test
    fun alertsAloneAreEnoughForTheBackground() {
        val camera = Camera(name = "Door", host = "192.168.1.2").withAlerts(true)
        assertTrue(camera.detect && camera.reacts)
        assertFalse(camera.records)
        val watched = camera.withBackground(true)
        assertTrue(watched.watched)
        assertEquals(RecordMode.OFF, watched.record.mode)
        assertFalse(watched.withAlerts(false).watched)
    }

    @Test
    fun alertsForSoundsLeaveObjectsOff() {
        val camera = Camera(name = "Door", host = "192.168.1.2", sounds = SoundSettings(on = true)).withAlerts(true)
        assertTrue(camera.reacts)
        assertFalse(camera.detect)
    }
}
