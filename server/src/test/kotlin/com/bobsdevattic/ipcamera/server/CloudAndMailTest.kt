package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.ServerEvent
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.ServerSocket
import java.time.ZoneId
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/** A mail server that takes everything and keeps it. */
class FakeMailServer(private val refuse: Boolean = false) : AutoCloseable {
    private val socket = ServerSocket(0)
    val port: Int = socket.localPort
    val received = CopyOnWriteArrayList<String>()
    val commands = CopyOnWriteArrayList<String>()

    init {
        thread(isDaemon = true) {
            runCatching {
                while (true) {
                    socket.accept().use { client ->
                        val input = client.getInputStream().bufferedReader(Charsets.UTF_8)
                        val output = client.getOutputStream()
                        fun say(text: String) = output.write("$text\r\n".toByteArray()).also { output.flush() }
                        say("220 test")
                        while (true) {
                            val line = input.readLine() ?: break
                            commands += line
                            when (line.substringBefore(' ').uppercase()) {
                                "DATA" -> {
                                    say("354 go on")
                                    received += generateSequence { input.readLine() }.takeWhile { it != "." }.joinToString("\n")
                                    say("250 ok")
                                }
                                "RCPT" -> say(if (refuse) "550 nobody here" else "250 ok")
                                "QUIT" -> {
                                    say("221 bye")
                                    break
                                }
                                else -> say("250 ok")
                            }
                        }
                    }
                }
            }
        }
    }

    override fun close() = socket.close()
}

/** A WebDAV server with a login, which rclone itself can play. */
class FakeCloud(shared: File, private val folder: File) : AutoCloseable {
    private val port = ServerSocket(0).use { it.localPort }
    val address = "http://127.0.0.1:$port"
    private val process: Process

    init {
        val program = File(CloudTest.PROGRAMS, if (System.getProperty("os.name").startsWith("Windows")) "rclone.exe" else "rclone").path
        val builder = ProcessBuilder(
            program, "serve", "webdav", shared.path, "--addr", "127.0.0.1:$port", "--user", USER, "--pass", PASSWORD,
            // It shall notice files that others put there.
            "--dir-cache-time", "0s", "--config", File(folder, "none.conf").path,
        )
        process = builder.redirectErrorStream(true).redirectOutput(File(folder, "webdav.log")).start()
        val end = System.nanoTime() + 30_000_000_000
        while (runCatching { java.net.Socket("127.0.0.1", port).close() }.isFailure) {
            check(System.nanoTime() < end) { "The pretended cloud does not start." }
            Thread.sleep(50)
        }
    }

    override fun close() {
        process.destroyForcibly().waitFor()
    }

    companion object {
        const val USER = "me"
        const val PASSWORD = "s3cret pass"
    }
}

class CloudTest {
    @get:Rule
    val folder = TemporaryFolder()
    private val closing = mutableListOf<AutoCloseable>()

    @After
    fun close() = closing.forEach { it.close() }

    private fun waitFor(what: String, look: () -> Boolean) {
        repeat(300) {
            if (look()) return
            Thread.sleep(50)
        }
        throw AssertionError("not $what")
    }

    private fun webdav(shared: File) = FakeCloud(shared, folder.root).also { closing += it }.address

