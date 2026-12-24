package com.bobsdevattic.ipcamera

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/** Installs newer APKs from the GitHub Releases of [BuildConfig.UPDATE_REPO]. */
class Updater(private val context: Context) {
    private val prefs = context.getSharedPreferences("updates", Context.MODE_PRIVATE)
    private var checked = false

    var status by mutableStateOf<String?>(null)
        private set

    /** True when Android still has to be told to let this app install packages. */
    var needsInstallPermission by mutableStateOf(false)
        private set

    var token: String
        get() = prefs.getString(TOKEN, null)?.let(SecretBox::decrypt).orEmpty()
        set(value) {
            val editor = prefs.edit()
            if (value.isBlank()) editor.remove(TOKEN)
            else editor.putString(TOKEN, SecretBox.encrypt(value.trim()))
            editor.apply()
        }

    suspend fun checkOnLaunch() {
        if (!checked && token.isNotEmpty()) check()
    }

    suspend fun check() {
        val key = token
        if (key.isEmpty()) {
            status = "Enter a GitHub token to check for updates."
            return
        }
        needsInstallPermission = false
        status = "Checking for updates…"
        try {
            withContext(Dispatchers.IO) {
                val release = open(
                    "https://api.github.com/repos/${BuildConfig.UPDATE_REPO}/releases/latest",
                    key,
                    "application/vnd.github+json",
                ).use { JSONObject(it.reader().readText()) }
                val latest = buildNumber(release.getString("tag_name"))
                if (latest == null || latest <= BuildConfig.VERSION_CODE) {
                    status = "Up to date (${BuildConfig.VERSION_NAME})."
                    return@withContext
                }
                if (!context.packageManager.canRequestPackageInstalls()) {
                    needsInstallPermission = true
                    status = "An update is available. Allow this app to install it."
                    return@withContext
                }
                val assets = release.getJSONArray("assets")
                val apk = (0 until assets.length())
                    .map(assets::getJSONObject)
                    .firstOrNull { it.getString("name").endsWith(".apk") }
                    ?: throw IOException("The latest release has no APK.")
                status = "Downloading update…"
                open(apk.getString("url"), key, "application/octet-stream").use { install(it) }
            }
            checked = true
        } catch (e: CancellationException) {
            status = null
            throw e
        } catch (e: Exception) {
            status = "Update failed: ${e.message}"
        }
    }

    /** Follows redirects by hand so the token is only ever sent to api.github.com. */
    private fun open(url: String, key: String, accept: String): InputStream {
        var target = URL(url)
        repeat(5) {
            val connection = target.openConnection() as HttpURLConnection
            connection.instanceFollowRedirects = false
            connection.connectTimeout = 15_000
            connection.readTimeout = 30_000
            connection.setRequestProperty("Accept", accept)
            if (target.protocol == "https" && target.host == "api.github.com") {
                connection.setRequestProperty("Authorization", "Bearer $key")
            }
            when (val code = connection.responseCode) {
                200 -> return connection.inputStream
                301, 302, 303, 307, 308 -> {
                    val location = connection.getHeaderField("Location")
                        ?: throw IOException("Redirect without a location.")
                    target = URL(target, location)
                    connection.disconnect()
                }
                401 -> throw IOException("GitHub rejected the token.")
                404 -> throw IOException("No release found, or the token cannot read the repository.")
                else -> throw IOException("GitHub answered HTTP $code.")
            }
        }
        throw IOException("Too many redirects.")
    }

    private suspend fun install(apk: InputStream) = withContext(Dispatchers.IO) {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(context.packageName)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val id = installer.createSession(params)
        var committed = false
        try {
            installer.openSession(id).use { session ->
                session.openWrite("update.apk", 0, -1).use { out ->
                    val buffer = ByteArray(64 * 1024)
                    while (true) {
                        ensureActive()
                        val count = apk.read(buffer)
                        if (count < 0) break
                        out.write(buffer, 0, count)
                    }
                    session.fsync(out)
                }
                status = "Installing update…"
                // The installer fills in the result extras, so the intent has to be mutable.
                val flags = PendingIntent.FLAG_UPDATE_CURRENT or
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val result = PendingIntent.getBroadcast(
                    context, id, Intent(context, InstallReceiver::class.java), flags,
                )
                session.commit(result.intentSender)
                committed = true
            }
        } finally {
            if (!committed) installer.abandonSession(id)
        }
    }

    private companion object {
        const val TOKEN = "token"
    }
}
