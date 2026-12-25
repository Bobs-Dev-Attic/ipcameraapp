package com.bobsdevattic.ipcamera

import android.content.Context
import android.text.format.DateFormat
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TimeInput
import androidx.compose.material3.rememberTimePickerState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.time.Duration
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** How detection with the app closed saves power. It applies to all cameras. */
data class BatterySettings(
    val onlyHome: Boolean = true,
    val onlyCharging: Boolean = false,
    /** Only run between [from] and [to], which may be past midnight. */
    val scheduled: Boolean = false,
    val from: LocalTime = LocalTime.of(22, 0),
    val to: LocalTime = LocalTime.of(6, 0),
    /** Look for objects only while something moves. */
    val onlyMotion: Boolean = false,
) {
    fun save(context: Context) = prefs(context).edit()
        .putBoolean(ONLY_HOME, onlyHome)
        .putBoolean(ONLY_CHARGING, onlyCharging)
        .putBoolean(SCHEDULED, scheduled)
        .putInt(FROM, from.toSecondOfDay())
        .putInt(TO, to.toSecondOfDay())
        .putBoolean(ONLY_MOTION, onlyMotion)
        .apply()

    /** Whether the schedule lets it run at [time]. */
    fun isTime(time: LocalTime): Boolean = when {
        !scheduled || from == to -> true
        else -> isBetween(time, from, to)
    }

    /** How long after [now] the schedule next starts. */
    fun untilStart(now: LocalDateTime): Duration {
        val today = now.toLocalDate().atTime(from)
        return Duration.between(now, if (today > now) today else today.plusDays(1))
    }

    /**
     * Why to pause, or null to keep going. [away] means that there is a network, but that no
     * camera answers on it.
     */
    fun pauseReason(time: LocalTime, charging: Boolean, wifi: Boolean, away: Boolean): String? = when {
        !isTime(time) -> "paused until ${from.format(CLOCK)}"
        onlyCharging && !charging -> "paused, not charging"
        onlyHome && !wifi -> "paused, not on Wi-Fi"
        onlyHome && away -> "paused, no camera answers on this Wi-Fi"
        else -> null
    }

    companion object {
        private const val ONLY_HOME = "onlyHome"
        private const val ONLY_CHARGING = "onlyCharging"
        private const val SCHEDULED = "scheduled"
        private const val FROM = "from"
        private const val TO = "to"
        private const val ONLY_MOTION = "onlyMotion"

        private fun prefs(context: Context) = context.getSharedPreferences("battery", Context.MODE_PRIVATE)

        fun load(context: Context): BatterySettings {
            val default = BatterySettings()
            val prefs = prefs(context)
            return BatterySettings(
                prefs.getBoolean(ONLY_HOME, default.onlyHome),
                prefs.getBoolean(ONLY_CHARGING, default.onlyCharging),
                prefs.getBoolean(SCHEDULED, default.scheduled),
                LocalTime.ofSecondOfDay(prefs.getInt(FROM, default.from.toSecondOfDay()).toLong()),
                LocalTime.ofSecondOfDay(prefs.getInt(TO, default.to.toSecondOfDay()).toLong()),
                prefs.getBoolean(ONLY_MOTION, default.onlyMotion),
            )
        }
    }
}

/** [to] may be past midnight. */
fun isBetween(time: LocalTime, from: LocalTime, to: LocalTime): Boolean =
    if (from < to) time >= from && time < to else time >= from || time < to

private val CLOCK = DateTimeFormatter.ofLocalizedTime(FormatStyle.SHORT)

/** Buttons to set the two ends of a time span. */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun TimeSpan(from: LocalTime, to: LocalTime, onChange: (from: LocalTime, to: LocalTime) -> Unit) {
    var choosingFrom by remember { mutableStateOf(false) }
    var choosingTo by remember { mutableStateOf(false) }
    if (choosingFrom) {
        PickTime(from, onDismiss = { choosingFrom = false }) {
            onChange(it, to)
            choosingFrom = false
        }
    }
    if (choosingTo) {
        PickTime(to, onDismiss = { choosingTo = false }) {
            onChange(from, it)
            choosingTo = false
        }
    }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = { choosingFrom = true }) { IconLabel(R.drawable.ic_schedule, "From ${from.format(CLOCK)}") }
        TextButton(onClick = { choosingTo = true }) { IconLabel(R.drawable.ic_schedule, "To ${to.format(CLOCK)}") }
    }
}