    @Test
    fun `copies to a server, deletes old copies and hides the password`() {
        val shared = folder.newFolder("shared")
        val values = mapOf("url" to webdav(shared), "user" to FakeCloud.USER)
        val settings = folder.root.resolve("cloud.conf")
        val rclone = Rclone(PROGRAMS, settings)
        val refused = assertThrows(IOException::class.java) {
            rclone.connect(CloudKind.WEBDAV, values, mapOf("pass" to "wrong"), "IP cameras", same = false)
        }
        assertFalse(refused.message.orEmpty(), "http" in refused.message.orEmpty())
        assertFalse(rclone.connected)
        rclone.connect(CloudKind.WEBDAV, values, mapOf("pass" to FakeCloud.PASSWORD), "IP cameras", same = false)
        assertTrue(rclone.connected)
        assertFalse(FakeCloud.PASSWORD in settings.readText())
        // The known password still does for another folder.
        rclone.connect(CloudKind.WEBDAV, values, emptyMap(), "Other", same = true)

        val photo = folder.newFile("1.jpg").apply { writeText("photo") }
        rclone.copy(photo, "IP cameras", "Detections/2026-12-24/18-30-05 Front, person.jpg", megabits = 8)
        val copy = shared.resolve("IP cameras/Detections/2026-12-24/18-30-05 Front, person.jpg")
        assertEquals("photo", copy.readText())
        // Only what is old and made by this server goes.
        val old = shared.resolve("IP cameras/Detections/2026-01-01/old.jpg").apply { parentFile.mkdirs() }
        val mine = shared.resolve("IP cameras/Detections/2026-01-01/letter.txt")
        listOf(old, mine).forEach {
            it.writeText("x")
            it.setLastModified(System.currentTimeMillis() - 40 * Shelves.DAY_MS)
        }
        rclone.deleteOld("IP cameras", "Detections", 30)
        assertEquals(listOf(true, false, true), listOf(copy, old, mine).map { it.exists() })
    }

    @Test
    fun `nothing else gets into rclone's settings`() {
        val rclone = Rclone(PROGRAMS, folder.root.resolve("cloud.conf"))
        assertThrows(IOException::class.java) {
            rclone.connect(CloudKind.SMB, mapOf("host" to "nas\ntype = local", "user" to "me"), emptyMap(), "x", same = false)
        }
        assertThrows(IOException::class.java) { rclone.connect(CloudKind.ONEDRIVE, emptyMap(), emptyMap(), "x", same = false) }
        assertFalse(rclone.connected)
        val from = CloudSettings.from(JSONObject("""{"kind":"S3","values":{"region":"eu","secret_access_key":"hush"}}"""))
        assertFalse("hush" in from.toJson().toString())
    }

    @Test
    fun `begins a sign-in on this PC`() {
        val rclone = Rclone(PROGRAMS, folder.root.resolve("cloud.conf"))
        closing += AutoCloseable { rclone.cancelSignIn() }
        val address = rclone.signIn(CloudKind.DROPBOX, emptyMap(), emptyMap())
        assertTrue(address, address.startsWith("http://127.0.0.1:"))
        assertEquals("waiting", rclone.signInState)
        rclone.cancelSignIn()
        assertEquals("", rclone.signInState)
    }

    @Test
    fun `the outbox sends photos first and survives a restart`() {
        val list = folder.root.resolve("outbox.jsonl")
        val file = folder.newFile("a.jpg")
        val offline = Outbox(list) { _, _ -> throw IOException("no internet") }
        offline.add(file, "recording", later = true)
        offline.add(file, "photo")
        offline.add(File(folder.root, "deleted.jpg"), "deleted")
        waitFor("failing") { offline.problem == "no internet" }
        offline.close()
        val sent = CopyOnWriteArrayList<String>()
        val online = Outbox(list) { _, name -> sent += name }
        closing += online
        waitFor("sent") { online.waiting == 0 }
        assertEquals(setOf("recording", "photo"), sent.toSet())
        assertEquals("recording", sent.last())
        assertNull(online.problem)
        assertEquals(1, online.missed)
    }

    @Test
    fun `names suit every service`() {
        assertEquals(
            "Detections/2026-12-24/18-30-05 Front door, person car.jpg",
            Outbox.nameFor("Detections", 1_798_137_005_000, "Front/door:, person\\car. ", "jpg", ZoneId.of("UTC")),
        )
        assertEquals("rclone could not", Rclone.explain("2026/12/26 13:12:38 ERROR : rclone could not"))
        assertEquals(listOf(5_000L, 10_000L, 600_000L), listOf(1, 2, 20).map(Outbox::waitAfter))
    }

    companion object {
        val PROGRAMS = File(System.getProperty("ipcamera.rclone"))
    }
}

class MailTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val mail = MailSettings(
        on = true, host = "127.0.0.1", port = 1, security = MailSecurity.NONE, from = "pc@example.com",
        to = "a@example.com, b@example.com", waitMinutes = 5,
    )

    private fun event(id: Long, camera: String = "Yard", message: String = "person") =
        ServerEvent(id, camera.lowercase(), camera, id, "person", message, alert = true)

    @Test
    fun `sends an email with a photo to everyone`() = FakeMailServer().use { server ->
        mail.copy(port = server.port).send(Letter("Türe: person\r\nBcc: evil@example.com", "Text ä", listOf("a.jpg" to byteArrayOf(1, 2, 3))))
        val text = server.received.single()
        assertFalse(text.lines().any { it.startsWith("Bcc") })
        assertTrue("AQID" in text)
        assertTrue("a.jpg" in text)
        assertEquals(2, server.commands.count { it.startsWith("RCPT") })
    }

    @Test
    fun `tells what is wrong`() {
        FakeMailServer(refuse = true).use { server ->
            assertThrows(IOException::class.java) { mail.copy(port = server.port).send(Letter("x", "x")) }
            // It offers no encryption, so nothing may be sent.
            val strict = mail.copy(port = server.port, security = MailSecurity.STARTTLS, user = "me", password = "hush")
            assertThrows(IOException::class.java) { strict.send(Letter("x", "x")) }
            assertFalse(server.commands.any { it.startsWith("AUTH") || it.startsWith("MAIL") && server.received.isNotEmpty() })
        }
        assertThrows(IOException::class.java) { mail.copy(password = "hush").check() }
        assertThrows(IOException::class.java) { mail.copy(to = "nobody").check() }
        assertThrows(IOException::class.java) { mail.copy(to = "").check() }
        assertFalse("hush" in mail.copy(password = "hush").toJson(withPassword = false).toString())
        assertEquals(mail.copy(password = "hush", cameras = setOf("a")), MailSettings.from(mail.copy(password = "hush", cameras = setOf("a")).toJson(true)))
    }

    @Test
    fun `trusts nobody who only claims to be the mail server`() {
        val identity = Identity.load(folder.root.resolve("identity.p12"))
        identity.context().serverSocketFactory.createServerSocket(0).use { socket ->
            thread(isDaemon = true) { runCatching { socket.accept().use { it.getInputStream().read() } } }
            val strict = mail.copy(port = socket.localPort, security = MailSecurity.TLS, user = "me", password = "hush")
            val problem = assertThrows(IOException::class.java) { strict.send(Letter("x", "x")) }
            assertTrue(problem.message, problem.message.orEmpty().startsWith("No protected connection"))
        }
    }

    @Test
    fun `puts together what happens`() {
        val photo = folder.newFile("p.jpg")
        val events = HashMap<Long, ServerEvent>()
        val sent = mutableListOf<Letter>()
        var online = true
        var settings = mail
        val mailer = Mailer({ settings }, { id -> events[id]?.let { it to photo } }, ZoneId.of("UTC")) { _, letter ->
            if (!online) throw IOException("offline")
            sent += letter
        }
        fun happen(id: Long, camera: String, names: List<String> = listOf("person")) =
            event(id, camera).also { events[id] = it }.let { mailer.onEvent(it, names, id) }
        happen(1_000, "Yard")
        mailer.tick(2_000)
        assertEquals(0, sent.size)
        // The plate was read meanwhile.
        events[1_000] = event(1_000, message = "car, plate ABC")
        mailer.tick(10_000)
        assertEquals("Yard: car, plate ABC", sent.single().subject)
        assertEquals(1, sent.single().photos.size)

        happen(20_000, "Yard")
        happen(21_000, "Door")
        happen(22_000, "Door", listOf(com.bobsdevattic.ipcamera.MotionSettings.LABEL))
        mailer.tick(200_000)
        assertEquals(1, sent.size)
        online = false
        mailer.tick(310_001)
        assertEquals("offline", mailer.problem)
        online = true
        mailer.tick(320_000)
        assertEquals(1, sent.size)
        mailer.tick(350_000)
        assertEquals("2 detections: Yard, Door", sent.last().subject)
        assertNull(mailer.problem)

        // At night, only what is wrong is worth an email.
        settings = mail.copy(waitMinutes = 0, quietFrom = 23 * 60, quietTo = 6 * 60, cameras = setOf("yard"))
        mailer.reset()
        val hour = 3_600_000L
        happen(24 * hour, "Yard")
        happen(24 * hour + 1, "Door")
        mailer.onNote("Storage: gone", 24 * hour)
        mailer.tick(25 * hour)
        assertEquals("Storage: gone", sent.last().subject)
        mailer.tick(26 * hour)
        assertEquals(3, sent.size)
        mailer.tick(30 * hour)
        assertEquals("Yard: person", sent.last().subject)
    }

    @Test
    fun `tells of trouble once, and when it is over`() {
        val told = mutableListOf<String>()
        val troubles = Troubles { text, _ -> told += text }
        for (time in 0L..10L) troubles.update("Yard", "no answer", 5, time)
        troubles.update("Door", "no answer", 5, 0)
        troubles.update("Door", null, 5, 1)
        troubles.update("Yard", null, 5, 11)
        assertEquals(listOf("Yard: no answer", "Yard: works again"), told)
    }
}

class ShelvesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private val main get() = folder.root.resolve("main")
    private val spare get() = folder.root.resolve("spare")

    private fun add(library: Library) = library.addEvent(ByteArray(10)) { ServerEvent(it, "a", "A", it, "car", "car", alert = false) }

    @Test
    fun `goes to the spare folder and back`() {
        val shelves = Shelves({ StorageSettings(main.path, spare = spare.path) }, minFree = 0)
        assertTrue(shelves.check())
        assertNull(shelves.problem)
        val first = add(checkNotNull(shelves.active))
        // The drive is pulled out: a file in its place cannot be a folder.
        val away = folder.root.resolve("away")
        assertTrue(main.renameTo(away))
        main.writeText("")
        shelves.check()
        assertTrue(shelves.check())
        assertTrue(shelves.problem.orEmpty().startsWith("Recording to the spare folder."))
        val second = add(checkNotNull(shelves.active))
        assertTrue(spare.resolve("events/${second.id}.jpg").exists())
        assertEquals(listOf(second), shelves.events(null, 0, Long.MAX_VALUE))
        assertFalse(shelves.check())

        main.delete()
        assertTrue(away.renameTo(main))
        assertTrue(shelves.check())
        assertNull(shelves.problem)
        // Both can be seen, and phones get what they missed.
        assertEquals(listOf(second, first), shelves.events(null, 0, Long.MAX_VALUE))
        assertEquals(listOf(first, second), shelves.news(first.id - 1, 0))
        assertEquals(listOf(second), shelves.news(first.id, 0))
        assertEquals(main.resolve("events/${first.id}.jpg"), shelves.holding(first.id)?.photo(first.id))
    }

    @Test
    fun `a disk that others filled is left alone`() {
        val minFree = Long.MAX_VALUE / 4
        val shelves = Shelves({ StorageSettings(main.path, spare = spare.path) }, minFree)
        shelves.check()
        val event = add(checkNotNull(shelves.active))
        shelves.prune(event.time, 0)
        shelves.check()
        assertEquals("The disk of ${main.path} is full.", shelves.problem?.removePrefix("Recording to the spare folder. "))
        assertEquals(event, shelves.event(event.id))
        assertEquals(1, main.resolve("events").listFiles().orEmpty().count { it.extension == "jpg" })
        // Without a spare folder, going on matters more.
        val alone = Shelves({ StorageSettings(main.path) }, minFree)
        alone.check()
        alone.prune(event.time, 0)
        assertNull(alone.event(event.id))
    }

    @Test
    fun `deletes detections after some days`() {
        val shelves = Shelves({ StorageSettings(main.path, eventDays = 7) }, minFree = 0)
        shelves.check()
        val event = add(checkNotNull(shelves.active))
        shelves.prune(event.time + 6 * Shelves.DAY_MS, 0)
        assertEquals(event, shelves.event(event.id))
        shelves.prune(event.time + 8 * Shelves.DAY_MS, 0)
        assertNull(shelves.event(event.id))
    }

    @Test
    fun `without any folder it says so`() {
        main.writeText("")
        val shelves = Shelves({ StorageSettings(main.path) }, minFree = 0)
        shelves.check()
        assertNull(shelves.active)
        assertTrue(shelves.problem.orEmpty().startsWith("Nothing is recorded:"))
    }
}
