package com.bobsdevattic.ipcamera

import org.json.JSONArray
import org.json.JSONObject
import java.io.Closeable
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

class LoginRejected : IOException("The camera rejected the username or password. Correct them before trying again.")

/** The web interface that recordings and moving the camera depend on is off or on another port. */
class NoWebAnswer(message: String) : IOException(message)

/** [challenge] is how the camera wants the login, if it asked for one. */
class HttpReply(val status: Int, val body: String, val challenge: String?)

fun Camera.webAddress(port: Int = webPort) = "http://$urlHost:$port"

/** Posts [body] if there is one. The URL can hold a login: never log or display it. */
fun request(
    url: String,
    authorization: String? = null,
    body: String? = null,
    contentType: String = "application/json",
    readTimeoutMs: Int = 20_000,
): HttpReply {
    val connection = URL(url).openConnection() as HttpURLConnection
    try {
        connection.connectTimeout = 5_000
        connection.readTimeout = readTimeoutMs
        connection.instanceFollowRedirects = false
        if (authorization != null) connection.setRequestProperty("Authorization", authorization)
        if (body != null) {
            connection.doOutput = true
            connection.setRequestProperty("Content-Type", contentType)
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        val stream = if (status < 400) connection.inputStream else connection.errorStream
        val text = stream?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
        val challenges = connection.headerFields.entries
            .filter { it.key.equals("WWW-Authenticate", ignoreCase = true) }
            .flatMap { it.value }
        return HttpReply(status, text, strongest(challenges))
    } finally {
        connection.disconnect()
    }
}

/** Asks a Lorex or Dahua camera's CGI interface. [path] includes the query. */
fun Camera.dahuaGet(path: String, readTimeoutMs: Int = 20_000): HttpReply {
    val first = request(webAddress() + path, readTimeoutMs = readTimeoutMs)
    if (first.status != 401 || first.challenge == null) return first
    val login = loginHeader(first.challenge, "GET", path, username, password)
    val reply = request(webAddress() + path, login, readTimeoutMs = readTimeoutMs)
    if (reply.status == 401) throw LoginRejected()
    return reply
}

/** Reads the `name=value` lines of a Lorex or Dahua answer. */
fun dahuaValues(body: String): Map<String, String> = body.lineSequence().map { it.trim() }.filter { '=' in it }
    .associate { it.substringBefore('=') to it.substringAfter('=') }

/** The camera understood the command but would not do it. */
class ReolinkRefused(val reason: String) : IOException("The camera refused ($reason).")

/** Reolink's HTTP interface, which hands out a temporary token. */
class ReolinkApi(private val camera: Camera) : Closeable {
    private var token: String? = null
    val address get() = camera.webAddress() + "/cgi-bin/api.cgi"

    /** The token that the last command used, for addresses that need one. */
    val key: String get() = token.orEmpty()

    /** Returns the answer's value, which some commands leave empty. */
    @Synchronized
    fun send(command: String, param: JSONObject): JSONObject {
        val renewable = token != null
        val reply = call(command, token ?: login().also { token = it }, param)
        if (reply.optInt("code", -1) == 0) return reply.optJSONObject("value") ?: JSONObject()
        val error = reply.optJSONObject("error")
        // The token has run out: get another, once.
        if (error?.optInt("rspCode") == -6) {
            token = null
            if (renewable) return send(command, param)
        }
        throw ReolinkRefused(reason(error))
    }

    private fun login(): String {
        val user = JSONObject().put("userName", camera.username).put("password", camera.password)
        val reply = call("Login", null, JSONObject().put("User", user))
        if (reply.optInt("code", -1) != 0) {
            val error = reply.optJSONObject("error")
            if (error?.optInt("rspCode") == -7) throw LoginRejected()
            throw IOException("The camera refused to log in (${reason(error)}).")
        }
        return reply.getJSONObject("value").getJSONObject("Token").getString("name")
    }

    private fun reason(error: JSONObject?) = error?.optString("detail") ?: "no reason given"

    private fun call(command: String, key: String?, param: JSONObject): JSONObject {
        val body = JSONArray().put(JSONObject().put("cmd", command).put("action", 0).put("param", param))
        val url = "$address?cmd=$command" + if (key == null) "" else "&token=$key"
        val reply = try {
            request(url, body = body.toString())
        } catch (_: IOException) {
            throw NoWebAnswer(
                "The camera did not answer on web port ${camera.webPort}. Turn HTTP on in its network settings " +
                    "(advanced, port settings), then refresh.",
            )
        }
        return runCatching { JSONArray(reply.body).getJSONObject(0) }.getOrNull()
            ?: throw IOException("The camera gave an unexpected answer (HTTP ${reply.status}).")
    }

    /** Logs out, because the camera only allows a few logins at once. It can be used again. */
    @Synchronized
    override fun close() {
        val key = token ?: return
        token = null
        runCatching { call("Logout", key, JSONObject()) }
    }
}
