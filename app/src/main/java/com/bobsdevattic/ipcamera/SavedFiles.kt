package com.bobsdevattic.ipcamera

import android.content.Context
import java.io.File
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

/** A clip or photo saved on this phone when something was detected. */
data class SavedFile(val file: File, val cameraId: String, val time: LocalDateTime, val label: String) {
    val isClip: Boolean get() = file.extension == "mp4"

    /** What was seen, such as `person` and `traffic light`. */
    val objects: List<String> get() = label.split(", ").filter { it.isNotBlank() }
}

/** What detections saved, in the app's own storage with one folder for each camera. */
class SavedFiles(private val root: File) {
    constructor(context: Context) : this(File(context.getExternalFilesDir(null) ?: context.filesDir, "saved"))

    /** Newest first. */
    fun list(): List<SavedFile> = root.listFiles().orEmpty()
        .flatMap { folder -> folder.listFiles().orEmpty().mapNotNull { parse(it, folder.name) } }
        .sortedByDescending { it.time }

    /**
     * Saves one file: [write] fills a temporary file that only gets its real name once complete.
     * Then the camera's oldest files go until it is within [limitMb].
     */
    fun start(cameraId: String, label: String, extension: String, time: LocalDateTime = LocalDateTime.now()): Pending {
        val folder = File(root, cameraId)
        folder.mkdirs()
        val name = "${time.format(STAMP)}_${label.replace(Regex("[^A-Za-z0-9+]"), "-")}.$extension"
        return Pending(File(folder, "$name$PART"), File(folder, name))
    }

    class Pending(val part: File, private val target: File) {
        fun keep(limitMb: Int) {
            if (part.renameTo(target)) prune(target, limitMb * 1024L * 1024L)
        }

        fun discard() {
            part.delete()
        }
    }

    companion object {
        private const val PART = ".part"
        private const val STALE_MS = 60 * 60 * 1000L
        private val STAMP = DateTimeFormatter.ofPattern("yyyyMMdd-HHmmss")

        private fun parse(file: File, cameraId: String): SavedFile? {
            if (file.extension != "mp4" && file.extension != "jpg") return null
            val time = runCatching { LocalDateTime.parse(file.name.substringBefore('_'), STAMP) }.getOrNull()
                ?: return null
            val label = file.nameWithoutExtension.substringAfter('_').replace("+", ", ").replace('-', ' ')
            return SavedFile(file, cameraId, time, label)
        }

        /** Deletes from the folder of [newest], oldest first and never [newest] itself. */
        fun prune(newest: File, limit: Long) {
            val files = newest.parentFile?.listFiles().orEmpty()
            // Left behind when the app was stopped in the middle of a clip.
            files.filter { it.name.endsWith(PART) && System.currentTimeMillis() - it.lastModified() > STALE_MS }
                .forEach { it.delete() }
            val saved = files.filter { parse(it, "") != null }.sortedBy { it.name }
            var total = saved.sumOf { it.length() }
            for (file in saved) {
                if (total <= limit) return
                if (file == newest) continue
                val size = file.length()
                if (file.delete()) total -= size
            }
        }
    }
}
