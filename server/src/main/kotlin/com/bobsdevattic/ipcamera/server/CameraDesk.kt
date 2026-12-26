package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.AutoDetected
import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.CameraBrand
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.RtspClient
import com.bobsdevattic.ipcamera.Sensitivity
import com.bobsdevattic.ipcamera.SoundGroup
import com.bobsdevattic.ipcamera.StreamType
import com.bobsdevattic.ipcamera.TripWire
import com.bobsdevattic.ipcamera.Zone
import com.bobsdevattic.ipcamera.brandFromRealm
import com.bobsdevattic.ipcamera.detectCamera
import com.bobsdevattic.ipcamera.isOpen
import com.bobsdevattic.ipcamera.subnetHosts
import java.io.IOException
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.UUID
import java.util.concurrent.Callable
import java.util.concurrent.Executors
import org.json.JSONArray
import org.json.JSONObject

/** Lets the page on this PC find, add and change cameras without a phone. */
class CameraDesk(private val config: Config, private val engine: Engine) {
    /** Addresses at home where something answers like a camera, with the make if it tells. No login is sent. */
    fun find(hosts: List<String> = neighbours(), port: Int = Camera.DEFAULT_PORT): JSONArray {
        val pool = Executors.newFixedThreadPool(SEARCHERS)
        try {
            val found = pool.invokeAll(hosts.map { host -> Callable { host.takeIf { isOpen(it, port) } } })
                .mapNotNull { it.get() }
            val makes = pool.invokeAll(found.map { host -> Callable { make(host, port) } }).map { it.get() }
            return JSONArray(
                found.zip(makes) { host, make ->
                    JSONObject().put("host", host).put("make", make?.label ?: "").put("known", config.cameras.any { it.host == host })
                },
            )
        } finally {
            pool.shutdownNow()
        }
    }

    private fun make(host: String, port: Int): CameraBrand? = try {
        brandFromRealm(RtspClient(host, port, "", "").describe(CameraBrand.LOREX.path(1, StreamType.SUB, 0), login = false).realm)
    } catch (_: IOException) {
        null
    }

