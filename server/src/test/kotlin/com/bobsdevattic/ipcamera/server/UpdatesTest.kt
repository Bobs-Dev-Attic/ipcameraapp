package com.bobsdevattic.ipcamera.server

import com.sun.net.httpserver.HttpServer
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException
import java.net.InetSocketAddress

class UpdatesTest {
    @get:Rule
    val folder = TemporaryFolder()
    private var answer = """{"name": "v0.40.0 (build 120)", "body": "- Something new"}"""
    private var status = 200
    private val github = HttpServer.create(InetSocketAddress("127.0.0.1", 0), 0).apply {
        createContext("/") {
            it.sendResponseHeaders(status, answer.length.toLong())
            it.responseBody.use { body -> body.write(answer.toByteArray()) }
        }
        start()
    }
    private var started = 0
    private var time = System.currentTimeMillis()

    @After
    fun stop() = github.stop(0)

    private fun updates(version: String, at: File? = folder.root, start: () -> Unit = { started++ }) =
        Updates(version, at, "http://127.0.0.1:${github.address.port}/", start, { time })

    private fun say(state: String, message: String = "") {
        time += 1_000
        File(folder.root, "state.json").apply { writeText("""{"state": "$state", "message": "$message"}""") }.setLastModified(time)
    }

    @Test
    fun `compares versions by number`() {
        assertTrue(Release.isNewer("0.10.0", "0.9.9"))
        assertTrue(Release.isNewer("1.0.0", "0.99.0"))
        assertFalse(Release.isNewer("0.34.0", "0.34.0"))
        assertFalse(Release.isNewer("0.33.9", "0.34.0"))
    }

    @Test
    fun `tells of a newer version only`() {
        val old = updates("0.34.0").apply { check() }.toJson()
        assertEquals("0.40.0", old.getString("newer"))
        assertEquals("- Something new", old.getString("notes"))
        assertEquals("", updates("0.40.0").apply { check() }.toJson().getString("newer"))
    }

    @Test
    fun `a failed check is told and forgets nothing`() {
        val updates = updates("0.34.0").apply { check() }
        status = 403
        updates.check()
        assertTrue("403" in updates.toJson().getString("problem"))
        assertEquals("0.40.0", updates.toJson().getString("newer"))
        status = 200
        answer = "<html>"
        updates.check()
        assertTrue("not understood" in updates.toJson().getString("problem"))
    }

    @Test
    fun `follows the task and starts it only once`() {
        val updates = updates("0.34.0")
        say("failed", "from before")
        time += 1_000
        updates.install()
        assertEquals("starting", updates.toJson().getString("stage"))
        assertThrows(Refused::class.java) { updates.install() }
        say("downloading")
        assertEquals("downloading", updates.toJson().getString("stage"))
        assertThrows(Refused::class.java) { updates.install() }
        say("failed", "no space")
        assertEquals("no space", updates.toJson().getString("message"))
        updates.install()
        assertEquals(2, started)
        time += 61_000
        assertEquals("failed", updates.toJson().getString("stage"))
    }

    @Test
    fun `forgets an update that was cut off`() {
        say("installing")
        time += 2 * 60 * 60_000
        assertEquals("", updates("0.34.0").toJson().getString("stage"))
    }

    @Test
    fun `says why it cannot install`() {
        assertThrows(Refused::class.java) { updates("0.34.0", at = null).install() }
        val refused = updates("0.34.0") { throw IOException("no such task") }
        assertTrue("no such task" in assertThrows(Refused::class.java) { refused.install() }.message.orEmpty())
        assertEquals("", refused.toJson().getString("stage"))
    }
}
