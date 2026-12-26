package com.bobsdevattic.ipcamera

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/** Saves cameras in private app storage, with passwords encrypted by [SecretBox]. */
class CameraStore(context: Context) {
    private val prefs = context.getSharedPreferences("cameras", Context.MODE_PRIVATE)

    fun load(): List<Camera> {
        val array = JSONArray(prefs.getString(KEY, "[]"))
        return List(array.length()) { index ->
            val json = array.getJSONObject(index)
            Camera(
                id = json.getString("id"),
                name = json.getString("name"),
                host = json.getString("host"),
                port = json.getInt("port"),
                webPort = json.optInt("webPort", Camera.DEFAULT_WEB_PORT),
                username = json.getString("username"),
                password = SecretBox.decrypt(json.getString("password")),
                channel = json.getInt("channel"),
                customPath = json.getString("customPath"),
                brand = CameraBrand.entries.find { it.name == json.optString("brand") } ?: CameraBrand.LOREX,
                // Cameras saved by older versions lack some of the settings below.
                preview = json.optBoolean("preview", true),
                liveStream = StreamType.entries.find { it.name == json.optString("liveStream") } ?: StreamType.SUB,
                soundOn = json.optBoolean("soundOn", false),
                preferUdp = json.optBoolean("preferUdp", false),
                bufferMs = json.optInt("bufferMs", Camera.DEFAULT_BUFFER_MS),
                flipHorizontal = json.optBoolean("flipHorizontal", false),
                flipVertical = json.optBoolean("flipVertical", false),
                ptz = json.optBoolean("ptz", true),
                detect = json.optBoolean("detect", false),
                detectModel = DetectModel.entries.find { it.name == json.optString("detectModel") } ?: DetectModel.FAST,
                detectThreshold = json.optDouble("detectThreshold", Camera.DEFAULT_THRESHOLD.toDouble()).toFloat(),
                detectMax = json.optInt("detectMax", 10),
                detectRate = json.optInt("detectRate", 5),
                detectCount = CountPosition.entries.find { it.name == json.optString("detectCount") }
                    ?: CountPosition.TOP_LEFT,
                detectGroups = groups(json.optString("detectGroups")),
                zone = Zone.parse(json.optString("zone")),
                wires = json.optString("wires").split(';').mapNotNull(TripWire::parse),
                sounds = sounds(json.optJSONObject("sounds") ?: JSONObject()),
                motion = motion(json.optJSONObject("motion") ?: JSONObject()),
                record = record(json.optJSONObject("record") ?: JSONObject()),
                alerts = alerts(json.optJSONObject("alerts") ?: JSONObject()),
            )
        }
    }

    fun save(cameras: List<Camera>) {
        val array = JSONArray()
        cameras.forEach {
            array.put(
                JSONObject()
                    .put("id", it.id)
                    .put("name", it.name)
                    .put("host", it.host)
                    .put("port", it.port)
                    .put("webPort", it.webPort)
                    .put("username", it.username)
                    .put("password", SecretBox.encrypt(it.password))
                    .put("channel", it.channel)
                    .put("customPath", it.customPath)
                    .put("brand", it.brand.name)
                    .put("preview", it.preview)
                    .put("liveStream", it.liveStream.name)
                    .put("soundOn", it.soundOn)
                    .put("preferUdp", it.preferUdp)
                    .put("bufferMs", it.bufferMs)
                    .put("flipHorizontal", it.flipHorizontal)
                    .put("flipVertical", it.flipVertical)
                    .put("ptz", it.ptz)
                    .put("detect", it.detect)
                    .put("detectModel", it.detectModel.name)
                    .put("detectThreshold", it.detectThreshold.toDouble())
                    .put("detectMax", it.detectMax)
                    .put("detectRate", it.detectRate)
                    .put("detectCount", it.detectCount.name)
                    .put("detectGroups", names(it.detectGroups))
                    .put("zone", it.zone.text())
                    .put("wires", it.wires.joinToString(";") { wire -> wire.text() })
                    .put(
                        "sounds",
                        JSONObject()
                            .put("on", it.sounds.on)
                            .put("wanted", JSONObject(it.sounds.wanted.entries.associate { (group, how) -> group.name to how.name }))
                            .put("ignore", it.sounds.ignore.name),
                    )
                    .put(
                        "motion",
                        JSONObject()
                            .put("on", it.motion.on)
                            .put("size", it.motion.size.toDouble())
                            .put("strength", it.motion.strength)
                            .put("ignoreWhole", it.motion.ignoreWhole),
                    )
                    .put("alerts", JSONObject().put("on", it.alerts.on).put("wait", it.alerts.wait))
                    .put(
                        "record",
                        JSONObject()
                            .put("mode", it.record.mode.name)
                            .put("groups", names(it.record.groups))
                            .put("ignoreStill", it.record.ignoreStill)
                            .put("hd", it.record.hd)
                            .put("sound", it.record.sound)
                            .put("background", it.record.background)
                            .put("before", it.record.before)
                            .put("length", it.record.length)
                            .put("wait", it.record.wait)
                            .put("limitMb", it.record.limitMb),
                    ),
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
    }
}

private fun names(groups: Set<ObjectGroup>): String = groups.joinToString(",") { it.name }

private fun groups(names: String): Set<ObjectGroup> =
    names.split(',').mapNotNull { name -> ObjectGroup.entries.find { it.name == name } }.toSet()

private fun sounds(json: JSONObject): SoundSettings {
    val default = SoundSettings()
    val saved = json.optJSONObject("wanted")
    return SoundSettings(
        on = json.optBoolean("on", default.on),
        wanted = if (saved == null) {
            default.wanted
        } else {
            SoundGroup.entries.mapNotNull { group ->
                Sensitivity.entries.find { it.name == saved.optString(group.name) }?.let { group to it }
            }.toMap()
        },
        ignore = Quiet.entries.find { it.name == json.optString("ignore") } ?: default.ignore,
    )
}

private fun motion(json: JSONObject): MotionSettings {
    val default = MotionSettings()
    return MotionSettings(
        on = json.optBoolean("on", default.on),
        size = json.optDouble("size", default.size.toDouble()).toFloat(),
        strength = json.optInt("strength", default.strength),
        ignoreWhole = json.optBoolean("ignoreWhole", default.ignoreWhole),
    )
}

private fun alerts(json: JSONObject): AlertSettings {
    val default = AlertSettings()
    return AlertSettings(json.optBoolean("on", default.on), json.optInt("wait", default.wait))
}

private fun record(json: JSONObject): RecordSettings {
    val default = RecordSettings()
    return RecordSettings(
        mode = RecordMode.entries.find { it.name == json.optString("mode") } ?: default.mode,
        groups = groups(json.optString("groups")),
        ignoreStill = json.optBoolean("ignoreStill", default.ignoreStill),
        hd = json.optBoolean("hd", default.hd),
        sound = json.optBoolean("sound", default.sound),
        background = json.optBoolean("background", default.background),
        before = json.optInt("before", default.before),
        length = json.optInt("length", default.length),
        wait = json.optInt("wait", default.wait),
        limitMb = json.optInt("limitMb", default.limitMb),
    )
}
