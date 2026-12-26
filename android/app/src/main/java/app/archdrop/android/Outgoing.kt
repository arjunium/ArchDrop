package app.archdrop.android

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import androidx.core.content.IntentCompat
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID
import javax.net.ssl.SSLException

class SendTask(val files: List<SourceFile>, val local: Peer, val device: Nearby, val pin: String?) {
    val id = UUID.randomUUID().toString()
    val sender = Sender()
}

class Outgoing(private val app: ArchDrop) {
    val files = MutableStateFlow<List<SourceFile>>(emptyList())
    val loading = MutableStateFlow(false)
    val progress = MutableStateFlow<SendProgress?>(null)
    val pinRequest = MutableStateFlow<Nearby?>(null)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var selection: Job? = null
    var task: SendTask? = null
        private set

    fun shared(intent: Intent) {
        if (intent.action != Intent.ACTION_SEND && intent.action != Intent.ACTION_SEND_MULTIPLE) return
        try {
            val streams = if (intent.action == Intent.ACTION_SEND_MULTIPLE) {
                IntentCompat.getParcelableArrayListExtra(intent, Intent.EXTRA_STREAM, Uri::class.java).orEmpty()
            } else listOfNotNull(IntentCompat.getParcelableExtra(intent, Intent.EXTRA_STREAM, Uri::class.java))
            val clip = intent.clipData
            val uris = if (streams.isEmpty() && clip != null) {
                (0 until clip.itemCount).mapNotNull { clip.getItemAt(it).uri }
            } else streams
            select(uris, if (uris.isEmpty()) intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString() else null)
        } catch (_: RuntimeException) {
            app.receiver.message.value = "Cannot read shared content."
        }
    }

    fun select(uris: List<Uri>, text: String? = null) {
        if (task != null) return
        clear()
        loading.value = true
        selection = scope.launch {
            try {
                files.value = withContext(Dispatchers.IO) {
                    if (text != null) {
                        val bytes = text.encodeToByteArray()
                        if (text.isBlank() || bytes.size > 16384) throw SendFailure("Share up to 16 KiB of text.")
                        listOf(SourceFile("Message.txt", bytes.size.toLong(), "text/plain", text) { bytes.inputStream() })
                    } else {
                        if (uris.size !in 1..1000) throw SendFailure("Choose between 1 and 1,000 files.")
                        uris.distinct().map { ensureActive(); describe(it) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                app.receiver.message.value = (e as? SendFailure)?.message ?: "Cannot read selection. Choose the files again."
            } finally {
                if (isActive) loading.value = false
            }
        }
    }

    private fun describe(uri: Uri): SourceFile {
        require(uri.scheme == "content")
        val resolver = app.contentResolver
        val columns = arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE)
        val (name, reported) = checkNotNull(resolver.query(uri, columns, null, null, null)).use { cursor ->
            check(cursor.moveToFirst())
            val name = cursor.getString(cursor.getColumnIndexOrThrow(columns[0]))
            val index = cursor.getColumnIndex(columns[1])
            name to if (index < 0 || cursor.isNull(index)) -1L else cursor.getLong(index)
        }
        if (!safeName(name)) throw SendFailure("Choose files with safe names.")
        val size = if (reported >= 0) reported else resolver.openAssetFileDescriptor(uri, "r")?.use { it.length }
        if (size == null || size < 0) throw SendFailure("Unknown file size. Download the file locally first.")
        val type = resolver.getType(uri) ?: "application/octet-stream"
        return SourceFile(name, size, type) { checkNotNull(resolver.openInputStream(uri)) }
    }

    fun clear() {
        if (task != null) return
        selection?.cancel()
        pinRequest.value = null
        files.value = emptyList()
        loading.value = false
        app.receiver.message.value = null
    }

    fun start(device: Nearby, confirmed: List<SourceFile>, pin: String? = null) {
        if (task != null || confirmed.isEmpty() || confirmed !== files.value || app.receiver.transfer.value != null) return
        val state = app.discovery.state.value
        val local = state.local
        pinRequest.value = null
        if (local == null || state.peers.none {
                it.ip == device.ip && it.peer.fingerprint == device.peer.fingerprint && it.peer.port == device.peer.port
            }) {
            app.receiver.message.value = "Device changed. Refresh and select it again."
            return
        }
        val next = SendTask(confirmed, local, device, pin)
        task = next
        progress.value = SendProgress("Connecting…")
        app.receiver.message.value = null
        try {
            app.startForegroundService(Intent(app, SendService::class.java).putExtra("id", next.id))
        } catch (_: RuntimeException) {
            finish(next, "Unable to start transfer.")
        }
    }

    suspend fun run(current: SendTask) {
        try {
            val count = withContext(Dispatchers.IO) {
                current.sender.send(Identity.load(app), current.local, current.device, current.files, current.pin) {
                    progress.value = it
                }
            }
            if (count == current.files.size) files.value = emptyList()
            val result = if (current.files.singleOrNull()?.preview != null) "Text delivered."
                else "Sent $count of ${current.files.size} to ${current.device.peer.alias}."
            finish(current, result)
        } catch (e: Exception) {
            if (e is PinRequired && !current.sender.cancelled) {
                finish(current, if (current.pin == null) "PIN required." else "Incorrect PIN.")
                pinRequest.value = current.device
                return
            }
            finish(current, when {
                current.sender.cancelled -> "Transfer cancelled."
                e is SSLException -> "Secure connection failed. Refresh and verify the device."
                e is SendFailure -> e.message ?: "Transfer failed."
                else -> "Could not send. Check Wi-Fi and file access."
            })
        }
    }

    private fun finish(current: SendTask, result: String) {
        if (task !== current) return
        task = null
        progress.value = null
        app.receiver.message.value = result
    }
}
