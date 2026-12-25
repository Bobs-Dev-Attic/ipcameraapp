package com.bobsdevattic.ipcamera

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.IOException
import java.net.InetSocketAddress
import java.net.Socket

/** The camera with any settings that were worked out, and what to tell the user. */
data class AutoDetected(val camera: Camera, val message: String)

/** Paths used by other makes, tried after the known brands. */
private val OTHER_PATHS = listOf(
    "Streaming/Channels/101" to "Hikvision",
    "stream1" to "TP-Link Tapo",
    "axis-media/media.amp" to "Axis",
    "live/ch00_0" to "generic",
    "live" to "generic",
)

/** Guesses the brand from the name a camera gives when it asks for a login. */
fun brandFromRealm(realm: String?): CameraBrand? = when {
    realm == null -> null
    realm.startsWith("Login to", ignoreCase = true) -> CameraBrand.LOREX
    "BC Streaming" in realm || "reolink" in realm.lowercase() -> CameraBrand.REOLINK
    else -> null
}

/**
 * Works out the port, type and streams of the camera at [draft]'s address, using its login.
 * It stops at the first refused login, because cameras lock the account after repeated failures.
 */
suspend fun autoDetect(
    draft: Camera,
    ports: List<Int> = listOf(draft.port, Camera.DEFAULT_PORT, 8554).distinct(),
): AutoDetected = withContext(Dispatchers.IO) {
    val port = ports.firstOrNull { isOpen(draft.host, it) }
        ?: return@withContext withoutVideoPort(draft)
    val client = RtspClient(draft.host, port, draft.username, draft.password)
    val found = draft.copy(port = port)

    val realm = try {
        val answer = client.describe(draft.brand.path(draft.channel, StreamType.SUB, 0), login = false)
        if (answer.status == 401 && draft.password.isEmpty()) {
            return@withContext AutoDetected(found, "The camera wants a login. Enter its password and try again.")
        }
        answer.realm
    } catch (_: IOException) {
        null
    }
    val rejected = AutoDetected(
        found,
        "The camera rejected the username or password. Correct them before trying again: " +
            "cameras lock the account after repeated failures.",
    )

    val brands = (listOfNotNull(brandFromRealm(realm), draft.brand) + CameraBrand.entries).distinct()
    for (brand in brands) for (variant in 0 until brand.variants) {
        val codecs = mutableMapOf<StreamType, String?>()
        for (stream in StreamType.entries) {
            ensureActive()
            val answer = client.tryDescribe(brand.path(draft.channel, stream, variant)) ?: continue
            if (answer.status == 401) return@withContext rejected
            if (answer.status == 200) codecs[stream] = answer.codec
        }
        if (codecs.isEmpty()) continue
        val live = if (draft.liveStream in codecs) draft.liveStream else codecs.keys.first()
        val streams = StreamType.entries.joinToString(", ") {
            "${it.label}: " + if (it in codecs) codecs[it] ?: "available" else "not available"
        }
        return@withContext AutoDetected(
            found.copy(brand = brand, customPath = "", liveStream = live),
            "Found a ${brand.label} camera on port $port. $streams.",
        )
    }
    val others = listOfNotNull(draft.customPath.ifBlank { null }?.let { it.removePrefix("/") to "custom" }) + OTHER_PATHS
    for ((path, make) in others) {
        ensureActive()
        val answer = client.tryDescribe(path) ?: continue
        if (answer.status == 401) return@withContext rejected
        if (answer.status == 200) {
            val codec = answer.codec?.let { " ($it)" }.orEmpty()
            return@withContext AutoDetected(
                found.copy(customPath = path),
                "Found a stream on port $port at a $make path$codec. It is set as the custom RTSP path.",
            )
        }
    }
    AutoDetected(found, "Something answers on port $port, but none of the known stream paths worked.")
}

private fun RtspClient.tryDescribe(path: String): RtspAnswer? = try {
    describe(path)
} catch (_: IOException) {
    null
}

/** With RTSP off, the ports used by the makers' own apps still give the brand away. */
private fun withoutVideoPort(draft: Camera): AutoDetected = when {
    isOpen(draft.host, 9000) -> AutoDetected(
        draft.copy(brand = CameraBrand.REOLINK),
        "This looks like a Reolink camera with RTSP turned off. Turn RTSP on in the camera's network settings " +
            "(advanced, port settings), then try again.",
    )
    isOpen(draft.host, 37777) -> AutoDetected(
        draft.copy(brand = CameraBrand.LOREX),
        "This looks like a Lorex or Dahua camera with RTSP turned off or on another port.",
    )
    else -> AutoDetected(draft, "No video port answered. Check the address and that RTSP is on in the camera.")
}

fun isOpen(host: String, port: Int, timeoutMs: Int = 1_500): Boolean = try {
    Socket().use { it.connect(InetSocketAddress(host.removeSurrounding("[", "]"), port), timeoutMs) }
    true
} catch (_: IOException) {
    false
}
