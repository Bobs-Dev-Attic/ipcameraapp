package com.bobsdevattic.ipcamera

import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.util.concurrent.ConcurrentHashMap

/** A way to move, as seen in the camera's own picture. */
enum class PtzMove(val label: String, val pan: Int = 0, val tilt: Int = 0, val zoom: Int = 0) {
    LEFT("Move left", pan = -1),
    RIGHT("Move right", pan = 1),
    UP("Move up", tilt = 1),
    DOWN("Move down", tilt = -1),
    ZOOM_IN("Zoom in", zoom = 1),
    ZOOM_OUT("Zoom out", zoom = -1);

    /** The move that looks like this one in a picture that is shown flipped. */
    fun flipped(horizontal: Boolean, vertical: Boolean): PtzMove = when (this) {
        LEFT -> if (horizontal) RIGHT else this
        RIGHT -> if (horizontal) LEFT else this
        UP -> if (vertical) DOWN else this
        DOWN -> if (vertical) UP else this
        else -> this
    }
}

/** A position stored in the camera. */
data class PtzPreset(val id: String, val name: String)

/** The motors of one camera. The calls block, so make them off the main thread. */
interface Ptz : Closeable {
    val canMove: Boolean
    val canZoom: Boolean
    val hasPresets: Boolean

    /** Whether positions can be saved from here, and not only visited. */
    val canSave: Boolean

    /** Keeps moving until [stop], or for a while if that never arrives. Repeat it to go on for longer. */
    fun start(move: PtzMove)
    fun stop()
    fun presets(): List<PtzPreset>
    fun goTo(preset: PtzPreset)

    /** Saves where the camera points now, replacing [existing] if given. */
    fun save(name: String, existing: PtzPreset?)

    /** Logs out where that matters. It can be used again. */
    override fun close() = Unit
}

/** What was learned about each camera's motors since the app started. */
object PtzCameras {
    private class Finding(val ptz: Ptz?)

    private val known = ConcurrentHashMap<Pair<Camera, Int>, Finding>()

    /**
     * Returns null if the camera cannot move, or did not say. Only an answer is remembered, so that
     * a refused login is not repeated each time the camera is viewed.
     */
    fun find(camera: Camera, brand: CameraBrand): Ptz? {
        val key = camera.connection to camera.webPort
        known[key]?.let { return it.ptz }
        val ptz = try {
            findPtz(camera, brand)
        } catch (_: LoginRejected) {
            null
        } catch (_: IOException) {
            return null
        }
        known[key] = Finding(ptz)
        return ptz
    }
}

/** Where cameras answer ONVIF: Reolink uses 8000, and TP-Link Tapo 2020. */
private val ONVIF_PORTS = listOf(80, 8000, 2020, 8080, 8899)

/** Asks the camera by ONVIF, which most makes share, and then in its brand's own way. */
fun findPtz(
    camera: Camera,
    brand: CameraBrand,
    ports: List<Int> = (listOf(camera.webPort) + ONVIF_PORTS).distinct(),
): Ptz? {
    for (port in ports) {
        if (!isOpen(camera.host, port)) continue
        val onvif = Onvif(camera, port)
        if (!onvif.answers()) continue
        val ptz = try {
            onvif.ptz()
        } catch (_: IOException) {
            // Often ONVIF has a login of its own, or is only partly there.
            break
        }
        if (ptz != null) return ptz
        // Lorex and Dahua cameras without motors still claim them in their own interface.
        if (brand == CameraBrand.LOREX) return null
        break
    }
    if (camera.customPath.isNotBlank()) return null
    return when (brand) {
        CameraBrand.LOREX -> dahuaPtz(camera)
        CameraBrand.REOLINK -> reolinkPtz(camera)
    }
}

private const val REPLY_MS = 5_000

private fun dahuaPtz(camera: Camera): Ptz? {
    val reply = camera.dahuaGet("/cgi-bin/ptz.cgi?action=getCurrentProtocolCaps&channel=${camera.channel}", REPLY_MS)
    if (reply.status != 200) return null
    val caps = dahuaValues(reply.body)
    fun has(name: String) = caps["caps.$name"].toBoolean()
    val moves = has("Pan") || has("Tilt")
    return if (moves || has("Zoom")) DahuaPtz(camera, moves, has("Zoom")) else null
}

