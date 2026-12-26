package com.bobsdevattic.ipcamera.server

import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/** What is copied to a storage service, and where to. Logins are not in here, see [Rclone]. */
data class CloudSettings(
    val on: Boolean = false,
    val kind: CloudKind = CloudKind.ONEDRIVE,
    val folder: String = "IP cameras",
    /** What is not secret of the connection. */
    val values: Map<String, String> = emptyMap(),
    val detections: Boolean = true,
    val sightings: Boolean = false,
    val recordings: Boolean = false,
    /** The copies are deleted after this many days, or never if 0. */
    val keepDays: Int = 0,
    /** The most to use of the internet connection, in megabits per second, or 0. */
    val megabits: Int = 0,
) {
    fun toJson(): JSONObject = JSONObject().put("on", on).put("kind", kind.name).put("folder", folder)
        .put("values", JSONObject(values)).put("detections", detections).put("sightings", sightings)
        .put("recordings", recordings).put("keepDays", keepDays).put("megabits", megabits)

    companion object {
        fun from(json: JSONObject): CloudSettings {
            val kind = CloudKind.of(json.optString("kind", CloudKind.ONEDRIVE.name))
            val values = json.optJSONObject("values") ?: JSONObject()
            return CloudSettings(
                json.optBoolean("on"),
                kind,
                json.optString("folder").trim().replace('\\', '/').trim('/').filterNot { it.isISOControl() },
                // Only what is known not to be secret gets into the settings.
                kind.fields.filter { !it.secret && values.optString(it.key).isNotBlank() }.associate { it.key to values.getString(it.key).trim() },
                json.optBoolean("detections", true),
                json.optBoolean("sightings"),
                json.optBoolean("recordings"),
                json.optInt("keepDays").coerceIn(0, 3650),
                json.optInt("megabits").coerceIn(0, 10_000),
            )
        }
    }
}

/**
 * Copies files to a storage service, one after the other. What is still to be copied is kept in [file], so that a
 * restart or days without internet lose nothing. [send] does the copying.
 */
class Outbox(
    private val file: File,
    private val now: () -> Long = System::currentTimeMillis,
    private val send: (local: File, name: String) -> Unit,
) : AutoCloseable {
    private class Item(val local: File, val name: String, val later: Boolean) {
        var tries = 0
        var firstFailure = 0L

        fun toJson() = JSONObject().put("file", local.path).put("name", name).put("later", later)
    }

    private val items = ArrayDeque<Item>()
    private val lock = Object()
    private var lastSuccess = 0L
    private var failures = 0
    private var finished = 0
    private var closed = false

    @Volatile var problem: String? = null
        private set

    /** Since when nothing could be copied, or 0. */
    @Volatile var failingSince = 0L
        private set

    /** Files that were deleted on the PC before their turn came. */
    @Volatile var missed = 0
        private set

    val waiting: Int get() = synchronized(lock) { items.size }

    init {
        if (file.exists()) {
            for (line in file.readLines()) {
                // The last line may be cut off after a power failure.
                val json = runCatching { JSONObject(line) }.getOrNull() ?: continue
                items += Item(File(json.getString("file")), json.getString("name"), json.getBoolean("later"))
            }
        }
    }

    private val worker = Thread({ work() }, "cloud").apply {
        isDaemon = true
        start()
    }

    /** Files that can wait go [later], after all others. */
    fun add(local: File, name: String, later: Boolean = false) = synchronized(lock) {
        val item = Item(local, name, later)
        items += item
        if (items.size > MOST) {
            items.remove(items.find { it.later } ?: items.first())
            missed++
        }
        file.appendText("${item.toJson()}\n")
        lock.notifyAll()
    }

    fun clear() = synchronized(lock) {
        items.clear()
        save()
        problem = null
        failingSince = 0
        failures = 0
    }

    /** Tries again at once, for example after the settings were changed. */
    fun hurry() = synchronized(lock) {
        failures = 0
        lock.notifyAll()
    }

    private fun save() = file.replaceWith(items.joinToString("") { "${it.toJson()}\n" })

    private fun work() {
        try {
            while (true) {
                val item = synchronized(lock) {
                    while (!closed && items.isEmpty()) lock.wait()
                    if (closed) return
                    items.find { !it.later } ?: items.first()
                }
                handle(item)
                synchronized(lock) {
                    if (failures > 0 && !closed) lock.wait(waitAfter(failures))
                }
            }
        } catch (_: InterruptedException) {
            // The server ends.
        }
    }

    private fun handle(item: Item) {
        val error = when {
            !item.local.isFile -> null.also { missed++ }
            else -> try {
                send(item.local, item.name)
                lastSuccess = now()
                null
            } catch (e: IOException) {
                // It may have been deleted meanwhile.
                if (item.local.isFile) e.message ?: "The copy failed." else null.also { missed++ }
            }
        }
        synchronized(lock) {
            if (closed) return
            // It is no longer there if the user switched the copies off.
            if (!items.remove(item)) return
            if (error == null) {
                failures = 0
                problem = null
                failingSince = 0
                // The list is written anew only now and then. At worst, a few files are copied again.
                if (items.isEmpty() || ++finished % 50 == 0) save()
                return
            }
            if (failures++ == 0) log("cloud: $error")
            problem = error
            if (failingSince == 0L) failingSince = now()
            if (item.tries++ == 0) item.firstFailure = now()
            // If others get through, it is this file's own fault.
            if (item.tries < MOST_TRIES || lastSuccess < item.firstFailure) items += item else missed++
        }
    }

    override fun close() {
        synchronized(lock) {
            closed = true
            lock.notifyAll()
        }
        worker.interrupt()
        runCatching { synchronized(lock) { save() } }
    }

    companion object {
        private const val MOST = 5_000
        private const val MOST_TRIES = 6

        fun waitAfter(failures: Int): Long = (5_000L shl (failures - 1).coerceAtMost(7)).coerceAtMost(10 * 60_000L)

        private val DAY = DateTimeFormatter.ofPattern("yyyy-MM-dd")
        private val TIME = DateTimeFormatter.ofPattern("HH-mm-ss")

        /** Such as `Detections/2026-12-24/18-30-05 Front door, person.jpg`, in the PC's time. */
        fun nameFor(kind: String, time: Long, words: String, type: String, zone: ZoneId = ZoneId.systemDefault()): String {
            val local = LocalDateTime.ofInstant(Instant.ofEpochMilli(time), zone)
            // What no service forbids in a file's name.
            val plain = words.map { if (it.isLetterOrDigit() || it in " ,-") it else ' ' }.joinToString("")
                .replace(Regex(" +"), " ").replace(" ,", ",").trim(' ', ',').take(80)
            return "$kind/${local.format(DAY)}/${local.format(TIME)} $plain.$type"
        }
    }
}
