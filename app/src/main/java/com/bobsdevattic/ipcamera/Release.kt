package com.bobsdevattic.ipcamera

/** The version shown in the app, such as `Version 0.1.0 (build 7)`. */
val versionLabel = "Version ${BuildConfig.VERSION_NAME} (build ${BuildConfig.VERSION_CODE})"

/** The CI workflow tags each release `build-N`, where N is the APK's versionCode. */
fun buildNumber(tag: String): Int? =
    if (tag.startsWith("build-")) tag.removePrefix("build-").toIntOrNull() else null
