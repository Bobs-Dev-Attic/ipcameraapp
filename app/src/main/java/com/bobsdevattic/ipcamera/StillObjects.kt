package com.bobsdevattic.ipcamera

import kotlin.math.max
import kotlin.math.min

/**
 * Tells objects that arrive or move from those that just stay where they are, such as parked cars.
 * Give it every frame that was looked at, in order. Not thread safe.
 */
class StillObjects {
    private class Track(val kind: Any, var last: Detected, val alreadyThere: Boolean, now: Long, looked: Long) {
        /** Where it was when it last moved. */
        var place = last
        var placedAt = now
        var seenInPlace = 1
        var moved = false
        var still = false

        /** Seen this many times in all. */
        var seen = 1
        var lastLooked = looked
    }

    private val tracks = mutableListOf<Track>()
    private var lastNow: Long? = null

    /** Milliseconds spent looking. It stands still while no frames come, so nothing is forgotten then. */
    private var looked = 0L

    /** Returns those of [objects] that are new or moving. [now] is in milliseconds. */
    fun active(objects: List<Detected>, now: Long): List<Detected> {
        looked += lastNow?.let { (now - it).coerceIn(0, MAX_STEP_MS) } ?: 0
        lastNow = now
        tracks.removeAll { looked - it.lastLooked > remember(it) }
        val found = mutableListOf<Detected>()
        for (candidate in objects.sortedByDescending { it.score }) {
            // The model may call one vehicle both a car and a truck.
            if (found.none { kind(it) == kind(candidate) && overlap(it, candidate) > SAME_OBJECT }) found.add(candidate)
        }
        return found.filter { isActive(it, now) }
    }

    private fun isActive(seen: Detected, now: Long): Boolean {
        val kind = kind(seen)
        val alike = tracks.filter { it.kind == kind }
        alike.filter { it.still }.maxByOrNull { overlap(it.place, seen) }?.let {
            if (overlap(it.place, seen) >= STILL_THERE) {
                it.lastLooked = looked
                return false
            }
        }
        val track = alike.filter { !it.still }.maxByOrNull { overlap(it.last, seen) }
            ?.takeIf { overlap(it.last, seen) >= SAME_TRACK }
        if (track == null) {
            val new = Track(kind, seen, alreadyThere = looked < SETTLE_MS && kind != ObjectGroup.PEOPLE, now, looked)
            tracks.add(new)
            if (tracks.size > MAX_TRACKS) tracks.remove(tracks.minBy { it.lastLooked })
            return counts(new, alike)
        }
        track.last = seen
        track.seen++
        track.lastLooked = looked
        if (overlap(track.place, seen) >= IN_PLACE) {
            track.seenInPlace++
            if (now - track.placedAt >= stillAfter(kind) && track.seenInPlace >= MIN_SEEN) {
                track.still = true
                return false
            }
        } else {
            track.place = seen
            track.placedAt = now
            track.seenInPlace = 1
            track.moved = true
        }
        return counts(track, alike)
    }

    private fun counts(track: Track, alike: List<Track>): Boolean {
        // What is in the first pictures was there before, unless it turns out to move.
        if (track.alreadyThere && !track.moved) return false
        // A parked car's box may jump for a moment, for example when someone walks in front of it.
        val inPlaceOfAnother = alike.any { it.still && covered(track.last, it.place) > HALF }
        return !inPlaceOfAnother || track.seen >= MIN_SEEN
    }

    private fun kind(seen: Detected): Any = ObjectGroup.entries.find { seen.name in it.names } ?: seen.name

    /** People are worth more than one clip if they stay. */
    private fun stillAfter(kind: Any) = if (kind == ObjectGroup.PEOPLE) PERSON_STILL_MS else STILL_MS

    private fun remember(track: Track) = when {
        !track.still || track.kind == ObjectGroup.PEOPLE -> 60_000L
        // The model may lose a parked car for a long time, for example in the dark.
        else -> 2 * 60 * 60_000L
    }

    private companion object {
        const val STILL_MS = 10_000L
        const val PERSON_STILL_MS = 60_000L
        const val SETTLE_MS = 10_000L
        const val MAX_STEP_MS = 2_000L
        const val MIN_SEEN = 3
        const val MAX_TRACKS = 100

        // How much two boxes must overlap, from 0 to 1.
        const val SAME_OBJECT = 0.6f
        const val SAME_TRACK = 0.2f
        const val IN_PLACE = 0.6f
        const val STILL_THERE = 0.4f
        const val HALF = 0.5f
    }
}

/** The part of [box] that lies within [other], from 0 to 1. */
private fun covered(box: Detected, other: Detected): Float {
    val width = max(0f, min(box.right, other.right) - max(box.left, other.left))
    val height = max(0f, min(box.bottom, other.bottom) - max(box.top, other.top))
    val area = (box.right - box.left) * (box.bottom - box.top)
    return if (area > 0f) width * height / area else 0f
}
