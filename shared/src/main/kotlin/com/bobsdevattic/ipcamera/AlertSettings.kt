package com.bobsdevattic.ipcamera

/** Whether a camera's detections send an alert to this phone. */
data class AlertSettings(
    val on: Boolean = false,
    /** Seconds before the camera's next alert. */
    val wait: Int = 60,
)
