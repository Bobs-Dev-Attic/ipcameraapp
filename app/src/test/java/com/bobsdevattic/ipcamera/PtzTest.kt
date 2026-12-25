package com.bobsdevattic.ipcamera

import org.json.JSONArray
import org.json.JSONObject
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.time.Duration
import java.time.Instant
import java.util.Base64
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class PtzTest {
    private val server = FakeWeb()

    /** What the camera was told, without the logins. */
    private val told = CopyOnWriteArrayList<String>()

    private fun camera(password: String = "secret1") =
        Camera(name = "Test", host = "127.0.0.1", webPort = server.port, password = password)

    private fun find(brand: CameraBrand, camera: Camera = camera()) = findPtz(camera, brand, listOf(server.port))

    @After
    fun stop() = server.close()

    @Test
    fun flippedPicturesTurnTheArrowsAround() {
        assertEquals(PtzMove.RIGHT, PtzMove.LEFT.flipped(horizontal = true, vertical = false))
        assertEquals(PtzMove.UP, PtzMove.UP.flipped(horizontal = true, vertical = false))
        assertEquals(PtzMove.DOWN, PtzMove.UP.flipped(horizontal = true, vertical = true))
        assertEquals(PtzMove.ZOOM_IN, PtzMove.ZOOM_IN.flipped(horizontal = true, vertical = true))
    }

    @Test
    fun digestsPasswordsAsInTheOnvifGuide() {
        val nonce = Base64.getDecoder().decode("LKqI6G/AikKCQrN0zqZFlg==")
        assertEquals("tuOSpGlFlIXsozq4HFNeeGeFLEI=", passwordDigest(nonce, "2010-09-16T07:50:45Z", "userpassword"))
    }

    private fun soap(body: String, status: String = "200 OK") = Triple(
        status, "", """<?xml version="1.0"?><e:Envelope xmlns:e="http://www.w3.org/2003/05/soap-envelope" """ +
            """xmlns:t="http://www.onvif.org/ver10/schema" xmlns:p="http://www.onvif.org/ver20/ptz/wsdl">""" +
            "<e:Body>$body</e:Body></e:Envelope>",
    )

    private val refused = soap(
        "<e:Fault><e:Code><e:Value>e:Sender</e:Value><e:Subcode><e:Value>ter:NotAuthorized</e:Value></e:Subcode>" +
            "</e:Code><e:Reason><e:Text>Sender not Authorized</e:Text></e:Reason></e:Fault>",
        "400 Bad Request",
    )

    /** A camera whose clock is years behind, and that refuses logins that do not follow it. */
    private fun onvif(motors: Boolean = true, zoomOnly: Boolean = false) = server.serve { path, _, body ->
        val request = parseXml(body)!!
        fun text(name: String) = request.getElementsByTagNameNS("*", name).item(0)?.textContent
        val operation = request.getElementsByTagNameNS("*", "Body").item(0).firstChild
        val created = text("Created")
        val allowed = created != null &&
            Duration.between(CAMERA_TIME, Instant.parse(created)).abs() < Duration.ofMinutes(1) &&
            text("Password") == passwordDigest(Base64.getDecoder().decode(text("Nonce")), created, "secret1")
        if (operation.localName == "GetSystemDateAndTime") {
            assertNull(created)
            return@serve soap(
                "<r><t:UTCDateTime><t:Time><t:Hour>3</t:Hour><t:Minute>4</t:Minute><t:Second>5</t:Second></t:Time>" +
                    "<t:Date><t:Year>2020</t:Year><t:Month>1</t:Month><t:Day>2</t:Day></t:Date></t:UTCDateTime></r>",
            )
        }
        if (!allowed) return@serve refused
        when (operation.localName) {
            "GetCapabilities" -> soap(
                "<t:Media><t:XAddr>http://10.9.9.9/onvif/media</t:XAddr></t:Media>" +
                    if (motors) "<t:PTZ><t:XAddr>http://10.9.9.9:81/onvif/ptz</t:XAddr></t:PTZ>" else "",
            )
            "GetProfiles" -> soap(
                """<r><Profiles token="a"><t:VideoSourceConfiguration><t:SourceToken>s</t:SourceToken>""" +
                    """</t:VideoSourceConfiguration></Profiles><Profiles token="b&amp;1"><t:VideoSourceConfiguration>""" +
                    "<t:SourceToken>s</t:SourceToken></t:VideoSourceConfiguration><t:PTZConfiguration>" +
                    "<t:NodeToken>n</t:NodeToken></t:PTZConfiguration></Profiles></r>",
            )
            "GetNode" -> soap(
                "<r><t:ContinuousZoomVelocitySpace/>" +
                    (if (zoomOnly) "" else "<t:ContinuousPanTiltVelocitySpace/>") +
                    "<t:MaximumNumberOfPresets>8</t:MaximumNumberOfPresets></r>",
            )
            "GetPresets" -> soap(
                """<r><p:Preset token="1"><t:Name>Gate &amp; road</t:Name></p:Preset><p:Preset token="2"/></r>""",
            )
            else -> {
                assertEquals("/onvif/ptz", path)
                val velocity = request.getElementsByTagNameNS("*", "Velocity").item(0)?.firstChild as? org.w3c.dom.Element
                told.add(
                    listOfNotNull(
                        operation.localName, text("ProfileToken"),
                        velocity?.let { "${it.localName} ${it.getAttribute("x")} ${it.getAttribute("y")}".trim() },
                        text("PresetName"), text("PresetToken"),
                    ).joinToString("|"),
                )
                soap("<r/>")
            }
        }
    }

    @Test
    fun movesByOnvif() {
        onvif()
        val ptz = find(CameraBrand.LOREX)!!
        assertTrue(ptz.canMove && ptz.canZoom && ptz.canSave)
        ptz.start(PtzMove.LEFT)
        ptz.start(PtzMove.DOWN)
        ptz.start(PtzMove.ZOOM_OUT)
        ptz.stop()
        val presets = ptz.presets()
        assertEquals(listOf(PtzPreset("1", "Gate & road"), PtzPreset("2", "Position 2")), presets)
        ptz.goTo(presets[1])
        ptz.save("A<b", null)
        ptz.save("Gate & road", presets[0])
        assertEquals(
            listOf(
                "ContinuousMove|b&1|PanTilt -0.5 0.0", "ContinuousMove|b&1|PanTilt 0.0 -0.5",
                "ContinuousMove|b&1|Zoom -0.5", "Stop|b&1", "GotoPreset|b&1|2", "SetPreset|b&1|A<b",
                "SetPreset|b&1|Gate & road|1",
            ),
            told,
        )
    }

    @Test
    fun aZoomLensGetsNoArrows() {
        onvif(zoomOnly = true)
        val ptz = find(CameraBrand.LOREX)!!
        assertTrue(ptz.canZoom)
        assertFalse(ptz.canMove)
    }

    @Test
    fun fixedCamerasGetNoControls() {
        onvif(motors = false)
        assertNull(find(CameraBrand.LOREX))
        assertTrue(server.requests.none { "cgi-bin" in it })
    }

    @Test
    fun aLoginPageIsNotOnvif() {
        server.serve { _, login, _ ->
            assertNull(login)
            Triple("401 Unauthorized", "WWW-Authenticate: Basic realm=\"x\"\r\n", "")
        }
        assertNull(find(CameraBrand.LOREX, camera().copy(customPath = "live")))
        assertEquals(1, server.requests.size)
    }

    @Test
    fun twoPicturesAreToldApart() {
        fun profile(token: String, source: String) = """<Profiles token="$token"><VideoSourceConfiguration>""" +
            "<SourceToken>$source</SourceToken></VideoSourceConfiguration><PTZConfiguration/></Profiles>"
        val reply = parseXml("<r>${profile("a", "1")}${profile("b", "2")}</r>")!!
        assertEquals("b", ptzProfile(reply, 2)?.token)
        assertNull(ptzProfile(reply, 3))
        assertEquals("a", ptzProfile(parseXml("<r>${profile("a", "1")}</r>")!!, 3)?.token)
    }

    @Test
    fun movesDahuaWithoutOnvif() {
        server.serve { path, _, _ ->
            val query = path.substringAfter("ptz.cgi?", "")
            val answer = when {
                query.startsWith("action=getCurrentProtocolCaps") -> "caps.Pan=true\r\ncaps.Tilt=true\r\ncaps.Zoom=false"
                query.startsWith("action=getPresets") -> "presets[0].Index=3\r\npresets[0].Name=Gate\r\n"
                // This firmware counts channels from 0.
                "channel=0" in query -> "OK\r\n".also { told.add(query) }
                else -> null
            }
            if (answer == null) Triple("400 Bad Request", "", "Error") else Triple("200 OK", "", answer)
        }
        val ptz = find(CameraBrand.LOREX)!!
        assertTrue(ptz.canMove && !ptz.canZoom && !ptz.canSave)
        ptz.start(PtzMove.UP)
        ptz.stop()
        ptz.goTo(ptz.presets().single())
        assertEquals(
            listOf(
                "action=start&channel=0&code=Up&arg1=0&arg2=4&arg3=0",
                "action=stop&channel=0&code=Up&arg1=0&arg2=0&arg3=0",
                "action=start&channel=0&code=GotoPreset&arg1=0&arg2=3&arg3=0",
            ),
            told,
        )
    }

    private fun reolink(type: Int) = server.serve { path, _, body ->
        if ("api.cgi" !in path) return@serve Triple("404 Not Found", "", "")
        val command = JSONArray(body).getJSONObject(0)
        val name = command.getString("cmd")
        val value = when (name) {
            "Login" -> """{"Token":{"name":"t1"}}"""
            "GetAbility" -> """{"Ability":{"abilityChn":[{"ptzType":{"ver":$type},"ptzPreset":{"ver":1}}]}}"""
            "GetPtzPreset" -> """{"PtzPreset":[{"channel":0,"enable":1,"id":1,"name":"Gate"},{"channel":0,"enable":0,"id":2,"name":"pos2"}]}"""
            else -> "{}"
        }
        if (name.contains("Ptz") && name != "GetPtzPreset") told.add(command.getJSONObject("param").toString())
        Triple("200 OK", "", """[{"cmd":"$name","code":0,"value":$value}]""")
    }

    private fun same(expected: String, actual: String) = assertEquals(sorted(JSONObject(expected)), sorted(JSONObject(actual)))

    private fun sorted(json: JSONObject): Map<String, Any> = json.keys().asSequence().associateWith {
        val value = json.get(it)
        if (value is JSONObject) sorted(value) else value
    }

    @Test
    fun movesReolinkWithoutOnvif() {
        reolink(type = 2)
        val ptz = find(CameraBrand.REOLINK)!!
        assertTrue(ptz.canMove && ptz.canZoom && ptz.canSave)
        ptz.start(PtzMove.ZOOM_IN)
        ptz.stop()
        ptz.goTo(ptz.presets().single())
        ptz.save("Road", null)
        same("""{"channel":0,"op":"ZoomInc","speed":32}""", told[0])
        same("""{"channel":0,"op":"Stop"}""", told[1])
        same("""{"channel":0,"op":"ToPos","id":1,"speed":32}""", told[2])
        same("""{"PtzPreset":{"channel":0,"enable":1,"id":2,"name":"Road"}}""", told[3])
    }

    @Test
    fun fixedReolinkGetsNoControlsAndIsLoggedOut() {
        reolink(type = 0)
        assertNull(find(CameraBrand.REOLINK))
        assertTrue(server.requests.last().contains("cmd=Logout"))
    }

    /** Fails the first [failures] stops. */
    private class Motors(private var failures: Int = 0) : Ptz {
        val log = CopyOnWriteArrayList<String>()
        val closed = CountDownLatch(1)
        override val canMove = true
        override val canZoom = true
        override val hasPresets = true
        override val canSave = true
        override fun start(move: PtzMove) {
            log.add(move.name)
        }
        override fun stop() {
            log.add("stop")
            if (failures-- > 0) throw IOException("lost")
        }
        override fun presets() = listOf(PtzPreset("7", "Gate"))
        override fun goTo(preset: PtzPreset) = Unit
        override fun save(name: String, existing: PtzPreset?) {
            log.add("$name ${existing?.id}")
        }
        override fun close() = closed.countDown()
    }

    @Test
    fun aQuickTapStillMovesAndStops() {
        val motors = Motors(failures = 1)
        PtzControls(motors) { throw AssertionError(it) }.use {
            it.hold(PtzMove.LEFT)
            it.release()
        }
        assertTrue(motors.closed.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("LEFT", "stop", "stop"), motors.log)
    }

    @Test
    fun leavingWhileHoldingStops() {
        val motors = Motors()
        PtzControls(motors) { throw AssertionError(it) }.use { it.hold(PtzMove.UP) }
        assertTrue(motors.closed.await(5, TimeUnit.SECONDS))
        assertEquals("stop", motors.log.last())
    }

    @Test
    fun savingUnderAnOldNameReplacesIt() {
        val motors = Motors()
        PtzControls(motors) { throw AssertionError(it) }.use {
            it.save("gate") {}
            it.save("Road") {}
        }
        assertTrue(motors.closed.await(5, TimeUnit.SECONDS))
        assertEquals(listOf("gate 7", "Road null"), motors.log)
    }

    private companion object {
        val CAMERA_TIME: Instant = Instant.parse("2020-01-02T03:04:05Z")
    }
}
