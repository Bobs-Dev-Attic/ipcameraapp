package com.bobsdevattic.ipcamera

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.graphics.BitmapFactory
import android.net.ConnectivityManager
import android.net.Network
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import java.io.IOException
import java.time.LocalTime
import javax.net.ssl.HttpsURLConnection
import kotlin.concurrent.thread

/**
 * Shows the PC's alerts while the app is closed. It keeps a connection open on which nothing is sent until something
 * happens, so the phone can sleep in between. A message that arrives wakes it up.
 */
class PcAlertService : Service() {
    private val lock = Object()
    private var listener: Thread? = null

    @Volatile
    private var stopped = false

    @Volatile
    private var open: HttpsURLConnection? = null

    /** When the PC last answered. */
    @Volatile
    private var answeredAt = 0L

    /** Set to try again at once. */
    private var kicked = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        // The old connection may be dead without anyone noticing.
        override fun onAvailable(network: Network) = kick()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        getSystemService(ConnectivityManager::class.java).registerDefaultNetworkCallback(networkCallback)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            ServiceCompat.startForeground(this, NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        } catch (_: IllegalStateException) {
            // Android restarted the service at a time it does not allow it to run.
            stopSelf()
            return START_NOT_STICKY
        }
        if (!wanted() || intent == null && CrashReports.looping(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (listener == null) {
            listener = thread(name = "pc alerts") { listen() }
        } else if (intent?.action != ACTION_CHECK || SystemClock.elapsedRealtime() - answeredAt > (WAIT_SECONDS + 60) * 1_000L) {
            kick()
        }
        checkLater()
        return START_STICKY
    }

    override fun onDestroy() {
        stopped = true
        getSystemService(ConnectivityManager::class.java).unregisterNetworkCallback(networkCallback)
        getSystemService(AlarmManager::class.java).cancel(check())
        kick()
        state = null
        super.onDestroy()
    }

    /** Drops the connection and makes a new one. */
    private fun kick() {
        synchronized(lock) {
            kicked = true
            lock.notifyAll()
        }
        // Closing uses the network, which the main thread may not.
        open?.let { old -> thread { old.disconnect() } }
    }

    /** The phone's clock for waiting stands still while it sleeps, so an alarm looks whether the connection still works. */
    private fun checkLater() = getSystemService(AlarmManager::class.java).setAndAllowWhileIdle(
        AlarmManager.ELAPSED_REALTIME_WAKEUP,
        SystemClock.elapsedRealtime() + CHECK_MS,
        check(),
    )

    private fun check(): PendingIntent = PendingIntent.getService(
        this,
        3,
        Intent(this, PcAlertService::class.java).setAction(ACTION_CHECK),
        PendingIntent.FLAG_IMMUTABLE,
    )

    private fun listen() {
        var failures = 0
        while (!stopped) {
            synchronized(lock) { kicked = false }
            val client = Pc.client ?: return
            try {
                val (last, events) = client.news(Pc.seen, if (failures == 0 && state == CONNECTED) WAIT_SECONDS else 0) { open = it }
                answeredAt = SystemClock.elapsedRealtime()
                failures = 0
                set(CONNECTED)
                if (events.isNotEmpty()) awake { events.forEach { show(client, it) } }
                Pc.seen = last
                continue
            } catch (e: NotPaired) {
                set(e.message)
                return
            } catch (e: WrongServer) {
                set(e.message)
            } catch (_: IOException) {
                // Not if the connection was only made anew.
                if (!synchronized(lock) { kicked }) set("the PC does not answer")
            } catch (e: Exception) {
                set("failed: ${e.javaClass.simpleName}")
            } finally {
                open = null
            }
            val pause = (FIRST_RETRY_MS shl failures.coerceAtMost(6)).coerceAtMost(LAST_RETRY_MS)
            failures++
            synchronized(lock) {
                if (!kicked && !stopped) lock.wait(pause)
                // The phone may have come home.
                if (kicked) failures = failures.coerceAtMost(1)
            }
        }
    }

    /** Keeps the phone from falling asleep again before the photo is there. */
    private fun awake(task: () -> Unit) {
        val wakeLock = getSystemService(PowerManager::class.java)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "ipcamera:alert").apply { acquire(30_000) }
        try {
            task()
        } finally {
            if (wakeLock.isHeld) wakeLock.release()
        }
    }

    private fun show(client: ServerClient, event: ServerEvent) {
        // What was missed while the phone was away is in the recordings.
        val old = System.currentTimeMillis() - event.time > OLD_MS
        if (!event.alert || old || QuietHours.load(this).isQuiet(LocalTime.now())) return
        val photo = runCatching { client.photo(event.id).let { BitmapFactory.decodeByteArray(it, 0, it.size) } }.getOrNull()
        Alerts.show(this, event.cameraId, "${event.camera}: ${event.message}", photo, AlertTarget(event.cameraId, event.localTime, event.id))
    }

    private fun set(new: String?) {
        if (stopped || state == new) return
        state = new
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION, notification())
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Connection to the PC", NotificationManager.IMPORTANCE_MIN),
        )
        val open = PendingIntent.getActivity(
            this,
            4,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_desktop_windows)
            .setContentTitle("Alerts from the PC")
            .setContentText(state?.replaceFirstChar { it.uppercase() } ?: "Connecting")
            .setContentIntent(open)
            .setOngoing(true)
            .setGroup(CHANNEL)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        /** What the connection is doing, in words, or null if it is off. */
        var state by mutableStateOf<String?>(null)
            private set
        const val CONNECTED = "connected"
        private const val ACTION_CHECK = "check"
        private const val WAIT_SECONDS = 14 * 60
        private const val CHECK_MS = 15 * 60_000L
        private const val FIRST_RETRY_MS = 10_000L
        private const val LAST_RETRY_MS = 10 * 60_000L
        private const val OLD_MS = 10 * 60_000L
        private const val CHANNEL = "pc"
        private const val NOTIFICATION = 2

        private fun wanted() = Pc.client != null && Pc.alerts

        /** Starts or stops it to match the settings. */
        fun sync(context: Context) {
            val intent = Intent(context, PcAlertService::class.java)
            if (!wanted()) {
                context.stopService(intent)
                return
            }
            try {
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
}
