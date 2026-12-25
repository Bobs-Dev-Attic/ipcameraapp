package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Test

class CrashReportsTest {
    @Test
    fun reportsLeaveOutAddressesAndLogins() {
        assertEquals("open (address) failed", CrashReports.redact("open rtsp://admin:pa55@192.168.1.9:554/cam failed"))
        assertEquals("to (address):554", CrashReports.redact("to 192.168.1.9:554"))
        assertEquals("Password: (hidden)\nnext", CrashReports.redact("Password: abc def\nnext"))
        assertEquals("cmd?token=(hidden)&x=1", CrashReports.redact("cmd?token=abc&x=1"))
        assertEquals("at a.B.c(D.kt:12)", CrashReports.redact("at a.B.c(D.kt:12)"))
    }
}
