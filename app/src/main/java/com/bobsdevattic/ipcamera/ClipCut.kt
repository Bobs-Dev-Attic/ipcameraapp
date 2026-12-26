package com.bobsdevattic.ipcamera

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMuxer
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URI
import java.nio.ByteBuffer
import java.util.UUID

private const val LARGEST_SAMPLE = 8 * 1024 * 1024
private const val SPARE_BYTES = 200L * 1024 * 1024

/**
 * Copies a part of [source] to [target] without loss. It starts with the key frame before [fromMs], because the
 * pictures after that need it.
 */
fun cutVideo(source: File, target: File, fromMs: Long, toMs: Long) {
    val extractor = MediaExtractor()
    var muxer: MediaMuxer? = null
    var done = false
    try {
        extractor.setDataSource(source.path)
        val formats = (0 until extractor.trackCount).map(extractor::getTrackFormat)
        fun track(kind: String) = formats.indexOfFirst { it.getString(MediaFormat.KEY_MIME).orEmpty().startsWith(kind) }
        val video = track("video/").takeIf { it >= 0 } ?: throw IOException("there is no video in it")
        extractor.selectTrack(video)
        extractor.seekTo(fromMs * 1_000, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        val startUs = extractor.sampleTime
        if (startUs < 0) throw IOException("there is no video at this time")
        val output = MediaMuxer(target.path, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4)
        muxer = output
        val tracks = hashMapOf(video to output.addTrack(formats[video]))
        val sound = track("audio/")
        if (sound >= 0) {
            // Not every kind of sound fits in this kind of file.
            runCatching { tracks[sound] = output.addTrack(formats[sound]) }
            if (sound in tracks) extractor.selectTrack(sound)
        }
        output.start()
        val buffer = ByteBuffer.allocate(LARGEST_SAMPLE)
        val info = MediaCodec.BufferInfo()
        extractor.seekTo(startUs, MediaExtractor.SEEK_TO_PREVIOUS_SYNC)
        while (true) {
            val time = extractor.sampleTime
            val size = extractor.readSampleData(buffer, 0)
            if (size < 0 || time < 0 || time > toMs * 1_000) break
            val key = extractor.sampleFlags and MediaExtractor.SAMPLE_FLAG_SYNC != 0
            info.set(0, size, time - startUs, if (key) MediaCodec.BUFFER_FLAG_KEY_FRAME else 0)
            if (time >= startUs) output.writeSampleData(checkNotNull(tracks[extractor.sampleTrackIndex]), buffer, info)
            if (!extractor.advance()) break
        }
        output.stop()
        done = true
    } finally {
        extractor.release()
        runCatching { muxer?.release() }
        if (!done) target.delete()
    }
}

/** An empty place for a file that is only needed until it is in the Gallery. */
fun passingFile(context: Context): File {
    val folder = File(context.cacheDir, "cut").apply { mkdirs() }
    val old = System.currentTimeMillis() - 60 * 60_000
    folder.listFiles().orEmpty().filter { it.lastModified() < old }.forEach { it.delete() }
    return File(folder, "${UUID.randomUUID()}.mp4")
}

/** Reads all [size] bytes, or as many as come if that is negative. */
fun InputStream.saveTo(file: File, size: Long, onProgress: (Float) -> Unit) {
    val folder = checkNotNull(file.parentFile)
    if (folder.usableSpace < size + SPARE_BYTES) throw IOException("this phone is almost out of storage")
    file.outputStream().use { output ->
        val buffer = ByteArray(64 * 1024)
        var done = 0L
        while (true) {
            val count = read(buffer)
            if (count < 0) break
            output.write(buffer, 0, count)
            done += count
            if (size > 0) onProgress(done.toFloat() / size)
            else if (done % (64 * 1024 * 1024) < count && folder.usableSpace < SPARE_BYTES) throw IOException("this phone is almost out of storage")
        }
        if (done < size) throw IOException("the connection was lost")
    }
}

/** Loads a recording from a camera's card. The addresses hold the login, so no message may show them. */
fun loadRecording(urls: List<String>, target: File, onProgress: (Float) -> Unit) {
    // The first is meant for playing, the last for loading.
    for (url in urls.asReversed()) {
        val connection = URI(url).toURL().openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = 10_000
            connection.readTimeout = 30_000
            if (connection.responseCode != 200 || connection.contentType.orEmpty().contains("json")) continue
            connection.inputStream.use { it.saveTo(target, connection.contentLengthLong, onProgress) }
            return
        } finally {
            connection.disconnect()
        }
    }
    throw IOException("the camera did not hand it out")
}
