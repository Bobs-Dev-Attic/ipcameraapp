package com.bobsdevattic.ipcamera

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext

/** [detectCamera] off the main thread. It ends early when the caller does. */
suspend fun autoDetect(
    draft: Camera,
    ports: List<Int> = listOf(draft.port, Camera.DEFAULT_PORT, 8554).distinct(),
): AutoDetected = withContext(Dispatchers.IO) { detectCamera(draft, ports) { ensureActive() } }
