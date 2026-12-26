package com.bobsdevattic.ipcamera

import android.content.Context
import org.json.JSONArray

/** Saves cameras in private app storage, with passwords encrypted by [SecretBox]. */
class CameraStore(context: Context) {
    private val prefs = context.getSharedPreferences("cameras", Context.MODE_PRIVATE)

    fun load(): List<Camera> {
        val array = JSONArray(prefs.getString(KEY, "[]"))
        return List(array.length()) { cameraFrom(array.getJSONObject(it), SecretBox::decrypt) }
    }

    fun save(cameras: List<Camera>) {
        val array = JSONArray()
        cameras.forEach { array.put(it.toJson(SecretBox::encrypt)) }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
    }
}
