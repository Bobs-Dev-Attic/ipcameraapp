package com.bobsdevattic.ipcamera

import android.content.Context
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp

/** When detection with the app closed takes a break. It applies to all cameras. */
data class BatterySettings(val onlyHome: Boolean = true, val onlyCharging: Boolean = false) {
    fun save(context: Context) = prefs(context).edit()
        .putBoolean(ONLY_HOME, onlyHome)
        .putBoolean(ONLY_CHARGING, onlyCharging)
        .apply()

    /**
     * Why to pause, or null to keep going. [away] means that there is a network, but that no
     * camera answers on it.
     */
    fun pauseReason(charging: Boolean, wifi: Boolean, away: Boolean): String? = when {
        onlyCharging && !charging -> "paused, not charging"
        onlyHome && !wifi -> "paused, not on Wi-Fi"
        onlyHome && away -> "paused, no camera answers on this Wi-Fi"
        else -> null
    }

    companion object {
        private const val ONLY_HOME = "onlyHome"
        private const val ONLY_CHARGING = "onlyCharging"

        private fun prefs(context: Context) = context.getSharedPreferences("battery", Context.MODE_PRIVATE)

        fun load(context: Context): BatterySettings {
            val default = BatterySettings()
            val prefs = prefs(context)
            return BatterySettings(
                prefs.getBoolean(ONLY_HOME, default.onlyHome),
                prefs.getBoolean(ONLY_CHARGING, default.onlyCharging),
            )
        }
    }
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
                val state = when {
                    cameras.none { it.watched } -> "No camera has closed-app detection on."
                    !Watch.running -> "Now: stopped"
                    else -> "Now: ${Watch.paused ?: "running"}"
                }
                Text(state, color = MaterialTheme.colorScheme.primary)
            }
        },
        confirmButton = { TextButton(onClick = onClose) { IconLabel(R.drawable.ic_check, "Done") } },
    )
}
