package app.archdrop.android

import android.app.DownloadManager
import android.content.Intent
import android.provider.DocumentsContract
import android.text.format.Formatter
import android.widget.Toast
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.net.toUri

@Composable
fun HomeScreen(
    enabled: Boolean, state: DiscoveryState, message: String?, idle: Boolean, options: Options,
    background: Boolean, files: List<SourceFile>, loading: Boolean, settings: () -> Unit,
    refresh: () -> Unit, choose: () -> Unit, text: (String) -> Unit, clear: () -> Unit, send: (Nearby) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val peers = if (enabled) state.peers else emptyList()
    val online = enabled && state.local != null
    var writing by remember { mutableStateOf(false) }
    if (writing) TextComposer({ writing = false }) { writing = false; text(it) }

    Column(Modifier.fillMaxSize().safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        LazyColumn(
            Modifier.weight(1f).widthIn(max = 720.dp).fillMaxWidth(),
            contentPadding = PaddingValues(horizontal = 18.dp, vertical = 16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            item {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Image(painterResource(R.drawable.ic_archdrop_mark), null, Modifier.size(32.dp))
                    Spacer(Modifier.width(10.dp))
                    Text("archdrop", Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall)
                    IconButton(onClick = settings, enabled = idle) { Glyph(Symbol.Settings, "Settings", 23.dp) }
                }
                Row(Modifier.padding(start = 3.dp, top = 4.dp, bottom = 10.dp),
                    verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Box(Modifier.size(8.dp).background(if (online) colors.secondary else colors.outline, CircleShape))
                    Text(options.alias, Modifier.weight(1f, fill = false), maxLines = 1, overflow = TextOverflow.Ellipsis,
                        style = MaterialTheme.typography.labelLarge)
                    if (online) {
                        Text("·", color = colors.outline)
                        Text(state.status, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                    }
                }
                SharePanel(files, loading, idle, choose, { writing = true }, clear)
            }
            item {
                Row(Modifier.fillMaxWidth().padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Row(Modifier.weight(1f), verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(9.dp)) {
                        Text("Nearby devices", style = MaterialTheme.typography.titleLarge, modifier = Modifier.weight(1f, false))
                        Text("${peers.size}", Modifier.background(colors.primaryContainer, CircleShape)
                            .defaultMinSize(minWidth = 25.dp).padding(horizontal = 7.dp, vertical = 3.dp),
                            color = colors.primary, style = MaterialTheme.typography.labelMedium, textAlign = TextAlign.Center)
                    }
                    if (enabled) {
                        IconButton(onClick = refresh, enabled = idle) {
                            Box(Modifier.background(colors.surfaceContainerHighest, ControlShape)
                                .border(1.dp, colors.outlineVariant, ControlShape).padding(10.dp)) {
                                Glyph(Symbol.Refresh, "Refresh")
                            }
                        }
                    }
                }
            }
            if (peers.isEmpty()) item {
                Panel {
                    Column(Modifier.fillMaxWidth().padding(vertical = 20.dp), horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Glyph(Symbol.Wifi, size = 30.dp, tint = colors.primary)
                        Text(when {
                            !enabled -> "Local network access"
                            !online -> "Wi-Fi discovery"
                            else -> "No nearby devices"
                        }, style = MaterialTheme.typography.titleMedium)
                        Text(when {
                            !enabled -> "Allow local network access to find nearby devices."
                            !online -> state.status
                            else -> "Open archdrop or LocalSend on another device on the same Wi-Fi, then refresh."
                        }, color = colors.onSurfaceVariant, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
                        if (!enabled) Button(onClick = refresh, shape = ControlShape) { Text("Open permissions") }
                    }
                }
            }
            items(peers, key = { it.peer.fingerprint }) { device ->
                DeviceRow(device, idle && files.isNotEmpty()) { send(device) }
            }
        }
        StatusBar(message, background, options)
    }
}

@Composable
private fun SharePanel(files: List<SourceFile>, loading: Boolean, idle: Boolean,
                       choose: () -> Unit, text: () -> Unit, clear: () -> Unit) {
    val selected = files.isNotEmpty()
    val first = files.firstOrNull()
    val title = when {
        loading -> "Reading files…"
        files.size > 1 -> "${files.size} files"
        first?.preview != null -> "Text selected"
        first != null -> first.name
        else -> "Send files"
    }
    val subtitle = when {
        loading -> "Checking your selection"
        selected -> "${Formatter.formatFileSize(LocalContext.current, files.sumOf { it.size })} · Choose a device below"
        else -> "Share files or text over Wi-Fi."
    }
    val shape = RoundedCornerShape(20.dp)
    val lavender = Color(0xFFB7A3FF)
    Column(Modifier.fillMaxWidth().background(Brush.linearGradient(listOf(
        Color(0xFF201F30), Color(0xFF26223E), Color(0xFF382B60))), shape)
        .border(1.dp, Color(0xFF484064), shape).padding(18.dp)) {
        BoxWithConstraints(Modifier.fillMaxWidth()) {
            val artwork = (maxWidth * .48f).coerceAtMost(186.dp)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(title, maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.headlineSmall,
                        color = Color(0xFFF8F6FF))
                    Text(subtitle, style = MaterialTheme.typography.bodyMedium, color = Color(0xFFC9C6E0))
                }
                Image(painterResource(R.drawable.share_folder), null, Modifier.width(artwork).aspectRatio(260f / 182))
            }
        }
        Spacer(Modifier.height(16.dp))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Button(onClick = choose, enabled = idle && !loading, shape = ControlShape,
                colors = ButtonDefaults.buttonColors(containerColor = lavender, contentColor = Color(0xFF19132E)),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.weight(1f).widthIn(min = 144.dp).heightIn(min = 46.dp)) {
                Glyph(Symbol.Folder, size = 18.dp)
                Spacer(Modifier.width(8.dp))
                Text(if (selected) "Change files" else "Choose files")
            }
            val reset = selected || loading
            Button(onClick = if (reset) clear else text, enabled = idle, shape = ControlShape,
                colors = ButtonDefaults.buttonColors(containerColor = Color(0xFF38334F), contentColor = Color.White),
                border = BorderStroke(1.dp, Color(0xFF5A5376)),
                contentPadding = PaddingValues(horizontal = 14.dp, vertical = 10.dp),
                modifier = Modifier.heightIn(min = 46.dp)) {
                Glyph(if (reset) Symbol.Close else Symbol.Text, size = 17.dp)
                Spacer(Modifier.width(6.dp))
                Text(if (reset) "Clear" else "Text")
            }
        }
    }
}

