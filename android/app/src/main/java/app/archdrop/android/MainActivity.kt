package app.archdrop.android

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.net.toUri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.platform.LocalContext
import androidx.compose.runtime.saveable.rememberSaveable
import android.text.format.Formatter
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

class MainActivity : ComponentActivity() {
    private val allowed = MutableStateFlow(false)
    private val request = registerForActivityResult(ActivityResultContracts.RequestPermission()) {
        allowed.value = it
    }

    private fun canDiscover() = Build.VERSION.SDK_INT < 37 ||
        checkSelfPermission(Manifest.permission.ACCESS_LOCAL_NETWORK) == PackageManager.PERMISSION_GRANTED

    override fun onResume() {
        super.onResume()
        allowed.value = canDiscover()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        (application as ArchDrop).outgoing.shared(intent)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        val app = application as ArchDrop
        val discovery = app.discovery
        if (savedInstanceState == null) app.outgoing.shared(intent)
        allowed.value = canDiscover()
        if (!allowed.value && savedInstanceState == null && Build.VERSION.SDK_INT >= 37) {
            request.launch(Manifest.permission.ACCESS_LOCAL_NETWORK)
        }
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                try {
                    allowed.collectLatest { app.visible.value = it }
                } finally {
                    app.visible.value = false
                }
            }
        }
        setContent {
            val enabled by allowed.collectAsState()
            val state by discovery.state.collectAsState()
            val transfer by app.receiver.transfer.collectAsState()
            val sending by app.outgoing.progress.collectAsState()
            val pinRequest by app.outgoing.pinRequest.collectAsState()
            val options by app.preferences.options.collectAsState()
            val background by app.background.collectAsState()
            var settings by rememberSaveable { mutableStateOf(false) }
            val message by app.receiver.message.collectAsState()
            val dark = options.theme == "Dark" || (options.theme == "System" && isSystemInDarkTheme())
            val colors = if (dark) darkColorScheme(primary = Color(0xff78f2ca))
                else lightColorScheme(primary = Color(0xff174f51))
            MaterialTheme(colorScheme = colors) {
                Surface(Modifier.fillMaxSize()) {
                    if (settings) SettingsScreen(app, enabled) { settings = false }
                    else DiscoveryScreen(enabled, state, message, transfer == null && sending == null, app.outgoing,
                        options.alias, background, { settings = true }) {
                        if (enabled) discovery.refresh()
                        else startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:$packageName".toUri()))
                    }
                    if (enabled && transfer == null) pinRequest?.let { PinPrompt(app.outgoing, it, message) }
                    transfer?.let { key(it.id) { ReceiveDialog(it, app.receiver, options.folder) } }
                    sending?.let { SendDialog(it) { app.outgoing.task?.sender?.cancel() } }
                }
            }
        }
    }
}

@Composable
private fun DiscoveryScreen(
    enabled: Boolean, state: DiscoveryState, message: String?, idle: Boolean, outgoing: Outgoing,
    alias: String, background: Boolean, settings: () -> Unit, action: () -> Unit,
) {
    val files by outgoing.files.collectAsState()
    val loading by outgoing.loading.collectAsState()
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
        if (it.isNotEmpty()) outgoing.select(it)
    }
    var target by remember(files) { mutableStateOf<Nearby?>(null) }
    val context = LocalContext.current
    target?.let { device ->
        AlertDialog(
            onDismissRequest = { target = null },
            title = { Text("Send to ${device.peer.alias}?") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text(device.ip)
                    LazyColumn(Modifier.heightIn(max = 240.dp)) {
                        items(files) { file ->
                            Text(file.preview ?: file.name)
                            Text(Formatter.formatFileSize(context, file.size), style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                }
            },
            confirmButton = {
                Button(enabled = idle && enabled, onClick = {
                    target = null
                    outgoing.start(device, files)
                }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { target = null }) { Text("Cancel") } },
        )
    }
    LazyColumn(
        modifier = Modifier.safeDrawingPadding(),
        contentPadding = PaddingValues(24.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(stringResource(R.string.app_name), Modifier.weight(1f), style = MaterialTheme.typography.headlineLarge)
                TextButton(enabled = idle, onClick = settings) { Text("Settings") }
            }
            Spacer(Modifier.height(24.dp))
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.primary) {
                Column(Modifier.fillMaxWidth().padding(20.dp)) {
                    Text(if (background) "Background listening on" else "This phone", style = MaterialTheme.typography.labelLarge)
                    Text(alias, style = MaterialTheme.typography.headlineSmall)
                    Spacer(Modifier.height(8.dp))
                    Text(if (enabled) state.status else "Allow local network access in Settings to find nearby devices.")
                }
            }
        }
        if (message != null) item {
            Text(message, color = MaterialTheme.colorScheme.primary)
        }
        item {
            if (files.isNotEmpty()) {
                val summary = when {
                    files.size > 1 -> "${files.size} files selected"
                    files.first().preview != null -> "Shared text"
                    else -> files.first().name
                }
                Text(summary, style = MaterialTheme.typography.titleMedium, maxLines = 2)
                Text("Choose a device below to review and send.")
            }
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Button(
                    onClick = { picker.launch(arrayOf("*/*")) },
                    enabled = idle && !loading, modifier = Modifier.weight(1f),
                ) { Text(if (loading) "Reading selection…" else if (files.isEmpty()) "Choose files" else "Change selection") }
                if (files.isNotEmpty() || loading) {
                    TextButton(enabled = idle, onClick = outgoing::clear) { Text("Clear") }
                }
            }
        }
        item {
            Row(verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text("Nearby devices", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                TextButton(onClick = action, enabled = idle) { Text(if (enabled) "Refresh" else "Settings") }
            }
        }
        if (enabled && state.peers.isEmpty()) {
            item { Text("Open ArchDrop or LocalSend on another device on the same Wi-Fi.") }
        }
        if (enabled) items(state.peers, key = { it.peer.fingerprint }) { device ->
            Card(Modifier.fillMaxWidth()) {
                Row(Modifier.fillMaxWidth().padding(16.dp), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                    Text(device.peer.alias, style = MaterialTheme.typography.titleMedium)
                    Text(device.ip, style = MaterialTheme.typography.bodyMedium)
                    }
                    if (files.isNotEmpty()) {
                        FilledTonalButton(enabled = idle, onClick = { target = device }) { Text("Send") }
                    }
                }
            }
        }
    }
}

