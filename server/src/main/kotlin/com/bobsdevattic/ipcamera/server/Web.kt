package com.bobsdevattic.ipcamera.server

import com.bobsdevattic.ipcamera.Detected
import com.bobsdevattic.ipcamera.Pairing
import com.bobsdevattic.ipcamera.ServerEvent
import com.bobsdevattic.ipcamera.ServerLink
import com.bobsdevattic.ipcamera.ServerSighting
import com.bobsdevattic.ipcamera.cameraFrom
import com.bobsdevattic.ipcamera.server.CameraDesk.Companion.samePlace
import com.sun.net.httpserver.HttpExchange
import com.sun.net.httpserver.HttpServer
import com.sun.net.httpserver.HttpsConfigurator
import com.sun.net.httpserver.HttpsServer
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.NetworkInterface
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.UUID
import java.util.concurrent.SynchronousQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Ends a request with an HTTP status and words for the user. */
class Refused(val status: Int, message: String) : Exception(message)

/** The code that lets a phone in. It works once, for a few minutes, and not after many wrong tries. */
class PairingDesk(private val now: () -> Long = System::currentTimeMillis) {
    private var code: String? = null
    private var until = 0L
    private var tries = 0

    @Synchronized
    fun open(): String {
        until = now() + VALID_MS
        tries = 0
        return Pairing.newCode().also { code = it }
    }

    /** The code that is still valid, and for how many seconds. */
    @Synchronized
    fun current(): Pair<String, Long>? = code?.takeIf { now() < until }?.let { it to (until - now()) / 1_000 }

    /** Returns the code if [proof] shows that the phone knows it. */
    @Synchronized
    fun check(proof: String, fingerprint: String, phone: String): String? {
        val valid = current()?.first ?: return null
        if (Pairing.same(proof, Pairing.proof(valid, Pairing.PHONE, fingerprint, phone))) {
            code = null
            return valid
        }
        if (++tries >= MOST_TRIES) code = null
        return null
    }

    private companion object {
        const val VALID_MS = 10 * 60_000L
        const val MOST_TRIES = 5
    }
}

/**
 * Answers phones over an encrypted connection, and the browser on this PC over a plain one that no other computer can
 * reach. Phones need a token. The page can also change the storage and let phones in, so anyone who can use this PC can.
 */
