package com.bobsdevattic.ipcamera

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.util.UUID

/** A camera of a known [brand], or one reached by a custom RTSP path. */
data class Camera(
    val id: String = UUID.randomUUID().toString(),
    val name: String,
    val host: String,
    val port: Int = DEFAULT_PORT,
    /** Where the camera answers HTTP, which is how recordings are listed and the camera is moved. */
    val webPort: Int = DEFAULT_WEB_PORT,
    val username: String = "admin",
    val password: String = "",
    val channel: Int = 1,
    /** Blank means the brand's own path. */
    val customPath: String = "",
    val brand: CameraBrand = CameraBrand.LOREX,
    /** Whether the camera list plays this camera. */
    val preview: Boolean = true,
    /** The stream the full-screen view opens with. */
    val liveStream: StreamType = StreamType.SUB,
    val soundOn: Boolean = false,
    /** Try UDP before TCP. TCP is steadier; UDP can have less delay. */
    val preferUdp: Boolean = false,
    val bufferMs: Int = DEFAULT_BUFFER_MS,
    /** Mirrors the picture left to right, in the app only. */
    val flipHorizontal: Boolean = false,
    /** Turns the picture top to bottom, in the app only. */
    val flipVertical: Boolean = false,
    /** Whether to look for motors, and show controls for them in full screen. */
    val ptz: Boolean = true,
    /** Whether objects are detected in the preview, and in full screen when it opens. */
    val detect: Boolean = false,
    val detectModel: DetectModel = DetectModel.FAST,
    /** How sure the model must be, from 0 to 1. */
    val detectThreshold: Float = DEFAULT_THRESHOLD,
    val detectMax: Int = 10,
    /** Frames looked at per second. */
    val detectRate: Int = 5,
    /** Empty means everything the model knows. */
    val detectGroups: Set<ObjectGroup> = emptySet(),
    val detectCount: CountPosition = CountPosition.TOP_LEFT,
    /** Where in the picture objects count. */
    val zone: Zone = Zone(),
    /** If there are any, objects count only when they cross one. */
    val wires: List<TripWire> = emptyList(),
    /** Sounds to recognise, apart from the objects in the picture. */
    val sounds: SoundSettings = SoundSettings(),
    val motion: MotionSettings = MotionSettings(),
    val record: RecordSettings = RecordSettings(),
    val alerts: AlertSettings = AlertSettings(),
) {
    /** Only what affects the connection, so that changing anything else does not interrupt the video. */
    val connection: Camera
        get() = Camera(
            id = id,
            name = "",
            host = host,
            port = port,
            username = username,
            password = password,
            channel = channel,
            customPath = customPath,
            brand = brand,
            preferUdp = preferUdp,
            bufferMs = bufferMs,
        )

    /** Whether anything is detected without looking for objects. */
    private val detectsOther: Boolean get() = sounds.active || motion.on

    /** Whether anything is detected at all. */
    val detects: Boolean get() = detect || detectsOther

    /** Whether detections save anything. */
    val records: Boolean get() = detects && record.mode != RecordMode.OFF

    /** Whether detections do anything besides being shown. */
    val reacts: Boolean get() = records || (detects && alerts.on)

    /** Whether detections save clips with sound. */
    val savesSound: Boolean get() = records && record.mode == RecordMode.CLIP && record.sound

    /** Whether the sound has to be fetched even where it is not played. */
    val needsSound: Boolean get() = savesSound || sounds.active

    /** This camera with detection and saving on. Clips, unless photos were chosen before. */
    fun savingDetections(): Camera = copy(
        detect = detect || !detectsOther,
        record = if (record.mode == RecordMode.OFF) record.copy(mode = RecordMode.CLIP) else record,
    )

    /** Turns alerts on or off. On also turns on detection. */
    fun withAlerts(on: Boolean): Camera =
        copy(detect = detect || (on && !detectsOther), alerts = alerts.copy(on = on))

    /** Turns detection with the app closed on or off. On also turns on detection, and saving if there are no alerts. */
    fun withBackground(on: Boolean): Camera = when {
        !on -> this
        alerts.on -> withAlerts(true)
        else -> savingDetections()
    }.let {
        it.copy(record = it.record.copy(background = on))
    }

    /** Handed over to the server on a PC, which detects something in any case. The phone can then rest. */
    fun onPc(): Camera = copy(
        detect = detect || !motion.on,
        alerts = alerts.copy(on = true),
        record = record.copy(background = false),
    )

    /** Without what only matters on the phone's screen, so that changing that does not interrupt the server. */
    fun forServer(): Camera {
        val default = Camera(name = "", host = "")
        return copy(
            preview = default.preview,
            liveStream = default.liveStream,
            soundOn = default.soundOn,
            preferUdp = default.preferUdp,
            bufferMs = default.bufferMs,
            ptz = default.ptz,
            detectModel = default.detectModel,
            detectCount = default.detectCount,
            sounds = default.sounds,
        )
    }

    /** Whether [WatchService] does the recording, instead of the screens that show the camera. */
    val watched: Boolean get() = reacts && record.background

    /** Previews use the light stream, unless what they save should be in HD. */
    val previewStream: StreamType
        get() = if (records && !watched && record.hd) StreamType.MAIN else StreamType.SUB

    /** The host as it is written in a URL. */
    val urlHost: String get() = if (':' in host && !host.startsWith("[")) "[$host]" else host

    /** Recordings can only be found on cameras of a known brand. */
    val hasRecordings: Boolean get() = customPath.isBlank()

    /** Every way to spell the stream's path: this brand's first, then the others' in case it is one of those. */
    val spellings: List<Spelling>
        get() = (listOf(brand) + (CameraBrand.entries - brand)).flatMap { make ->
            List(make.variants) { Spelling(make, it) }
        }

    /** [variant] counts through [spellings]. The returned URL contains the password: never log or display it. */
    fun rtspUrl(stream: StreamType, variant: Int = 0): String = url(streamPath(stream, variant))

    /** The part of [rtspUrl] after the address, which holds no login. */
    fun streamPath(stream: StreamType, variant: Int = 0): String {
        if (customPath.isNotBlank()) return customPath.trim().removePrefix("/")
        val spelling = spellings[variant.mod(spellings.size)]
        return spelling.brand.path(channel, stream, spelling.variant)
    }

    /** Plays a Lorex or Dahua camera's own recording. The URL contains the password, as in [rtspUrl]. */
    fun playbackUrl(start: LocalDateTime, end: LocalDateTime): String = url(
        "cam/playback?channel=$channel&subtype=0" +
            "&starttime=${start.format(PLAYBACK_TIME)}&endtime=${end.format(PLAYBACK_TIME)}",
    )

    private fun url(path: String): String {
        val credentials = if (username.isEmpty()) "" else "${encode(username)}:${encode(password)}@"
        return "rtsp://$credentials$urlHost:$port/$path"
    }

    companion object {
        const val DEFAULT_PORT = 554
        const val DEFAULT_WEB_PORT = 80
        private val PLAYBACK_TIME = DateTimeFormatter.ofPattern("yyyy_MM_dd_HH_mm_ss")
        const val DEFAULT_BUFFER_MS = 500
        const val DEFAULT_THRESHOLD = 0.45f

        /** Percent-encodes everything outside the RFC 3986 unreserved set. */
        private fun encode(value: String): String = buildString {
            for (byte in value.toByteArray(Charsets.UTF_8)) {
                val code = byte.toInt() and 0xFF
                val char = code.toChar()
                if (char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' || char in "-._~") {
                    append(char)
                } else {
                    append('%').append("%02X".format(code))
                }
            }
        }
    }
}

