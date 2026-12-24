package com.bobsdevattic.ipcamera

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp

@Composable
fun CameraEditScreen(
    camera: Camera?,
    onSave: (Camera) -> Unit,
    onDelete: () -> Unit,
    onCancel: () -> Unit,
) {
    var name by remember { mutableStateOf(camera?.name ?: "Lorex LNE9252B") }
    var host by remember { mutableStateOf(camera?.host ?: "") }
    var port by remember { mutableStateOf((camera?.port ?: Camera.DEFAULT_PORT).toString()) }
    var username by remember { mutableStateOf(camera?.username ?: "admin") }
    var password by remember { mutableStateOf(camera?.password ?: "") }
    var channel by remember { mutableStateOf((camera?.channel ?: 1).toString()) }
    var customPath by remember { mutableStateOf(camera?.customPath ?: "") }
    var showPassword by remember { mutableStateOf(false) }

    val portNumber = port.toIntOrNull()?.takeIf { it in 1..65535 }
    val channelNumber = channel.toIntOrNull()?.takeIf { it >= 1 }
    val hostValid = host.isNotBlank() && host.trim().none { it.isWhitespace() || it in "/@?#" }
    val valid = name.isNotBlank() && hostValid && portNumber != null && channelNumber != null

    Column(
        Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Text(
            if (camera == null) "Add camera" else "Edit camera",
            style = MaterialTheme.typography.headlineMedium,
        )
        Field("Name", name, { name = it })
        Field("IP address or hostname", host, { host = it }, KeyboardType.Uri)
        Field("RTSP port", port, { port = it }, KeyboardType.Number)
        Field("Username", username, { username = it }, KeyboardType.Email)
        Field(
            "Password",
            password,
            { password = it },
            KeyboardType.Password,
            if (showPassword) VisualTransformation.None else PasswordVisualTransformation(),
        )
        TextButton(onClick = { showPassword = !showPassword }) {
            Text(if (showPassword) "Hide password" else "Show password")
        }
        Field("Channel (1 unless connecting through an NVR)", channel, { channel = it }, KeyboardType.Number)
        Field("Custom RTSP path (leave blank for Lorex)", customPath, { customPath = it }, KeyboardType.Uri)

        Button(
            enabled = valid,
            modifier = Modifier.fillMaxWidth(),
            onClick = {
                val base = camera ?: Camera(name = "", host = "")
                onSave(
                    base.copy(
                        name = name.trim(),
                        host = host.trim(),
                        port = portNumber!!,
                        username = username.trim(),
                        password = password,
                        channel = channelNumber!!,
                        customPath = customPath.trim(),
                    ),
                )
            },
        ) { Text("Save") }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            TextButton(onClick = onCancel) { Text("Cancel") }
            if (camera != null) {
                TextButton(onClick = onDelete) {
                    Text("Delete camera", color = MaterialTheme.colorScheme.error)
                }
            }
        }
    }
}

@Composable
private fun Field(
    label: String,
    value: String,
    onValueChange: (String) -> Unit,
    keyboardType: KeyboardType = KeyboardType.Text,
    visualTransformation: VisualTransformation = VisualTransformation.None,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onValueChange,
        label = { Text(label) },
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType, autoCorrectEnabled = false),
        visualTransformation = visualTransformation,
        modifier = Modifier.fillMaxWidth(),
    )
}