    private fun neighbours(): List<String> = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.interfaceAddresses }
        .filter { it.address is Inet4Address && it.address.isSiteLocalAddress }
        .flatMap { subnetHosts(it.address.hostAddress.orEmpty(), it.networkPrefixLength.toInt()) }
        .distinct()

    /** Adds a camera after trying it out. Returns what was found. */
    fun add(entered: JSONObject): String {
        val draft = read(Camera(id = OWN + UUID.randomUUID(), name = "", host = "").onPc(), entered)
        if (config.cameras.any { it.samePlace(draft) }) throw Refused(409, "This camera is already in the list.")
        return keep(draft)
    }

    /** Changes a camera, and tries it out if it is to be reached in another way. */
    fun change(id: String, entered: JSONObject): String {
        val old = config.cameras.find { it.id == id } ?: throw Refused(404, "No such camera.")
        val typed = entered.optString("password").isNotEmpty()
        val new = read(old, entered)
        // A saved password must not go to another address that someone at this PC enters.
        if (!typed && old.password.isNotEmpty() && (new.host != old.host || new.port != old.port)) {
            throw Refused(400, "Enter the camera's password again, because its address has changed.")
        }
        if (config.cameras.any { it.id != id && it.samePlace(new) }) throw Refused(409, "This camera is already in the list.")
        if (typed || new.connection != old.connection) return keep(new)
        config.putCamera(new)
        engine.sync()
        return ""
    }

    /** Changes where and what the camera detects, as set over its live picture. */
    fun watch(id: String, entered: JSONObject) {
        val old = config.cameras.find { it.id == id } ?: throw Refused(404, "No such camera.")
        val zone = Zone.parse(entered.optString("zone"))
        if (zone.isNothing) throw Refused(400, "The whole picture is ignored, so nothing would be detected. Mark where to trigger, or switch detection off.")
        val lines = entered.optJSONArray("wires") ?: JSONArray()
        val wires = (0 until lines.length()).mapNotNull { TripWire.parse(lines.optString(it)) }
            .filter { it.length >= TripWire.SHORTEST && listOf(it.startX, it.startY, it.endX, it.endY).all { end -> end in 0f..1f } }
            .take(TripWire.MOST)
        val before = config.detection.of(id)
        val look = CameraLook.from(entered).copy(follow = before.follow, sensitivity = before.sensitivity)
        engine.changeCamera(old.copy(detect = entered.optBoolean("detect", old.detect), zone = zone, wires = wires), look)
    }

    private fun keep(draft: Camera): String {
        val result = tryOut(draft)
        if (!result.works) throw Refused(400, result.message)
        val camera = result.camera
        config.putCamera(camera.copy(name = camera.name.ifEmpty { "${camera.brand.label} ${camera.host}".takeIf { camera.customPath.isEmpty() } ?: camera.host }))
        engine.restart(camera.id)
        return result.message
    }

    private fun tryOut(draft: Camera): AutoDetected {
        if (draft.customPath.isEmpty()) return detectCamera(draft)
        fun failed(message: String) = AutoDetected(draft, message)
        return try {
            when (val status = draft.ask(StreamType.MAIN, 0).status) {
                200 -> AutoDetected(draft, "The camera answers at this path.", works = true)
                401, 403 -> failed("The camera rejected the user name or password. Correct them before trying again: cameras lock the account after repeated failures.")
                else -> failed("The camera has no stream at this path (it answered $status).")
            }
        } catch (_: IOException) {
            failed("No video port answered. Check the address and that RTSP is on in the camera.")
        }
    }

    private fun read(base: Camera, json: JSONObject): Camera {
        fun number(key: String, usual: Int, range: IntRange) =
            json.optInt(key, usual).takeIf { it in range } ?: throw Refused(400, "The $key must be from ${range.first} to ${range.last}.")
        // People copy the address from their browser.
        val host = json.optString("host").trim().substringAfter("://").trimEnd('/')
        if (!HOST.matches(host)) throw Refused(400, "Enter the camera's address, such as 192.168.1.50.")
        val path = json.optString("customPath").trim().removePrefix("/")
        if (path.any { it.isWhitespace() || it.isISOControl() }) throw Refused(400, "The path must not contain spaces.")
        val sounds = json.optJSONArray("sounds") ?: JSONArray()
        val wanted = SoundGroup.entries.filter { it.name in sounds }
        return base.copy(
            name = json.optString("name").trim().take(60),
            host = host,
            port = number("port", base.port, 1..65_535),
            channel = number("channel", base.channel, 1..64),
            username = json.optString("username").trim(),
            password = json.optString("password").ifEmpty { base.password },
            customPath = path,
            detect = json.optBoolean("detect", base.detect),
            sounds = base.sounds.copy(
                on = json.optBoolean("listen", base.sounds.on),
                wanted = if (wanted.isEmpty()) base.sounds.wanted else wanted.associateWith { base.sounds.wanted[it] ?: Sensitivity.MEDIUM },
            ),
            motion = base.motion.copy(
                on = json.optBoolean("motion", base.motion.on),
                size = json.optDouble("motionSize", base.motion.size.toDouble()).toFloat()
                    .coerceIn(MotionSettings.SIZES.first(), MotionSettings.SIZES.last()),
            ),
            alerts = base.alerts.copy(on = json.optBoolean("alerts", base.alerts.on)),
        )
    }

    /** All cameras for the page, without their passwords. */
    fun list() = JSONArray(
        config.cameras.map { camera ->
            JSONObject().put("id", camera.id).put("name", camera.name).put("host", camera.host).put("port", camera.port)
                .put("channel", camera.channel).put("username", camera.username).put("hasPassword", camera.password.isNotEmpty())
                .put("customPath", camera.customPath).put("detect", camera.detect).put("listen", camera.sounds.on)
                .put("sounds", JSONArray(camera.sounds.wanted.keys.map { it.name })).put("motion", camera.motion.on)
                .put("motionSize", "${camera.motion.size}".toDouble()).put("alerts", camera.alerts.on)
                .put("fromPhone", !isOwn(camera.id))
                .put("zone", camera.zone.text()).put("wires", JSONArray(camera.wires.map { it.text() }))
                .put("flipHorizontal", camera.flipHorizontal).put("flipVertical", camera.flipVertical)
        },
    )

    /** What there is to choose from. */
    fun choices(): JSONObject = JSONObject()
        .put("sounds", JSONArray(SoundGroup.entries.map { JSONArray(listOf(it.name, it.label)) }))
        .put("kinds", JSONArray(ObjectKinds.ALL.map { (group, names) -> JSONArray(listOf(group, JSONArray(names))) }))
        .put("mostWires", TripWire.MOST)
        .put("motionSizes", JSONArray(MotionSettings.SIZES.map { "$it".toDouble() }))

    companion object {
        /** The numbers of cameras that were added here, and not by a phone, begin with this. */
        private const val OWN = "pc-"
        private const val SEARCHERS = 256
        private val HOST = Regex("""[A-Za-z0-9._-]{1,253}|\[?[0-9A-Fa-f:]{2,45}]?""")

        fun isOwn(cameraId: String) = cameraId.startsWith(OWN)

        /** Whether both are the same camera, or the same one behind a recorder. */
        fun Camera.samePlace(other: Camera) = host.equals(other.host, ignoreCase = true) && port == other.port && channel == other.channel &&
            customPath.trim().removePrefix("/") == other.customPath.trim().removePrefix("/")
    }
}
