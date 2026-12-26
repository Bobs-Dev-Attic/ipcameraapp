package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.AlertSettings
import com.bobsdevattic.ipcamera.Camera
import com.bobsdevattic.ipcamera.CameraBrand
import com.bobsdevattic.ipcamera.CrossingWay
import com.bobsdevattic.ipcamera.NotPaired
import com.bobsdevattic.ipcamera.ObjectGroup
import com.bobsdevattic.ipcamera.Pairing
import com.bobsdevattic.ipcamera.Sensitivity
import com.bobsdevattic.ipcamera.ServerClient
import com.bobsdevattic.ipcamera.ServerEvent
import com.bobsdevattic.ipcamera.ServerSegment
import com.bobsdevattic.ipcamera.ServerSighting
import com.bobsdevattic.ipcamera.SoundGroup
import com.bobsdevattic.ipcamera.StreamType
import com.bobsdevattic.ipcamera.TripWire
import com.bobsdevattic.ipcamera.WrongServer
import com.bobsdevattic.ipcamera.Zone
import com.bobsdevattic.ipcamera.cameraFrom
import com.bobsdevattic.ipcamera.toJson
import com.bobsdevattic.ipcamera.together
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.awt.Color
import java.awt.image.BufferedImage
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URI
import java.time.Instant
import kotlin.concurrent.thread

class ServerTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val closing = mutableListOf<AutoCloseable>()

    /** Pretends to be configured without starting any recording: the address answers nothing. */
    private val camera = Camera(id = "front-1", name = "Front", host = "127.0.0.1", port = 9, password = "p:w/d%")
    private lateinit var config: Config
    private lateinit var engine: Engine

    private fun start(): Web {
        config = Config(folder.root.resolve("config.json"), folder.root.resolve("recordings"))
        val rclone = Rclone(CloudTest.PROGRAMS, folder.root.resolve("cloud.conf"))
        engine = Engine(config, Ffmpeg(File(System.getProperty("ipcamera.ffmpeg"))), senses, rclone, folder.root.resolve("outbox.jsonl"))
            .also { closing.add(it) }
        engine.start()
        return Web(config, engine, rclone, Identity.load(folder.root.resolve("identity.p12")), Updates("0.0.1", null)).also {
            closing.add(0, it)
            it.start()
        }
    }

    @After
    fun close() = closing.forEach { it.close() }

    private fun page(method: String, path: String, host: String? = null, header: Boolean = true, body: String? = null): Pair<Int, String> {
        val connection = URI("http://127.0.0.1:${Web.PAGE_PORT}$path").toURL().openConnection() as HttpURLConnection
        connection.requestMethod = method
        if (host != null) connection.setRequestProperty("Host", host)
        if (header) connection.setRequestProperty("X-IP-Camera", "1")
        if (body != null) {
            connection.doOutput = true
            connection.outputStream.use { it.write(body.toByteArray()) }
        }
        val status = connection.responseCode
        return status to (if (status < 400) connection.inputStream else connection.errorStream).use { it.readBytes().toString(Charsets.UTF_8) }
    }

    private fun code(): String {
        page("POST", "/pairing")
        return JSONObject(page("GET", "/setup").second).getString("code")
    }

    private fun addEvent(time: Long, alert: Boolean = true) = checkNotNull(engine.shelves.active).addEvent(byteArrayOf(1, 2, 3)) {
        ServerEvent(it, camera.id, camera.name, time, "person", "person", alert)
    }

    @Test
    fun `a phone pairs, hands over a camera and gets news`() {
        start()
        val link = ServerClient.pair("127.0.0.1", code().lowercase().replace("-", " "), "Galaxy")
        val client = ServerClient(link)
        client.put(camera)
        assertEquals(listOf("Front"), client.state().cameras.map { it.name })
        assertEquals(camera, Config(folder.root.resolve("config.json"), folder.root).cameras.single())
        assertNull(client.state().problem)

        val (last, none) = client.news(-1, 0)
        assertEquals(emptyList<ServerEvent>(), none)
        thread {
            Thread.sleep(300)
            addEvent(1_000)
        }
        val (next, news) = client.news(last, 20)
        assertEquals("person", news.single().message)
        assertEquals(news.single().id, next)
        assertArrayEquals(byteArrayOf(1, 2, 3), client.photo(next))
        assertEquals(news, client.events(camera.id, 0, 2_000))
        assertEquals(emptyList<ServerEvent>(), client.events("other", 0, 2_000))
        client.deleteEvent(next)
        assertThrows(IOException::class.java) { client.event(next) }
        assertEquals("", client.marks(camera.id, 0, 2_000))
        // Phones may have clips made as well.
        assertEquals(
            "Nothing was recorded then, or it was deleted.",
            assertThrows(IOException::class.java) { client.export(camera.id, 0, 2_000, false) }.message,
        )

        client.removeCamera(camera.id)
        assertEquals(0, client.state().cameras.size)
        client.unpair()
        assertThrows(NotPaired::class.java) { client.state() }
    }

    @Test
    fun `a wrong or used code lets nobody in`() {
        start()
        val code = code()
        assertThrows(IOException::class.java) { ServerClient.pair("127.0.0.1", "AAAA-AAAA-AAAA", "x") }
        ServerClient.pair("127.0.0.1", code, "first")
        assertThrows(IOException::class.java) { ServerClient.pair("127.0.0.1", code, "second") }
        assertEquals(listOf("first"), config.phones.map { it.name })
    }

    @Test
    fun `a phone notices another server at the same address`() {
        start()
        val link = ServerClient.pair("127.0.0.1", code(), "x")
        assertThrows(WrongServer::class.java) { ServerClient(link.copy(fingerprint = "00".repeat(32))).state() }
        assertThrows(NotPaired::class.java) { ServerClient(link.copy(token = "guess")).state() }
    }

    @Test
    fun `someone in between does not get in`() {
        val desk = PairingDesk()
        val code = desk.open()
        // The phone would prove that it saw the other certificate.
        assertNull(desk.check(Pairing.proof(code, Pairing.PHONE, "other", "x"), "ours", "x"))
        assertNotNull(desk.check(Pairing.proof(code, Pairing.PHONE, "ours", "x"), "ours", "x"))
    }

    @Test
    fun `codes run out`() {
        var now = 0L
        val desk = PairingDesk { now }
        val code = desk.open()
        now = 11 * 60_000L
        assertNull(desk.check(Pairing.proof(code, Pairing.PHONE, "f", "x"), "f", "x"))
        val next = desk.open()
        repeat(5) { assertNull(desk.check("wrong", "f", "x")) }
        assertNull(desk.check(Pairing.proof(next, Pairing.PHONE, "f", "x"), "f", "x"))
    }

    @Test
    fun `other websites cannot use the page`() {
        start()
        assertEquals(200, page("GET", "/").first)
        assertEquals(403, page("POST", "/pairing", header = false).first)
        assertEquals(400, page("PUT", "/storage").first)
        // Java's own client does not send another host, so this checks with a plain socket.
        java.net.Socket("127.0.0.1", Web.PAGE_PORT).use {
            it.getOutputStream().write("GET /setup HTTP/1.1\r\nHost: evil.example:8780\r\nConnection: close\r\n\r\n".toByteArray())
            assertTrue("403" in it.getInputStream().bufferedReader().readLine())
        }
    }

    private fun sight(kind: String, text: String, time: Long) =
        checkNotNull(engine.shelves.active).sightings.add(byteArrayOf(7)) { ServerSighting(it, kind, camera.id, camera.name, time, text, 0) }

    @Test
    fun `keeps faces and plates for a while`() {
        val now = System.currentTimeMillis()
        start()
        val client = ServerClient(ServerClient.pair("127.0.0.1", code(), "x"))
        sight(ServerSighting.FACE, "", now)
        sight(ServerSighting.PLATE, "7ABC123", now - 10_000)
        sight(ServerSighting.PLATE, "XYZ99", now)
        assertEquals(listOf("XYZ99", "7ABC123"), client.sightings(ServerSighting.PLATE).map { it.text })
        val found = client.sightings(ServerSighting.PLATE, "abc 12").single()
        assertArrayEquals(byteArrayOf(7), client.sightingPhoto(found.id))
        // They are still there after a restart, without the deleted one.
        client.deleteSighting(found.id)
        val again = Sightings(folder.root.resolve("recordings/sightings"))
        assertEquals(listOf("XYZ99", ""), again.find(null, "", 10).map { it.text })
        assertFalse("7ABC123" in folder.root.resolve("recordings/sightings/sightings.jsonl").readText())
        again.deleteBefore(now + 1)
        assertEquals(0L, again.usedBytes)
    }

    @Test
    fun `detection can be set on the page`() {
        start()
        ServerClient(ServerClient.pair("127.0.0.1", code(), "x")).put(camera)
        val look = CameraLook(follow = false, faces = true, sureness = 0.6f, kinds = setOf("person"), sensitivity = Sensitivity.HIGH)
        val new = DetectionSettings(ObjectModel.STRONG, SoundModel.STRONG, 7, mapOf(camera.id to look))
        assertEquals(200, page("PUT", "/detection", body = new.toJson().toString()).first)
        assertEquals(new, Config(folder.root.resolve("config.json"), folder.root).detection)
        assertNull(engine.modelProblem)
        // The app's own settings stay as they are.
        assertEquals(camera, config.cameras.single())
        val used = look.applyTo(camera)
        assertEquals(0.6f, used.detectThreshold)
        engine.changeDetection(DetectionSettings())
    }

    @Test
    fun `groups from an older version become kinds`() {
        val old = JSONObject().put("groups", org.json.JSONArray(listOf(ObjectGroup.PEOPLE.name, ObjectGroup.BAGS.name)))
        assertEquals(setOf("person", "backpack", "handbag", "suitcase"), CameraLook.from(old).kinds)
        assertNull(CameraLook.from(JSONObject()).kinds)
    }

    @Test
    fun `zones, lines and kinds are set over the live picture`() {
        start()
        config.putCamera(camera)
        engine.changeDetection(DetectionSettings(cameras = mapOf(camera.id to CameraLook(follow = false))))
        val zone = Zone().painted(0.5f, 0.5f, ignore = true)
        val body = JSONObject().put("detect", true).put("zone", zone.text()).put("wires", listOf("0.1,0.2,0.8,0.9,FORWARD", "0.1,0.1,0.11,0.1,BOTH", "9,9,1,1,BOTH", "x"))
            .put("kinds", listOf("dog", "dragon")).put("plates", true).put("alertPlates", true)
        assertEquals(200, page("PUT", "/cameras/${camera.id}/watching", body = body.toString()).first)
        val saved = config.cameras.single()
        assertEquals(camera.copy(detect = true, zone = zone, wires = listOf(TripWire(0.1f, 0.2f, 0.8f, 0.9f, CrossingWay.FORWARD))), saved)
        assertEquals(CameraLook(follow = false, plates = true, alertPlates = true, kinds = setOf("dog")), config.detection.of(camera.id))
        assertEquals(400, page("PUT", "/cameras/${camera.id}/watching", body = JSONObject().put("zone", Zone.NOTHING.text()).toString()).first)
        assertEquals(403, page("PUT", "/cameras/${camera.id}/watching", header = false, body = body.toString()).first)
        assertEquals(404, page("GET", "/cameras/other/now").first)
        assertFalse(JSONObject(page("GET", "/cameras/${camera.id}/now").second).getBoolean("looking"))
        // The camera answers nothing.
        assertEquals(503, page("GET", "/cameras/${camera.id}/live").first)
        for (file in listOf("live.js", "recordings.js")) assertEquals(200, page("GET", "/$file").first)
    }

    @Test
    fun `flagged plates and faces are kept`() {
        start()
        val sightings = checkNotNull(engine.shelves.active).sightings
        fun sight(kind: String, text: String) = sightings.add(byteArrayOf(7)) { ServerSighting(it, kind, camera.id, camera.name, it, text, 0) }.id
        val face = sight(ServerSighting.FACE, "")
        sight(ServerSighting.FACE, "")
        val plate = sight(ServerSighting.PLATE, "7ABC1O3")
        sight(ServerSighting.PLATE, "XYZ99")
        assertEquals(200, page("POST", "/plates", body = JSONObject().put("text", "7abc-103").put("note", "Neighbor").toString()).first)
        assertEquals(400, page("POST", "/plates", body = JSONObject().put("text", "?").toString()).first)
        assertEquals("7ABC103" to "Neighbor", config.detection.flagged("7ABC1O3"))
        assertEquals(200, page("PUT", "/sightings/$face", body = JSONObject().put("flagged", true).toString()).first)
        // Saving the other settings leaves them alone.
        page("PUT", "/detection", body = DetectionSettings(keepDays = 5).toJson().toString())
        assertEquals(1, config.detection.flaggedPlates.size)
        page("DELETE", "/sightings?kind=face")
        page("DELETE", "/sightings?kind=plate")
        sightings.deleteBefore(Long.MAX_VALUE)
        assertEquals(listOf(plate, face), Sightings(folder.root.resolve("recordings/sightings")).find(null, "", 9, flagged = true).map { it.id })
        page("PUT", "/sightings/$plate", body = JSONObject().put("flagged", false).toString())
        assertEquals(emptyMap<String, String>(), config.detection.flaggedPlates)
        assertFalse(checkNotNull(sightings.find(plate)).flagged)
    }

    @Test
    fun `an export needs a part that was recorded`() {
        start()
        fun export(from: Long, to: Long) = page("POST", "/exports", body = JSONObject().put("camera", camera.id).put("from", from).put("to", to).toString()).first
        assertEquals(400, export(2_000, 1_000))
        assertEquals(400, export(0, 24 * 3_600_000))
        assertEquals(404, export(0, 1_000))
        assertEquals(404, page("GET", "/exports/..%2Fconfig").first)
        assertEquals(404, page("GET", "/converted/${camera.id}/5").first)
    }

    private fun entered(port: Int, password: String = "secret", more: JSONObject.() -> Unit = {}) =
        JSONObject().put("host", "http://127.0.0.1/").put("port", port).put("username", "admin").put("password", password).apply(more).toString()

    @Test
    fun `the page adds and changes a camera`() {
        start()
        FakeCamera("secret").use { fake ->
            assertEquals(400, page("POST", "/cameras", body = entered(fake.port, "wrong")).first)
            // Cameras lock the account after a few of these.
            assertEquals(1, fake.wrongLogins.get())
            assertEquals(0, config.cameras.size)

            assertEquals(200, page("POST", "/cameras", body = entered(fake.port)).first)
            val added = config.cameras.single()
            assertEquals("127.0.0.1", added.host)
            assertEquals("Reolink 127.0.0.1", added.name)
            assertEquals(CameraBrand.REOLINK, added.brand)
            assertTrue(added.detect && added.alerts.on)
            assertFalse("secret" in page("GET", "/setup").second)
            assertEquals(409, page("POST", "/cameras", body = entered(fake.port)).first)

            // Without a password, the saved one stays, and the camera is left alone if only the rest changes.
            val change = entered(fake.port, "") { put("name", "Drive").put("detect", false).put("motion", true).put("listen", true).put("sounds", listOf("DOGS")) }
            assertEquals(200, page("PUT", "/cameras/${added.id}/settings", body = change).first)
            val changed = config.cameras.single()
            assertEquals("Drive", changed.name)
            assertEquals("secret", changed.password)
            assertEquals(CameraBrand.REOLINK, changed.brand)
            assertTrue(!changed.detect && changed.motion.on && changed.sounds.on)
            assertEquals(setOf(SoundGroup.DOGS), changed.sounds.wanted.keys)

            // The saved password goes nowhere else.
            FakeCamera("secret").use { other ->
                assertEquals(400, page("PUT", "/cameras/${added.id}/settings", body = entered(other.port, "")).first)
                assertEquals(fake.port, config.cameras.single().port)
            }
            assertEquals(404, page("GET", "/cameras/${added.id}/picture").first)

            // A phone must not make the PC record it twice.
            val client = ServerClient(ServerClient.pair("127.0.0.1", code(), "Galaxy"))
            assertThrows(IOException::class.java) { client.put(camera.copy(port = fake.port)) }
            client.put(camera)
            assertEquals(2, config.cameras.size)
            assertEquals(200, page("DELETE", "/cameras/${added.id}").first)
        }
    }

    @Test
    fun `finds cameras without logging in`() {
        start()
        FakeCamera("secret").use { fake ->
            val found = CameraDesk(config, engine).find(listOf("127.0.0.1", "127.0.0.2"), fake.port)
            assertEquals("""{"known":false,"host":"127.0.0.1","make":"Reolink"}""", JSONObject(found.single().toString()).toString())
            assertEquals(0, fake.wrongLogins.get())
        }
    }

    @Test
    fun `cameras are not added from nonsense`() {
        start()
        for (host in listOf("", "a b", "x/y", "a@b", "-\n")) {
            val body = JSONObject().put("host", host).put("password", "x").toString()
            assertEquals(host, 400, page("POST", "/cameras", body = body).first)
        }
        assertEquals(400, page("POST", "/cameras", body = entered(554) { put("customPath", "live\r\nX: y") }).first)
        assertEquals(400, page("POST", "/cameras", body = entered(0)).first)
        assertEquals(403, page("POST", "/cameras", header = false, body = entered(554)).first)
        assertEquals(403, page("POST", "/updates/install", header = false).first)
        assertEquals(400, page("POST", "/updates/install").first)
    }

    @Test
    fun `phones cannot start updates or search for cameras`() {
        start()
        val client = ServerClient(ServerClient.pair("127.0.0.1", code(), "Galaxy"))
        for (path in listOf("/updates/install", "/cameras/find", "/cameras")) assertThrows(IOException::class.java) { client.open("POST", path) }
    }

    @Test
    fun `the page never shows camera passwords`() {
        start()
        ServerClient(ServerClient.pair("127.0.0.1", code(), "x")).put(camera)
        for (path in listOf("/state", "/setup", "/events")) assertFalse(camera.password in page("GET", path).second)
    }

    @Test
    fun `a saved email password only goes to its own server`() {
        start()
        val mail = MailSettings(host = "127.0.0.1", port = 1, user = "me", password = "hush", from = "a@example.com", to = "a@example.com")
        assertEquals(200, page("PUT", "/mail", body = mail.toJson(true).toString()).first)
        assertFalse("hush" in page("GET", "/setup").second)
        // The page sends no password if none was entered.
        val unchanged = mail.copy(password = "", waitMinutes = 9)
        assertEquals(200, page("PUT", "/mail", body = unchanged.toJson(true).toString()).first)
        assertEquals("hush", Config(folder.root.resolve("config.json"), folder.root).mail.password)
        page("PUT", "/mail", body = unchanged.copy(host = "evil.example").toJson(true).toString())
        assertEquals("", config.mail.password)
    }

    @Test
    fun `storage and cloud can be set on the page`() {
        start()
        val good = StorageSettings(folder.root.resolve("a").path, 20, true, folder.root.resolve("b").path, 5, 14, 60)
        assertEquals(200, page("PUT", "/storage", body = good.toJson().toString()).first)
        assertEquals(good, Config(folder.root.resolve("config.json"), folder.root).storage)
        assertEquals(400, page("PUT", "/storage", body = good.copy(spare = good.folder).toJson().toString()).first)
        assertEquals(400, page("PUT", "/storage", body = good.copy(spare = "b").toJson().toString()).first)
        val cloud = CloudSettings(on = true, kind = CloudKind.S3)
        assertEquals(400, page("PUT", "/cloud", body = cloud.toJson().toString()).first)
        assertFalse(config.cloud.on)
    }

    @Test
    fun `cameras cannot leave their folder`() {
        start()
        val client = ServerClient(ServerClient.pair("127.0.0.1", code(), "x"))
        assertThrows(IOException::class.java) { client.put(camera.copy(id = "../../x")) }
        assertThrows(IOException::class.java) { client.segments("..", 0, 1) }
    }

    companion object {
        val models = ModelFolder(File(System.getProperty("ipcamera.models")))
        private val senses by lazy { Senses(Eyes(models, 2), Ears(models), Closeups(models)) }
    }
}

class LibraryTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val moov = byteArrayOf(0, 0, 0, 8) + "ftyp".toByteArray() + byteArrayOf(0, 0, 0, 8) + "moov".toByteArray()

    private fun segment(library: Library, start: Long, seconds: Int, bytes: Int = 16) {
        val file = File(library.folder("a"), Library.nameFor(Instant.ofEpochMilli(start)))
        file.writeBytes(moov + ByteArray(bytes - 16))
        file.setLastModified(start + seconds * 1_000L)
        library.add("a", file)
    }

    private fun event(library: Library, time: Long) =
        library.addEvent(ByteArray(10)) { ServerEvent(it, "a", "A", time, "car", "car", alert = false) }

    @Test
    fun `finds what covers a time, also after a restart`() {
        val library = Library(folder.root)
        val start = 1_800_000_000_000
        repeat(3) { segment(library, start + it * 60_000L, 60) }
        for (one in listOf(library, Library(folder.root))) {
            assertEquals(3, one.segments("a", 0, Long.MAX_VALUE).size)
            assertEquals(
                listOf(ServerSegment(start + 60_000, start + 120_000), ServerSegment(start + 120_000, start + 180_000)),
                one.segments("a", start + 100_000, start + 130_000),
            )
            assertNotNull(one.file("a", start))
        }
    }

    @Test
    fun `drops a last file that was cut off`() {
        val library = Library(folder.root)
        segment(library, 1_800_000_000_000, 60)
        val broken = File(library.folder("a"), Library.nameFor(Instant.ofEpochMilli(1_800_000_060_000)))
        broken.writeBytes(byteArrayOf(0, 0, 0, 8) + "ftyp".toByteArray() + byteArrayOf(0, 0, 1, 8) + "mdat".toByteArray() + ByteArray(30))
        assertEquals(1, Library(folder.root).segments("a", 0, Long.MAX_VALUE).size)
        assertFalse(broken.exists())
    }

    @Test
    fun `deletes the oldest recordings before detections`() {
        val library = Library(folder.root)
        val start = 1_800_000_000_000
        repeat(5) { segment(library, start + it * 60_000L, 60, bytes = 100) }
        val event = event(library, start)
        library.prune(limit = 250, minFree = 0)
        assertEquals(listOf(start + 180_000, start + 240_000), library.segments("a", 0, Long.MAX_VALUE).map { it.start })
        assertNotNull(library.event(event.id))
        library.prune(limit = 0, minFree = 0)
        assertEquals(0L, library.usedBytes)
        assertNull(library.event(event.id))
    }

    @Test
    fun `deletes what is only kept for clips`() {
        val library = Library(folder.root)
        val start = 1_800_000_000_000
        repeat(3) { segment(library, start + it * 60_000L, 60) }
        library.prune(limit = 1_000, minFree = 0, stale = start + 120_001)
        assertEquals(1, library.segments("a", 0, Long.MAX_VALUE).size)
    }

    @Test
    fun `remembers how an event went on`() {
        val library = Library(folder.root)
        val event = event(library, 1)
        library.changeEvent(event.id) { it.copy(seconds = 12, path = "1,2 3,4") }
        for (one in listOf(library, Library(folder.root))) assertEquals(event.copy(seconds = 12, path = "1,2 3,4"), one.event(event.id))
    }

    @Test
    fun `event numbers go up even if all events were deleted`() {
        val first = event(Library(folder.root), 1)
        val library = Library(folder.root)
        assertEquals(listOf(first), library.events(null, 0, 10))
        library.deleteEvent(first.id)
        assertTrue(event(library, 2).id > first.id)
        assertEquals(1, Library(folder.root).events(null, 0, 10).size)
    }
}

