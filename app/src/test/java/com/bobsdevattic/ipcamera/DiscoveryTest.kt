package com.bobsdevattic.ipcamera

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class DiscoveryTest {
    @Test
    fun listsTheRestOfTheSubnet() {
        val hosts = subnetHosts("192.168.1.20", 24)
        assertEquals(253, hosts.size)
        assertEquals("192.168.1.1", hosts.first())
        assertEquals("192.168.1.254", hosts.last())
        assertEquals(false, "192.168.1.20" in hosts)
    }

    @Test
    fun limitsLargeNetworksAndHandlesSmallOnes() {
        assertEquals(1021, subnetHosts("10.0.5.9", 16).size)
        assertEquals("10.0.4.1", subnetHosts("10.0.5.9", 16).first())
        assertEquals(listOf("10.0.0.2"), subnetHosts("10.0.0.1", 30))
    }

    @Test
    fun readsTheNameFromOnvifScopes() {
        val reply = "<d:Scopes>onvif://www.onvif.org/name/Lorex%20Cam onvif://www.onvif.org/hardware/LNE9252B</d:Scopes>"
        assertEquals("Lorex Cam LNE9252B", onvifName(reply))
        assertNull(onvifName("<d:Scopes/>"))
    }
}
