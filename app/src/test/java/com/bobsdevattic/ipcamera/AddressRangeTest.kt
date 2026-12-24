package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class AddressRangeTest {
    private fun read(text: String) = parseRange(text)?.toString()

    @Test
    fun readsEachForm() {
        assertEquals("192.168.0.0 to 192.168.255.255", read("192.168.x.x"))
        assertEquals("192.168.7.0 to 192.168.7.255", read(" 192.168.7.* "))
        assertEquals("192.168.1.10 to 192.168.1.50", read("192.168.1.10-50"))
        assertEquals("192.168.1.200 to 192.168.2.5", read("192.168.1.200 - 192.168.2.5"))
        assertEquals("192.168.4.0 to 192.168.7.255", read("192.168.5.9/22"))
        assertEquals("10.1.2.3 to 10.1.2.3", read("10.1.2.3"))
        assertEquals(MAX_RANGE, parseRange("192.168.x.x")!!.size)
    }

    @Test
    fun refusesPublicOversizedAndMalformedRanges() {
        listOf(
            "8.8.8.x", "172.32.0.1", "10.x.x.x", "192.168.0.0/8", "192.x.1.1",
            "192.168.1.50-10", "192.168.1", "192.168.1.300", "camera", "",
        ).forEach { assertNull(it, parseRange(it)) }
    }
}