class PiecesTest {
    @Test
    fun `motion does not hold back the person that follows`() {
        val pace = Pace()
        val camera = Camera(id = "a", name = "", host = "", alerts = AlertSettings(on = true, wait = 60))
        assertEquals(true, pace.take(camera, onlyMotion = true, now = 100_000))
        assertNull(pace.take(camera, onlyMotion = true, now = 110_000))
        assertEquals(true, pace.take(camera, onlyMotion = false, now = 111_000))
        assertNull(pace.take(camera, onlyMotion = false, now = 120_000))
        // The clip is over, but it is too early for another alert.
        assertEquals(false, pace.take(camera, onlyMotion = false, now = 162_000))
        assertNull(pace.take(camera, onlyMotion = true, now = 165_000))
        assertEquals(true, pace.take(camera, onlyMotion = false, now = 172_000))
    }

    @Test
    fun `cameras survive being sent`() {
        val camera = Camera(
            name = "Ünï", host = "10.0.0.2", password = "ä;:,\"", detect = true, zone = Zone(setOf(1, 5)),
            wires = listOf(TripWire(0.1f, 0.2f, 0.3f, 0.4f, CrossingWay.BACK)),
        )
        assertEquals(camera, cameraFrom(JSONObject(camera.toJson().toString())))
        assertEquals("cam/realmonitor?channel=1&subtype=1", camera.streamPath(StreamType.SUB))
    }

