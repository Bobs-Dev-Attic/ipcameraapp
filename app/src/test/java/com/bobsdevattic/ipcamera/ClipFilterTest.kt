package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test
import java.io.File
import java.time.LocalDate
import java.time.LocalDateTime

class ClipFilterTest {
    private val day = LocalDate.of(2026, 12, 24)

    private fun item(label: String, time: LocalDateTime, extension: String = "mp4", camera: String = "a") =
        SavedFile(File("x.$extension"), camera, time, label)

    private val person = item("person, car", day.atTime(2, 0))
    private val dog = item("dog", day.atTime(13, 30), "jpg", "b")
    private val light = item("traffic light", day.plusDays(1).atTime(18, 0))
    private val all = listOf(person, dog, light)

    @Test
    fun showsEverythingNewestFirstByDefault() {
        assertEquals(listOf(light, dog, person), ClipFilter().apply(all))
        assertEquals(listOf(person, dog, light), ClipFilter(oldestFirst = true).apply(all))
        assertEquals(0, ClipFilter(oldestFirst = true).count)
    }

    @Test
    fun matchesAnyOfTheChosenObjects() {
        assertEquals(listOf(light, person), ClipFilter(objects = setOf("car", "traffic light")).apply(all))
    }

    @Test
    fun narrowsByEveryKindOfChoiceTogether() {
        assertEquals(listOf(dog), ClipFilter(kinds = setOf(SavedKind.PHOTO)).apply(all))
        assertEquals(listOf(dog), ClipFilter(cameras = setOf("b")).apply(all))
        assertEquals(listOf(dog, person), ClipFilter(from = day, to = day).apply(all))
        assertEquals(listOf(person), ClipFilter(to = day, times = setOf(DayPart.NIGHT)).apply(all))
        assertEquals(2, ClipFilter(from = day, times = setOf(DayPart.NIGHT)).count)
    }

    @Test
    fun partsOfTheDayMeetWithoutOverlapping() {
        assertEquals(listOf(light), ClipFilter(times = setOf(DayPart.EVENING)).apply(all))
        assertEquals(emptyList<SavedFile>(), ClipFilter(times = setOf(DayPart.MORNING)).apply(all))
    }
}
