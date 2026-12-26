package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.ServerSegment
import java.io.File
import java.io.IOException
import java.util.UUID
import java.util.concurrent.Semaphore

/** Files that are only made to be downloaded or played once: parts of recordings, and those that a browser could not play. */
class Exports(private val folder: File, private val ffmpeg: Ffmpeg) {
    /** Converting takes all the processor it can get, which the cameras need too. */
    private val converting = Semaphore(1, true)

    init {
        folder.listFiles()?.forEach { it.delete() }
    }

    /** Joins what lies between the times. Returns the number to get it with. */
    fun make(files: List<Pair<File, ServerSegment>>, from: Long, to: Long, convert: Boolean): String {
        clean()
        val needed = files.sumOf { it.first.length() } * if (convert) 2 else 1
        if (folder.usableSpace < needed + SPARE_BYTES) throw IOException("There is not enough space on the drive with the server's settings.")
        val id = UUID.randomUUID().toString()
        val target = File(folder, "$id.mp4")
        // The name of a recording has its start in whole seconds, so what is wanted may begin a little earlier in it.
        if (!convert) {
            ffmpeg.cut(files, from - 1_000, to, target, LONGEST_MINUTES)
            return id
        }
        val whole = File(folder, "$id-whole.mp4")
        try {
            ffmpeg.cut(files, from - 1_000, to, whole, LONGEST_MINUTES)
            convert(whole, target)
        } finally {
            whole.delete()
        }
        return id
    }

    fun file(id: String): File? = File(folder, "$id.mp4").takeIf { ID.matches(id) && it.isFile }

    /** The same recording in a format that every browser plays. */
    fun playable(source: File, cameraId: String, start: Long): File {
        val target = File(folder, "play-$cameraId-$start.mp4")
        if (!target.isFile) {
            clean()
            convert(source, target)
        }
        target.setLastModified(System.currentTimeMillis())
        return target
    }

    private fun convert(source: File, target: File) {
        converting.acquire()
        try {
            if (!target.isFile) ffmpeg.convert(source, target, LONGEST_MINUTES)
        } finally {
            converting.release()
        }
    }

    private fun clean() {
        folder.mkdirs()
        val old = System.currentTimeMillis() - KEEP_MS
        val files = folder.listFiles().orEmpty().sortedByDescending { it.lastModified() }
        val played = files.filter { it.name.startsWith("play-") && it.extension == "mp4" }.drop(MOST_PLAYED)
        (files.filter { it.lastModified() < old } + played).forEach { it.delete() }
    }

    private companion object {
        const val KEEP_MS = 2 * 60 * 60_000L
        const val MOST_PLAYED = 60
        const val LONGEST_MINUTES = 60L
        const val SPARE_BYTES = 500L * 1024 * 1024
        val ID = Regex("[0-9a-f-]{36}")
    }
}
