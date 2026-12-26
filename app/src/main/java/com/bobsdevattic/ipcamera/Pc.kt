package com.bobsdevattic.ipcamera

import android.content.Context
import android.net.Uri
import androidx.annotation.OptIn
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.BaseDataSource
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.util.concurrent.Executors
import javax.net.ssl.HttpsURLConnection

/** The server on a Windows PC that records and detects in this phone's place. */
object Pc {
    private const val LINK = "link"
    private const val IDS = "cameras"
    private const val SENT = "sent"
    private const val ALERTS = "alerts"
    private const val SEEN = "seen"
    private lateinit var context: Context
    private val prefs by lazy { context.getSharedPreferences("pc", Context.MODE_PRIVATE) }
    private val worker = Executors.newSingleThreadExecutor()

    var client by mutableStateOf<ServerClient?>(null)
        private set

    /** The cameras that the PC watches. */
    var ids by mutableStateOf(emptySet<String>())
        private set

    /** Whether alerts arrive while the app is closed. */
    var alerts by mutableStateOf(true)
        private set

    /** The number of the last event this phone knows of, or -1 to start from now. */
    var seen: Long
        get() = prefs.getLong(SEEN, -1)
        set(value) = prefs.edit().putLong(SEEN, value).apply()

    fun load(context: Context) {
        this.context = context.applicationContext
        client = prefs.getString(LINK, null)
            ?.let { saved -> runCatching { ServerLink.from(JSONObject(SecretBox.decrypt(saved))) }.getOrNull() }
            ?.let(::ServerClient)
        ids = prefs.getStringSet(IDS, null).orEmpty().toSet()
        alerts = prefs.getBoolean(ALERTS, true)
    }

    fun watches(id: String): Boolean = client != null && id in ids

    fun connect(link: ServerLink) {
        prefs.edit().putString(LINK, SecretBox.encrypt(link.toJson().toString()))
            .remove(IDS).remove(SENT).putLong(SEEN, -1).apply()
        ids = emptySet()
        client = ServerClient(link)
        PcAlertService.sync(context)
    }

    /** Leaves the server, which goes on recording. */
    fun disconnect() {
        val old = client
        client = null
        ids = emptySet()
        prefs.edit().remove(LINK).remove(IDS).remove(SENT).remove(SEEN).apply()
        PcAlertService.sync(context)
        // If the PC is off, it can remove the phone from its own page.
        worker.execute { runCatching { old?.unpair() } }
    }

    fun receiveAlerts(on: Boolean) {
        alerts = on
        prefs.edit().putBoolean(ALERTS, on).apply()
        PcAlertService.sync(context)
    }

    /** Hands [camera] over to the PC, or takes it back. Blocks, and fails if the PC does not answer. */
    fun setWatched(camera: Camera, on: Boolean) {
        val active = client ?: return
        if (on) {
            active.put(camera.forServer())
            remember(camera.id, hash(camera))
            keep(ids + camera.id)
        } else {
            active.removeCamera(camera.id)
            remember(camera.id, null)
            keep(ids - camera.id)
        }
    }

    private fun keep(new: Set<String>) {
        ids = new
        prefs.edit().putStringSet(IDS, new).apply()
    }

    /** Tells the PC about changed settings and deleted cameras. What fails is tried again the next time. */
    fun sync(cameras: List<Camera>) {
        if (client == null) return
        worker.execute {
            for (id in ids) {
                val camera = cameras.find { it.id == id }
                runCatching {
                    if (camera == null) {
                        client?.removeCamera(id)
                        remember(id, null)
                        keep(ids - id)
                    } else if (sent().optString(id) != hash(camera)) {
                        client?.put(camera.forServer())
                        remember(id, hash(camera))
                    }
                }
            }
        }
    }

    private fun hash(camera: Camera) = Pairing.hash(camera.forServer().toJson().toString().toByteArray())

    private fun sent() = JSONObject(prefs.getString(SENT, null) ?: "{}")

    /** Notes what the PC knows of a camera. */
    @Synchronized
    private fun remember(id: String, hash: String?) = prefs.edit().putString(SENT, sent().put(id, hash).toString()).apply()

