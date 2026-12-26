package com.bobsdevattic.ipcamera

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.os.Build
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import java.time.LocalDateTime
import java.time.LocalTime

/** When no camera sends alerts. What is detected is still saved. */
data class QuietHours(
    val on: Boolean = false,
    val from: LocalTime = LocalTime.of(22, 0),
    val to: LocalTime = LocalTime.of(7, 0),
) {
    fun isQuiet(time: LocalTime): Boolean = on && from != to && isBetween(time, from, to)

    fun save(context: Context) = prefs(context).edit()
        .putBoolean(ON, on)
        .putInt(FROM, from.toSecondOfDay())
        .putInt(TO, to.toSecondOfDay())
        .apply()

    companion object {
        private const val ON = "quiet"
        private const val FROM = "quietFrom"
        private const val TO = "quietTo"

        private fun prefs(context: Context) = context.getSharedPreferences("alerts", Context.MODE_PRIVATE)

        fun load(context: Context): QuietHours {
            val default = QuietHours()
            val prefs = prefs(context)
            return QuietHours(
                prefs.getBoolean(ON, default.on),
                LocalTime.ofSecondOfDay(prefs.getInt(FROM, default.from.toSecondOfDay()).toLong()),
                LocalTime.ofSecondOfDay(prefs.getInt(TO, default.to.toSecondOfDay()).toLong()),
            )
        }
    }
}

/** What to show after a tap on an alert: the clip or photo from [time], or the live view if that is null. */
data class AlertTarget(
    val cameraId: String,
    val time: LocalDateTime?,
    /** The number of the PC's event, if the alert is from there. */
    val event: Long? = null,
) {
    fun putInto(intent: Intent): Intent =
        intent.putExtra(CAMERA, cameraId).putExtra(TIME, time?.toString()).putExtra(EVENT, event ?: -1L)

    companion object {
        private const val CAMERA = "alertCamera"
        private const val TIME = "alertTime"
        private const val EVENT = "alertEvent"

        fun from(intent: Intent): AlertTarget? {
            // Android repeats the last intent when the app is opened from the list of recent apps.
            if (intent.flags and Intent.FLAG_ACTIVITY_LAUNCHED_FROM_HISTORY != 0) return null
            val camera = intent.getStringExtra(CAMERA) ?: return null
            val time = intent.getStringExtra(TIME)?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            return AlertTarget(camera, time, intent.getLongExtra(EVENT, -1).takeIf { it >= 0 })
        }
    }
}

/** Finds the clip or photo in which something detected at [time] can be seen. A clip runs for [clipSeconds]. */
fun List<SavedFile>.showing(cameraId: String, time: LocalDateTime, clipSeconds: Int): SavedFile? =
    filter { it.cameraId == cameraId && it.objects.isNotEmpty() }
        .filter { it.time <= time.plusSeconds(5) }
        // The time in a file's name lacks the fraction of a second.
        .filter { it.time.plusSeconds(if (it.isClip) clipSeconds.toLong() else 5L) > time }
        .maxByOrNull { it.time }

/** Shows notifications with a picture of what was detected. */
object Alerts {
    private const val CHANNEL = "alerts"
    private const val PICTURE_WIDTH = 1024

    /** Older alerts of the same camera are replaced beyond this. */
    private const val KEPT = 3
    private val sentAt = mutableMapOf<String, Long>()
    private var count = 0

    fun areAllowed(context: Context): Boolean = NotificationManagerCompat.from(context).areNotificationsEnabled()

    /** Whether [camera] wants an alert now. If so, its waiting time starts. */
    @Synchronized
    fun take(context: Context, camera: Camera): Boolean {
        if (!isDue(context, camera)) return false
        sentAt[camera.id] = SystemClock.elapsedRealtime()
        return true
    }

    @Synchronized
    fun isDue(context: Context, camera: Camera): Boolean {
        if (!camera.alerts.on) return false
        val last = sentAt[camera.id]
        if (last != null && SystemClock.elapsedRealtime() - last < camera.alerts.wait * 1_000L) return false
        return !QuietHours.load(context).isQuiet(LocalTime.now())
    }

    /** [what] is what was detected, such as `person, car`. */
    fun send(context: Context, camera: Camera, what: String, picture: Bitmap) =
        show(context, camera.id, "${camera.name}: $what", picture, AlertTarget(camera.id, LocalDateTime.now()))

    /** Shows an alert that opens [target]. */
    fun show(context: Context, cameraId: String, title: String, picture: Bitmap?, target: AlertTarget) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return
        }
        context.getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Detection alerts", NotificationManager.IMPORTANCE_HIGH),
        )
        val slot = synchronized(this) { count++ % KEPT }
        val small = picture?.let {
            if (it.width <= PICTURE_WIDTH) it
            else Bitmap.createScaledBitmap(it, PICTURE_WIDTH, PICTURE_WIDTH * it.height / it.width, true)
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(R.drawable.ic_notifications)
            .setContentTitle(title)
            .setLargeIcon(small)
            .apply {
                if (small != null) setStyle(NotificationCompat.BigPictureStyle().bigPicture(small).bigLargeIcon(null as Bitmap?))
            }
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_EVENT)
            .setAutoCancel(true)
            // Otherwise Android folds them into one, without their pictures.
            .setGroup("$cameraId $slot")
            .setContentIntent(open(context, target, "$slot"))
            .addAction(R.drawable.ic_play_arrow, "Live view", open(context, AlertTarget(cameraId, null), "$slot live"))
            .build()
        NotificationManagerCompat.from(context).notify(cameraId, slot, notification)
    }

    /** [key] tells the camera's alerts apart, as Android would otherwise give them all the newest one's target. */
    private fun open(context: Context, target: AlertTarget, key: String): PendingIntent = PendingIntent.getActivity(
        context,
        "${target.cameraId} $key".hashCode(),
        target.putInto(Intent(context, MainActivity::class.java))
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
    )
}
