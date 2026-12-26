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
            var preview by rememberSaveable(settings) { mutableStateOf<String?>(null) }
            val theme = preview ?: options.theme
            val dark = theme == "Dark" || (theme == "System" && isSystemInDarkTheme())
            ArchDropTheme(dark) {
                Surface(Modifier.fillMaxSize()) {
                    if (settings) SettingsScreen(app, enabled, { preview = it }) { settings = false }
                    else DiscoveryScreen(enabled, state, message, transfer == null && sending == null, app.outgoing,
                        options, background, { settings = true }) {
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
    options: Options, background: Boolean, settings: () -> Unit, action: () -> Unit,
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
                Button(shape = ControlShape, enabled = idle && enabled, onClick = {
                    target = null
                    outgoing.start(device, files)
                }) { Text("Send") }
            },
            dismissButton = { TextButton(onClick = { target = null }) { Text("Cancel") } },
        )
    }
    HomeScreen(enabled, state, message, idle, options, background, files, loading,
        settings = settings, refresh = action, choose = { picker.launch(arrayOf("*/*")) },
        text = { outgoing.select(emptyList(), it) }, clear = outgoing::clear, send = { target = it })
}

@Composable
private fun SendDialog(progress: SendProgress, cancel: () -> Unit) {
    val context = LocalContext.current
    AlertDialog(
        onDismissRequest = {},
        title = { Text("Sending") },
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
            if (!transfer.accepted) Button(shape = ControlShape, enabled = !starting, onClick = {
                starting = true
                if (Build.VERSION.SDK_INT >= 29 || folder != null) start(folder?.toUri()) else picker.launch(null)
            }) { Text("Accept") }
        },
        dismissButton = {
            TextButton(onClick = cancel) { Text(if (transfer.accepted) "Cancel" else "Reject") }
        },
    )
}
