package com.bobsdevattic.ipcamera.server

import java.time.LocalDateTime
import java.time.format.DateTimeFormatter

private val TIME = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss")

/** Writes to the service's log file. */
fun log(text: String, error: Throwable? = null) {
    println("${LocalDateTime.now().format(TIME)} $text" + if (error == null) "" else ": ${redact(error.toString())}")
}

/** Leaves out addresses, which can hold a camera's login. */
fun redact(text: String): String = text.replace(Regex("[A-Za-z]+://\\S+"), "(address)")
