package com.bobsdevattic.ipcamera

import java.time.LocalDate
import java.time.LocalDateTime

/** Parts of the day that recordings can be narrowed to, from [first] o'clock up to [end]. */
enum class DayPart(val label: String, val first: Int, val end: Int) {
    NIGHT("Night (0–6)", 0, 6),
    MORNING("Morning (6–12)", 6, 12),
    AFTERNOON("Afternoon (12–18)", 12, 18),
    EVENING("Evening (18–24)", 18, 24),
}

enum class SavedKind(val label: String) {
    CLIP("Video clips"),
    PHOTO("Photos"),
}

/** Which recordings to show, and in what order. An empty set or a missing date lets everything through. */
data class ClipFilter(
    val objects: Set<String> = emptySet(),
    val kinds: Set<SavedKind> = emptySet(),
    val cameras: Set<String> = emptySet(),
    val from: LocalDate? = null,
    val to: LocalDate? = null,
    val times: Set<DayPart> = emptySet(),
    val oldestFirst: Boolean = false,
) {
    /** How many kinds of narrowing are on. The order is not one of them. */
    val count: Int
        get() = listOf(objects, kinds, cameras, times).count { it.isNotEmpty() } +
            (if (from != null || to != null) 1 else 0)

    fun matchesTime(time: LocalDateTime): Boolean = times.isEmpty() || times.any { time.hour >= it.first && time.hour < it.end }

    private fun matches(item: SavedFile): Boolean {
        val day = item.time.toLocalDate()
        return (objects.isEmpty() || item.objects.any { it in objects }) &&
            (kinds.isEmpty() || (if (item.isClip) SavedKind.CLIP else SavedKind.PHOTO) in kinds) &&
            (cameras.isEmpty() || item.cameraId in cameras) &&
            (from == null || day >= from) &&
            (to == null || day <= to) &&
            matchesTime(item.time)
    }

    fun apply(items: List<SavedFile>): List<SavedFile> {
        val shown = items.filter(::matches)
        return if (oldestFirst) shown.sortedBy { it.time } else shown.sortedByDescending { it.time }
    }
}

/** Adds [value] to the set, or takes it out if it is there. */
fun <T> Set<T>.toggled(value: T): Set<T> = if (value in this) this - value else this + value
