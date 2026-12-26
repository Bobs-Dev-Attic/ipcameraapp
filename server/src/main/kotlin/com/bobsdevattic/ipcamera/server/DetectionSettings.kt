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
    /** Make an event with an alert for every face. */
    val alertFaces: Boolean = false,
    /** The same for every plate. Flagged plates always do. */
    val alertPlates: Boolean = false,
    /** How sure the model must be of an object, from 0 to 1. */
    val sureness: Float? = null,
    /** The only kinds of object to look for, by the names in [ObjectKinds]. */
    val kinds: Set<String>? = null,
    val sensitivity: Sensitivity? = null,
) {
    /** Whether details in the picture matter, which only the camera's large stream has. */
    val closeUp: Boolean get() = faces || plates

    fun applyTo(camera: Camera): Camera = camera.copy(
        detectThreshold = sureness ?: camera.detectThreshold,
        // What the app picked for clips may be none of these.
        record = if (kinds == null) camera.record else camera.record.copy(groups = emptySet()),
        sounds = sensitivity?.let { chosen -> camera.sounds.copy(wanted = camera.sounds.wanted.mapValues { chosen }) } ?: camera.sounds,
    )

    fun toJson(): JSONObject = JSONObject().put("follow", follow).put("faces", faces).put("plates", plates)
        .put("alertFaces", alertFaces).put("alertPlates", alertPlates)
        .put("sureness", sureness?.let { Math.round(it * 100) } ?: 0)
        .put("kinds", JSONArray(kinds.orEmpty()))
        .put("sensitivity", sensitivity?.name ?: "")

    companion object {
        private fun kinds(json: JSONObject): Set<String> {
            // Before 0.36 there were only groups to choose from.
            val old = json.optJSONArray("groups") ?: JSONArray()
            val chosen = json.optJSONArray("kinds") ?: JSONArray()
            return ObjectGroup.entries.filter { it.name in old }.flatMap { it.names }.toSet() +
                ObjectKinds.ALL.values.flatten().filter { it in chosen }
        }

        fun from(json: JSONObject) = CameraLook(
            follow = json.optBoolean("follow", true),
            faces = json.optBoolean("faces"),
            plates = json.optBoolean("plates"),
            sureness = json.optInt("sureness").takeIf { it > 0 }?.let { it.coerceIn(10, 95) / 100f },
            alertFaces = json.optBoolean("alertFaces"),
            alertPlates = json.optBoolean("alertPlates"),
            kinds = kinds(json).takeIf { it.isNotEmpty() },
            sensitivity = Sensitivity.entries.find { it.name == json.optString("sensitivity") },
        )
    }
}

/** Everything the object models were taught, in the order it is offered. */
object ObjectKinds {
    val ALL: Map<String, List<String>> = linkedMapOf(
        "People" to listOf("person"),
        "Vehicles" to listOf("car", "truck", "bus", "motorcycle", "bicycle", "train", "boat", "airplane"),
        "Animals" to listOf("dog", "cat", "bird", "horse", "cow", "sheep", "bear", "elephant", "zebra", "giraffe"),
        "Bags and things people carry" to listOf("backpack", "handbag", "suitcase", "umbrella", "tie"),
        "Street" to listOf("traffic light", "stop sign", "fire hydrant", "parking meter", "bench"),
        "Sports" to listOf(
            "skateboard", "surfboard", "skis", "snowboard", "sports ball", "baseball bat", "baseball glove", "tennis racket", "frisbee", "kite",
        ),
        "Furniture and rooms" to listOf("chair", "couch", "bed", "dining table", "potted plant", "toilet", "sink", "refrigerator", "oven", "microwave", "toaster"),
        "Electronics" to listOf("cell phone", "laptop", "tv", "remote", "keyboard", "mouse"),
        "Small things" to listOf("bottle", "cup", "wine glass", "bowl", "fork", "knife", "spoon", "book", "clock", "vase", "scissors", "teddy bear", "hair drier", "toothbrush"),
        "Food" to listOf("banana", "apple", "orange", "sandwich", "pizza", "hot dog", "donut", "cake", "broccoli", "carrot"),
    )
}

data class DetectionSettings(
    val objects: ObjectModel = ObjectModel.STANDARD,
    val sounds: SoundModel = SoundModel.STANDARD,
    /** Faces and plates are deleted after this many days. */
    val keepDays: Int = 30,
    /** By the camera's id. */
    val cameras: Map<String, CameraLook> = emptyMap(),
    /** Plates that always alert, with a note on whose they are. */
    val flaggedPlates: Map<String, String> = emptyMap(),
) {
    fun of(cameraId: String): CameraLook = cameras[cameraId] ?: CameraLook()

    fun toJson(): JSONObject = JSONObject().put("objects", objects.name).put("sounds", sounds.name).put("keepDays", keepDays)
        .put("cameras", JSONObject().also { all -> cameras.forEach { (id, look) -> all.put(id, look.toJson()) } })
        .put("flaggedPlates", JSONObject(flaggedPlates))

    /** The flagged plate that reads like [text], with its note. */
    fun flagged(text: String): Pair<String, String>? = flaggedPlates.entries.find { samePlate(it.key, text) }?.toPair()

    companion object {
        fun from(json: JSONObject): DetectionSettings {
            val cameras = json.optJSONObject("cameras") ?: JSONObject()
            return DetectionSettings(
                ObjectModel.entries.find { it.name == json.optString("objects") } ?: ObjectModel.STANDARD,
                SoundModel.entries.find { it.name == json.optString("sounds") } ?: SoundModel.STANDARD,
                json.optInt("keepDays", 30).coerceIn(1, 3650),
                cameras.keySet().associateWith { CameraLook.from(cameras.getJSONObject(it)) },
                json.optJSONObject("flaggedPlates")?.let { all -> all.keySet().associateWith { all.optString(it) } }.orEmpty(),
            )
        }

        /** Letters and digits only, as plates are kept. */
        fun plate(text: String): String = text.uppercase().filter { it in 'A'..'Z' || it in '0'..'9' }

        /** On many plates, O and 0 or I and 1 look the same. */
        fun samePlate(one: String, other: String): Boolean = alike(one) == alike(other)

        private fun alike(text: String) = plate(text).replace('O', '0').replace('Q', '0').replace('I', '1')
    }
}
