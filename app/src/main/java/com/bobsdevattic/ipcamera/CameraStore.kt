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
                username = json.getString("username"),
                password = SecretBox.decrypt(json.getString("password")),
                channel = json.getInt("channel"),
                customPath = json.getString("customPath"),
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
                    .put("username", it.username)
                    .put("password", SecretBox.encrypt(it.password))
                    .put("channel", it.channel)
                    .put("customPath", it.customPath),
            )
        }
        prefs.edit().putString(KEY, array.toString()).apply()
    }

    private companion object {
        const val KEY = "list"
    }
}
