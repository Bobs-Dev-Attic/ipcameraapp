package com.bobsdevattic.ipcamera

import org.json.JSONObject

/** Reads what [toJson] wrote. [decrypt] turns the stored password back into the real one. */
fun cameraFrom(json: JSONObject, decrypt: (String) -> String = { it }): Camera =
    Camera(
        id = json.getString("id"),
        name = json.getString("name"),
        host = json.getString("host"),
        port = json.getInt("port"),
        webPort = json.optInt("webPort", Camera.DEFAULT_WEB_PORT),
        username = json.getString("username"),
        password = decrypt(json.getString("password")),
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

/** The camera with all its settings. [encrypt] is applied to the password. */
fun Camera.toJson(encrypt: (String) -> String = { it }): JSONObject =
    JSONObject()
        .put("id", id)
        .put("name", name)
        .put("host", host)
        .put("port", port)
        .put("webPort", webPort)
        .put("username", username)
        .put("password", encrypt(password))
        .put("channel", channel)
        .put("customPath", customPath)
        .put("brand", brand.name)
        .put("preview", preview)
        .put("liveStream", liveStream.name)
        .put("soundOn", soundOn)
        .put("preferUdp", preferUdp)
        .put("bufferMs", bufferMs)
        .put("flipHorizontal", flipHorizontal)
        .put("flipVertical", flipVertical)
        .put("ptz", ptz)
        .put("detect", detect)
        .put("detectModel", detectModel.name)
        .put("detectThreshold", detectThreshold.toDouble())
        .put("detectMax", detectMax)
        .put("detectRate", detectRate)
        .put("detectCount", detectCount.name)
        .put("detectGroups", names(detectGroups))
        .put("zone", zone.text())
        .put("wires", wires.joinToString(";") { wire -> wire.text() })
        .put(
            "sounds",
            JSONObject()
                .put("on", sounds.on)
                .put("wanted", JSONObject(sounds.wanted.entries.associate { (group, how) -> group.name to how.name }))
                .put("ignore", sounds.ignore.name),
        )
        .put(
            "motion",
            JSONObject()
                .put("on", motion.on)
                .put("size", motion.size.toDouble())
                .put("strength", motion.strength)
                .put("ignoreWhole", motion.ignoreWhole),
        )
        .put("alerts", JSONObject().put("on", alerts.on).put("wait", alerts.wait))
        .put(
            "record",
            JSONObject()
                .put("mode", record.mode.name)
                .put("groups", names(record.groups))
                .put("ignoreStill", record.ignoreStill)
                .put("hd", record.hd)
                .put("sound", record.sound)
                .put("background", record.background)
                .put("before", record.before)
                .put("length", record.length)
                .put("wait", record.wait)
                .put("limitMb", record.limitMb),
        )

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
