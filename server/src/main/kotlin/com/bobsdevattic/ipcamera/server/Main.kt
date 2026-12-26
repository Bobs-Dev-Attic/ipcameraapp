package com.bobsdevattic.ipcamera.server

import java.io.File
import kotlin.system.exitProcess

/** Starts the server. The only argument is the folder for its settings, and for recordings unless another is chosen. */
fun main(arguments: Array<String>) {
    // Slow or broken requests must not keep threads busy for good.
    System.setProperty("sun.net.httpserver.maxReqTime", "30")
    System.setProperty("java.awt.headless", "true")
    val data = File(arguments.firstOrNull() ?: "data").absoluteFile
    try {
        data.mkdirs()
        val config = Config(File(data, "config.json"), File(data, "video"))
        val ffmpeg = Ffmpeg(File(System.getProperty("ipcamera.ffmpeg") ?: error("ipcamera.ffmpeg is not set")))
        val models = ModelFolder(File(System.getProperty("ipcamera.models") ?: error("ipcamera.models is not set")))
        val senses = Senses(Eyes(models), Ears(models), Closeups(models))
        val rclone = Rclone(File(System.getProperty("ipcamera.rclone") ?: error("ipcamera.rclone is not set")), File(data, "cloud.conf"))
        val engine = Engine(config, ffmpeg, senses, rclone, File(data, "outbox.jsonl"))
        val updates = Updates(Web.VERSION, System.getProperty("ipcamera.update")?.let(::File))
        val web = Web(config, engine, rclone, Identity.load(File(data, "identity.p12")), updates)
        Runtime.getRuntime().addShutdownHook(
            Thread {
                updates.close()
                web.close()
                engine.close()
            },
        )
        web.start()
        engine.start()
        updates.start()
        log("Ready. Open http://localhost:${Web.PAGE_PORT} on this PC.")
    } catch (e: Exception) {
        log("The server could not start", e)
        exitProcess(1)
    }
}
