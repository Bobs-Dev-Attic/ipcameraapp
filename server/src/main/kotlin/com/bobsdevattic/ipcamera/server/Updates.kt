package com.bobsdevattic.ipcamera.server

import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.security.KeyStore
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import javax.net.ssl.HttpsURLConnection
import javax.net.ssl.SSLContext
import javax.net.ssl.SSLHandshakeException
import javax.net.ssl.TrustManagerFactory

/** A release on GitHub. */
data class Release(val version: String, val notes: String) {
    companion object {
        fun from(json: JSONObject): Release? {
            val version = Regex("""v(\d+\.\d+\.\d+)\b.*""").matchEntire(json.optString("name"))?.groupValues?.get(1) ?: return null
            return Release(version, json.optString("body").trim())
        }

        /** Whether version [one] is newer than [other]. */
        fun isNewer(one: String, other: String): Boolean {
            val (a, b) = listOf(one, other).map { text -> text.split('.').map { it.toIntOrNull() ?: 0 } }
            for (place in 0 until maxOf(a.size, b.size)) {
                val difference = (a.getOrNull(place) ?: 0) - (b.getOrNull(place) ?: 0)
                if (difference != 0) return difference > 0
            }
            return false
        }
    }
}

/**
 * Looks for new versions, and has them installed when the user wants. The server may not install programs itself. It only
 * starts a task of Windows that the installer has set up, which gets the newest release on its own (`update.ps1`).
 */
class Updates(
    private val version: String,
    /** Where the task writes how far it is, or null if there is none, as on other systems. */
    private val folder: File?,
    private val address: String = LATEST,
    private val startTask: () -> Unit = ::startWindowsTask,
    private val now: () -> Long = System::currentTimeMillis,
) : AutoCloseable {
    private val clock = Executors.newSingleThreadScheduledExecutor { Thread(it, "updates").apply { isDaemon = true } }

    @Volatile
    private var latest: Release? = null

    @Volatile
    private var checkedAt = 0L

    @Volatile
    private var problem = ""

    /** When the task was started, until it says something itself. */
    @Volatile
    private var askedAt = 0L

    fun start() {
        clock.scheduleWithFixedDelay({ check() }, 1, 12 * 60, TimeUnit.MINUTES)
    }

    /** Asks GitHub for the newest version. Nothing about this PC is sent. */
    @Synchronized
    fun check() {
        problem = try {
            latest = Release.from(JSONObject(read())) ?: throw IOException("The answer was not understood.")
            ""
        } catch (e: IOException) {
            "GitHub could not be asked for a new version: ${e.message ?: e.javaClass.simpleName}"
        } catch (_: JSONException) {
            "GitHub could not be asked for a new version: the answer was not understood."
        }
        checkedAt = now()
    }

    private fun read(): String = try {
        read(null)
    } catch (e: SSLHandshakeException) {
        // Some antivirus programs put themselves in between, with a certificate that only Windows knows.
        read(windowsTrust() ?: throw e)
    }

    private fun read(trust: SSLContext?): String {
        val connection = URI(address).toURL().openConnection() as HttpURLConnection
        if (trust != null) (connection as HttpsURLConnection).sslSocketFactory = trust.socketFactory
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Accept", "application/vnd.github+json")
        connection.setRequestProperty("User-Agent", "IPCameraServer")
        try {
            if (connection.responseCode != 200) throw IOException("it answered ${connection.responseCode}.")
            return connection.inputStream.use { it.readNBytes(1_000_000) }.toString(Charsets.UTF_8)
        } finally {
            connection.disconnect()
        }
    }

    private fun windowsTrust(): SSLContext? = runCatching {
        val roots = KeyStore.getInstance("Windows-ROOT").apply { load(null, null) }
        val managers = TrustManagerFactory.getInstance(TrustManagerFactory.getDefaultAlgorithm()).apply { init(roots) }.trustManagers
        SSLContext.getInstance("TLS").apply { init(null, managers, null) }
    }.getOrNull()

    /** Downloads and installs the newest version. The server is restarted for that. */
    fun install() {
        if (folder == null) throw Refused(400, "This only works with the version that was installed on Windows.")
        if (stage().first in BUSY) throw Refused(409, "The update is already on its way.")
        askedAt = now()
        try {
            startTask()
        } catch (e: IOException) {
            askedAt = 0
            throw Refused(500, "The update could not be started: ${e.message}")
        }
    }

    /** How far the task is, and its words. */
    private fun stage(): Pair<String, String> {
        val file = folder?.let { File(it, "state.json") }
        val written = file?.lastModified() ?: 0
        if (askedAt > written) {
            return if (now() - askedAt < START_MS) "starting" to "" else "failed" to "Windows did not start the update."
        }
        // The PC may have been switched off in between.
        if (written == 0L || now() - written > FORGOTTEN_MS) return "" to ""
        return try {
            JSONObject(file!!.readText()).let { it.optString("state") to it.optString("message") }
        } catch (_: IOException) {
            "" to ""
        } catch (_: JSONException) {
            // It is being written.
            "starting" to ""
        }
    }

    fun toJson(): JSONObject {
        val (stage, message) = stage()
        val new = latest?.takeIf { Release.isNewer(it.version, version) }
        return JSONObject().put("possible", folder != null).put("checkedAt", checkedAt).put("problem", problem)
            .put("newer", new?.version ?: "").put("notes", new?.notes ?: "").put("stage", stage).put("message", message)
    }

    override fun close() {
        clock.shutdownNow()
    }

    companion object {
        const val LATEST = "https://api.github.com/repos/Bobs-Dev-Attic/ipcameraapp/releases/latest"
        private const val TASK = "IP Camera Server update"
        private const val START_MS = 60_000L
        private const val FORGOTTEN_MS = 60 * 60_000L
        private val BUSY = setOf("starting", "downloading", "installing")

        private fun startWindowsTask() {
            val program = File(System.getenv("SystemRoot") ?: "C:\\Windows", "System32\\schtasks.exe").path
            val process = ProcessBuilder(program, "/run", "/tn", TASK).redirectErrorStream(true).start()
            process.outputStream.close()
            val words = process.inputStream.readBytes().decodeToString().trim()
            if (process.waitFor() != 0) throw IOException(words)
        }
    }
}
