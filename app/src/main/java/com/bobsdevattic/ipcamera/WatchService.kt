package com.bobsdevattic.ipcamera

import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.BatteryManager
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.time.LocalDateTime
import java.time.LocalTime
import java.util.concurrent.FutureTask
import kotlin.concurrent.thread

/** Starts and stops background recording, and tells the screens what it is doing. */
object Watch {
    var running by mutableStateOf(false)
    val status = mutableStateMapOf<String, RecorderStatus>()

    /** Why watching is paused to save the battery, or null. */
    var paused by mutableStateOf<String?>(null)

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
        PcAlertService.sync(context)
    }
}

/**
 * Keeps watching cameras while the app is closed, with the notification Android requires. While
 * [BatterySettings] say to pause, it stays but lets the phone sleep.
 */
class WatchService : Service() {
    private val main = Handler(Looper.getMainLooper())
    private val watchers = mutableMapOf<String, CameraWatcher>()
    private var wanted = emptyMap<String, Camera>()
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    /** The Wi-Fi and cable networks the phone is on. */
    private val networks = mutableSetOf<Network>()

    /** No camera answers on the current network. */
    private var away = false
    private var asking = false
    private var destroyed = false

    /** When a camera last worked, or got a new chance to. */
    private var lastSeen = 0L

