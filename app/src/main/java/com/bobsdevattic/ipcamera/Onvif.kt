package com.bobsdevattic.ipcamera

import org.w3c.dom.Element
import org.w3c.dom.Node
import java.io.IOException
import java.net.URI
import java.security.MessageDigest
import java.security.SecureRandom
import java.time.Duration
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneOffset
import java.time.temporal.ChronoUnit
import java.util.Base64
import javax.xml.parsers.DocumentBuilderFactory

private const val DEVICE = "http://www.onvif.org/ver10/device/wsdl"
private const val MEDIA = "http://www.onvif.org/ver10/media/wsdl"
private const val PTZ = "http://www.onvif.org/ver20/ptz/wsdl"
private const val SCHEMA = "http://www.onvif.org/ver10/schema"
private const val SECURITY = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-wssecurity"
private const val TOKEN = "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-username-token-profile-1.0"

/** Talks ONVIF, the standard that most makes of camera share, to the camera at one of its ports. */
class Onvif(private val camera: Camera, private val port: Int) {
    /** How far the camera's clock is ahead of this one. Logins hold the time, and old ones are refused. */
    private var clock = Duration.ZERO

    /** Whether there is ONVIF at this port. Sends no login. */
    fun answers(): Boolean {
        val reply = try {
            call(DEVICE_PATH, DEVICE, "GetSystemDateAndTime", login = false)
        } catch (_: OnvifRefused) {
            // It understood.
            return true
        } catch (_: IOException) {
            return false
        }
        val utc = reply.find("UTCDateTime") ?: return true
        fun number(name: String) = utc.find(name)?.textContent?.trim()?.toIntOrNull() ?: throw IOException("No $name")
        clock = runCatching {
            val now = LocalDateTime.of(
                number("Year"), number("Month"), number("Day"), number("Hour"), number("Minute"), number("Second"),
            )
            Duration.between(Instant.now(), now.toInstant(ZoneOffset.UTC))
        }.getOrDefault(Duration.ZERO)
        return true
    }

    /** Returns null if the camera has no motors. */
    fun ptz(): Ptz? {
        val services = call(DEVICE_PATH, DEVICE, "GetCapabilities", "<Category>All</Category>")
        // Only the path is used, so that the login cannot be sent anywhere else than to this camera.
        fun path(service: String) = services.find(service)?.find("XAddr")?.textContent?.trim()
            ?.let { runCatching { URI(it).rawPath }.getOrNull() }?.ifEmpty { null }
        val ptzPath = path("PTZ") ?: return null
        val media = path("Media") ?: return null
        val profile = ptzProfile(call(media, MEDIA, "GetProfiles"), camera.channel) ?: return null
        val node = profile.node?.let {
            try {
                call(ptzPath, PTZ, "GetNode", "<NodeToken>${escape(it)}</NodeToken>")
            } catch (_: OnvifRefused) {
                null
            }
        }
        // A camera that cannot say what its motors do has probably got all of them.
        val canMove = node == null || node.find("ContinuousPanTiltVelocitySpace") != null
        val canZoom = node == null || node.find("ContinuousZoomVelocitySpace") != null
        val places = node?.find("MaximumNumberOfPresets")?.textContent?.trim()?.toIntOrNull()
        return if (canMove || canZoom) OnvifPtz(this, ptzPath, profile.token, canMove, canZoom, places != 0) else null
    }

    /** Returns the answer's body. Without ONVIF at this address it fails with another error than [OnvifRefused]. */
    fun call(path: String, service: String, operation: String, content: String = "", login: Boolean = true): Element {
        val security = if (login && camera.username.isNotEmpty()) security() else ""
        val message = """<?xml version="1.0" encoding="UTF-8"?>""" +
            """<s:Envelope xmlns:s="http://www.w3.org/2003/05/soap-envelope"><s:Header>$security</s:Header>""" +
            """<s:Body><$operation xmlns="$service">$content</$operation></s:Body></s:Envelope>"""
        fun send(authorization: String?) = request(
            camera.webAddress(port) + path,
            authorization,
            message,
            """application/soap+xml; charset=utf-8; action="$service/$operation"""",
            readTimeoutMs = 5_000,
        )
        var reply = send(null)
        // Some cameras want the login in the web server's way instead.
        if (reply.status == 401 && reply.challenge != null && login) {
            reply = send(loginHeader(reply.challenge, "POST", path, camera.username, camera.password))
        }
        val body = parseXml(reply.body)?.find("Body")
        val fault = body?.find("Fault")
        val wantsLogin = reply.status == 401 || fault != null && isLoginFault(fault)
        if (wantsLogin && login) throw LoginRejected()
        if (fault != null) throw OnvifRefused(fault.find("Text")?.textContent?.trim() ?: "no reason given")
        if (body == null || reply.status != 200) throw IOException("The camera gave an unexpected answer (HTTP ${reply.status}).")
        return body
    }

    private fun isLoginFault(fault: Element) =
        listOf("NotAuthorized", "FailedAuthentication").any { it in fault.textContent }

