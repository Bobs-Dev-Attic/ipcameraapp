package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.Pairing
import com.bobsdevattic.ipcamera.cameraFrom
import com.bobsdevattic.ipcamera.toJson
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** A phone that may talk to the server. Only a hash of its token is kept. */
data class Phone(val id: String, val name: String, val tokenHash: String, val added: Long)

data class StorageSettings(
    /** Where the recordings go. */
    val folder: String,
    /** The oldest recordings are deleted above this. */
    val limitGb: Int = 100,
    /** Record all the time, not just when something is detected. */
    val always: Boolean = true,
    /** Used while [folder] is gone or full, if it is not empty. */
    val spare: String = "",
    val spareLimitGb: Int = 50,
    /** Recordings and detections older than this many days are deleted, even if there is room. 0 means never. */
    val recordingDays: Int = 0,
    val eventDays: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("folder", folder).put("limitGb", limitGb).put("always", always)
        .put("spare", spare).put("spareLimitGb", spareLimitGb).put("recordingDays", recordingDays).put("eventDays", eventDays)

    companion object {
        /** What is missing in [json] is as in [usual]. */
        fun from(json: JSONObject, usual: StorageSettings) = StorageSettings(
            json.optString("folder").trim().ifEmpty { usual.folder },
            json.optInt("limitGb", usual.limitGb),
            json.optBoolean("always", usual.always),
            json.optString("spare").trim(),
            json.optInt("spareLimitGb", usual.spareLimitGb),
            json.optInt("recordingDays").coerceIn(0, 3650),
            json.optInt("eventDays").coerceIn(0, 3650),
        )
    }
}

/**
 * What the server has to remember. The file holds the passwords of cameras and email, so the installer lets only the service and
 * administrators read the folder.
 */
class Config(private val file: File, private val defaultFolder: File) {
    var cameras: List<Camera> = emptyList()
        private set
    var phones: List<Phone> = emptyList()
        private set
    var storage = StorageSettings(defaultFolder.path, sensibleLimit(defaultFolder))
        private set
    var detection = DetectionSettings()
        private set

    var cloud = CloudSettings()
        private set
    var mail = MailSettings()
        private set

    init {
        if (file.exists()) load(JSONObject(file.readText()))
    }

    @Synchronized
    fun putCamera(camera: Camera) {
        cameras = if (cameras.any { it.id == camera.id }) cameras.map { if (it.id == camera.id) camera else it } else cameras + camera
        save()
    }

    @Synchronized
    fun removeCamera(id: String) {
        cameras = cameras.filterNot { it.id == id }
        detection = detection.copy(cameras = detection.cameras - id)
        save()
    }

    @Synchronized
    fun addPhone(phone: Phone) {
        phones = phones + phone
        save()
    }

    @Synchronized
    fun removePhone(id: String) {
        phones = phones.filterNot { it.id == id }
        save()
    }

    @Synchronized
    fun changeStorage(new: StorageSettings) {
        storage = new
        save()
    }

    @Synchronized
    fun changeDetection(new: DetectionSettings) {
        detection = new
        save()
    }

    @Synchronized
    fun changeCloud(new: CloudSettings) {
        cloud = new
        save()
    }

    @Synchronized
    fun changeMail(new: MailSettings) {
        mail = new
        save()
    }

    /** Half of what is free, but not without end. */
    private fun sensibleLimit(folder: File): Int {
        val free = generateSequence(folder.absoluteFile) { it.parentFile }.first { it.exists() }.usableSpace
        return (free / 2 / (1L shl 30)).toInt().coerceIn(10, 1000)
    }

    fun phoneWith(token: String): Phone? {
        val hash = Pairing.hash(token.toByteArray())
        return phones.find { Pairing.same(it.tokenHash, hash) }
    }

    private fun load(json: JSONObject) {
        cameras = json.optJSONArray("cameras").objects().map { cameraFrom(it) }
        phones = json.optJSONArray("phones").objects().map {
            Phone(it.getString("id"), it.getString("name"), it.getString("tokenHash"), it.getLong("added"))
        }
        json.optJSONObject("detection")?.let { detection = DetectionSettings.from(it) }
        json.optJSONObject("storage")?.let { storage = StorageSettings.from(it, storage) }
        json.optJSONObject("cloud")?.let { cloud = CloudSettings.from(it) }
        json.optJSONObject("mail")?.let { mail = MailSettings.from(it) }
    }

    private fun save() {
        val json = JSONObject()
            .put("cameras", JSONArray(cameras.map { it.toJson() }))
            .put(
                "phones",
                JSONArray(
                    phones.map {
                        JSONObject().put("id", it.id).put("name", it.name).put("tokenHash", it.tokenHash).put("added", it.added)
                    },
                ),
            )
            .put("storage", storage.toJson())
            .put("detection", detection.toJson())
            .put("cloud", cloud.toJson())
            .put("mail", mail.toJson(withPassword = true))
        file.replaceWith(json.toString(2))
    }
}

private fun JSONArray?.objects(): List<JSONObject> = this?.let { array -> List(array.length()) { array.getJSONObject(it) } }.orEmpty()

/** Writes the whole file or nothing, even if the power fails. */
fun File.replaceWith(text: String) {
    val new = File(parentFile, "$name.new")
    new.outputStream().use {
        it.write(text.toByteArray())
        it.fd.sync()
    }
    Files.move(new.toPath(), toPath(), StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE)
}
