package com.bobsdevattic.ipcamera

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.annotation.RequiresApi
import java.io.IOException
import java.time.ZoneId
import java.time.format.DateTimeFormatter

private const val ALBUM = "IP Camera"
private val FILE_TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH.mm.ss")

/** The name of the Gallery's copy, such as `Porch 2026-12-24 12.00.00 person.mp4`. */
fun galleryName(item: SavedFile, cameraName: String?): String =
    listOfNotNull(cameraName?.ifBlank { null }, item.time.format(FILE_TIME), item.label)
        .joinToString(" ")
        .replace(Regex("""[\\/:*?"<>|\p{Cntrl}]"""), "-") + "." + item.file.extension

/**
 * Copies a clip or photo to the phone's Gallery, where the storage limit does not reach it and it
 * outlives the app. Returns what to tell the user.
 */
fun saveToGallery(context: Context, item: SavedFile, cameraName: String?): String {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return "This needs Android 10 or later. Use Share instead."
    return try {
        if (copy(context, item, galleryName(item, cameraName))) {
            "Saved to the Gallery, in the album $ALBUM"
        } else {
            "Already in the Gallery, in the album $ALBUM"
        }
    } catch (e: Exception) {
        "Could not save: ${e.message ?: e.javaClass.simpleName}"
    }
}

/** Returns false if a copy of that name is already there. */
@RequiresApi(Build.VERSION_CODES.Q)
private fun copy(context: Context, item: SavedFile, name: String): Boolean {
    val resolver = context.contentResolver
    val volume = MediaStore.VOLUME_EXTERNAL_PRIMARY
    val collection = if (item.isClip) {
        MediaStore.Video.Media.getContentUri(volume)
    } else {
        MediaStore.Images.Media.getContentUri(volume)
    }
    val folder = (if (item.isClip) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/$ALBUM/"
    resolver.query(
        collection,
        arrayOf(MediaStore.MediaColumns._ID),
        "${MediaStore.MediaColumns.DISPLAY_NAME} = ? AND ${MediaStore.MediaColumns.RELATIVE_PATH} = ?",
        arrayOf(name, folder),
        null,
    )?.use { if (it.count > 0) return false }

    val values = ContentValues().apply {
        put(MediaStore.MediaColumns.DISPLAY_NAME, name)
        put(MediaStore.MediaColumns.MIME_TYPE, if (item.isClip) "video/mp4" else "image/jpeg")
        put(MediaStore.MediaColumns.RELATIVE_PATH, folder)
        put(MediaStore.MediaColumns.DATE_TAKEN, item.time.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli())
        // Hidden from other apps until it is complete.
        put(MediaStore.MediaColumns.IS_PENDING, 1)
    }
    val uri = resolver.insert(collection, values) ?: throw IOException("the Gallery did not accept the file")
    try {
        val output = resolver.openOutputStream(uri) ?: throw IOException("the Gallery did not accept the file")
        output.use { target -> item.file.inputStream().use { it.copyTo(target) } }
        resolver.update(uri, ContentValues().apply { put(MediaStore.MediaColumns.IS_PENDING, 0) }, null, null)
    } catch (e: Exception) {
        resolver.delete(uri, null, null)
        throw e
    }
    return true
}
