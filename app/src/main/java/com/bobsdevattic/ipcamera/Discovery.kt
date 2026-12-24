package com.bobsdevattic.ipcamera

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.channels.ProducerScope
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.launch
import java.io.IOException
import java.net.DatagramPacket
import java.net.Inet4Address
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.Socket
import java.net.SocketTimeoutException
import java.net.URLDecoder
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger

/** Something on the local network that looks like a camera. [name] is what it calls itself. */
data class FoundCamera(val host: String, val name: String? = null)

/** The phone's own address on the local network. */
data class LocalNetwork(val iface: NetworkInterface, val address: Inet4Address, val prefix: Int)

fun localNetwork(): LocalNetwork? {
    val candidates = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
        .filter { it.isUp && !it.isLoopback }
        // Wi-Fi and Ethernet, not mobile data or a VPN.
        .filter { it.name.startsWith("wlan") || it.name.startsWith("eth") }
    for (iface in candidates) {
        for (address in iface.interfaceAddresses) {
            val ip = address.address
            if (ip is Inet4Address && ip.isSiteLocalAddress) {
                return LocalNetwork(iface, ip, address.networkPrefixLength.toInt())
            }
        }
    }
    return null
}

/** The other addresses on the subnet. Larger networks are cut down to the 1022 nearest. */
fun subnetHosts(address: String, prefix: Int): List<String> {
    val own = address.split('.').fold(0L) { total, part -> total * 256 + part.toInt() }
    val bits = 32 - prefix.coerceIn(22, 30)
    val base = own shr bits shl bits
    return (1L until (1L shl bits) - 1)
        .map { base + it }
        .filter { it != own }
        .map(::formatAddress)
}

/** Reads the camera's own name from an ONVIF discovery reply. */
fun onvifName(reply: String): String? {
    fun scope(kind: String) = Regex("""onvif://www\.onvif\.org/$kind/([^\s<]+)""")
        .find(reply)?.groupValues?.get(1)
        ?.let { runCatching { URLDecoder.decode(it, "UTF-8") }.getOrDefault(it) }
    return listOfNotNull(scope("name"), scope("hardware")).distinct().joinToString(" ").ifEmpty { null }
}

/**
 * Looks for cameras two ways at once: asking ONVIF cameras to announce themselves, and trying the
 * RTSP port on every address. No login is sent. A camera may be emitted twice, the second time
 * with its name.
 */
fun findCameras(network: LocalNetwork, checked: AtomicInteger = AtomicInteger()): Flow<FoundCamera> = channelFlow {
    launch { probeOnvif(network) }
    val own = network.address.hostAddress.orEmpty()
    launch { scanRtsp(subnetHosts(own, network.prefix).asSequence(), checked) }
}.flowOn(Dispatchers.IO)

private suspend fun ProducerScope<FoundCamera>.probeOnvif(network: LocalNetwork) {
    val probe = """<?xml version="1.0" encoding="UTF-8"?>
<e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" xmlns:w="http://schemas.xmlsoap.org/ws/2004/08/addressing" xmlns:d="http://schemas.xmlsoap.org/ws/2005/04/discovery" xmlns:dn="http://www.onvif.org/ver10/network/wsdl">
<e:Header><w:MessageID>uuid:${UUID.randomUUID()}</w:MessageID><w:To>urn:schemas-xmlsoap-org:ws:2005:04:discovery</w:To><w:Action>http://schemas.xmlsoap.org/ws/2005/04/discovery/Probe</w:Action></e:Header>
<e:Body><d:Probe><d:Types>dn:NetworkVideoTransmitter</d:Types></d:Probe></e:Body>
</e:Envelope>""".toByteArray()
    try {
        MulticastSocket(InetSocketAddress(network.address, 0)).use { socket ->
            socket.networkInterface = network.iface
            socket.soTimeout = 500
            val group = InetAddress.getByName("239.255.255.250")
            // UDP can be lost, so ask twice.
            repeat(2) { socket.send(DatagramPacket(probe, probe.size, group, 3702)) }
            val buffer = ByteArray(16 * 1024)
            val end = System.nanoTime() + 4_000_000_000L
            while (System.nanoTime() < end) {
                ensureActive()
                val packet = DatagramPacket(buffer, buffer.size)
                try {
                    socket.receive(packet)
                } catch (_: SocketTimeoutException) {
                    continue
                }
                val reply = String(packet.data, 0, packet.length, Charsets.UTF_8)
                val host = packet.address.hostAddress ?: continue
                if ("ProbeMatch" in reply) send(FoundCamera(host, onvifName(reply)))
            }
        }
    } catch (_: IOException) {
        // Some networks block multicast; the port scan still works there.
    }
}

/** Tries the RTSP port on every address in [range], counting each one tried in [checked]. */
fun searchRange(range: AddressRange, checked: AtomicInteger): Flow<FoundCamera> = channelFlow {
    scanRtsp(range.addresses(), checked)
}.flowOn(Dispatchers.IO)

@OptIn(ExperimentalCoroutinesApi::class)
private suspend fun ProducerScope<FoundCamera>.scanRtsp(hosts: Sequence<String>, checked: AtomicInteger) {
    // More threads than Dispatchers.IO normally allows: almost all of them are just waiting.
    val dispatcher = Dispatchers.IO.limitedParallelism(PARALLEL)
    val queue = hosts.iterator()
    coroutineScope {
        repeat(PARALLEL) {
            launch(dispatcher) {
                while (true) {
                    ensureActive()
                    val host = synchronized(queue) { if (queue.hasNext()) queue.next() else null } ?: break
                    try {
                        Socket().use { it.connect(InetSocketAddress(host, Camera.DEFAULT_PORT), 1_500) }
                        this@scanRtsp.send(FoundCamera(host))
                    } catch (_: IOException) {
                        // Nothing is listening there.
                    }
                    checked.incrementAndGet()
                }
            }
        }
    }
}

private const val PARALLEL = 256