    /** Loads the clip of [event] into a file, which stays until there are several newer ones. */
    fun download(event: ServerEvent, onProgress: (Float) -> Unit): SavedFile {
        val active = client ?: throw IOException("Not connected to a PC.")
        val folder = File(context.cacheDir, "pc").apply { mkdirs() }
        val file = File(folder, "${event.id}.mp4")
        if (!file.exists()) {
            val part = File(folder, "${event.id}.part")
            val connection = active.open("GET", ServerClient.clipPath(event.id))
            val size = connection.contentLengthLong.coerceAtLeast(1)
            connection.inputStream.use { input ->
                part.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var done = 0L
                    while (true) {
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        done += count
                        onProgress(done.toFloat() / size)
                    }
                    if (done < size) throw IOException("The connection to the PC was lost.")
                }
            }
            if (!part.renameTo(file)) throw IOException("The clip could not be saved.")
        }
        folder.listFiles().orEmpty().filter { it != file }.sortedByDescending { it.lastModified() }.drop(KEPT).forEach { it.delete() }
        return SavedFile(file, event.cameraId, event.localTime, event.label)
    }

    private const val KEPT = 5

    /** Has the PC make a clip of the recording around the clock, and loads it into [target]. */
    fun export(cameraId: String, from: Long, to: Long, convert: Boolean, target: File, onProgress: (Float) -> Unit) {
        val active = client ?: throw IOException("Not connected to a PC.")
        val connection = active.open("GET", ServerClient.exportPath(active.export(cameraId, from, to, convert)))
        connection.inputStream.use { it.saveTo(target, connection.contentLengthLong, onProgress) }
    }
}

/** Finds PCs on this Wi-Fi that run the server. */
@kotlin.OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
suspend fun findServers(): List<String> = coroutineScope {
    val network = localNetwork() ?: throw IOException("Connect to the same Wi-Fi as the PC first.")
    val limit = Semaphore(128)
    val waiting = Dispatchers.IO.limitedParallelism(128)
    subnetHosts(network.address.hostAddress.orEmpty(), network.prefix)
        .map { host -> async(waiting) { limit.withPermit { host.takeIf { isOpen(it, ServerLink.PORT) } } } }
        .mapNotNull { it.await() }
}

/** Reads one file of the PC's recording around the clock. */
@OptIn(UnstableApi::class)
fun pcSource(client: ServerClient, cameraId: String, segment: ServerSegment): MediaSource =
    ProgressiveMediaSource.Factory(PcSource.Factory(client))
        .createMediaSource(MediaItem.fromUri(Uri.parse("pc:${ServerClient.segmentPath(cameraId, segment)}")))

/** Reads a file from the server, with its certificate and token. */
@OptIn(UnstableApi::class)
private class PcSource(private val client: ServerClient) : BaseDataSource(true) {
    class Factory(private val client: ServerClient) : DataSource.Factory {
        override fun createDataSource(): DataSource = PcSource(client)
    }

    private var uri: Uri? = null
    private var connection: HttpsURLConnection? = null
    private var input: InputStream? = null
    private var left = 0L

    override fun open(dataSpec: DataSpec): Long {
        transferInitializing(dataSpec)
        uri = dataSpec.uri
        val end = if (dataSpec.length == C.LENGTH_UNSET.toLong()) "" else "${dataSpec.position + dataSpec.length - 1}"
        val opened = client.open("GET", checkNotNull(dataSpec.uri.path), range = "bytes=${dataSpec.position}-$end")
        connection = opened
        input = opened.inputStream
        left = opened.contentLengthLong
        transferStarted(dataSpec)
        return left
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (length == 0) return 0
        if (left == 0L) return C.RESULT_END_OF_INPUT
        val count = checkNotNull(input).read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (count < 0) throw IOException("The connection to the PC was lost.")
        left -= count
        bytesTransferred(count)
        return count
    }

    override fun getUri(): Uri? = uri

    override fun close() {
        // Without this, the rest of the file would still be read.
        connection?.disconnect()
        if (connection != null) transferEnded()
        connection = null
        input = null
        uri = null
    }
}
