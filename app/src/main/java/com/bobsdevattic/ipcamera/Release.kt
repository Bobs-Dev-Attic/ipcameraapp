package com.bobsdevattic.ipcamera

/** The CI workflow tags each release `build-N`, where N is the APK's versionCode. */
fun buildNumber(tag: String): Int? =
    if (tag.startsWith("build-")) tag.removePrefix("build-").toIntOrNull() else null
