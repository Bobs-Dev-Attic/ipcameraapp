package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.MotionSettings
import com.bobsdevattic.ipcamera.ServerEvent
import jakarta.activation.DataHandler
import jakarta.mail.AuthenticationFailedException
import jakarta.mail.Message
import jakarta.mail.MessagingException
import jakarta.mail.Session
import jakarta.mail.internet.AddressException
import jakarta.mail.internet.InternetAddress
import jakarta.mail.internet.MimeBodyPart
import jakarta.mail.internet.MimeMessage
import jakarta.mail.internet.MimeMultipart
import jakarta.mail.util.ByteArrayDataSource
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.UnknownHostException
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Date
import java.util.Properties

/** How the connection to the mail server is protected. [NONE] is only for one at home that wants no password. */
enum class MailSecurity { TLS, STARTTLS, NONE }

data class MailSettings(
    val on: Boolean = false,
    val host: String = "",
    val port: Int = 465,
    val security: MailSecurity = MailSecurity.TLS,
    val user: String = "",
    val password: String = "",
    val from: String = "",
    /** One or more addresses with commas between them. */
    val to: String = "",
    val detections: Boolean = true,
    /** Also when nothing but motion was seen. */
    val motion: Boolean = false,
    /** Also when the storage, a camera or the copies fail. */
    val problems: Boolean = true,
    val photos: Boolean = true,
    /** The cameras to write about, or null for all. */
    val cameras: Set<String>? = null,
    /** At least this long between two emails. What happens meanwhile is in the next one. */
    val waitMinutes: Int = 5,
    /** No emails about detections between these minutes of the day. They come afterwards. Off if both are the same. */
    val quietFrom: Int = 0,
    val quietTo: Int = 0,
) {
    /** Whether [other] is the same account, so that the password may be used for it. */
    fun sameAccount(other: MailSettings) =
        host.equals(other.host, ignoreCase = true) && port == other.port && security == other.security && user == other.user

    fun isQuiet(minute: Int) =
        if (quietFrom <= quietTo) minute in quietFrom until quietTo else minute >= quietFrom || minute < quietTo

    /** Fails with words for the user if an email could not be sent with these. */
    fun check() {
        if (host.isBlank()) throw IOException("Enter the mail server.")
        if (port !in 1..65535) throw IOException("The port is wrong.")
        if (security == MailSecurity.NONE && password.isNotEmpty()) {
            throw IOException("Without encryption, everyone in between could read the password. Choose TLS or STARTTLS.")
        }
        try {
            val people = InternetAddress.parse(to, true)
            if (people.isEmpty()) throw IOException("Enter who the emails are for.")
            // Without this, a name alone would do, as in the early days.
            if ((people + InternetAddress(from, true)).any { '@' !in it.address }) throw AddressException()
        } catch (_: AddressException) {
            throw IOException("An email address is not written correctly.")
        }
    }

    fun toJson(withPassword: Boolean): JSONObject = JSONObject().put("on", on).put("host", host).put("port", port)
        .put("security", security.name).put("user", user).put("from", from).put("to", to).put("detections", detections)
        .put("motion", motion).put("problems", problems).put("photos", photos)
        .put("cameras", cameras?.let { JSONArray(it) } ?: JSONObject.NULL)
        .put("waitMinutes", waitMinutes).put("quietFrom", quietFrom).put("quietTo", quietTo)
        .put(if (withPassword) "password" else "hasPassword", if (withPassword) password else password.isNotEmpty())

    companion object {
        fun from(json: JSONObject) = MailSettings(
            json.optBoolean("on"),
            json.optString("host").trim(),
            json.optInt("port", 465),
            MailSecurity.entries.find { it.name == json.optString("security") } ?: MailSecurity.TLS,
            json.optString("user").trim(),
            json.optString("password"),
            json.optString("from").trim(),
            json.optString("to").trim(),
            json.optBoolean("detections", true),
            json.optBoolean("motion"),
            json.optBoolean("problems", true),
            json.optBoolean("photos", true),
            json.optJSONArray("cameras")?.let { list -> List(list.length()) { list.getString(it) }.toSet() },
            json.optInt("waitMinutes", 5).coerceIn(0, 24 * 60),
            json.optInt("quietFrom").coerceIn(0, 24 * 60 - 1),
            json.optInt("quietTo").coerceIn(0, 24 * 60 - 1),
        )
    }
}

