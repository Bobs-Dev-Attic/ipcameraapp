package com.bobsdevattic.ipcamera.server

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** One thing to fill in to reach a storage service. */
class CloudField(val key: String, val secret: Boolean = false, val needed: Boolean = true)

/** The services that copies can go to. [type] is rclone's name for it. */
enum class CloudKind(val type: String, val fields: List<CloudField>, val signIn: Boolean = false) {
    ONEDRIVE("onedrive", emptyList(), signIn = true),
    DROPBOX("dropbox", emptyList(), signIn = true),
    DRIVE("drive", listOf(CloudField("client_id"), CloudField("client_secret", secret = true)), signIn = true),
    S3(
        "s3",
        listOf(
            CloudField("endpoint", needed = false), CloudField("region", needed = false),
            CloudField("access_key_id"), CloudField("secret_access_key", secret = true),
        ),
    ),
    WEBDAV("webdav", listOf(CloudField("url"), CloudField("user", needed = false), CloudField("pass", secret = true, needed = false))),
    SMB("smb", listOf(CloudField("host"), CloudField("user"), CloudField("pass", secret = true, needed = false))),
    ;

    companion object {
        fun of(name: String) = entries.find { it.name == name } ?: throw IOException("Choose where the copies should go.")
    }
}

/**
 * Runs rclone, which copies files to storage services. The logins are only in its settings file [settings], which
 * nothing here ever shows. rclone itself renews the ones that expire.
 */
class Rclone(private val folder: File, private val settings: File) {
    private val windows = System.getProperty("os.name").startsWith("Windows")
    private val program get() = File(folder, if (windows) "rclone.exe" else "rclone").path

    /** What a finished sign-in brought, until it is saved. */
    private class Access(val kind: CloudKind, val lines: Map<String, String>)

    @Volatile private var access: Access? = null
    @Volatile private var signingIn: Process? = null

    /** Empty, "waiting", "done" or what went wrong. */
    @Volatile var signInState = ""
        private set

    val connected: Boolean get() = settings.exists()

    private fun start(config: File, arguments: List<String>, extra: Map<String, String> = emptyMap()): Process {
        val builder = ProcessBuilder(listOf(program, "--config", config.path, "--ask-password=false") + arguments)
        builder.environment() += extra
        return builder.start()
    }

    /** Runs it to its end and returns what it wrote. Fails with rclone's own words. */
    private fun run(config: File, arguments: List<String>, input: ByteArray = ByteArray(0), minutes: Long = 2): String {
        val process = start(config, arguments)
        try {
            var errors = ""
            val listening = thread(isDaemon = true) { runCatching { errors = process.errorStream.bufferedReader().readText() } }
            val limit = thread(isDaemon = true) {
                runCatching { if (!process.waitFor(minutes, TimeUnit.MINUTES)) process.destroyForcibly() }
            }
            runCatching { process.outputStream.use { it.write(input) } }
            val answer = process.inputStream.bufferedReader().readText()
            val result = process.waitFor()
            limit.interrupt()
            listening.join(2_000)
            if (result != 0) throw IOException(explain(errors))
            return answer
        } finally {
            process.destroyForcibly()
        }
    }

    /** Hides a password the way rclone wants it. It goes in by a pipe, as other programs can see arguments. */
    private fun obscure(password: String) = run(settings, listOf("obscure", "-"), password.toByteArray()).trim()

    /**
     * Connects to a service and tries it out in [folder]. Without new [secrets] the known login stays, so [same] must
     * tell whether they are still meant for the same service. Nothing changes if it fails.
     */
    fun connect(kind: CloudKind, values: Map<String, String>, secrets: Map<String, String>, folder: String, same: Boolean) {
        val fresh = File(settings.path + ".new")
        val signedIn = access?.takeIf { it.kind == kind }
        val given = kind.fields.any { it.secret && !secrets[it.key].isNullOrEmpty() }
        try {
            when {
                kind.signIn && signedIn != null -> write(fresh, kind, signedIn.lines)
                same && !given && settings.exists() -> settings.copyTo(fresh, overwrite = true)
                kind.signIn -> throw IOException("Sign in first.")
                else -> write(fresh, kind, lines(kind, values, secrets))
            }
            val test = path(folder, "connection test.txt")
            run(fresh, listOf("rcat", test) + PATIENCE, "IP Camera Server can save here.\n".toByteArray())
            runCatching { run(fresh, listOf("deletefile", test) + PATIENCE) }
            fresh.copyTo(settings, overwrite = true)
            access = null
            signInState = ""
        } finally {
            fresh.delete()
        }
    }

    private fun lines(kind: CloudKind, values: Map<String, String>, secrets: Map<String, String>): Map<String, String> {
        val lines = LinkedHashMap<String, String>()
        for (field in kind.fields) {
            val value = (if (field.secret) secrets[field.key] else values[field.key]?.trim()).orEmpty()
            if (value.isEmpty()) {
                if (field.needed) throw IOException("Something is not filled in.")
                continue
            }
            if (value.any { it.isISOControl() }) throw IOException("A line break is not possible here.")
            // Of these, only the ones called "pass" are hidden in the file.
            lines[field.key] = if (field.key == "pass") obscure(value) else value
        }
        when (kind) {
            CloudKind.S3 -> {
                lines["provider"] = if ("endpoint" in lines) "Other" else "AWS"
                lines["no_check_bucket"] = "true"
            }
            CloudKind.WEBDAV -> {
                if (!values["url"].orEmpty().trim().matches(Regex("https?://.+"))) throw IOException("The address must begin with https://.")
                lines["vendor"] = "other"
            }
            CloudKind.DRIVE -> lines["scope"] = "drive.file"
            else -> {}
        }
        return lines
    }