    private fun security(): String {
        val nonce = ByteArray(16).also(SecureRandom()::nextBytes)
        val created = Instant.now().plus(clock).truncatedTo(ChronoUnit.SECONDS).toString()
        val base64 = Base64.getEncoder()
        return """<Security s:mustUnderstand="1" xmlns="$SECURITY-secext-1.0.xsd"><UsernameToken>""" +
            "<Username>${escape(camera.username)}</Username>" +
            """<Password Type="$TOKEN#PasswordDigest">${passwordDigest(nonce, created, camera.password)}</Password>""" +
            """<Nonce EncodingType="$SECURITY_MESSAGE#Base64Binary">${base64.encodeToString(nonce)}</Nonce>""" +
            """<Created xmlns="$SECURITY-utility-1.0.xsd">$created</Created></UsernameToken></Security>"""
    }

    private companion object {
        const val DEVICE_PATH = "/onvif/device_service"
        const val SECURITY_MESSAGE =
            "http://docs.oasis-open.org/wss/2004/01/oasis-200401-wss-soap-message-security-1.0"
    }
}

/** The camera understood the request but would not do it. */
class OnvifRefused(reason: String) : IOException("The camera refused ($reason).")

fun passwordDigest(nonce: ByteArray, created: String, password: String): String = Base64.getEncoder().encodeToString(
    MessageDigest.getInstance("SHA-1").digest(nonce + created.toByteArray() + password.toByteArray()),
)

/** Which of the camera's profiles to move, and the motors behind it. */
class PtzProfile(val token: String, val node: String?)

/** Finds a profile with motors for the [channel], which counts the camera's pictures from 1. */
fun ptzProfile(reply: Element, channel: Int): PtzProfile? {
    val bySource = reply.findAll("Profiles").groupBy {
        it.find("VideoSourceConfiguration")?.find("SourceToken")?.textContent?.trim()
    }.values.toList()
    // A camera on its own has one picture, whatever channel was filled in.
    val profiles = if (bySource.size > 1) bySource.getOrNull(channel - 1) else bySource.firstOrNull()
    val profile = profiles?.find { it.find("PTZConfiguration") != null } ?: return null
    return PtzProfile(profile.getAttribute("token"), profile.find("PTZConfiguration")?.find("NodeToken")?.textContent?.trim())
}

private class OnvifPtz(
    private val onvif: Onvif,
    private val path: String,
    profile: String,
    override val canMove: Boolean,
    override val canZoom: Boolean,
    override val hasPresets: Boolean,
) : Ptz {
    private val profile = "<ProfileToken>${escape(profile)}</ProfileToken>"
    override val canSave get() = hasPresets

    override fun start(move: PtzMove) {
        val velocity = if (move.zoom != 0) {
            """<Zoom xmlns="$SCHEMA" x="${move.zoom * SPEED}"/>"""
        } else {
            """<PanTilt xmlns="$SCHEMA" x="${move.pan * SPEED}" y="${move.tilt * SPEED}"/>"""
        }
        // The camera stops by itself after this, in case the phone loses the connection.
        send("ContinuousMove", "<Velocity>$velocity</Velocity><Timeout>PT10S</Timeout>")
    }

    override fun stop() {
        send("Stop", "<PanTilt>true</PanTilt><Zoom>true</Zoom>")
    }

    override fun presets(): List<PtzPreset> = send("GetPresets").findAll("Preset").map {
        val token = it.getAttribute("token")
        PtzPreset(token, it.find("Name")?.textContent?.trim().orEmpty().ifEmpty { "Position $token" })
    }

    override fun goTo(preset: PtzPreset) {
        send("GotoPreset", token(preset))
    }

    override fun save(name: String, existing: PtzPreset?) {
        send("SetPreset", "<PresetName>${escape(name)}</PresetName>" + existing?.let(::token).orEmpty())
    }

    private fun token(preset: PtzPreset) = "<PresetToken>${escape(preset.id)}</PresetToken>"

    private fun send(operation: String, content: String = "") = onvif.call(path, PTZ, operation, profile + content)

    private companion object {
        /** From 0 to 1. */
        const val SPEED = 0.5
    }
}

/** Returns null for anything that is not XML. */
fun parseXml(text: String): Element? {
    // Cameras have no use for these, which could make the parser open files.
    if ("<!DOCTYPE" in text || "<!ENTITY" in text) return null
    return runCatching {
        val factory = DocumentBuilderFactory.newInstance().apply { isNamespaceAware = true }
        val builder = factory.newDocumentBuilder().apply { setErrorHandler(null) }
        builder.parse(text.trim().byteInputStream()).documentElement
    }.getOrNull()
}

/** The elements inside this one that are called [name], whatever their namespace. */
private fun Element.findAll(name: String): List<Element> {
    val nodes = getElementsByTagNameNS("*", name)
    return (0 until nodes.length).map(nodes::item).filter { it.nodeType == Node.ELEMENT_NODE }.map { it as Element }
}

private fun Element.find(name: String): Element? = findAll(name).firstOrNull()

private fun escape(text: String) =
    text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;")