/** An email as it is written, without the way to send it. */
class Letter(val subject: String, val text: String, val photos: List<Pair<String, ByteArray>> = emptyList())

/** Sends one email and fails with words for the user. */
fun MailSettings.send(letter: Letter) {
    check()
    val properties = Properties().apply {
        put("mail.smtp.host", host)
        put("mail.smtp.port", "$port")
        for (limit in listOf("connectiontimeout", "timeout", "writetimeout")) put("mail.smtp.$limit", "20000")
        put("mail.smtp.auth", "${user.isNotEmpty() && password.isNotEmpty()}")
        put("mail.smtp.ssl.enable", "${security == MailSecurity.TLS}")
        put("mail.smtp.ssl.checkserveridentity", "true")
        put("mail.smtp.starttls.enable", "${security == MailSecurity.STARTTLS}")
        // Otherwise the password would go out in the open if someone in between hides that encryption is possible.
        put("mail.smtp.starttls.required", "${security == MailSecurity.STARTTLS}")
        put("mail.smtp.localhost", "localhost")
    }
    try {
        val message = MimeMessage(Session.getInstance(properties))
        message.setFrom(InternetAddress(from, true))
        message.setRecipients(Message.RecipientType.TO, InternetAddress.parse(to, true))
        message.setSubject(letter.subject.map { if (it.isISOControl()) ' ' else it }.joinToString("").take(150), "UTF-8")
        message.sentDate = Date()
        val parts = MimeMultipart()
        parts.addBodyPart(MimeBodyPart().apply { setText(letter.text, "UTF-8") })
        for ((name, bytes) in letter.photos) {
            parts.addBodyPart(
                MimeBodyPart().apply {
                    dataHandler = DataHandler(ByteArrayDataSource(bytes, "image/jpeg"))
                    fileName = name
                },
            )
        }
        message.setContent(parts)
        message.saveChanges()
        Session.getInstance(properties).getTransport("smtp").use {
            if (user.isNotEmpty() && password.isNotEmpty()) it.connect(host, port, user, password) else it.connect()
            it.sendMessage(message, message.allRecipients)
        }
    } catch (_: AuthenticationFailedException) {
        throw IOException("The mail server refused the user name or password. Gmail, Yahoo and iCloud need an app password.")
    } catch (e: MessagingException) {
        val cause = generateSequence<Throwable>(e) { (it as? MessagingException)?.nextException ?: it.cause }.take(8).toList()
        val reason = when {
            cause.any { it is UnknownHostException } -> "$host was not found."
            cause.any { it is javax.net.ssl.SSLException } -> "No protected connection to $host. Is it the right port for this kind of encryption?"
            cause.any { it is java.net.ConnectException || it is java.net.SocketTimeoutException } -> "$host does not answer on port $port."
            else -> e.message.orEmpty().lines().first().take(200)
        }
        throw IOException(redact(reason))
    }
}

/**
 * Puts together what happens into emails, so that a busy evening does not send a hundred. [find] gets an event as it is
 * known by now, with its photo, and [deliver] sends.
 */
