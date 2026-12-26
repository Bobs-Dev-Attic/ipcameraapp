package com.bobsdevattic.ipcamera

import kotlin.math.abs

/** Something that was detected, to jump to. */
data class Moment(val time: Long, val label: String)

/**
 * Files that are played one after the other, and the time of the clock in each of them. Times are in milliseconds
 * since 1970, or since the start of a clip that is played alone.
 */
class Reel(
    pieces: List<ServerSegment>,
    /** The PC only knows the second in which a file starts, but its end exactly. For others it is the start that counts. */
    private val endsExact: Boolean = false,
) {
    var pieces = pieces
        private set
    private val measured = HashMap<Long, ServerSegment>()

    fun piece(index: Int): ServerSegment = pieces[index].let { measured[it.start] ?: it }

    /** Notes how long the video in a file turned out to be. */
    fun measure(index: Int, duration: Long) {
        val piece = pieces.getOrNull(index) ?: return
        if (duration <= 0) return
        if (!endsExact) {
            // The player may find that it is longer once it has read more of it.
            if (piece(index).end != piece.start + duration) measured[piece.start] = ServerSegment(piece.start, piece.start + duration)
        } else if (piece.start !in measured && abs(piece.end - duration - piece.start) < MOST_WRONG_MS) {
            measured[piece.start] = ServerSegment(piece.end - duration, piece.end)
        }
    }

    fun timeOf(index: Int, position: Long): Long = if (index in pieces.indices) piece(index).start + position else 0

    /** The file and the position in it for [time], or for the next time that was recorded. */
    fun find(time: Long): Pair<Int, Long> {
        // There can be more than a thousand, and this is asked often.
        val guess = pieces.binarySearchBy(time) { it.end }.let { if (it < 0) -it - 1 else it }
        val index = (maxOf(0, guess - 1)..minOf(pieces.lastIndex, guess + 1)).firstOrNull { piece(it).end > time }
            ?: return pieces.lastIndex to (piece(pieces.lastIndex).let { it.end - it.start } - FROM_END_MS).coerceAtLeast(0)
        return index to (time - piece(index).start).coerceAtLeast(0)
    }

    val start: Long get() = piece(0).start
    val end: Long get() = piece(pieces.lastIndex).end

    /** Takes over the files that are newer than those known, and returns them. */
    fun add(all: List<ServerSegment>): List<ServerSegment> {
        val new = all.filter { it.start > pieces.last().start }
        pieces = pieces + new
        return new
    }

    private companion object {
        const val MOST_WRONG_MS = 3_000L
        const val FROM_END_MS = 1_000L
    }
}

/** What was detected before or after [now] when the picture starts [lead] before each. */
fun List<Moment>.beside(now: Long, later: Boolean, lead: Long): Moment? =
    if (later) filter { it.time - lead > now + 700 }.minByOrNull { it.time }
    // Pressing it again soon goes one further back.
    else filter { it.time - lead < now - 2_000 }.maxByOrNull { it.time }

/** Where objects were in a recording, as the PC noted it. */
class RecordedMarks(text: String) {
    private class Mark(val time: Long, val box: Detected?)

    private val tracks: List<List<Mark>> = text.lineSequence().mapNotNull(::parse).groupBy({ it.first }, { it.second })
        .values.map { track -> track.sortedBy { it.time } }

    /** Boxes at [time], moved evenly between two that were noted. */
    fun at(time: Long): List<Detected> = tracks.mapNotNull { track ->
        val index = track.indexOfLast { it.time <= time }
        val last = track.getOrNull(index) ?: return@mapNotNull null
        val box = last.box
        if (box == null || time - last.time > LASTS_MS) return@mapNotNull null
        val next = track.getOrNull(index + 1)
        val to = next?.box
        if (next == null || to == null || next.time - last.time > MOVING_MS) return@mapNotNull box
        val share = (time - last.time).toFloat() / (next.time - last.time)
        fun between(a: Float, b: Float) = a + (b - a) * share
        box.copy(
            left = between(box.left, to.left),
            top = between(box.top, to.top),
            right = between(box.right, to.right),
            bottom = between(box.bottom, to.bottom),
        )
    }

    private companion object {
        /** An object that stays is noted again every five seconds. */
        const val LASTS_MS = 6_000L
        const val MOVING_MS = 1_200L

        fun parse(line: String): Pair<String, Mark>? {
            val parts = line.split(',')
            val time = parts[0].toLongOrNull() ?: return null
            if (parts.size < 7) return parts.getOrNull(1)?.let { it to Mark(time, null) }
            val edges = parts.drop(3).map { (it.toFloatOrNull() ?: return null) / 1_000 }
            return parts[1] to Mark(time, Detected(parts[2], 0f, edges[0], edges[1], edges[2], edges[3]))
        }
    }
}