    private val reviewing = Runnable { review() }
    private val checking = Runnable { checkCameras() }

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            networks.add(network)
            away = false
            lastSeen = SystemClock.elapsedRealtime()
            reviewSoon()
        }

        override fun onLost(network: Network) {
            networks.remove(network)
            reviewSoon()
        }
    }
    private val powerReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) = reviewSoon()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val request = NetworkRequest.Builder()
            .addTransportType(NetworkCapabilities.TRANSPORT_WIFI)
            .addTransportType(NetworkCapabilities.TRANSPORT_ETHERNET)
            // Cameras may be on a network without internet.
            .removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
            .build()
        getSystemService(ConnectivityManager::class.java).registerNetworkCallback(request, networkCallback, main)
        val power = IntentFilter(Intent.ACTION_POWER_CONNECTED).apply { addAction(Intent.ACTION_POWER_DISCONNECTED) }
        ContextCompat.registerReceiver(this, powerReceiver, power, ContextCompat.RECEIVER_NOT_EXPORTED)
    }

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
        wanted = CameraStore(applicationContext).load().filter { it.watched }.associateBy { it.id }
        if (wanted.isEmpty()) {
            stopSelf()
            return START_NOT_STICKY
        }
        Watch.running = true
        review()
        // The app was opened, or it is time to look again.
        if (away && isTime()) askCameras()
        return START_STICKY
    }

    override fun onDestroy() {
        destroyed = true
        main.removeCallbacksAndMessages(null)
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        unregisterReceiver(powerReceiver)
        getSystemService(AlarmManager::class.java).cancel(lookAgain())
        watchers.keys.toList().forEach(::drop)
        Watch.states.clear()
        Watch.paused = null
        Watch.running = false
        release()
        super.onDestroy()
    }

    private fun pauseReason(): String? {
        val battery = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        // Plugged in counts, because a full battery is no longer charging.
        val plugged = (battery?.getIntExtra(BatteryManager.EXTRA_PLUGGED, 0) ?: 0) != 0
        return BatterySettings.load(this).pauseReason(LocalTime.now(), plugged, networks.isNotEmpty(), away)
    }

    /** Goes on at once, but waits a little before pausing, as Wi-Fi may only be switching access points. */
    private fun reviewSoon() {
        main.removeCallbacks(reviewing)
        if (pauseReason() == null) review() else main.postDelayed(reviewing, PAUSE_DELAY_MS)
    }

    private fun review() {
        main.removeCallbacks(reviewing)
        if (wanted.isEmpty()) return
        val reason = pauseReason()
        val resumed = Watch.paused != null && reason == null
        Watch.paused = reason
        Watch.states.keys.retainAll(wanted.keys)
        if (reason != null) {
            main.removeCallbacks(checking)
            watchers.keys.toList().forEach(::drop)
            wanted.keys.forEach { Watch.states[it] = reason }
            waitForStart()
            release()
        } else {
            hold()
            val onlyMotion = BatterySettings.load(this).onlyMotion
            watchers.filter { (id, watcher) -> wanted[id] != watcher.camera || watcher.onlyMotion != onlyMotion }
                .keys.forEach(::drop)
            if (resumed || watchers.isEmpty()) lastSeen = SystemClock.elapsedRealtime()
            wanted.filterKeys { it !in watchers }.forEach { (id, camera) -> watch(id, camera, onlyMotion) }
            main.removeCallbacks(checking)
            main.postDelayed(checking, CHECK_MS)
        }
        show()
    }

    private fun watch(id: String, camera: Camera, onlyMotion: Boolean) {
        Watch.states[id] = "connecting"
        watchers[id] = CameraWatcher(applicationContext, camera, onlyMotion) { state, recorder ->
            Watch.states[id] = recorder.problem ?: if (recorder.recording) Watch.RECORDING else state
            Watch.status[id] = recorder
            show()
        }
    }

    /** Notices that the phone is on some other Wi-Fi, where the cameras are not. */
    private fun checkCameras() {
        // The scheduled time may be over.
        if (!isTime()) {
            review()
            return
        }
        val now = SystemClock.elapsedRealtime()
        if (wanted.values.any(Watch::covers)) lastSeen = now
        if (now - lastSeen > AWAY_MS && BatterySettings.load(this).onlyHome) askCameras()
        main.postDelayed(checking, CHECK_MS)
    }

    /** Finds out whether any camera can be reached, and pauses or goes on accordingly. */
    private fun askCameras() {
        if (asking) return
        asking = true
        // While paused, nothing else keeps the phone awake for the answer.
        val awake = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ipcamera:ask").apply { acquire(ASK_LIMIT_MS) }
        val asked = wanted.values.toList()
        val on = networks.toSet()
        thread(name = "ask") {
            val answers = asked.map { FutureTask { isOpen(it.host, it.port, ASK_TIMEOUT_MS) }.also { task -> thread(name = "ask") { task.run() } } }
                .any { it.get() }
            main.post {
                asking = false
                // An answer about a network the phone has left since then says nothing.
                if (!destroyed && on == networks) {
                    away = !answers
                    review()
                    // Outside the schedule, its own alarm is already set.
                    if (away && Watch.paused != null && isTime()) wakeIn(LOOK_AGAIN_MS)
                }
                if (awake.isHeld) awake.release()
            }
        }
    }

    private fun isTime() = BatterySettings.load(this).isTime(LocalTime.now())

    /** Makes sure that the phone is awake when the schedule starts. */
    private fun waitForStart() {
        if (isTime()) return
        val left = BatterySettings.load(this).untilStart(LocalDateTime.now()).toMillis()
        // The alarm may come late by three quarters of the wait. So the first ones are early, and
        // each sets the next.
        wakeIn(if (left > SHORT_WAIT_MS) left * 4 / 7 else left)
        // On time if the phone happens to be awake.
        main.removeCallbacks(reviewing)
        main.postDelayed(reviewing, left)
    }

    private fun wakeIn(delay: Long) = getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
        AlarmManager.ELAPSED_REALTIME_WAKEUP,
        SystemClock.elapsedRealtime() + delay,
        lookAgain(),
    )

    private fun lookAgain(): PendingIntent = PendingIntent.getService(
        this,
        2,
        Intent(this, WatchService::class.java).setAction(ACTION_LOOK_AGAIN),
        PendingIntent.FLAG_IMMUTABLE,
    )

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

    private fun release() {
        wakeLock?.release()
        wakeLock = null
        wifiLock?.release()
        wifiLock = null
    }

    private fun show() {
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Background recording", NotificationManager.IMPORTANCE_LOW),
        )
        val paused = Watch.paused
        val lines = if (paused != null) {
            listOf(paused.replaceFirstChar { it.uppercase() })
        } else {
            watchers.values.map {
                val id = it.camera.id
                "${it.camera.name}: " + listOfNotNull(Watch.states[id], Watch.status[id]?.note).joinToString(", ")
            }
        }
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
            .setContentTitle(
                when {
                    paused != null -> "Detection is paused"
                    wanted.values.any { it.sounds.active } -> "Watching and listening"
                    wanted.values.none { it.detect } -> "Watching for motion"
                    else -> "Watching for objects"
                },
            )
            .setContentText(lines.joinToString(" · "))
            .setStyle(NotificationCompat.BigTextStyle().bigText(lines.joinToString("\n")))
            .setContentIntent(open)
            .addAction(R.drawable.ic_stop, "Stop", stop)
            .setOngoing(true)
            // Keeps it apart from the alerts.
            .setGroup(CHANNEL)
            .setOnlyAlertOnce(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .build()
    }

    private companion object {
        const val ACTION_STOP = "stop"
        const val ACTION_LOOK_AGAIN = "look again"
        const val PAUSE_DELAY_MS = 10_000L
        const val CHECK_MS = 60_000L
        const val AWAY_MS = 170_000L
        const val LOOK_AGAIN_MS = 15 * 60_000L
        const val SHORT_WAIT_MS = 10 * 60_000L
        const val ASK_TIMEOUT_MS = 3_000
        const val ASK_LIMIT_MS = 15_000L
        const val CHANNEL = "watch"
        const val NOTIFICATION = 1
    }
}