    @Test
    fun `reads ranges`() {
        assertEquals(0L..99L, Web.parseRange("bytes=0-99", 1000))
        assertEquals(900L..999L, Web.parseRange("bytes=900-", 1000))
        assertEquals(990L..999L, Web.parseRange("bytes=-10", 1000))
        assertEquals(5L..999L, Web.parseRange("bytes=5-5000", 1000))
        assertTrue(checkNotNull(Web.parseRange("bytes=1000-", 1000)).isEmpty())
        assertNull(Web.parseRange(null, 1000))
        assertNull(Web.parseRange("bytes=0-1,5-6", 1000))
    }

    @Test
    fun `puts files together by the hour`() {
        val hour = 3_600_000L
        val list = listOf(
            ServerSegment(hour - 120_000, hour - 60_000), ServerSegment(hour - 60_000, hour),
            ServerSegment(hour, hour + 60_000), ServerSegment(hour + 60_500, hour + 120_000), ServerSegment(hour + 300_000, hour + 360_000),
        )
        assertEquals(listOf(2, 2, 1), together(list, hour).map { it.size })
    }

    @Test
    fun `keeps logins out of the log`() {
        assertEquals("failed (address) x", redact("failed rtsp://admin:secret@10.0.0.1/live x"))
    }

    @Test
    fun `turns pictures`() {
        val image = BufferedImage(4, 2, BufferedImage.TYPE_3BYTE_BGR).apply { setRGB(0, 0, Color.RED.rgb) }
        val camera = Camera(name = "", host = "", flipHorizontal = true, flipVertical = true)
        val turned = Picture(image).drawn(4, 2, camera)
        assertEquals(Color.RED.rgb, turned.getRGB(3, 1))
        assertEquals(Color.RED.rgb, Picture(image).drawn(4, 2).getRGB(0, 0))
    }
}
