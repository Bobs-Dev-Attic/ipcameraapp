package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Duration
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime

class BatterySettingsTest {
    private val noon = LocalTime.NOON

    @Test
    fun runsAtHomeOnBatteryByDefault() {
        assertNull(BatterySettings().pauseReason(noon, charging = false, wifi = true, away = false))
    }

    @Test
    fun pausesAwayFromHome() {
        val settings = BatterySettings(onlyHome = true)
        assertEquals("paused, not on Wi-Fi", settings.pauseReason(noon, charging = true, wifi = false, away = false))
        assertNotNull(settings.pauseReason(noon, charging = true, wifi = true, away = true))
    }

    @Test
    fun pausesWhenUnpluggedOnlyIfAsked() {
        val settings = BatterySettings(onlyHome = false, onlyCharging = true)
        assertEquals("paused, not charging", settings.pauseReason(noon, charging = false, wifi = true, away = false))
        assertNull(settings.pauseReason(noon, charging = true, wifi = false, away = true))
    }

    @Test
    fun neverPausesWithEverythingOff() {
        assertNull(BatterySettings(onlyHome = false).pauseReason(noon, charging = false, wifi = false, away = true))
    }

    @Test
    fun hoursCanGoPastMidnight() {
        val night = BatterySettings(scheduled = true, from = LocalTime.of(22, 0), to = LocalTime.of(6, 0))
        assertTrue(night.isTime(LocalTime.of(22, 0)))
        assertTrue(night.isTime(LocalTime.MIDNIGHT))
        assertTrue(night.isTime(LocalTime.of(5, 59)))
        assertFalse(night.isTime(LocalTime.of(6, 0)))
        assertFalse(night.isTime(noon))
        assertNotNull(night.pauseReason(noon, charging = true, wifi = true, away = false))
    }

    @Test
    fun hoursWithinADay() {
        val work = BatterySettings(scheduled = true, from = LocalTime.of(9, 0), to = LocalTime.of(17, 0))
        assertTrue(work.isTime(noon))
        assertFalse(work.isTime(LocalTime.of(17, 0)))
        assertFalse(work.isTime(LocalTime.of(8, 59)))
        assertTrue("not in use", work.copy(scheduled = false).isTime(LocalTime.of(20, 0)))
        assertTrue("the same time twice is all day", work.copy(to = work.from).isTime(LocalTime.of(20, 0)))
    }

    @Test
    fun countsDownToTheNextStart() {
        val settings = BatterySettings(scheduled = true, from = LocalTime.of(22, 0), to = LocalTime.of(6, 0))
        val day = LocalDate.of(2026, 12, 25)
        assertEquals(Duration.ofHours(10), settings.untilStart(day.atTime(noon)))
        assertEquals(Duration.ofHours(23), settings.untilStart(LocalDateTime.of(day, LocalTime.of(23, 0))))
    }
}