/** Reads the status from an RTSP failure message such as `DESCRIBE 401`. */
fun rtspStatus(message: String): Int? =
    Regex("""\b(?:OPTIONS|DESCRIBE|SETUP|PLAY) (\d{3})\b""").find(message)?.groupValues?.get(1)?.toInt()

/** One way a brand spells its stream paths. */
data class Spelling(val brand: CameraBrand, val variant: Int)

enum class CameraBrand(val label: String) {
    LOREX("Lorex / Dahua"),
    REOLINK("Reolink");

    /** How many spellings of the path this brand's firmware versions are known by. */
    val variants: Int get() = if (this == REOLINK) REOLINK_PREFIXES.size else 1

    fun path(channel: Int, stream: StreamType, variant: Int): String = when (this) {
        LOREX -> "cam/realmonitor?channel=$channel&subtype=${stream.subtype}"
        REOLINK -> {
            val prefix = REOLINK_PREFIXES[variant.mod(REOLINK_PREFIXES.size)]
            val kind = if (stream == StreamType.MAIN) "main" else "sub"
            "${prefix}Preview_${channel.toString().padStart(2, '0')}_$kind"
        }
    }

    companion object {
        private val REOLINK_PREFIXES = listOf("", "h264", "h265")

        /** Guesses the brand from the name a discovered camera gives itself. */
        fun guess(name: String?): CameraBrand =
            if (name != null && listOf("reolink", "rlc-").any { it in name.lowercase() }) REOLINK else LOREX
    }
}

enum class StreamType(val subtype: Int, val label: String) {
    MAIN(0, "Main (HD)"),
    SUB(1, "Sub (SD)"),
}

/** Where the number of detected objects is shown over the picture. */
enum class CountPosition(val label: String) {
    TOP_LEFT("Upper left"),
    TOP_RIGHT("Upper right"),
    BOTTOM_LEFT("Lower left"),
    BOTTOM_RIGHT("Lower right"),
    HIDDEN("Hidden"),
}

enum class RecordMode(val label: String) {
    OFF("Nothing"),
    PHOTO("Photo"),
    CLIP("Video clip"),
}

/** What happens on this phone when something is detected. Times are in seconds. */
data class RecordSettings(
    val mode: RecordMode = RecordMode.OFF,
    /** Empty means anything that is detected. */
    val groups: Set<ObjectGroup> = emptySet(),
    /** Leave out objects that stay where they are, such as parked cars. */
    val ignoreStill: Boolean = true,
    val hd: Boolean = false,
    /** Whether clips have the camera's sound. */
    val sound: Boolean = true,
    /** Keep going while the app is closed. */
    val background: Boolean = false,
    /** Video kept from before the detection. */
    val before: Int = 5,
    /** Video recorded after the detection. */
    val length: Int = 20,
    /** Pause before the next clip or photo. */
    val wait: Int = 30,
    /** The oldest files of the camera are deleted above this. */
    val limitMb: Int = 1024,
)
