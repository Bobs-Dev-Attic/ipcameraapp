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
        val engine = Engine(config, ffmpeg, Eyes(), Ears())
        val web = Web(config, engine, Identity.load(File(data, "identity.p12")))
        Runtime.getRuntime().addShutdownHook(
            Thread {
                web.close()
                engine.close()
            },
        )
        web.start()
        engine.start()
        log("Ready. Open http://localhost:${Web.PAGE_PORT} on this PC.")
    } catch (e: Exception) {
        log("The server could not start", e)
        exitProcess(1)
    }
}
