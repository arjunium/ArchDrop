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
import androidx.compose.foundation.background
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
        state = pin, label = { Text(label) }, shape = ControlShape,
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
            Button(shape = ControlShape, enabled = Pin.valid(pin.text.toString()), onClick = {
                outgoing.start(device, outgoing.files.value, pin.text.toString())
            }) { Text("Send") }
        },
        dismissButton = { TextButton(onClick = { outgoing.pinRequest.value = null }) { Text("Cancel") } },
    )
}

@Composable
fun SettingsScreen(app: ArchDrop, allowed: Boolean, preview: (String) -> Unit, close: () -> Unit) {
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
    val colors = MaterialTheme.colorScheme
    Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(max = 720.dp)
            .fillMaxWidth().padding(start = 6.dp, end = 18.dp, top = 10.dp, bottom = 8.dp)) {
            IconButton(enabled = !busy, onClick = close) { Glyph(Symbol.Back, "Discard changes and go back", 23.dp) }
            Text("Settings", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
            Button(shape = ControlShape, enabled = next.valid && validPin && !busy, onClick = {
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
        Column(Modifier.widthIn(max = 720.dp).fillMaxWidth().verticalScroll(rememberScrollState())
            .padding(start = 18.dp, end = 18.dp, top = 10.dp, bottom = 24.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)) {
            Panel {
                SectionHeading(Symbol.Mobile, "This phone")
                OutlinedTextField(alias, { if (it.length <= 64) alias = it }, label = { Text("Device name") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), shape = ControlShape, isError = alias.isBlank())
                OutlinedTextField(port, { if (it.length <= 5 && it.all(Char::isDigit)) port = it },
                    label = { Text("Network port") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    shape = ControlShape, isError = next.port !in 1024..65535,
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    supportingText = { Text(if (next.port !in 1024..65535) "Use a port from 1024 to 65535."
                        else "Default: 53317. Use the same port on both devices.") })
            }
            Panel {
                SectionHeading(Symbol.Folder, "Download folder")
                Text(folderName(folder), color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
                FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedButton(shape = ControlShape, colors = ButtonDefaults.outlinedButtonColors(contentColor = colors.primary),
                        onClick = { picker.launch(folder?.toUri()) }) { Text("Choose folder") }
                    if (folder != null) TextButton(onClick = { folder = null }) { Text("Reset") }
                }
                HorizontalDivider(color = colors.outlineVariant)
                Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    Glyph(Symbol.Lock, tint = colors.primary)
                    Text("Require PIN", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium)
                    Switch(checked = protect, onCheckedChange = { protect = it; pin.clearText() })
                }
                if (protect) {
                    PinField(pin, if (original.pinHash == null) "Six-digit PIN" else "New PIN (blank keeps current)")
                    Text("You still approve each transfer.", color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                }
            }
            Panel {
                SectionHeading(Symbol.Theme, "Appearance")
                Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow, ControlShape).padding(4.dp)) {
                    listOf("System", "Light", "Dark").forEach { mode ->
                        val selected = theme == mode
                        Surface(selected = selected, onClick = { theme = mode; preview(mode) }, modifier = Modifier.weight(1f),
                            shape = ControlShape, color = if (selected) colors.primaryContainer else colors.surfaceContainerLow,
                            contentColor = if (selected) colors.onPrimaryContainer else colors.onSurfaceVariant) {
                            Box(Modifier.heightIn(min = 44.dp), contentAlignment = Alignment.Center) {
                                Text(mode, style = MaterialTheme.typography.labelLarge)
                            }
                        }
                    }
                }
            }
            Panel { BackgroundControl(app, allowed) }
        }
    }
}

@Composable
private fun SectionHeading(symbol: Symbol, title: String) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(symbol, tint = MaterialTheme.colorScheme.primary)
        Text(title, style = MaterialTheme.typography.titleMedium)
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
    SectionHeading(Symbol.Wifi, "Background listening")
    Text("Stay visible on Wi-Fi and get notified about incoming requests. This uses more battery.",
        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    OutlinedButton(shape = ControlShape, colors = ButtonDefaults.outlinedButtonColors(contentColor = MaterialTheme.colorScheme.primary),
        enabled = allowed || listening, onClick = {
        when {
            listening -> context.stopService(Intent(context, BackgroundService::class.java))
            Build.VERSION.SDK_INT >= 33 && context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED ->
                request.launch(Manifest.permission.POST_NOTIFICATIONS)
            else -> start()
        }
    }) { Text(if (listening) "Stop listening" else "Start listening") }
    Text("Takes effect immediately. Android may stop the service.",
        style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (blocked) {
        Text("Enable notifications to receive background requests.")
        TextButton(onClick = { context.startActivity(Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            .putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)) }) { Text("Notification settings") }
    }
}