private class DahuaPtz(
    private val camera: Camera,
    override val canMove: Boolean,
    override val canZoom: Boolean,
) : Ptz {
    override val hasPresets get() = canMove
    override val canSave get() = false

    // Firmware versions disagree on whether the first channel is 1 or 0.
    private var channel = camera.channel
    private var moving: PtzMove? = null

    override fun start(move: PtzMove) {
        moving = move
        command("start", code(move), if (move.zoom == 0) SPEED else 0)
    }

    override fun stop() {
        val move = moving ?: return
        command("stop", code(move), 0)
        moving = null
    }

    override fun presets(): List<PtzPreset> =
        parseDahuaPresets(get("action=getPresets&channel=$channel").body)

    override fun goTo(preset: PtzPreset) = command("start", "GotoPreset", preset.id.toInt())

    override fun save(name: String, existing: PtzPreset?) = throw IOException("This camera cannot save positions here.")

    private fun code(move: PtzMove) = when (move) {
        PtzMove.LEFT -> "Left"
        PtzMove.RIGHT -> "Right"
        PtzMove.UP -> "Up"
        PtzMove.DOWN -> "Down"
        PtzMove.ZOOM_IN -> "ZoomTele"
        PtzMove.ZOOM_OUT -> "ZoomWide"
    }

    private fun command(action: String, code: String, value: Int) {
        for (number in listOf(channel, camera.channel, camera.channel - 1).distinct()) {
            val reply = get("action=$action&channel=$number&code=$code&arg1=0&arg2=$value&arg3=0")
            if (reply.status == 200 && reply.body.trim() == "OK") {
                channel = number
                return
            }
        }
        throw IOException("The camera refused to move.")
    }

    private fun get(query: String) = camera.dahuaGet("/cgi-bin/ptz.cgi?$query", REPLY_MS)

    private companion object {
        /** From 1 to 8. */
        const val SPEED = 4
    }
}

fun parseDahuaPresets(body: String): List<PtzPreset> {
    val fields = dahuaValues(body)
    return generateSequence(0) { it + 1 }.takeWhile { "presets[$it].Index" in fields }.mapNotNull {
        val number = fields["presets[$it].Index"]?.toIntOrNull() ?: return@mapNotNull null
        PtzPreset("$number", fields["presets[$it].Name"].orEmpty().ifBlank { "Position $number" })
    }.toList()
}

private fun reolinkPtz(camera: Camera): Ptz? {
    val api = ReolinkApi(camera)
    // Logged in only while the controls are in use, because the camera allows few logins at once.
    val answer = api.use {
        it.send("GetAbility", JSONObject().put("User", JSONObject().put("userName", camera.username)))
    }
    val abilities = answer.optJSONObject("Ability")?.optJSONArray("abilityChn")?.optJSONObject(camera.channel - 1)
        ?: return null
    fun version(name: String, missing: Int = 0) = abilities.optJSONObject(name)?.optInt("ver") ?: missing
    val type = version("ptzType")
    val ptz = ReolinkPtz(
        api,
        camera.channel - 1,
        canMove = type in setOf(2, 3, 5, 6, 7),
        canZoom = type in setOf(1, 2, 5),
        hasPresets = version("ptzPreset") > 0,
        // Other types refuse a move that names a speed.
        speed = if (type in setOf(2, 3) && version("supportPtzSpeed", missing = 1) > 0) 32 else null,
    )
    return ptz.takeIf { it.canMove || it.canZoom }
}

private class ReolinkPtz(
    private val api: ReolinkApi,
    private val channel: Int,
    override val canMove: Boolean,
    override val canZoom: Boolean,
    override val hasPresets: Boolean,
    /** From 1 to 64. */
    private val speed: Int?,
) : Ptz {
    override val canSave get() = hasPresets

    override fun start(move: PtzMove) = control(
        when (move) {
            PtzMove.LEFT -> "Left"
            PtzMove.RIGHT -> "Right"
            PtzMove.UP -> "Up"
            PtzMove.DOWN -> "Down"
            PtzMove.ZOOM_IN -> "ZoomInc"
            PtzMove.ZOOM_OUT -> "ZoomDec"
        },
    ) { if (speed != null) put("speed", speed) }

    override fun stop() = control("Stop")

    override fun presets(): List<PtzPreset> =
        places().filter { it.optInt("enable") == 1 }.map { PtzPreset(it.getInt("id").toString(), it.optString("name")) }

    override fun goTo(preset: PtzPreset) = control("ToPos") {
        put("id", preset.id.toInt())
        if (speed != null) put("speed", speed)
    }

    override fun save(name: String, existing: PtzPreset?) {
        val id = existing?.id?.toInt()
            ?: places().find { it.optInt("enable") == 0 }?.getInt("id")
            ?: throw IOException("The camera has no room for another position.")
        val place = JSONObject().put("channel", channel).put("enable", 1).put("id", id).put("name", name)
        api.send("SetPtzPreset", JSONObject().put("PtzPreset", place))
    }

    /** Every place the camera has for a position, used or not. */
    private fun places(): List<JSONObject> {
        val list = api.send("GetPtzPreset", JSONObject().put("channel", channel)).optJSONArray("PtzPreset")
        return List(list?.length() ?: 0) { list!!.getJSONObject(it) }
    }

    private fun control(operation: String, more: JSONObject.() -> Unit = {}) {
        api.send("PtzCtrl", JSONObject().put("channel", channel).put("op", operation).apply(more))
    }

    override fun close() = api.close()
}
