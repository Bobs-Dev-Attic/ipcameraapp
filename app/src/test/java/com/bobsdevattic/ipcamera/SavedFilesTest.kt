package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.time.LocalDateTime

class SavedFilesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val noon = LocalDateTime.of(2026, 12, 24, 12, 0)

    private fun SavedFiles.save(camera: String, hour: Long, megabytes: Int, label: String = "person") =
        start(camera, label, "mp4", noon.plusHours(hour)).run {
            part.writeBytes(ByteArray(megabytes * 1024 * 1024))
            keep(limitMb = 5)
        }

    @Test
    fun deletesTheOldestOfTheSameCameraOverTheLimit() {
        val files = SavedFiles(folder.root)
        files.save("other", hour = -9, megabytes = 2)
        for (hour in 0L..3L) files.save("a", hour, megabytes = 2)
        assertEquals(
            listOf("a" to noon.plusHours(3), "a" to noon.plusHours(2), "other" to noon.minusHours(9)),
            files.list().map { it.cameraId to it.time },
        )
    }

    @Test
    fun stepsToTheNextFrame() {
        val frames = listOf(0L, 33L, 66L)
        assertEquals(33L, nextFrame(frames, 0))
        assertEquals(66L, nextFrame(frames, 40))
        assertEquals(null, nextFrame(frames, 66))
    }

    @Test
    fun namesTheGalleryCopySafely() {
        val files = SavedFiles(folder.root)
        files.save("a", 0, 1, "person+car")
        assertEquals("Front-Back 2026-12-24 12.00.00 person, car.mp4", galleryName(files.list().single(), "Front/Back"))
    }

    @Test
    fun keepsTheNewestEvenWhenItIsTooLarge() {
        val files = SavedFiles(folder.root)
        files.save("a", 0, 1)
        files.save("a", 1, 6)
        assertEquals(listOf(noon.plusHours(1)), files.list().map { it.time })
    }

    @Test
    fun whatIsSavedByHandIsNotAnObject() {
        val files = SavedFiles(folder.root)
        val pending = files.start("a", SavedFile.SCREENSHOT, "jpg", noon)
        pending.part.writeBytes(ByteArray(1))
        val kept = pending.keep(1)
        assertEquals(files.list().single(), kept)
        assertEquals("screenshot", kept?.label)
        assertEquals(emptyList<String>(), kept?.objects)
    }

    @Test
    fun readsBackWhatWasSeenAndHidesUnfinishedFiles() {
        val files = SavedFiles(folder.root)
        files.save("a", 0, 1, "person+traffic light")
        files.start("a", "car", "mp4", noon).part.writeBytes(ByteArray(1))
        assertEquals("person, traffic light", files.list().single().label)
    }
}
