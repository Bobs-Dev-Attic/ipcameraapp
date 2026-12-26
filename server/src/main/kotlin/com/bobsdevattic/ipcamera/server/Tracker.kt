package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Detected
import com.bobsdevattic.ipcamera.ObjectGroup
import com.bobsdevattic.ipcamera.overlap
import kotlin.math.hypot
import kotlin.math.max

/** One object that is followed from picture to picture. Times are in milliseconds. */
class Track(val kind: Any, var box: Detected, val firstAt: Long) {
    var lastAt = firstAt
        private set

    /** In how many pictures it was seen. */
    var hits = 1
        private set

    /** The event that it caused, if any. */
    var eventId: Long? = null

    /** Where it touched the ground, as fractions of the picture. */
    val path = mutableListOf(foot(box))
    private val votes = HashMap<String, Float>()

    // Movement of the box in a millisecond.
    private var speedX = 0f
    private var speedY = 0f
    private var place = box
    private var placedAt = firstAt

    /** What the model calls it most of the time. */
    val name: String get() = votes.maxBy { it.value }.key
    val parked: Boolean get() = lastAt - placedAt > PARKED_MS

    init {
        votes[box.name] = box.score
    }

    /** Where it should be by now. */
    fun expected(now: Long): Detected {
        val time = (now - lastAt).coerceAtMost(1_500)
        val x = speedX * time
        val y = speedY * time
        return box.copy(left = box.left + x, right = box.right + x, top = box.top + y, bottom = box.bottom + y)
    }

    fun see(seen: Detected, now: Long) {
        val time = (now - lastAt).coerceAtLeast(1)
        // Boxes jump a little, so one step says little about the speed.
        speedX = speedX / 2 + (seen.left + seen.right - box.left - box.right) / 2 / time / 2
        speedY = speedY / 2 + (seen.top + seen.bottom - box.top - box.bottom) / 2 / time / 2
        box = seen
        lastAt = now
        hits++
        votes.merge(seen.name, seen.score, Float::plus)
        if (overlap(place, seen) < IN_PLACE) {
            place = seen
            placedAt = now
        }
        val (x, y) = foot(seen)
        if (hypot(x - path.last().first, y - path.last().second) > STEP) path.add(x to y)
        if (path.size > MOST_POINTS) path.removeAll(path.filterIndexed { index, _ -> index % 2 == 1 && index < path.lastIndex }.toSet())
    }

    /** The path in few characters: `12,80 14,79`, in percent of the picture. */
    fun pathText(): String = path.joinToString(" ") { (x, y) -> "${Math.round(x * 100)},${Math.round(y * 100)}" }

    private fun foot(box: Detected) = (box.left + box.right) / 2 to box.bottom

    private companion object {
        const val PARKED_MS = 5_000L
        const val IN_PLACE = 0.6f
        const val STEP = 0.02f
        const val MOST_POINTS = 60
    }
}

/** Follows all objects of one camera. Give it what was found in every picture, in order. Not thread safe. */
class Tracker {
    /** The objects of one picture with their tracks, and the tracks that are over. */
    class Step(val seen: Map<Detected, Track>, val ended: List<Track>)

    private val tracks = mutableListOf<Track>()

    fun update(objects: List<Detected>, now: Long): Step {
        val ended = tracks.filter { now - it.lastAt > remember(it) }
        tracks.removeAll(ended)
        val found = mutableListOf<Detected>()
        for (candidate in objects.sortedByDescending { it.score }) {
            // The model may call one vehicle both a car and a truck.
            if (found.none { it.name != candidate.name && kind(it) == kind(candidate) && overlap(it, candidate) > SAME_OBJECT }) found.add(candidate)
        }
        val pairs = tracks.flatMap { track -> found.map { Triple(track, it, likeness(track, it, now)) } }
            .filter { it.third != null }
            .sortedByDescending { it.third }
        val seen = LinkedHashMap<Detected, Track>()
        for ((track, box) in pairs) if (box !in seen && track !in seen.values) seen[box] = track
        for (box in found) {
            val track = seen[box]
            if (track != null) track.see(box, now) else seen[box] = Track(kind(box), box, now).also(tracks::add)
        }
        return Step(seen, ended)
    }

    /** Ends all tracks, because the camera stopped. */
    fun end(): List<Track> = tracks.toList().also { tracks.clear() }

    /** How well [seen] continues [track], or null if it cannot be the same object. Overlapping always beats being near. */
    private fun likeness(track: Track, seen: Detected, now: Long): Float? {
        if (track.kind != kind(seen)) return null
        val expected = track.expected(now)
        val shared = max(overlap(expected, seen), overlap(track.box, seen))
        if (shared >= SAME_TRACK) return 1 + shared
        // What passes a parked car must not be taken for it.
        if (track.parked) return null
        val size = size(track.box).coerceAtLeast(0.001f)
        if (size(seen) / size !in 1 / MOST_GROWTH..MOST_GROWTH) return null
        val steps = ((now - track.lastAt) / 500f).coerceIn(0.4f, 2f)
        val reach = max((if (track.kind == ObjectGroup.VEHICLES) VEHICLE_REACH else REACH) * steps, size / 2)
        val distance = hypot((expected.left + expected.right - seen.left - seen.right) / 2, expected.bottom - seen.bottom)
        return if (distance <= reach) -distance else null
    }

    private fun remember(track: Track): Long = when {
        track.hits == 1 -> 3_000
        // The model may lose a parked car for a while.
        track.parked -> 10 * 60_000
        else -> 5_000
    }

    private fun kind(seen: Detected): Any = ObjectGroup.entries.find { seen.name in it.names } ?: seen.name

    private fun size(box: Detected) = max(box.right - box.left, box.bottom - box.top)

    private companion object {
        const val SAME_OBJECT = 0.6f
        const val SAME_TRACK = 0.2f
        const val MOST_GROWTH = 2.5f

        // Fractions of the picture in half a second.
        const val REACH = 0.12f
        const val VEHICLE_REACH = 0.3f
    }
}
