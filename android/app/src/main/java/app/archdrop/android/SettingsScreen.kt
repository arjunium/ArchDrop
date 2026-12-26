package app.archdrop.android

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

fun folderName(folder: String?): String = folder?.toUri()?.lastPathSegment
    ?: if (Build.VERSION.SDK_INT >= 29) "Downloads/ArchDrop" else "Ask each time"

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PinField(pin: TextFieldState, label: String) {
    OutlinedSecureTextField(
        state = pin, label = { Text(label) },
        inputTransformation = InputTransformation {
            if (length > 6 || asCharSequence().any { it !in '0'..'9' }) revertAllChanges()
        },
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword),
        textObfuscationMode = TextObfuscationMode.Hidden,
        modifier = Modifier.fillMaxWidth(),
    )
}

@Composable
fun PinPrompt(outgoing: Outgoing, device: Nearby, error: String?) {
    val pin = remember(device) { TextFieldState() }
    AlertDialog(
        onDismissRequest = { outgoing.pinRequest.value = null },
        title = { Text("PIN for ${device.peer.alias}") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(device.ip)
                if (error != null) Text(error)
                PinField(pin, "Six-digit PIN")
            }
        },
        confirmButton = {
            Button(enabled = Pin.valid(pin.text.toString()), onClick = {
                outgoing.start(device, outgoing.files.value, pin.text.toString())
            }) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = { outgoing.pinRequest.value = null }) { Text("Cancel") } },
    )
}

@Composable
fun SettingsScreen(app: ArchDrop, allowed: Boolean, close: () -> Unit) {
    val original by app.preferences.options.collectAsState()
    var alias by rememberSaveable { mutableStateOf(original.alias) }
    var port by rememberSaveable { mutableStateOf(original.port.toString()) }
    var folder by rememberSaveable { mutableStateOf(original.folder) }
    var theme by rememberSaveable { mutableStateOf(original.theme) }
    var protect by rememberSaveable { mutableStateOf(original.pinHash != null) }
    val pin = remember { TextFieldState() }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it != null) folder = it.toString()
    }
    val scope = rememberCoroutineScope()
    val next = Options(alias.trim(), port.toIntOrNull() ?: 0, theme, folder, original.pinHash)
    val validPin = !protect || Pin.valid(pin.text.toString()) || (original.pinHash != null && pin.text.isEmpty())
    BackHandler { if (!busy) close() }
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 20.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.fillMaxWidth()) {
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            TextButton(enabled = !busy, onClick = close) { Text("Cancel") }
            Button(enabled = next.valid && validPin && !busy, onClick = {
                busy = true
                val newPin = pin.text.toString()
                val enabled = protect
                scope.launch {
                    try {
                        val hash = when {
                            !enabled -> null
                            newPin.isEmpty() -> original.pinHash
                            else -> withContext(Dispatchers.Default) { Pin.hash(newPin) }
                        }
                        if (app.receiver.transfer.value != null || app.outgoing.task != null) {
                            error = "Finish the transfer first."
                            return@launch
                        }
                        val flags = Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                        val oldFolder = original.folder
                        if (next.folder != oldFolder && next.folder != null) {
                            app.contentResolver.takePersistableUriPermission(next.folder.toUri(), flags)
                        }
                        val restart = original.alias != next.alias || original.port != next.port
                        app.preferences.save(next.copy(pinHash = hash))
                        if (oldFolder != null && oldFolder != next.folder) {
                            try { app.contentResolver.releasePersistableUriPermission(oldFolder.toUri(), flags) }
                            catch (_: SecurityException) { /* Grant was already revoked. */ }
                        }
                        if (restart) app.discovery.refresh()
                        close()
                    } catch (_: SecurityException) {
                        error = "Cannot keep access to this folder. Choose another folder."
                    } finally {
                        busy = false
                    }
                }
            }) { Text(if (busy) "Saving…" else "Save") }
        }
        error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        Column(Modifier.verticalScroll(rememberScrollState()).padding(vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedTextField(alias, { if (it.length <= 64) alias = it }, label = { Text("Device name") },
                singleLine = true, modifier = Modifier.fillMaxWidth())
            OutlinedTextField(port, { if (it.length <= 5 && it.all(Char::isDigit)) port = it },
                label = { Text("Network port") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                supportingText = { Text("1024–65535. Use 53317 for default LocalSend discovery.") })
            Text("Download folder", style = MaterialTheme.typography.titleMedium)
            Text(folderName(folder))
            Row {
                OutlinedButton(onClick = { picker.launch(folder?.toUri()) }) { Text("Choose folder") }
                if (folder != null) TextButton(onClick = { folder = null }) { Text("Reset") }
            }
            HorizontalDivider()
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Require PIN to receive", Modifier.weight(1f))
                Switch(checked = protect, onCheckedChange = { protect = it; pin.clearText() })
            }
            if (protect) {
                PinField(pin, if (original.pinHash == null) "Six-digit PIN" else "New PIN (blank keeps current)")
                Text("You still approve each transfer.", style = MaterialTheme.typography.bodySmall)
            }
            Text("Theme", style = MaterialTheme.typography.titleMedium)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("System", "Light", "Dark").forEach { mode ->
                    FilterChip(theme == mode, { theme = mode }, { Text(mode) })
                }
            }
            HorizontalDivider()
            BackgroundControl(app, allowed)
        }
    }
}

@Composable
private fun BackgroundControl(app: ArchDrop, allowed: Boolean) {
    val listening by app.background.collectAsState()
    val context = LocalContext.current
    var blocked by remember { mutableStateOf(false) }
    fun start() {
        val manager = app.getSystemService(NotificationManager::class.java)!!
        blocked = !manager.areNotificationsEnabled() ||
            manager.getNotificationChannel("requests")?.importance == NotificationManager.IMPORTANCE_NONE
        if (!blocked && allowed) {
            try { context.startForegroundService(Intent(context, BackgroundService::class.java)) }
            catch (_: IllegalStateException) { blocked = true }
        }
    }
    val request = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) {
        if (it) start() else blocked = true
    }
    Text("Background listening", style = MaterialTheme.typography.titleMedium)
    Text("Stay discoverable on Wi-Fi and get a notification for incoming requests. This uses more battery.")
    OutlinedButton(enabled = allowed || listening, onClick = {
        when {
            listening -> context.stopService(Intent(context, BackgroundService::class.java))
            Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                request.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> start()
        }
    }) { Text(if (listening) "Stop listening" else "Start listening") }
    Text("Takes effect immediately. Stops when you turn it off or Android ends the service.",
        style = MaterialTheme.typography.bodySmall)
    if (blocked) {
        Text("Enable notifications to receive background requests.")
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text("Notification settings") }
    }
}