class Mailer(
    private val settings: () -> MailSettings,
    private val find: (Long) -> Pair<ServerEvent, File>?,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val deliver: (MailSettings, Letter) -> Unit = { mail, letter -> mail.send(letter) },
) {
    private val events = ArrayDeque<Long>()
    private val notes = ArrayDeque<Pair<Long, String>>()
    private var nextTime = 0L
    private var firstEvent = 0L
    private var failures = 0

    @Volatile var problem: String? = null
        private set

    @Synchronized
    fun onEvent(event: ServerEvent, names: List<String>, now: Long) {
        val mail = settings()
        if (!mail.on || !mail.detections || (mail.cameras != null && event.cameraId !in mail.cameras)) return
        if (!mail.motion && names == listOf(MotionSettings.LABEL)) return
        if (events.isEmpty()) firstEvent = now
        events += event.id
        if (events.size > MOST_EVENTS) events.removeFirst()
    }

    /** Something that is wrong, or right again. */
    @Synchronized
    fun onNote(text: String, now: Long) {
        val mail = settings()
        if (!mail.on || !mail.problems) return
        notes += now to text
        if (notes.size > MOST_LINES) notes.removeFirst()
    }

    @Synchronized
    fun reset() {
        nextTime = 0
        failures = 0
        problem = null
        if (!settings().on) {
            events.clear()
            notes.clear()
        }
    }

    /** Sends what is due. To be called every few seconds. */
    fun tick(now: Long) {
        val mail = settings()
        val someEvents: List<Long>
        val someNotes: List<Pair<Long, String>>
        synchronized(this) {
            if (!mail.on || now < nextTime) return
            val local = Instant.ofEpochMilli(now).atZone(zone).toLocalTime()
            // The first moments bring the plate, and others who come along.
            val due = now >= firstEvent + COLLECT_MS && !mail.isQuiet(local.hour * 60 + local.minute)
            someEvents = if (due) events.toList() else emptyList()
            someNotes = notes.toList()
        }
        // Deleted ones are not worth an email.
        val found = someEvents.mapNotNull(find)
        if (found.isEmpty() && someNotes.isEmpty()) return synchronized(this) { events.removeAll(someEvents.toSet()) }
        try {
            deliver(mail, write(mail, found, someNotes))
            synchronized(this) {
                events.removeAll(someEvents.toSet())
                notes.removeAll(someNotes.toSet())
                nextTime = now + mail.waitMinutes * 60_000L
                failures = 0
                problem = null
            }
        } catch (e: IOException) {
            synchronized(this) {
                if (failures++ == 0) log("email: ${e.message}")
                problem = e.message
                nextTime = now + (30_000L shl (failures - 1).coerceAtMost(6)).coerceAtMost(30 * 60_000L)
            }
        }
    }

    private fun write(mail: MailSettings, events: List<Pair<ServerEvent, File>>, notes: List<Pair<Long, String>>): Letter {
        val time = DateTimeFormatter.ofLocalizedDateTime(FormatStyle.SHORT, FormatStyle.MEDIUM)
        fun at(millis: Long) = Instant.ofEpochMilli(millis).atZone(zone).format(time)
        val subject = when {
            events.isEmpty() -> if (notes.size == 1) notes.single().second else "IP cameras: ${notes.size} notes"
            events.size == 1 -> events.single().first.let { "${it.camera}: ${it.message}" }
            else -> "${events.size} detections: " + events.map { it.first.camera }.distinct().joinToString()
        }
        val lines = notes.map { "${at(it.first)}  ${it.second}" } +
            events.takeLast(MOST_LINES).map { (event) -> "${at(event.time)}  ${event.camera}: ${event.message}" }
        val more = events.size - MOST_LINES
        val text = lines.joinToString("\n") + (if (more > 0) "\nand $more earlier ones" else "") +
            "\n\nThe clips are in the app and on the PC's page.\n"
        val photos = if (!mail.photos) emptyList() else events.takeLast(MOST_PHOTOS).mapNotNull { (event, file) ->
            runCatching { Outbox.nameFor("", event.time, event.camera, "jpg", zone).substringAfterLast('/') to file.readBytes() }.getOrNull()
        }
        return Letter(subject, text, photos)
    }

    companion object {
        const val COLLECT_MS = 8_000L
        private const val MOST_EVENTS = 1_000
        private const val MOST_LINES = 50
        private const val MOST_PHOTOS = 8
    }
}

/** Notices what goes wrong for a while, and when it is over. Times are in milliseconds. */
class Troubles(private val tell: (String, Long) -> Unit) {
    private class Trouble(val since: Long, var told: Boolean = false)

    private val known = HashMap<String, Trouble>()

    /** [name] is what the trouble is about. It is told once it has lasted [patience]. */
    fun update(name: String, problem: String?, patience: Long, now: Long) {
        val trouble = known[name]
        when {
            problem == null -> if (known.remove(name)?.told == true) tell("$name: works again", now)
            trouble == null -> known[name] = Trouble(now).also { if (patience <= 0) report(it, name, problem, now) }
            !trouble.told && now - trouble.since >= patience -> report(trouble, name, problem, now)
        }
    }

    private fun report(trouble: Trouble, name: String, problem: String, now: Long) {
        trouble.told = true
        tell("$name: $problem", now)
    }
}
