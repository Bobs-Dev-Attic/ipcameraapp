package com.bobsdevattic.ipcamera

import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max

/** Which way an object must cross a line. [FORWARD] ends on the line's positive [TripWire.side]. */
enum class CrossingWay(val label: String) {
    BOTH("Both"),
    FORWARD("One way"),
    BACK("Other way"),
}

/**
 * A line across the picture. Its ends are fractions of the width and height of the picture as the camera sends it, so
 * that it still fits after the picture is flipped in the app.
 */
data class TripWire(
    val startX: Float,
    val startY: Float,
    val endX: Float,
    val endY: Float,
    val way: CrossingWay = CrossingWay.BOTH,
) {
    val length: Float get() = hypot(endX - startX, endY - startY)

    /** How far a point is from the endless line through both ends. The sign tells the side. */
    fun side(x: Float, y: Float): Float =
        ((endX - startX) * (y - startY) - (endY - startY) * (x - startX)) / length.coerceAtLeast(0.0001f)

    /** Whether going straight from one point to the other passes between the ends, in a [way] that counts. */
    fun isCrossed(fromX: Float, fromY: Float, toX: Float, toY: Float): Boolean {
        val before = side(fromX, fromY)
        val after = side(toX, toY)
        if ((before < 0) == (after < 0)) return false
        if (way == CrossingWay.FORWARD && after < 0 || way == CrossingWay.BACK && after > 0) return false
        val path = TripWire(fromX, fromY, toX, toY)
        return (path.side(startX, startY) < 0) != (path.side(endX, endY) < 0)
    }

    /** To be read by [parse]. */
    fun text(): String = "$startX,$startY,$endX,$endY,${way.name}"

    companion object {
        /** As many as a camera can have. */
        const val MOST = 4

        /** Anything shorter was a tap. */
        const val SHORTEST = 0.05f

        fun parse(text: String): TripWire? {
            val parts = text.split(',')
            val ends = parts.take(4).mapNotNull { it.toFloatOrNull() }
            val way = CrossingWay.entries.find { it.name == parts.getOrNull(4) }
            return if (ends.size == 4 && way != null) TripWire(ends[0], ends[1], ends[2], ends[3], way) else null
        }
    }
}

/**
 * Follows objects from picture to picture to find those that cross one of [camera]'s lines, by where they touch the
 * ground. Give it every frame that was looked at, in order. Not thread safe.
 */
class LineWatch(private val camera: Camera) {
    private class Track(var box: Detected, var at: Pair<Float, Float>, lines: Int, var seenAt: Long) {
        /** For each line, where it last was clearly on one side. */
        val clear = arrayOfNulls<Pair<Float, Float>>(lines)

        /** Where it has been standing, and since when. */
        var place = box
        var placedAt = seenAt
    }

    private val tracks = mutableListOf<Track>()

    /** Returns those of [objects] that just crossed. [now] is in milliseconds. */
    fun crossed(objects: List<Detected>, now: Long): List<Detected> {
        tracks.removeAll { now - it.seenAt > REMEMBER_MS }
        // The nearest pairs go first, so that two people who pass each other are not mixed up.
        val pairs = tracks.flatMap { track -> objects.map { track to it } }
            .filter { (track, seen) -> mayBe(track, seen, now) }
            .sortedBy { (track, seen) -> distance(track.box, seen) }
        val matches = LinkedHashMap<Detected, Track>()
        for ((track, seen) in pairs) if (seen !in matches && track !in matches.values) matches[seen] = track
        return objects.distinct().filter { seen ->
            val at = camera.unflipped((seen.left + seen.right) / 2, seen.bottom)
            val track = matches[seen] ?: Track(seen, at, camera.wires.size, now).also(tracks::add)
            follow(track, seen, at, now)
        }
    }

    private fun follow(track: Track, seen: Detected, at: Pair<Float, Float>, now: Long): Boolean {
        track.box = seen
        track.at = at
        track.seenAt = now
        if (overlap(track.place, seen) < IN_PLACE) {
            track.place = seen
            track.placedAt = now
        }
        var crossed = false
        camera.wires.forEachIndexed { index, wire ->
            // Boxes are never quite still, so someone who stands on the line is on neither side.
            if (abs(wire.side(at.first, at.second)) < max(MARGIN, size(seen) * MARGIN_OF_SIZE)) return@forEachIndexed
            val before = track.clear[index]
            track.clear[index] = at
            if (before != null && wire.isCrossed(before.first, before.second, at.first, at.second)) {
                // A line in a part of the picture that is ignored does not count.
                crossed = crossed || camera.zone.watches(before.first, before.second) ||
                    camera.zone.watches(at.first, at.second)
            }
        }
        return crossed
    }

    /** Whether [seen] may be the same object a moment later. */
    private fun mayBe(track: Track, seen: Detected, now: Long): Boolean {
        val kind = kind(seen)
        if (kind(track.box) != kind) return false
        val growth = size(seen) / size(track.box).coerceAtLeast(0.001f)
        if (growth !in 1 / MOST_GROWTH..MOST_GROWTH) return false
        // What passes a parked car must not be taken for it.
        val parked = now - track.placedAt > PARKED_MS
        // The reaches are for half a second. What was not recognised for a moment has moved on.
        val steps = ((now - track.seenAt) / 500f).coerceIn(0.4f, 2f)
        val reach = when {
            parked -> size(track.box) / 2
            kind == ObjectGroup.VEHICLES -> max(VEHICLE_REACH * steps, size(track.box))
            else -> max(REACH * steps, size(track.box))
        }
        return distance(track.box, seen) <= reach
    }

    private fun kind(seen: Detected): Any = ObjectGroup.entries.find { seen.name in it.names } ?: seen.name

    private fun size(box: Detected) = max(box.right - box.left, box.bottom - box.top)

    private fun distance(a: Detected, b: Detected) =
        hypot((a.left + a.right - b.left - b.right) / 2, a.bottom - b.bottom)

    private companion object {
        const val REMEMBER_MS = 3_000L
        const val PARKED_MS = 5_000L
        const val IN_PLACE = 0.6f
        const val MOST_GROWTH = 2.5f

        // Fractions of the picture.
        const val REACH = 0.15f
        const val VEHICLE_REACH = 0.3f
        const val MARGIN = 0.01f
        const val MARGIN_OF_SIZE = 0.06f
    }
}
