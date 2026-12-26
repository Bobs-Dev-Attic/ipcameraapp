package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.ObjectGroup
import com.bobsdevattic.ipcamera.Sensitivity
import org.json.JSONArray
import org.json.JSONObject

/** How objects are found. The better, the more work for the PC. */
enum class ObjectModel(val file: String?) { STANDARD(null), STRONG("yolox_s.onnx"), STRONGEST("yolox_m.onnx") }

enum class SoundModel(val file: String?) { STANDARD(null), STRONG("zipformer.onnx") }

/** What the PC does with one camera on top of the settings from the app, or in their place where one is not null. */
data class CameraLook(
    /** Follow each object, so that it makes one clip and alert however long it stays. */
    val follow: Boolean = true,
    /** Keep a picture of each visitor's face. */
    val faces: Boolean = false,
    /** Read the plates of vehicles. */
    val plates: Boolean = false,
    /** How sure the model must be of an object, from 0 to 1. */
    val sureness: Float? = null,
    /** The only kinds of object to look for. */
    val groups: Set<ObjectGroup>? = null,
    val sensitivity: Sensitivity? = null,
) {
    /** Whether details in the picture matter, which only the camera's large stream has. */
    val closeUp: Boolean get() = faces || plates

    fun applyTo(camera: Camera): Camera = camera.copy(
        detectThreshold = sureness ?: camera.detectThreshold,
        detectGroups = groups ?: camera.detectGroups,
        // What the app picked for clips may be none of these.
        record = if (groups == null) camera.record else camera.record.copy(groups = emptySet()),
        sounds = sensitivity?.let { chosen -> camera.sounds.copy(wanted = camera.sounds.wanted.mapValues { chosen }) } ?: camera.sounds,
    )

    fun toJson(): JSONObject = JSONObject().put("follow", follow).put("faces", faces).put("plates", plates)
        .put("sureness", sureness?.let { Math.round(it * 100) } ?: 0)
        .put("groups", JSONArray(groups.orEmpty().map { it.name }))
        .put("sensitivity", sensitivity?.name ?: "")

    companion object {
        fun from(json: JSONObject) = CameraLook(
            follow = json.optBoolean("follow", true),
            faces = json.optBoolean("faces"),
            plates = json.optBoolean("plates"),
            sureness = json.optInt("sureness").takeIf { it > 0 }?.let { it.coerceIn(10, 95) / 100f },
            groups = json.optJSONArray("groups")?.let { names -> ObjectGroup.entries.filter { it.name in names }.toSet() }
                ?.takeIf { it.isNotEmpty() },
            sensitivity = Sensitivity.entries.find { it.name == json.optString("sensitivity") },
        )
    }
}

data class DetectionSettings(
    val objects: ObjectModel = ObjectModel.STANDARD,
    val sounds: SoundModel = SoundModel.STANDARD,
    /** Faces and plates are deleted after this many days. */
    val keepDays: Int = 30,
    /** By the camera's id. */
    val cameras: Map<String, CameraLook> = emptyMap(),
) {
    fun of(cameraId: String): CameraLook = cameras[cameraId] ?: CameraLook()

    fun toJson(): JSONObject = JSONObject().put("objects", objects.name).put("sounds", sounds.name).put("keepDays", keepDays)
        .put("cameras", JSONObject().also { all -> cameras.forEach { (id, look) -> all.put(id, look.toJson()) } })

    companion object {
        fun from(json: JSONObject): DetectionSettings {
            val cameras = json.optJSONObject("cameras") ?: JSONObject()
            return DetectionSettings(
                ObjectModel.entries.find { it.name == json.optString("objects") } ?: ObjectModel.STANDARD,
                SoundModel.entries.find { it.name == json.optString("sounds") } ?: SoundModel.STANDARD,
                json.optInt("keepDays", 30).coerceIn(1, 3650),
                cameras.keySet().associateWith { CameraLook.from(cameras.getJSONObject(it)) },
            )
        }
    }
}
