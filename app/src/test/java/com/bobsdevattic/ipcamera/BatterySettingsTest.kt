package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

class BatterySettingsTest {
    @Test
    fun runsAtHomeOnBatteryByDefault() {
        assertNull(BatterySettings().pauseReason(charging = false, wifi = true, away = false))
    }

    @Test
    fun pausesAwayFromHome() {
        val settings = BatterySettings(onlyHome = true)
        assertEquals("paused, not on Wi-Fi", settings.pauseReason(charging = true, wifi = false, away = false))
        assertNotNull(settings.pauseReason(charging = true, wifi = true, away = true))
    }

    @Test
    fun pausesWhenUnpluggedOnlyIfAsked() {
        val settings = BatterySettings(onlyHome = false, onlyCharging = true)
        assertEquals("paused, not charging", settings.pauseReason(charging = false, wifi = true, away = false))
        assertNull(settings.pauseReason(charging = true, wifi = false, away = true))
    }

    @Test
    fun neverPausesWithBothOff() {
        assertNull(BatterySettings(false, false).pauseReason(charging = false, wifi = false, away = true))
    }
}
