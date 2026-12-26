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
)

/**
 * What the server has to remember. The file holds the cameras' passwords, so the installer lets only the service and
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
        val saved = json.optJSONObject("storage") ?: return
        storage = StorageSettings(
            saved.optString("folder").ifBlank { defaultFolder.path },
            saved.optInt("limitGb", storage.limitGb),
            saved.optBoolean("always", storage.always),
        )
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
            .put(
                "storage",
                JSONObject().put("folder", storage.folder).put("limitGb", storage.limitGb).put("always", storage.always),
            )
            .put("detection", detection.toJson())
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