/** A clock in a dialog. */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PickTime(time: LocalTime, onDismiss: () -> Unit, onPick: (LocalTime) -> Unit) {
    val state = rememberTimePickerState(time.hour, time.minute, DateFormat.is24HourFormat(LocalContext.current))
    AlertDialog(
        onDismissRequest = onDismiss,
        text = { TimeInput(state) },
        confirmButton = {
            TextButton(onClick = { onPick(LocalTime.of(state.hour, state.minute)) }) {
                IconLabel(R.drawable.ic_check, "Set time")
            }
        },
        dismissButton = { TextButton(onClick = onDismiss) { IconLabel(R.drawable.ic_close, "Cancel") } },
    )
}

/** Sets when no camera sends alerts. */
@Composable
fun QuietHoursDialog(cameras: List<Camera>, onClose: () -> Unit) {
    val context = LocalContext.current
    var hours by remember { mutableStateOf(QuietHours.load(context)) }
    fun change(new: QuietHours) {
        hours = new
        new.save(context)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Quiet hours") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                val alerting = cameras.filter { it.alerts.on }
                Text(
                    if (alerting.isEmpty()) "No camera sends alerts. Turn them on in a camera's menu."
                    else "Alerts are on for: ${alerting.joinToString { it.name }}",
                    color = MaterialTheme.colorScheme.primary,
                )
                Toggle("No alerts at set times", hours.on) { change(hours.copy(on = it)) }
                if (hours.on) TimeSpan(hours.from, hours.to) { from, to -> change(hours.copy(from = from, to = to)) }
                Text(
                    "Every day, for all cameras. Clips and photos are still saved.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { IconLabel(R.drawable.ic_check, "Done") } },
    )
}

@Composable
fun BatterySaverDialog(cameras: List<Camera>, onClose: () -> Unit) {
    val context = LocalContext.current
    var settings by remember { mutableStateOf(BatterySettings.load(context)) }
    fun change(new: BatterySettings) {
        settings = new
        new.save(context)
        Watch.sync(context, cameras)
    }
    AlertDialog(
        onDismissRequest = onClose,
        title = { Text("Battery saver") },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("For detection with the app closed, on all cameras.")
                val state = when {
                    cameras.none { it.watched } -> "No camera has closed-app detection on."
                    !Watch.running -> "Now: stopped"
                    else -> "Now: ${Watch.paused ?: "running"}"
                }
                Text(state, color = MaterialTheme.colorScheme.primary)
                Toggle("Pause away from home Wi-Fi", settings.onlyHome) { change(settings.copy(onlyHome = it)) }
                Text(
                    "Pauses without Wi-Fi, or when none of the cameras answers for a few minutes. " +
                        "Turn this off if you reach your cameras through a VPN.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Toggle("Only while charging", settings.onlyCharging) { change(settings.copy(onlyCharging = it)) }
                Text(
                    "Pauses while the phone is unplugged.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Toggle("Only at set times", settings.scheduled) { change(settings.copy(scheduled = it)) }
                if (settings.scheduled) {
                    TimeSpan(settings.from, settings.to) { from, to -> change(settings.copy(from = from, to = to)) }
                }
                Text(
                    "Runs between these times every day, and pauses for the rest.",
                    style = MaterialTheme.typography.bodySmall,
                )
                Toggle("Only when something moves", settings.onlyMotion) { change(settings.copy(onlyMotion = it)) }
                Text(
                    "Looks for objects only while the picture changes. Something that stays still is not saved " +
                        "over and over, but very slow or faint movement can be missed.",
                    style = MaterialTheme.typography.bodySmall,
                )
            }
        },
        confirmButton = { TextButton(onClick = onClose) { IconLabel(R.drawable.ic_check, "Done") } },
    )
}
