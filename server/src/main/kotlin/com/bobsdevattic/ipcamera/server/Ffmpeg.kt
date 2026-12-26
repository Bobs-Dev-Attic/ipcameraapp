package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.RtspAnswer
import com.bobsdevattic.ipcamera.RtspClient
import com.bobsdevattic.ipcamera.ServerSegment
import com.bobsdevattic.ipcamera.StreamType
import java.io.File
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** Runs the ffmpeg programs that come with the server. Their arguments hold camera passwords: never log or display them. */
class Ffmpeg(private val folder: File) {
    private val windows = System.getProperty("os.name").startsWith("Windows")

    private fun program(name: String) = File(folder, if (windows) "$name.exe" else name).path

    /** Ends what an earlier server left running when it was stopped the hard way. */
    fun endLeftovers() {
        val ours = setOf(program("ffmpeg"), program("ffprobe")).map { File(it).canonicalPath }
        ProcessHandle.allProcesses().filter { it.info().command().orElse("") in ours }.forEach { it.destroyForcibly() }
    }

    private fun start(name: String, arguments: List<String>, errors: (String) -> Unit): Process {
        val builder = ProcessBuilder(listOf(program(name)) + arguments)
        // File names get their time from this, see Library.
        builder.environment()["TZ"] = "UTC0"
        if (!windows) builder.environment()["LD_LIBRARY_PATH"] = folder.path
        val process = builder.start()
        thread(name = "$name errors", isDaemon = true) {
            runCatching { process.errorStream.bufferedReader().forEachLine(errors) }
        }
        return process
    }

    /**
     * Records [url] into files of about a minute in [folder]. It calls [onFrames] with the number of pictures so far every
     * second, and [onFile] with each file when it is finished.
     */
    fun record(
        url: String,
        codec: String?,
        sound: Boolean,
        folder: File,
        onError: (String) -> Unit,
        onFrames: (Long) -> Unit,
        onFile: (File) -> Unit,
    ): Process {
        val arguments = listOf("-hide_banner", "-loglevel", "error", "-progress", "pipe:1", "-stats_period", "1") + INPUT + listOf("-i", url, "-map", "0:v:0", "-c:v", "copy") +
            // The name that players other than ffmpeg expect.
            (if (codec == "H265") listOf("-tag:v", "hvc1") else emptyList()) +
            // Cameras send kinds of sound that do not fit into an MP4 file.
            (if (sound) listOf("-map", "0:a:0?", "-c:a", "aac", "-b:a", "64k") else emptyList()) +
            listOf(
                "-f", "segment", "-segment_time", "$SEGMENT_SECONDS", "-segment_atclocktime", "1", "-segment_format", "mp4",
                "-reset_timestamps", "1", "-segment_list", "pipe:1", "-segment_list_type", "csv", "-strftime", "1",
                "${folder.path.replace('\\', '/').replace("%", "%%")}/%Y%m%d-%H%M%S.mp4",
            )
        val process = start("ffmpeg", arguments, onError)
        thread(name = "ffmpeg files", isDaemon = true) {
            runCatching {
                process.inputStream.bufferedReader().forEachLine { line ->
                    if (line.startsWith("frame=")) line.substringAfter('=').trim().toLongOrNull()?.let(onFrames)
                    Regex("""\d{8}-\d{6}\.mp4""").find(line)?.let { onFile(File(folder, it.value)) }
                }
            }
        }
        return process
    }

    /** The width and height of the video, or null. */
    fun size(url: String): Pair<Int, Int>? {
        val process = start(
            "ffprobe",
            listOf("-v", "error") + INPUT +
                listOf("-select_streams", "v:0", "-show_entries", "stream=width,height", "-of", "csv=p=0", url),
        ) {}
        thread(name = "ffprobe limit", isDaemon = true) {
            if (!process.waitFor(30, TimeUnit.SECONDS)) process.destroyForcibly()
        }
        val answer = process.inputStream.bufferedReader().readText()
        val numbers = Regex("""(\d+),(\d+)""").find(answer)?.groupValues ?: return null
        return (numbers[1].toInt() to numbers[2].toInt()).takeIf { it.first > 0 && it.second > 0 }
    }

    /**
     * Decodes [url] to pictures of [width] by [height] with three bytes per pixel: blue, green, red. For each, [onTime]
     * tells when it came from the camera, in milliseconds since 1970: decoding holds pictures back for up to a second.
     */
    fun pictures(url: String, width: Int, height: Int, rate: Int, onTime: (Long) -> Unit, onError: (String) -> Unit): Process = start(
        "ffmpeg",
        listOf("-hide_banner", "-loglevel", "error", "-use_wallclock_as_timestamps", "1", "-copyts") + INPUT + listOf(
            "-i", url, "-an", "-vf", "fps=$rate,scale=$width:$height", "-pix_fmt", "bgr24",
            "-stats_enc_pre:v", "pipe:2", "-stats_enc_pre_fmt:v", "$TIME_MARK{pts}*{tb}", "-f", "rawvideo", "pipe:1",
        ),
    ) { line ->
        if (line.startsWith(TIME_MARK)) onTime(pictureTime(line) ?: 0) else onError(line)
    }