class Web(
    private val config: Config,
    private val engine: Engine,
    private val rclone: Rclone,
    private val identity: Identity,
    private val updates: Updates,
) : AutoCloseable {
    private val desk = PairingDesk()
    private val cameraDesk = CameraDesk(config, engine)
    private val version = VERSION
    private val name: String = runCatching { InetAddress.getLocalHost().hostName }.getOrDefault("PC")

    /** Waiting for news keeps a thread busy, so there may be many, but not without end. */
    private val threads = ThreadPoolExecutor(4, 64, 60, TimeUnit.SECONDS, SynchronousQueue())
    private val servers = mutableListOf<HttpServer>()

    fun start() {
        val phones = HttpsServer.create(InetSocketAddress(ServerLink.PORT), 0)
        phones.httpsConfigurator = HttpsConfigurator(identity.context())
        phones.serve { phone(it) }
        val page = HttpServer.create(InetSocketAddress(InetAddress.getByName("127.0.0.1"), PAGE_PORT), 0)
        page.serve { page(it) }
    }

    private fun HttpServer.serve(answer: (HttpExchange) -> Unit) {
        executor = threads
        createContext("/") { exchange ->
            try {
                answer(exchange)
            } catch (e: Refused) {
                exchange.fail(e.status, e.message.orEmpty())
            } catch (e: JSONException) {
                exchange.fail(400, "The request was not understood.")
            } catch (_: IOException) {
                // The other side went away.
            } catch (e: Exception) {
                log("${exchange.requestMethod} failed", e)
                exchange.fail(500, "Something went wrong on the PC (${e.javaClass.simpleName}).")
            } finally {
                exchange.close()
            }
        }
        start()
        servers.add(this)
    }

    private fun phone(exchange: HttpExchange) {
        val path = exchange.requestURI.path
        when ("${exchange.requestMethod} $path") {
            "GET /hello" -> return exchange.send(JSONObject().put("name", name).put("version", version))
            "POST /pair" -> return pair(exchange)
        }
        val token = exchange.requestHeaders.getFirst("Authorization")?.removePrefix("Bearer ").orEmpty()
        val phone = config.phoneWith(token) ?: throw Refused(401, "This phone is not paired.")
        if (exchange.requestMethod == "DELETE" && path == "/pair") {
            config.removePhone(phone.id)
            return exchange.done()
        }
        common(exchange)
    }

    private fun pair(exchange: HttpExchange) {
        val request = JSONObject(exchange.text())
        val phone = request.getString("phone").take(60)
        val code = desk.check(request.getString("proof"), identity.fingerprint, request.getString("phone"))
            ?: throw Refused(403, "The code is wrong or no longer valid. Check it, or show a new one on the PC.")
        val token = Pairing.newToken()
        config.addPhone(Phone(UUID.randomUUID().toString(), phone, Pairing.hash(token.toByteArray()), System.currentTimeMillis()))
        log("Paired with $phone")
        exchange.send(
            JSONObject().put("token", token).put("proof", Pairing.proof(code, Pairing.SERVER, identity.fingerprint, token)),
        )
    }

    /** The page on this PC. */
    private fun page(exchange: HttpExchange) {
        // Another website could otherwise use the browser on this PC to get in, by giving this address its own name.
        val host = exchange.requestHeaders.getFirst("Host").orEmpty().substringBeforeLast(':')
        if (host != "localhost" && host != "127.0.0.1") throw Refused(403, "Open http://localhost:$PAGE_PORT instead.")
        // Browsers let no other website send this header.
        if (exchange.requestMethod != "GET" && exchange.requestHeaders.getFirst("X-IP-Camera") == null) throw Refused(403, "Not allowed.")
        val path = exchange.requestURI.path
        when ("${exchange.requestMethod} $path") {
            "GET /" -> exchange.sendBytes(resource("index.html"), "text/html; charset=utf-8")
            "GET /live.js", "GET /recordings.js" -> exchange.sendBytes(resource(path.drop(1)), "text/javascript; charset=utf-8")
            "GET /setup" -> exchange.send(setup())
            "POST /plates" -> {
                val json = JSONObject(exchange.text())
                val text = DetectionSettings.plate(json.getString("text"))
                if (text.length !in 2..12) throw Refused(400, "Enter the letters and digits of the plate.")
                engine.flagPlate(text, json.optString("note").trim().take(60))
                exchange.done()
            }
            "POST /pairing" -> {
                desk.open()
                exchange.done()
            }
            "POST /updates/check" -> {
                updates.check()
                exchange.done()
            }
            "POST /updates/install" -> {
                updates.install()
                exchange.done()
            }
            "POST /cameras/find" -> exchange.send(JSONObject().put("found", cameraDesk.find()))
            "POST /cameras" -> exchange.send(JSONObject().put("message", cameraDesk.add(JSONObject(exchange.text()))))
            "PUT /detection" -> {
                val new = DetectionSettings.from(JSONObject(exchange.text()))
                // Flagged plates have their own place on the page.
                engine.changeDetection(new.copy(flaggedPlates = config.detection.flaggedPlates))
                exchange.done()
            }
            "PUT /storage" -> {
                val json = JSONObject(exchange.text())
                val new = StorageSettings.from(json, config.storage)
                if (new.limitGb < 1 || new.spareLimitGb < 1) throw Refused(400, "The limit must be at least 1 GB.")
                for (folder in listOf(new.folder, new.spare).filter { it.isNotEmpty() }) {
                    if (!File(folder).isAbsolute) throw Refused(400, "Enter the whole folder, such as D:\\Cameras.")
                }
                if (new.spare.isNotEmpty() && File(new.spare).canonicalFile == File(new.folder).canonicalFile) {
                    throw Refused(400, "The spare folder must be another one, best on another drive.")
                }
                tell { engine.changeStorage(new) }
                exchange.done()
            }
            "PUT /cloud" -> {
                val json = JSONObject(exchange.text())
                tell { engine.changeCloud(CloudSettings.from(json), secrets(json)) }
                exchange.done()
            }
            "DELETE /cloud" -> {
                engine.forgetCloud()
                exchange.done()
            }
            "POST /cloud/sign-in" -> {
                val json = JSONObject(exchange.text())
                val new = tell { CloudSettings.from(json) }
                exchange.send(JSONObject().put("address", tell { rclone.signIn(new.kind, new.values, secrets(json)) }))
            }
            "PUT /mail", "POST /mail/test" -> {
                val entered = MailSettings.from(JSONObject(exchange.text()))
                // A password that was saved must not go to another server that someone at this PC enters.
                val new = if (entered.password.isEmpty() && entered.sameAccount(config.mail)) entered.copy(password = config.mail.password) else entered
                if (path == "/mail/test") {
                    tell { new.send(Letter("IP Camera Server: test", "Emails from the PC arrive here.\n")) }
                } else {
                    if (new.on) tell { new.check() }
                    engine.changeMail(new)
                }
                exchange.done()
            }
            else -> {
                val camera = Regex("/cameras/([^/]+)/(settings|picture|live|now|watching)").matchEntire(path)?.destructured
                when {
                    exchange.requestMethod == "DELETE" && path.startsWith("/phones/") -> {
                        config.removePhone(path.removePrefix("/phones/"))
                        exchange.done()
                    }
                    exchange.requestMethod == "DELETE" && path.startsWith("/plates/") -> {
                        engine.unflagPlate(path.removePrefix("/plates/"))
                        exchange.done()
                    }
                    exchange.requestMethod == "PUT" && path.startsWith("/sightings/") -> {
                        flag(path.removePrefix("/sightings/"), JSONObject(exchange.text()).getBoolean("flagged"))
                        exchange.done()
                    }
                    exchange.requestMethod == "GET" && path.startsWith("/converted/") -> converted(exchange, path)
                    camera == null -> common(exchange)
                    exchange.requestMethod == "PUT" && camera.component2() == "watching" -> {
                        cameraDesk.watch(camera.component1(), JSONObject(exchange.text()))
                        exchange.done()
                    }
                    exchange.requestMethod == "GET" && camera.component2() == "now" -> exchange.send(now(camera.component1()))
                    exchange.requestMethod == "GET" && camera.component2() == "live" -> live(exchange, camera.component1())
                    exchange.requestMethod == "PUT" && camera.component2() == "settings" ->
                        exchange.send(JSONObject().put("message", cameraDesk.change(camera.component1(), JSONObject(exchange.text()))))
                    exchange.requestMethod == "GET" && camera.component2() == "picture" ->
                        exchange.sendBytes(engine.preview(camera.component1()) ?: throw Refused(404, "There is no picture now."), "image/jpeg")
                    else -> throw Refused(405, "Not possible.")
                }
            }
        }
    }

    /** The camera's video, as pictures that each replace the last. */
    private fun live(exchange: HttpExchange, id: String) {
        exchange.responseHeaders.set("Content-Type", "multipart/x-mixed-replace; boundary=${Ffmpeg.LIVE_BOUNDARY}")
        exchange.responseHeaders.set("Cache-Control", "no-store")
        var begun = false
        try {
            engine.live(id, exchange.query()["sharp"] == "1") { bytes, count ->
                if (!begun) exchange.sendResponseHeaders(200, 0)
                begun = true
                exchange.responseBody.write(bytes, 0, count)
                exchange.responseBody.flush()
            }
        } catch (e: IOException) {
            if (!begun) throw Refused(503, e.message.orEmpty())
        }
    }

    private fun now(id: String): JSONObject {
        val state = engine.states().find { it.id == id } ?: throw Refused(404, "No such camera.")
        val found = engine.objects(id)
        fun boxes(objects: List<Detected>, counts: Boolean) = objects.map {
            JSONObject().put("name", it.name).put("score", Math.round(it.score * 100)).put("counts", counts)
                .put("box", JSONArray(listOf(it.left, it.top, it.right, it.bottom).map { edge -> Math.round(edge * 1_000) }))
        }
        return JSONObject().put("state", state.state).put("recording", state.recording).put("looking", found != null)
            .put("objects", JSONArray(boxes(found?.counting.orEmpty(), true) + boxes(found?.outside.orEmpty(), false)))
    }

    private fun export(json: JSONObject): String {
        val from = json.getLong("from")
        val to = json.getLong("to")
        val convert = json.optBoolean("convert")
        val most = if (convert) MOST_CONVERTED_MINUTES else MOST_EXPORTED_MINUTES
        if (to <= from) throw Refused(400, "The end must be after the start.")
        if (to - from > most * 60_000L) throw Refused(400, "Choose at most $most minutes at a time.")
        val files = library().files(json.getString("camera"), from, to)
        if (files.isEmpty()) throw Refused(404, "Nothing was recorded then, or it was deleted.")
        return tell { engine.exports.make(files, from, to, convert) }
    }

    private fun converted(exchange: HttpExchange, path: String) {
        val (id, start) = Regex("/converted/([A-Za-z0-9-]{1,64})/(\\d{1,15})").matchEntire(path)?.destructured ?: throw Refused(404, "Not found.")
        val file = library().file(id, start.toLong()) ?: throw Refused(404, "It was deleted.")
        exchange.sendFile(tell { engine.exports.playable(file, id, start.toLong()) }, "video/mp4")
    }

    /** Flagging the picture of a plate flags the plate, wherever it is seen. A face is not recognised, so only the picture is kept. */
    private fun flag(id: String, flagged: Boolean) {
        val shelves = library()
        val sighting = id.toLongOrNull()?.let(shelves::sighting) ?: throw Refused(404, "It was deleted.")
        when {
            sighting.kind != ServerSighting.PLATE -> shelves.flag(flagged) { it.id == sighting.id }
            flagged -> engine.flagPlate(sighting.text, config.detection.flagged(sighting.text)?.second.orEmpty())
            else -> engine.unflagPlate(sighting.text)
        }
    }

    /** Passes on words that are meant for the user. */
    private fun <T> tell(action: () -> T): T = try {
        action()
    } catch (e: IOException) {
        throw Refused(400, e.message.orEmpty())
    }

    private fun secrets(json: JSONObject): Map<String, String> =
        json.optJSONObject("secrets")?.let { all -> all.keySet().associateWith { all.getString(it) } }.orEmpty()

    private fun setup() = JSONObject()
        .put("addresses", JSONArray(addresses()))
        .put("code", desk.current()?.first ?: "")
        .put("codeSeconds", desk.current()?.second ?: 0)
        .put(
            "phones",
            JSONArray(config.phones.map { JSONObject().put("id", it.id).put("name", it.name).put("added", it.added) }),
        )
        .put("cameras", cameraDesk.list())
        .put("choices", cameraDesk.choices())
        .put("updates", updates.toJson())
        .put("storage", config.storage.toJson())
        .put("storageProblem", engine.shelves.problem ?: "")
        .put("cloud", config.cloud.toJson())
        .put("cloudConnected", rclone.connected)
        .put("cloudSignIn", rclone.signInState)
        .put("cloudWaiting", engine.outbox.waiting)
        .put("cloudMissed", engine.outbox.missed)
        .put("cloudProblem", engine.outbox.problem ?: "")
        .put("mail", config.mail.toJson(withPassword = false))
        .put("mailProblem", engine.mailer.problem ?: "")
        .put("detection", config.detection.toJson())
        .put("pictureMs", Math.round(engine.pictureMs))
        .put("modelProblem", engine.modelProblem ?: "")

    /** What phones and the page can both do. */
    private fun common(exchange: HttpExchange) {
        val parts = exchange.requestURI.path.trim('/').split('/')
        val query = exchange.query()
        val method = exchange.requestMethod
        fun number(key: String) = query[key]?.toLongOrNull() ?: throw Refused(400, "$key is missing.")
        when (parts[0]) {
            "state" -> exchange.send(state())
            "cameras" -> {
                val id = parts.getOrNull(1)?.takeIf(::isId) ?: throw Refused(404, "No such camera.")
                when (method) {
                    "PUT" -> {
                        val camera = cameraFrom(JSONObject(exchange.text()))
                        if (camera.id != id) throw Refused(400, "The camera has another number.")
                        if (config.cameras.any { it.id != id && CameraDesk.isOwn(it.id) && it.samePlace(camera) }) {
                            throw Refused(409, "The PC already records this camera, because it was added on the PC's page. Remove it there first.")
                        }
                        config.putCamera(camera)
                    }
                    "DELETE" -> config.removeCamera(id)
                    else -> throw Refused(405, "Not possible.")
                }
                engine.sync()
                exchange.done()
            }
            "events" -> events(exchange, method, parts.drop(1), query)
            "exports" -> when (method) {
                "POST" -> exchange.send(JSONObject().put("id", export(JSONObject(exchange.text()))))
                "GET" -> exchange.sendFile(engine.exports.file(parts.getOrNull(1).orEmpty()), "video/mp4", query["name"])
                else -> throw Refused(405, "Not possible.")
            }
            "sightings" -> sightings(exchange, method, parts.drop(1), query)
            "recordings" -> {
                val shelf = library()
                val id = parts.getOrNull(1)?.takeIf(::isId) ?: throw Refused(404, "No such camera.")
                val start = parts.getOrNull(2)
                if (start == null) {
                    val list = shelf.segments(id, number("from"), number("to"))
                    exchange.send(JSONArray(list.map { JSONArray(listOf(it.start, it.end)) }).toString())
                } else if (start == "marks") {
                    exchange.sendBytes(shelf.marks(id, number("from"), number("to")).toByteArray(), "text/plain; charset=utf-8")
                } else {
                    exchange.sendFile(start.toLongOrNull()?.let { shelf.file(id, it) }, "video/mp4")
                }
            }
            else -> throw Refused(404, "Not found.")
        }
    }

    private fun events(exchange: HttpExchange, method: String, parts: List<String>, query: Map<String, String>) {
        val shelf = library()
        val id = parts.getOrNull(0)?.let { it.toLongOrNull() ?: throw Refused(404, "Not found.") }
        if (id != null) {
            when {
                method == "DELETE" -> {
                    shelf.holding(id)?.deleteEvent(id)
                    exchange.done()
                }
                parts.getOrNull(1) == "photo" -> exchange.sendFile(shelf.holding(id)?.photo(id), "image/jpeg")
                parts.getOrNull(1) == "clip" -> exchange.sendFile(shelf.holding(id)?.clip(id), "video/mp4")
                else -> exchange.send((shelf.event(id) ?: throw Refused(404, "It was deleted.")).toJson())
            }
            return
        }
        val after = query["after"]?.toLongOrNull()
        val list: List<ServerEvent>
        if (after != null) {
            val wait = (query["wait"]?.toLongOrNull() ?: 0).coerceIn(0, MOST_WAIT_SECONDS)
            // A phone that has just been paired starts from now.
            list = if (after < 0) emptyList() else shelf.news(after, wait * 1_000)
        } else {
            list = shelf.events(query["camera"], query["from"]?.toLongOrNull() ?: 0, query["to"]?.toLongOrNull() ?: Long.MAX_VALUE)
        }
        val last = maxOf(list.maxOfOrNull { it.id } ?: 0, if (after != null && after > 0) after else shelf.lastEvent)
        exchange.send(JSONObject().put("last", last).put("events", JSONArray(list.map { it.toJson() })))
    }

    /** Faces and plates. */
    private fun sightings(exchange: HttpExchange, method: String, parts: List<String>, query: Map<String, String>) {
        val all = library()
        val id = parts.getOrNull(0)?.let { it.toLongOrNull() ?: throw Refused(404, "Not found.") }
        when {
            id != null && method == "DELETE" -> all.deleteSighting(id)
            id != null -> return exchange.sendFile(all.sightingPhoto(id), "image/jpeg")
            method == "DELETE" -> all.deleteSightings(query["kind"] ?: throw Refused(400, "kind is missing."))
            else -> {
                val list = all.sightings(query["kind"], query["text"].orEmpty(), MOST_SIGHTINGS, query["flagged"] == "1")
                return exchange.send(JSONObject().put("sightings", JSONArray(list.map { it.toJson() })))
            }
        }
        exchange.done()
    }

    private fun library(): Shelves {
        val shelves = engine.shelves
        if (shelves.active == null) throw Refused(503, shelves.problem ?: "The storage is not ready.")
        return shelves
    }

    private fun state() = JSONObject()
        .put("name", name)
        .put("version", version)
        .put(
            "cameras",
            JSONArray(
                engine.states().map {
                    JSONObject().put("id", it.id).put("name", it.name).put("state", it.state)
                        .put("recording", it.recording).put("detecting", it.detecting)
                },
            ),
        )
        .put("usedBytes", engine.shelves.usedBytes)
        .put("limitBytes", config.storage.let { it.limitGb + if (it.spare.isEmpty()) 0 else it.spareLimitGb } * Engine.GIGABYTE)
        .put("problem", engine.problem ?: "")

    /** Where phones at home can reach this PC. */
    private fun addresses(): List<String> = NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback && !it.isVirtual }
        .flatMap { it.inetAddresses.toList() }
        .filter { it.isSiteLocalAddress && it.address.size == 4 }
        .mapNotNull { it.hostAddress }
        // Virtual machines and such use the others more often.
        .sortedByDescending { it.startsWith("192.168.") }

    override fun close() {
        servers.forEach { it.stop(0) }
        threads.shutdownNow()
    }

    companion object {
        const val PAGE_PORT = 8780
        val VERSION = resource("version.txt").toString(Charsets.UTF_8).trim()
        private const val MOST_WAIT_SECONDS = 15 * 60L
        private const val MOST_SIGHTINGS = 200
        private const val MOST_EXPORTED_MINUTES = 240
        private const val MOST_CONVERTED_MINUTES = 60
        private const val MOST_REQUEST = 200_000

        /** Camera numbers become folder names. */
        private fun isId(text: String) = Regex("[A-Za-z0-9-]{1,64}").matches(text)

        private fun HttpExchange.text(): String {
            val bytes = requestBody.readNBytes(MOST_REQUEST + 1)
            if (bytes.size > MOST_REQUEST) throw Refused(413, "The request is too long.")
            return bytes.toString(Charsets.UTF_8)
        }

        private fun HttpExchange.query(): Map<String, String> = requestURI.rawQuery.orEmpty().split('&').filter { '=' in it }
            .associate { it.substringBefore('=') to URLDecoder.decode(it.substringAfter('='), Charsets.UTF_8) }

        private fun HttpExchange.send(json: JSONObject) = send(json.toString())

        private fun HttpExchange.send(json: String) = sendBytes(json.toByteArray(), "application/json")

        private fun HttpExchange.done() = send("{}")

        private fun HttpExchange.sendBytes(bytes: ByteArray, type: String, status: Int = 200) {
            responseHeaders.set("Content-Type", type)
            responseHeaders.set("Cache-Control", "no-store")
            responseHeaders.set("X-Content-Type-Options", "nosniff")
            sendResponseHeaders(status, bytes.size.toLong())
            responseBody.write(bytes)
        }

        private fun HttpExchange.fail(status: Int, message: String) {
            // Fails if the answer has already begun.
            runCatching { sendBytes(JSONObject().put("error", message).toString().toByteArray(), "application/json", status) }
        }

        /** Sends a file, or the part that a player asked for. */
        private fun HttpExchange.sendFile(file: File?, type: String, name: String? = null) {
            if (file == null || !file.isFile) throw Refused(404, "It was deleted.")
            RandomAccessFile(file, "r").use { input ->
                val size = input.length()
                val range = parseRange(requestHeaders.getFirst("Range"), size)
                responseHeaders.set("Content-Type", type)
                responseHeaders.set("Accept-Ranges", "bytes")
                if (name != null) {
                    // Saves it under this name instead of showing it.
                    val encoded = URLEncoder.encode(name, Charsets.UTF_8).replace("+", "%20")
                    responseHeaders.set("Content-Disposition", "attachment; filename*=UTF-8''$encoded")
                }
                responseHeaders.set("Cache-Control", "no-store")
                if (range != null && range.isEmpty()) {
                    responseHeaders.set("Content-Range", "bytes */$size")
                    sendResponseHeaders(416, -1)
                    return
                }
                val part = range ?: (0 until size)
                if (range != null) responseHeaders.set("Content-Range", "bytes ${part.first}-${part.last}/$size")
                var left = part.last - part.first + 1
                // Here, 0 would mean that the length is not known.
                sendResponseHeaders(if (range != null) 206 else 200, if (left == 0L) -1 else left)
                input.seek(part.first)
                val buffer = ByteArray(64 * 1024)
                while (left > 0) {
                    val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                    if (count < 0) break
                    responseBody.write(buffer, 0, count)
                    left -= count
                }
            }
        }

        /** Reads `bytes=0-99`, `bytes=100-` or `bytes=-100`. Null means the whole file, and an empty range a wrong one. */
        fun parseRange(header: String?, size: Long): LongRange? {
            val match = Regex("""bytes=(\d*)-(\d*)""").matchEntire(header ?: return null) ?: return null
            val (first, last) = match.destructured.toList().map { it.toLongOrNull() }
            return when {
                first != null -> if (first >= size) LongRange.EMPTY else first..minOf(last ?: Long.MAX_VALUE, size - 1)
                last != null -> if (last == 0L) LongRange.EMPTY else (size - last).coerceAtLeast(0) until size
                else -> null
            }
        }
    }
}
