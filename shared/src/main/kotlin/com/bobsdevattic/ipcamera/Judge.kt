package com.bobsdevattic.ipcamera

/** Decides which objects are worth a clip and an alert. Give it every frame that was looked at, in order. */
class Judge(private val camera: Camera) {
    private val wanted = camera.record.groups.flatMap { it.names }.toSet()
    private val stillObjects = StillObjects()
    private val lineWatch = if (camera.wires.isEmpty()) null else LineWatch(camera)

    /** Names what counts in this frame. [now] is in milliseconds. */
    fun counting(found: Found, now: Long): List<String> = objects(found, now).map { it.name }.distinct()

    /** What counts in this frame. Use either this or [counting]. */
    fun objects(found: Found, now: Long): List<Detected> {
        // Also follows what is outside the zone, to know what moves when it comes in.
        val objects = found.counting + found.outside
        val counting = when {
            // What crosses a line moves, so there is no need to look for what stays still.
            lineWatch != null -> lineWatch.crossed(objects, now)
            camera.record.ignoreStill -> stillObjects.active(objects, now).filter(camera::watches)
            else -> found.counting
        }
        return counting.filter { wanted.isEmpty() || it.name in wanted }
    }

    /** What an alert says about [names]. */
    fun describe(names: List<String>): String =
        names.joinToString() + if (lineWatch != null) " crossed a line" else ""
}