@Composable
private fun SendDialog(progress: SendProgress, cancel: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Send") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Text(progress.label)
                if (progress.total > 0) {
                    LinearProgressIndicator(progress = { progress.sent.toFloat() / progress.total }, modifier = Modifier.fillMaxWidth())
                    Text("${Formatter.formatFileSize(context, progress.sent)} of ${Formatter.formatFileSize(context, progress.total)}")
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
            }
        },
        confirmButton = { TextButton(onClick = cancel) { Text("Cancel") } },
    )
}

@Composable
private fun ReceiveDialog(transfer: Transfer, receiver: Receiver, folder: String?) {
    val context = LocalContext.current
    val offer = transfer.offer
    val files = remember(offer) { offer.files.values.toList() }
    val total = remember(offer) { offer.total }
    var starting by rememberSaveable { mutableStateOf(false) }
    fun start(folder: android.net.Uri?) {
        try {
            context.startForegroundService(Intent(context, ReceiveService::class.java)
                .setData(folder).putExtra("id", transfer.id))
        } catch (_: RuntimeException) {
            receiver.stop(transfer.id, "Unable to start the transfer.")
        }
    }
    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocumentTree()) {
        if (it == null) starting = false else start(it)
    }
    val cancel = {
        receiver.stop(transfer.id, if (transfer.accepted) "Transfer cancelled." else "Request declined.")
        Unit
    }
    AlertDialog(
        onDismissRequest = { if (!transfer.accepted) cancel() },
        title = { Text(if (transfer.accepted) "Receiving files" else "Receive ${files.size} file${if (files.size == 1) "" else "s"}?") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("${offer.info.alias} · ${transfer.ip}", style = MaterialTheme.typography.titleMedium)
                if (transfer.accepted) {
                    val progress = if (total == 0L) 0f else transfer.received.toFloat() / total
                    LinearProgressIndicator(progress = { progress }, modifier = Modifier.fillMaxWidth())
                    Text("${Formatter.formatFileSize(context, transfer.received)} of ${Formatter.formatFileSize(context, total)}")
                    Text("${transfer.completed} of ${files.size} saved")
                } else {
                    Text("Total: ${Formatter.formatFileSize(context, total)}")
                    LazyColumn(Modifier.heightIn(max = 220.dp)) {
                        items(files) {
                            Text(it.fileName)
                            Text(Formatter.formatFileSize(context, it.size), style = MaterialTheme.typography.bodySmall)
                            Spacer(Modifier.height(8.dp))
                        }
                    }
                    Text(if (Build.VERSION.SDK_INT >= 29 || folder != null) "Save to ${folderName(folder)}" else "Choose a folder after accepting.")
                }
            }
        },
        confirmButton = {
            if (!transfer.accepted) Button(enabled = !starting, onClick = {
                starting = true
                if (Build.VERSION.SDK_INT >= 29 || folder != null) start(folder?.toUri()) else picker.launch(null)
            }) { Text("Accept") }
        },
        dismissButton = {
            TextButton(onClick = cancel) { Text(if (transfer.accepted) "Cancel" else "Reject") }
        },
    )
}
