package com.bobsdevattic.ipcamera

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.TimeUnit

class CameraApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReports.install(this)
        Pc.load(this)
    }
}

/** Remembers why the app stopped, so that the next start can show it. Nothing is sent anywhere. */
object CrashReports {
    private const val SEEN = "seen"
    private const val MAX_LENGTH = 12_000
    private const val LOOP = 3
    private val LOOP_MS = TimeUnit.MINUTES.toMillis(10)
    private val FIRST_LOOK_MS = TimeUnit.DAYS.toMillis(2)

    private fun file(context: Context) = File(context.filesDir, "crash.txt")
    private fun lastFile(context: Context) = File(context.filesDir, "last-crash.txt")
    private fun prefs(context: Context) = context.getSharedPreferences("crashes", Context.MODE_PRIVATE)

    /** Writes the cause of a crash to a file, then lets Android end the app as usual. */
    fun install(context: Context) {
        val usual = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            try {
                file(context).writeText(redact("Version ${BuildConfig.VERSION_NAME}, thread ${thread.name}\n${error.stackTraceToString()}").take(MAX_LENGTH))
            } catch (_: Throwable) {
                // Out of memory or storage. The crash itself matters more.
            }
            usual?.uncaughtException(thread, error)
        }
    }

    /** What stopped the app since the last call to [dismiss], or null if nothing did. */
    fun unseen(context: Context): String? = runCatching {
        val seen = prefs(context).getLong(SEEN, System.currentTimeMillis() - FIRST_LOOK_MS)
        val cause = file(context).takeIf { it.exists() }?.readText()
        val exits = exits(context).filter { it.first > seen }.take(5).map { it.second }
        if (cause == null && exits.isEmpty()) return null
        val about = "IP Camera ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE}), " +
            "Android ${Build.VERSION.RELEASE}, ${Build.MANUFACTURER} ${Build.MODEL}"
        (listOf(about) + exits + listOfNotNull(cause)).joinToString("\n\n").take(MAX_LENGTH)
    }.getOrNull()

    /** The report that was dismissed last, in case it is still wanted. */
    fun last(context: Context): String? =
        runCatching { lastFile(context).takeIf { it.exists() }?.readText() }.getOrNull()

    fun dismiss(context: Context, report: String) {
        runCatching { lastFile(context).writeText(report) }
        prefs(context).edit().putLong(SEEN, System.currentTimeMillis()).apply()
        file(context).delete()
    }

    /** Whether the app keeps crashing, so that background recording should not bring it back again. */
    fun looping(context: Context): Boolean = runCatching {
        exits(context).count { it.first > System.currentTimeMillis() - LOOP_MS } >= LOOP
    }.getOrDefault(false)

    /** When and why Android says the app crashed or froze, newest first. */
    private fun exits(context: Context): List<Pair<Long, String>> {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return emptyList()
        return context.getSystemService(ActivityManager::class.java)
            .getHistoricalProcessExitReasons(null, 0, 20)
            .mapNotNull { exit ->
                val kind = when (exit.reason) {
                    ApplicationExitInfo.REASON_CRASH -> "Crashed"
                    ApplicationExitInfo.REASON_CRASH_NATIVE -> "Crashed in native code"
                    ApplicationExitInfo.REASON_ANR -> "Stopped responding"
                    ApplicationExitInfo.REASON_LOW_MEMORY -> "Stopped, phone low on memory"
                    ApplicationExitInfo.REASON_EXCESSIVE_RESOURCE_USAGE -> "Stopped, used too much"
                    else -> return@mapNotNull null
                }
                val time = Instant.ofEpochMilli(exit.timestamp).atZone(ZoneId.systemDefault()).toLocalDateTime()
                val memory = "${exit.rss / 1024} MB in use"
                exit.timestamp to redact("$kind at $time, $memory. ${exit.description.orEmpty()}\n${trace(exit)}").trim()
            }
    }

    /** The readable part of what Android kept: plain text when frozen, a binary file for native code. */
    @androidx.annotation.RequiresApi(Build.VERSION_CODES.R)
    private fun trace(exit: ApplicationExitInfo): String = runCatching {
        val bytes = exit.traceInputStream?.use { it.readBytes() } ?: return ""
        val text = String(bytes, Charsets.ISO_8859_1)
        if (exit.reason == ApplicationExitInfo.REASON_ANR) text.substringAfter("\"main\"").take(3_000)
        else Regex("[\\x20-\\x7E]{8,}").findAll(text).map { it.value }.take(80).joinToString("\n").take(4_000)
    }.getOrDefault("")

    /** Leaves out addresses, which can hold the camera's login. */
    fun redact(text: String): String = text
        .replace(Regex("[A-Za-z]+://\\S+"), "(address)")
        .replace(Regex("\\b\\d{1,3}(\\.\\d{1,3}){3}\\b"), "(address)")
        .replace(Regex("(?i)(token|password|authorization)([=:]\\s*)[^\\n&]+"), "$1$2(hidden)")
}