@Composable
private fun DeviceRow(device: Nearby, ready: Boolean, send: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Surface(Modifier.fillMaxWidth(), shape = PanelShape, color = colors.surfaceContainer,
        border = BorderStroke(1.dp, colors.outlineVariant)) {
        Row(Modifier.padding(14.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Box(Modifier.size(44.dp).background(colors.secondaryContainer, RoundedCornerShape(13.dp)),
                contentAlignment = Alignment.Center) {
                val mobile = device.peer.type == "mobile"
                Glyph(if (mobile) Symbol.Mobile else Symbol.Desktop, if (mobile) "Mobile" else "Computer",
                    23.dp, colors.onSecondaryContainer)
            }
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Text(device.peer.alias, style = MaterialTheme.typography.titleMedium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(device.ip, color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
            }
            Button(onClick = send, enabled = ready, shape = ControlShape,
                colors = ButtonDefaults.buttonColors(disabledContainerColor = colors.primaryContainer,
                    disabledContentColor = colors.primary.copy(alpha = .76f)),
                contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp)) {
                Text("Send")
                Spacer(Modifier.width(7.dp))
                Glyph(Symbol.Send, size = 16.dp)
            }
        }
    }
}

@Composable
private fun StatusBar(message: String?, background: Boolean, options: Options) {
    val colors = MaterialTheme.colorScheme
    val context = LocalContext.current
    HorizontalDivider(color = colors.outlineVariant)
    Row(Modifier.fillMaxWidth().background(colors.surfaceContainerLow).padding(start = 20.dp, end = 10.dp)
        .padding(vertical = 6.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Glyph(Symbol.Shield, tint = colors.primary)
        Text(message ?: when {
            background -> "Background listening on"
            options.pinHash != null -> "PIN and approval required"
            else -> "Incoming files require approval"
        }, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite },
            color = colors.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
        IconButton(onClick = {
            try {
                val tree = options.folder?.toUri()
                val intent = if (tree == null) Intent(DownloadManager.ACTION_VIEW_DOWNLOADS) else {
                    val uri = DocumentsContract.buildDocumentUriUsingTree(tree, DocumentsContract.getTreeDocumentId(tree))
                    Intent(Intent.ACTION_VIEW).setDataAndType(uri, DocumentsContract.Document.MIME_TYPE_DIR)
                }
                context.startActivity(intent)
            } catch (_: android.content.ActivityNotFoundException) {
                Toast.makeText(context, folderName(options.folder), Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, "Choose the folder again in Settings.", Toast.LENGTH_LONG).show()
            }
        }) { Glyph(Symbol.Folder, "Open downloads", 21.dp, colors.onSurfaceVariant) }
    }
}

@Composable
private fun TextComposer(dismiss: () -> Unit, use: (String) -> Unit) {
    var draft by remember { mutableStateOf("") }
    val tooLong = draft.encodeToByteArray().size > 16384
    AlertDialog(onDismissRequest = dismiss, title = { Text("Share text") },
        text = {
            OutlinedTextField(draft, { draft = it }, shape = ControlShape,
                placeholder = { Text("Type or paste text") }, minLines = 4, maxLines = 8, isError = tooLong,
                supportingText = { Text(if (tooLong) "Text exceeds 16 KiB." else "Choose a recipient next.") })
        },
        confirmButton = {
            Button(onClick = { use(draft) }, shape = ControlShape, enabled = draft.isNotBlank() && !tooLong) { Text("Continue") }
        }, dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
