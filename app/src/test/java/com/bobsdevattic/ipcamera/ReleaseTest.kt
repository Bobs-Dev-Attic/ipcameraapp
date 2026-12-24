package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ReleaseTest {
    @Test
    fun readsBuildNumberFromTag() {
        assertEquals(12, buildNumber("build-12"))
        assertNull(buildNumber("v1.2"))
        assertNull(buildNumber("build-x"))
    }
}
