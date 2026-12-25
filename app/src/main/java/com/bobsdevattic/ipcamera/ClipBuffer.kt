package com.bobsdevattic.ipcamera

/** One compressed frame as the camera sent it. A clip can only start at a [key] frame. */
class Frame(val data: ByteArray, val timeUs: Long, val key: Boolean)

/** Receives the frames of one clip, timed from the start of the clip. */
interface ClipWriter {
    fun write(frame: Frame, timeUs: Long)
    fun writeSound(frame: Frame, timeUs: Long) = Unit
    fun finish()
}

/**
 * Keeps the last few seconds of video so that a clip can start before the moment something was
 * detected. Not thread safe: use it from one thread.
 */
class ClipBuffer(
    before: Int,
    length: Int,
    wait: Int,
    private val open: (label: String) -> ClipWriter?,
) {
    private val beforeUs = before * SECOND
    private val lengthUs = length * SECOND
    private val waitUs = wait * SECOND
    private val frames = ArrayDeque<Frame>()
    private var bytes = 0L

    /** Sound from the same time as [frames]. */
    private val sound = ArrayDeque<Frame>()
    private var lastSoundUs: Long? = null
    private var writer: ClipWriter? = null
    private var baseUs = 0L
    private var endUs = 0L
    private var lastUs: Long? = null
    private var resumeUs = Long.MIN_VALUE

    val recording: Boolean get() = writer != null

    /** Whether there is video that a clip could start with. */
    val ready: Boolean get() = frames.isNotEmpty()

    /** Whether the camera is sending sound. */
    val hasSound: Boolean
        get() {
            val heard = lastSoundUs ?: return false
            return heard > (lastUs ?: return true) - 5 * SECOND
        }

    /** Sound may arrive earlier or later than the video of the same time. */
    fun addSound(frame: Frame) {
        sound.addLast(frame)
        lastSoundUs = frame.timeUs
        if (sound.size > MAX_SOUND) sound.removeFirst()
        if (writer != null) writeSound(frame)
    }

    private fun writeSound(frame: Frame) {
        if (frame.timeUs in baseUs until endUs) writer?.writeSound(frame, frame.timeUs - baseUs)
    }

    fun add(frame: Frame) {
        val previous = lastUs
        // The stream restarted, so what came before does not join up with this.
        if (previous != null && frame.timeUs - previous !in -SECOND..5 * SECOND) reset()
        lastUs = frame.timeUs
        if (writer != null) {
            if (frame.timeUs >= endUs) finish() else writer?.write(frame, frame.timeUs - baseUs)
        }
        if (frames.isEmpty() && !frame.key) return
        frames.addLast(frame)
        bytes += frame.data.size
        trim(frame.timeUs - beforeUs)
        val first = frames.firstOrNull() ?: return
        while (sound.isNotEmpty() && sound.first().timeUs < first.timeUs) sound.removeFirst()
    }

    /** Starts a clip, unless one is running or the last one ended too recently. */
    fun trigger(label: String) {
        val now = lastUs ?: return
        if (writer != null || frames.isEmpty() || now < resumeUs) return
        val opened = open(label) ?: return
        writer = opened
        baseUs = frames.first().timeUs
        endUs = now + lengthUs
        frames.forEach { opened.write(it, it.timeUs - baseUs) }
        sound.forEach(::writeSound)
    }

    /** Ends the running clip before its time. */
    fun stop() = finish()

    /** Ends the running clip and forgets everything, for example when the stream changes. */
    fun reset() {
        finish()
        frames.clear()
        sound.clear()
        lastSoundUs = null
        bytes = 0
        lastUs = null
        resumeUs = Long.MIN_VALUE
    }

    private fun finish() {
        val open = writer ?: return
        writer = null
        resumeUs = (lastUs ?: 0) + waitUs
        open.finish()
    }

    /** Drops whole groups of frames, because the rest must still start at a key frame. */
    private fun trim(keepFromUs: Long) {
        while (true) {
            val next = (1 until frames.size).firstOrNull { frames[it].key }
            if (next == null) {
                if (bytes > MAX_BYTES) {
                    frames.clear()
                    bytes = 0
                }
                return
            }
            if (frames[next].timeUs > keepFromUs && bytes <= MAX_BYTES) return
            repeat(next) { bytes -= frames.removeFirst().data.size }
        }
    }

    private companion object {
        const val SECOND = 1_000_000L

        /** Pieces of sound, enough for many seconds. */
        const val MAX_SOUND = 3_000

        /** Several cameras may each hold this much. */
        val MAX_BYTES = (Runtime.getRuntime().maxMemory() / 12).coerceAtMost(48L * 1024 * 1024)
    }
}