    /**
     * Decodes the sound of [url] to samples of 16 bits, [Ears.RATE] per second. With [alone] it asks the camera to leave
     * out the video, which not every camera can do.
     */
    fun sound(url: String, alone: Boolean, onError: (String) -> Unit): Process = start(
        "ffmpeg",
        listOf("-hide_banner", "-loglevel", "error") + INPUT +
            (if (alone) listOf("-allowed_media_types", "audio") else emptyList()) +
            listOf("-i", url, "-vn", "-map", "0:a:0", "-ac", "1", "-ar", "${Ears.RATE}", "-f", "s16le", "pipe:1"),
        onError,
    )

    /** Cuts what lies between [from] and [to] out of recordings, without converting it. */
    fun cut(files: List<Pair<File, ServerSegment>>, from: Long, to: Long, target: File, minutes: Long = 2) {
        val list = File(target.path + ".txt")
        val part = File(target.path + ".part")
        try {
            list.writeText(files.joinToString("") { "file '${it.first.path.replace('\\', '/').replace("'", "'\\''")}'\n" })
            val start = (from - files.first().second.start).coerceAtLeast(0)
            val length = minOf(to, files.last().second.end) - maxOf(from, files.first().second.start)
            val process = start(
                "ffmpeg",
                listOf(
                    "-hide_banner", "-loglevel", "error", "-y", "-ss", seconds(start), "-f", "concat", "-safe", "0",
                    "-i", list.path, "-t", seconds(length), "-c", "copy", "-movflags", "+faststart", "-f", "mp4", part.path,
                ),
            ) {}
            if (!process.waitFor(minutes, TimeUnit.MINUTES)) process.destroyForcibly().waitFor()
            if (process.exitValue() != 0 || part.length() == 0L) throw IOException("the clip could not be cut")
            if (!part.renameTo(target)) throw IOException("the clip could not be saved")
        } finally {
            list.delete()
            part.delete()
        }
    }

    /** Writes [source] in H.264, not larger than Full HD, which every browser and phone plays. */
    fun convert(source: File, target: File, minutes: Long) {
        val part = File(target.path + ".part")
        try {
            val process = start(
                "ffmpeg",
                listOf(
                    "-hide_banner", "-loglevel", "error", "-y", "-i", source.path, "-map", "0:v:0", "-map", "0:a:0?",
                    "-vf", "scale='min(1920,iw)':-2", "-c:v", "libopenh264", "-b:v", "6M", "-pix_fmt", "yuv420p", "-c:a", "copy",
                    "-movflags", "+faststart", "-f", "mp4", part.path,
                ),
            ) {}
            if (!process.waitFor(minutes, TimeUnit.MINUTES)) process.destroyForcibly().waitFor()
            if (process.exitValue() != 0 || part.length() == 0L) throw IOException("The recording could not be converted.")
            if (!part.renameTo(target)) throw IOException("The converted recording could not be saved.")
        } finally {
            part.delete()
        }
    }

    /**
     * Turns [url] into pictures that a browser shows as they come, in the way [camera] is flipped. With [sharp] they have
     * all the detail there is.
     */
    fun live(url: String, camera: Camera, sharp: Boolean): Process {
        val filters = listOfNotNull(
            "fps=${if (sharp) 8 else 10}",
            "scale='min(${if (sharp) 3840 else 1280},iw)':-2",
            "hflip".takeIf { camera.flipHorizontal },
            "vflip".takeIf { camera.flipVertical },
        )
        return start(
            "ffmpeg",
            listOf("-hide_banner", "-loglevel", "error", "-fflags", "nobuffer", "-analyzeduration", "1000000") + INPUT + listOf(
                "-i", url, "-an", "-vf", filters.joinToString(","), "-c:v", "mjpeg", "-q:v", if (sharp) "4" else "5",
                "-flush_packets", "1", "-f", "mpjpeg", "-boundary_tag", LIVE_BOUNDARY, "pipe:1",
            ),
        ) {}
    }

    private fun seconds(millis: Long) = "%d.%03d".format(java.util.Locale.ROOT, millis / 1000, millis % 1000)

    companion object {
        const val SEGMENT_SECONDS = 60
        const val LIVE_BOUNDARY = "frame"
        private const val TIME_MARK = "picture-time "

        /** Reads `picture-time 7193221372*1/4`. The time in seconds would come rounded to ten thousands. */
        fun pictureTime(line: String): Long? {
            val (count, unit, units) = Regex("""(\d+)\*(\d+)/(\d+)""").find(line)?.destructured ?: return null
            return count.toLong() * unit.toLong() * 1_000 / units.toLong()
        }

        /** TCP, because lost packets would ruin the recording. The time limit is in millionths of a second. */
        private val INPUT = listOf("-rtsp_transport", "tcp", "-timeout", "15000000")

        /** Lets a recording finish its file, and ends it if it does not. */
        fun stop(process: Process) {
            runCatching {
                process.outputStream.write('q'.code)
                process.outputStream.flush()
            }
            if (!process.waitFor(5, TimeUnit.SECONDS)) process.destroyForcibly().waitFor(5, TimeUnit.SECONDS)
        }
    }
}

/** Asks the camera about a stream before ffmpeg does, whose errors do not tell a wrong login from a wrong path. */
fun Camera.ask(stream: StreamType, variant: Int): RtspAnswer =
    RtspClient(host, port, username, password).describe(streamPath(stream, variant))
