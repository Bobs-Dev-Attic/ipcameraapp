package com.bobsdevattic.ipcamera

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat

/** Starts and stops background recording, and tells the screens what it is doing. */
object Watch {
    var running by mutableStateOf(false)
    val status = mutableStateMapOf<String, RecorderStatus>()

    /** What each camera being watched is doing, in words. */
    val states = mutableStateMapOf<String, String>()

    /** Whether [camera] is being recorded in the background right now, rather than only meant to be. */
    fun covers(camera: Camera): Boolean =
        camera.watched && running && (states[camera.id] == CameraWatcher.WATCHING || states[camera.id] == RECORDING)

    const val RECORDING = "recording"

    /** Makes the service match the cameras that are set to record in the background. */
    fun sync(context: Context, cameras: List<Camera>) {
        val intent = Intent(context, WatchService::class.java)
        if (cameras.none { it.watched }) {
            context.stopService(intent)
            return
        }
        try {
            // Allowed while the app is open. The other way crashes the app if the phone is too busy
            // for the service to show its notification within a few seconds.
            context.startService(intent)
        } catch (_: IllegalStateException) {
            try {
                ContextCompat.startForegroundService(context, intent)
            } catch (_: IllegalStateException) {
                // Android refused a start from the background. Opening the app starts it.
            }
        }
    }
}

/** Starts background recording again after the phone restarts or the app is updated. */
class RestartReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Intent.ACTION_BOOT_COMPLETED && intent.action != Intent.ACTION_MY_PACKAGE_REPLACED) return
        Watch.sync(context, CameraStore(context.applicationContext).load())
    }
}

/** Keeps watching cameras while the app is closed, with the notification Android requires. */
class WatchService : Service() {
    private val watchers = mutableMapOf<String, CameraWatcher>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        try {
            ServiceCompat.startForeground(
                this,
                NOTIFICATION,
                notification(),
                ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE,
            )
        } catch (_: IllegalStateException) {
            // Android restarted the service at a time it does not allow it to run.
            stopSelf()
            return START_NOT_STICKY
        }
        // Only the app itself starts this with an intent. Otherwise Android is bringing it back.
        if (intent == null && CrashReports.looping(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        val wanted = CameraStore(applicationContext).load().filter { it.watched }.associateBy { it.id }
        if (wanted.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        hold()
        Watch.running = true
        watchers.filter { (id, watcher) -> wanted[id] != watcher.camera }.keys.forEach(::drop)
        for ((id, camera) in wanted) {
            if (id in watchers) continue
            Watch.states[id] = "connecting"
            watchers[id] = CameraWatcher(applicationContext, camera) { state, recorder ->
                Watch.states[id] = recorder.problem ?: if (recorder.recording) Watch.RECORDING else state
                Watch.status[id] = recorder
                show()
            }
        }
        show()
        return START_STICKY
    }

    override fun onDestroy() {
        watchers.keys.toList().forEach(::drop)
        Watch.running = false
        wakeLock?.release()
        wifiLock?.release()
        super.onDestroy()
    }

    private fun drop(id: String) {
        watchers.remove(id)?.stop()
        Watch.states.remove(id)
        Watch.status.remove(id)
    }

    /** Keeps the processor and Wi-Fi awake with the screen off. */
    @SuppressLint("WakelockTimeout") // Meant to last as long as the service.
    private fun hold() {
        if (wakeLock != null) return
        wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ipcamera:watch").apply { acquire() }
        @Suppress("DEPRECATION") // Its replacement only works with the screen on.
        wifiLock = applicationContext.getSystemService(WifiManager::class.java)
            .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "ipcamera:watch").apply { acquire() }
    }

    private fun show() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Background recording", NotificationManager.IMPORTANCE_LOW),
        )
        val lines = watchers.values.map { "${it.camera.name}: ${Watch.states[it.camera.id]}" }
        val open = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this,
            1,
            Intent(this, WatchService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_center_focus_strong)
            .setContentTitle("Watching for objects")
            .setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open)
            .addAction(R.drawable.ic_stop, "Stop", stop)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private companion object {
        const val ACTION_STOP = "stop"
        const val CHANNEL = "watch"
        const val NOTIFICATION = 1
    }
}
