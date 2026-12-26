package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.AlertSettings
import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.RecordSettings
import com.bobsdevattic.ipcamera.Sensitivity
import com.bobsdevattic.ipcamera.ServerClient
import com.bobsdevattic.ipcamera.SoundGroup
import com.bobsdevattic.ipcamera.SoundSettings
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.URI
import java.nio.file.Files
import javax.imageio.ImageIO

/**
 * Plays the phone against a server that is already running on this PC, with a stream that moves. It only runs when
 * IPCAMERA_LIVE has the stream's address as host:port/path.
 */
class LiveCheck {
    private val stream = System.getenv("IPCAMERA_LIVE")

    private fun page(method: String, path: String, body: String? = null): String {
        val connection = URI("http://localhost:${Web.PAGE_PORT}$path").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        connection.setRequestProperty("X-IP-Camera", "1")
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        return connection.inputStream.use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun <T : Any> waitFor(what: String, seconds: Int, look: () -> T?): T {
        val end = System.nanoTime() + seconds * 1_000_000_000L
        while (System.nanoTime() < end) {
            look()?.let { return it.also { println("$what after ${seconds - (end - System.nanoTime()) / 1_000_000_000} s") } }
            Thread.sleep(1_000)
        }
        throw AssertionError("No $what. The server says: ${page("GET", "/state")}")
    }

    private fun pair(): ServerClient {
        page("POST", "/pairing")
        val code = JSONObject(page("GET", "/setup")).getString("code")
        return ServerClient(ServerClient.pair("127.0.0.1", code, "Live check"))
    }

    private fun camera(id: String): Camera {
        val (address, path) = stream.split("/", limit = 2)
        return Camera(
            id = id,
            name = "Live check",
            host = address.substringBefore(':'),
            port = address.substringAfter(':').toInt(),
            username = "",
            customPath = path,
            alerts = AlertSettings(on = true),
            record = RecordSettings(length = 5),
        )
    }

    /** The stream needs a car horn for this. */
    @Test
    fun `hears a sound`() {
        assumeTrue(stream != null)
        val camera = camera("live-sound").copy(detect = false, sounds = SoundSettings(true, mapOf(SoundGroup.HORNS to Sensitivity.MEDIUM)))
        val client = pair()
        // Also shows that the stronger models came with the installer.
        val strong = DetectionSettings(ObjectModel.STRONGEST, SoundModel.STRONG, cameras = mapOf(camera.id to CameraLook(faces = true, plates = true)))
        page("PUT", "/detection", strong.toJson().toString())
        assertEquals("", JSONObject(page("GET", "/setup")).getString("modelProblem"))
        val start = System.currentTimeMillis()
        client.put(camera)
        waitFor("listening", 60) { client.state().cameras.find { it.id == camera.id && it.recording && it.detecting } }
        val event = client.news(start, 60).second.first { it.cameraId == camera.id }
        println("Detected ${event.message}")
        assertEquals("heard alarm", event.message)
        assertTrue(event.alert)
        // A photo of the camera, not the black one for when there is no video.
        val photo = ImageIO.read(client.photo(event.id).inputStream())
        assertTrue(photo.getRGB(photo.width / 2, 5) and 0xFF > 60)
        client.removeCamera(camera.id)
        page("PUT", "/detection", DetectionSettings().toJson().toString())
        client.unpair()
    }

    /** Without a phone. */
    @Test
    fun `the page adds a camera and shows it`() {
        assumeTrue(stream != null)
        val (address, path) = stream.split("/", limit = 2)
        val entered = JSONObject().put("name", "Added here").put("host", address.substringBefore(':'))
            .put("port", address.substringAfter(':').toInt()).put("username", "").put("customPath", path)
        page("POST", "/cameras", entered.toString())
        val id = JSONObject(page("GET", "/setup")).getJSONArray("cameras").getJSONObject(0).getString("id")
        val start = System.currentTimeMillis()
        val picture = waitFor("picture on the page", 60) {
            runCatching { ImageIO.read(URI("http://localhost:${Web.PAGE_PORT}/cameras/$id/picture").toURL()) }.getOrNull()
        }
        assertEquals(480, picture.width)
        waitFor("recording to play", 90) {
            page("GET", "/recordings/$id?from=${start - 60_000}&to=${start + 600_000}").takeIf { it.length > 5 }
        }
        val recorded = JSONArray(page("GET", "/recordings/$id?from=${start - 60_000}&to=${start + 600_000}")).getJSONArray(0)
        // The live view: pictures one after the other.
        URI("http://localhost:${Web.PAGE_PORT}/cameras/$id/live?sharp=1").toURL().openStream().use { video ->
            val begin = video.readNBytes(20_000).toString(Charsets.ISO_8859_1)
            assertTrue(begin.startsWith("--frame") && "image/jpeg" in begin)
        }
        // For browsers without H.265, and for clips that are to play everywhere.
        fun isWhole(path: String): Boolean {
            val file = File.createTempFile("played", ".mp4")
            URI("http://localhost:${Web.PAGE_PORT}$path").toURL().openStream().use { input -> file.outputStream().use(input::copyTo) }
            return Library.isWhole(file).also { file.delete() }
        }
        assertTrue(isWhole("/converted/$id/${recorded.getLong(0)}"))
        for (convert in listOf(false, true)) {
            val part = JSONObject().put("camera", id).put("from", recorded.getLong(0) + 1_000).put("to", recorded.getLong(1)).put("convert", convert)
            assertTrue(isWhole("/exports/${JSONObject(page("POST", "/exports", part.toString())).getString("id")}?name=clip.mp4"))
        }
        page("DELETE", "/cameras/$id")
    }

    @Test
    fun `records, detects and makes clips`() {
        assumeTrue(stream != null)
        val camera = camera("live-check").copy(detect = true, motion = MotionSettings(on = true))
        val client = pair()
        val work = Files.createTempDirectory("live").toFile()
        val shared = File(work, "shared").apply { mkdirs() }
        val cloud = FakeCloud(shared, work)
        val post = FakeMailServer()
        val copies = CloudSettings(on = true, kind = CloudKind.WEBDAV, values = mapOf("url" to cloud.address, "user" to FakeCloud.USER))
        page("PUT", "/cloud", copies.toJson().put("secrets", JSONObject().put("pass", FakeCloud.PASSWORD)).toString())
        val mail = MailSettings(
            on = true, host = "127.0.0.1", port = post.port, security = MailSecurity.NONE, from = "pc@example.com", to = "me@example.com",
            motion = true,
        )
        page("PUT", "/mail", mail.toJson(withPassword = true).toString())
        val start = System.currentTimeMillis()
        client.put(camera)
        waitFor("recording", 40) { client.state().cameras.find { it.id == camera.id && it.recording && it.detecting } }
        val event = client.news(start, 60).second.first()
        println("Detected ${event.message}")
        assertTrue(event.alert)
        val photo = ImageIO.read(client.photo(event.id).inputStream())
        assertTrue(photo.width > 100)
        waitFor("clip", 150) { client.event(event.id).takeIf { it.clip } }
        val clip = client.open("GET", ServerClient.clipPath(event.id)).inputStream.use { it.readBytes() }
        val file = File.createTempFile("clip", ".mp4").apply { writeBytes(clip) }
        assertTrue(Library.isWhole(file))
        // Players ask for parts.
        val part = client.open("GET", ServerClient.clipPath(event.id), range = "bytes=4-7")
        assertEquals(206, part.responseCode)
        assertEquals("ftyp", part.inputStream.use { it.readBytes() }.toString(Charsets.US_ASCII))
        val segment = client.segments(camera.id, start, Long.MAX_VALUE / 2).first()
        // The time in the file's name must be the real one, whatever the PC's time zone.
        assertTrue("${segment.start} is not near $start", segment.start in start - 5_000..start + 120_000)
        assertTrue(segment.end - segment.start in 1_000..90_000)
        waitFor("copies in the cloud", 60) {
            val names = shared.walk().filter { it.isFile }.map { it.extension }.toSet()
            true.takeIf { names == setOf("jpg", "mp4") }
        }
        val letter = waitFor("email", 60) { post.received.firstOrNull() }
        assertTrue("Live check" in letter && "image/jpeg" in letter)
        page("DELETE", "/cloud")
        page("PUT", "/mail", MailSettings().toJson(withPassword = true).toString())
        post.close()
        cloud.close()
        println("Clip of ${clip.size / 1024} KB, first recording ${(segment.end - segment.start) / 1000} s")
        client.removeCamera(camera.id)
        client.unpair()
    }
}