    private fun write(file: File, kind: CloudKind, lines: Map<String, String>) =
        file.writeText("[$REMOTE]\ntype = ${kind.type}\n" + lines.entries.joinToString("") { "${it.key} = ${it.value}\n" })

    /** Copies [file]. rclone only shows it under its name once it is complete. */
    fun copy(file: File, folder: String, name: String, megabits: Int) = run(
        settings,
        listOf("copyto", file.path, path(folder, name)) + PATIENCE +
            // Its unit is bytes.
            if (megabits > 0) listOf("--bwlimit", "${megabits * 125}k") else emptyList(),
        minutes = 60,
    )

    /** Deletes the server's own kinds of files below [folder] that are older than [days]. */
    fun deleteOld(folder: String, name: String, days: Int) = run(
        settings,
        listOf("delete", path(folder, name), "--min-age", "${days}d", "--include", "*.{jpg,mp4}", "--rmdirs") + PATIENCE,
        minutes = 30,
    )

    private fun path(folder: String, name: String) = "$REMOTE:" + listOf(folder.trim('/'), name).filter { it.isNotEmpty() }.joinToString("/")

    /** Begins a sign-in and returns the address to open in a browser on this PC. */
    @Synchronized
    fun signIn(kind: CloudKind, values: Map<String, String>, secrets: Map<String, String>): String {
        if (!kind.signIn) throw IOException("There is nothing to sign in to.")
        cancelSignIn()
        access = null
        val own = lines(kind, values, secrets)
        val extra = own.entries.associate { "RCLONE_${kind.type}_${it.key}".uppercase() to it.value }
        val process = start(File(settings.path + ".none"), listOf("authorize", kind.type, "--auth-no-open-browser"), extra)
        signingIn = process
        signInState = "waiting"
        val answer = StringBuilder()
        var address: String? = null
        val reading = thread(isDaemon = true, name = "sign-in errors") {
            runCatching {
                process.errorStream.bufferedReader().forEachLine { line ->
                    Regex("""http://127\.0\.0\.1:\d+/auth\?state=\S+""").find(line)?.let { address = it.value }
                }
            }
        }
        thread(isDaemon = true, name = "sign-in") {
            val limit = thread(isDaemon = true) {
                runCatching { if (!process.waitFor(SIGN_IN_MINUTES, TimeUnit.MINUTES)) process.destroyForcibly() }
            }
            runCatching { answer.append(process.inputStream.bufferedReader().readText()) }
            val result = process.waitFor()
            limit.interrupt()
            reading.join(2_000)
            // Another one may have begun.
            if (signingIn !== process) return@thread
            signInState = try {
                val token = Regex("""--->\s*(\{.*?\})\s*<---""", RegexOption.DOT_MATCHES_ALL).find(answer)?.groupValues?.get(1)
                if (result != 0 || token == null) throw IOException("The sign-in was not finished.")
                val lines = own + ("token" to JSONObject(token).toString()) +
                    if (kind == CloudKind.ONEDRIVE) drive(JSONObject(token).getString("access_token")) else emptyMap()
                access = Access(kind, lines)
                "done"
            } catch (e: Exception) {
                redact(e.message ?: "The sign-in failed.")
            }
        }
        val end = System.nanoTime() + 15_000_000_000
        while (address == null && process.isAlive && System.nanoTime() < end) Thread.sleep(50)
        return address ?: run {
            cancelSignIn()
            throw IOException("The sign-in could not begin.")
        }
    }

    fun cancelSignIn() {
        signingIn?.destroyForcibly()?.waitFor(5, TimeUnit.SECONDS)
        signingIn = null
        signInState = ""
    }

    /** OneDrive wants to know which of the person's drives is meant. */
    private fun drive(token: String): Map<String, String> {
        val connection = URI("https://graph.microsoft.com/v1.0/me/drive").toURL().openConnection() as HttpURLConnection
        connection.connectTimeout = 15_000
        connection.readTimeout = 15_000
        connection.setRequestProperty("Authorization", "Bearer $token")
        if (connection.responseCode != 200) throw IOException("OneDrive did not say where to save (${connection.responseCode}).")
        val drive = JSONObject(connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) })
        return mapOf("drive_id" to drive.getString("id"), "drive_type" to drive.getString("driveType"))
    }

    fun forget() {
        cancelSignIn()
        access = null
        settings.delete()
    }

    companion object {
        private const val REMOTE = "copies"
        private const val SIGN_IN_MINUTES = 10L
        private val PATIENCE = listOf("--retries", "1", "--low-level-retries", "3", "--contimeout", "15s", "--timeout", "1m")

        /** The last thing that went wrong, without time stamps and addresses. */
        fun explain(errors: String): String {
            val last = errors.lines().map { it.trim() }.lastOrNull { "ERROR" in it || "Failed" in it || "CRITICAL" in it }
                ?: return "The service did not answer."
            return redact(last.replace(Regex("""^[\d/]+ [\d:]+ (ERROR|NOTICE|CRITICAL)\s*:\s*"""), "")).take(300)
        }
    }
}
