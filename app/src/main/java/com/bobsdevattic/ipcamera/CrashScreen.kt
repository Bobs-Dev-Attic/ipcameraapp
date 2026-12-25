package com.bobsdevattic.ipcamera

import android.content.Intent
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp

/** Shown before anything else after a crash, so that the app can be updated even if a camera crashes it. */
@Composable
fun CrashScreen(report: String, onUpdates: () -> Unit, onContinue: () -> Unit) {
    val context = LocalContext.current
    Column(
        Modifier.fillMaxSize().safeDrawingPadding().padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text("The app stopped unexpectedly", style = MaterialTheme.typography.headlineMedium)
        Text("This report says why. Addresses and passwords are left out, and it is only sent if you share it.")
        Button(onClick = {
            val send = Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT, report)
            context.startActivity(Intent.createChooser(send, null))
        }) { IconLabel(R.drawable.ic_share, "Share report") }
        OutlinedButton(onClick = onUpdates) { IconLabel(R.drawable.ic_system_update, "App updates") }
        OutlinedButton(onClick = onContinue) { IconLabel(R.drawable.ic_check, "Continue to cameras") }
        SelectionContainer(Modifier.weight(1f).verticalScroll(rememberScrollState())) {
            Text(report, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}
