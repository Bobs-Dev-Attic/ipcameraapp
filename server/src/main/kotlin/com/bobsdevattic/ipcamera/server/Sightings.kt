package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.ServerSighting
import org.json.JSONObject
import java.io.File
import java.util.TreeMap

/** Pictures of faces and plates, in their own folder. */
class Sightings(private val folder: File) {
    private val list = File(folder, "sightings.jsonl")
    private val sightings = TreeMap<Long, ServerSighting>()
    private val sizes = HashMap<Long, Long>()

    init {
        folder.mkdirs()
        if (list.exists()) {
            for (line in list.readLines()) {
                // The last line may be cut off after a power failure.
                val sighting = runCatching { ServerSighting.from(JSONObject(line)) }.getOrNull() ?: continue
                if (photo(sighting.id).exists()) sightings[sighting.id] = sighting
            }
            sightings.keys.forEach { sizes[it] = photo(it).length() }
            save()
        }
    }

    val usedBytes: Long @Synchronized get() = sizes.values.sum()

    fun photo(id: Long) = File(folder, "$id.jpg")

    @Synchronized
    fun add(photo: ByteArray, make: (id: Long) -> ServerSighting): ServerSighting {
        val sighting = make(maxOf((sightings.lastEntry()?.key ?: 0) + 1, System.currentTimeMillis()))
        photo(sighting.id).writeBytes(photo)
        list.appendText("${sighting.toJson()}\n")
        sightings[sighting.id] = sighting
        sizes[sighting.id] = photo.size.toLong()
        return sighting
    }

    /** Newest first, or only the flagged ones. [text] is part of a plate, however it is written. */
    @Synchronized
    fun find(kind: String?, text: String, most: Int, flagged: Boolean = false): List<ServerSighting> {
        val wanted = text.uppercase().filter { it.isLetterOrDigit() }
        return sightings.descendingMap().values.asSequence()
            .filter { (kind == null || it.kind == kind) && wanted in it.text && (it.flagged || !flagged) }.take(most).toList()
    }

    @Synchronized
    fun find(id: Long): ServerSighting? = sightings[id]

    fun delete(id: Long) = remove { it.id == id }

    /** Flagged ones stay until they are deleted one by one. */
    fun deleteAll(kind: String) = remove { it.kind == kind && !it.flagged }

    fun deleteBefore(time: Long) = remove { it.time < time && !it.flagged }

    @Synchronized
    fun flag(flagged: Boolean, which: (ServerSighting) -> Boolean) {
        val changed = sightings.values.filter { it.flagged != flagged && which(it) }
        if (changed.isEmpty()) return
        changed.forEach { sightings[it.id] = it.copy(flagged = flagged) }
        save()
    }

    /** Makes room. Returns false if there was nothing. */
    @Synchronized
    fun deleteOldest(): Boolean {
        val first = (sightings.values.firstOrNull { !it.flagged } ?: sightings.values.firstOrNull())?.id ?: return false
        delete(first)
        return true
    }

    @Synchronized
    private fun remove(which: (ServerSighting) -> Boolean) {
        val gone = sightings.values.filter(which)
        if (gone.isEmpty()) return
        for (sighting in gone) {
            photo(sighting.id).delete()
            sightings.remove(sighting.id)
            sizes.remove(sighting.id)
        }
        // A deleted plate must not stay in the list.
        save()
    }

    private fun save() = list.replaceWith(sightings.values.joinToString("") { "${it.toJson()}\n" })
}
