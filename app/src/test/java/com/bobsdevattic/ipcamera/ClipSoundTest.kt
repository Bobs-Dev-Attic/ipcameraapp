package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test

class ClipSoundTest {
    @Test
    fun bringsBackSoundFromAWholeRoundLater() {
        val start = 1_000_000_000_000L
        // 373 ticks at 8 kHz before the start, as it was seen with a test server.
        assertEquals(start - 46_625, withoutWrap(start - 46_625 + 536_870_912_000, start, 8_000))
        assertEquals(start + 400_000, withoutWrap(start + 400_000, start, 8_000))
        assertEquals(start - 400_000, withoutWrap(start - 400_000, start, 8_000))
    }

    @Test
    fun decodesMuLaw() {
        // Silence, the loudest values, and the quietest step, from the G.711 tables.
        assertEquals(
            listOf<Short>(0, 0, 32124, -32124, 8, -8),
            listOf(0xFF, 0x7F, 0x80, 0x00, 0xFE, 0x7E).map { fromMuLaw(it.toByte()) },
        )
    }

    @Test
    fun decodesALaw() {
        assertEquals(
            listOf<Short>(8, -8, 32256, -32256, 264, 528),
            listOf(0xD5, 0x55, 0xAA, 0x2A, 0xC5, 0xF5).map { fromALaw(it.toByte()) },
        )
    }
}
