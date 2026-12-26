package app.archdrop.android

import okhttp3.Call
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.Request
import okhttp3.RequestBody
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import okio.BufferedSink
import org.json.JSONObject
import java.io.IOException
import java.io.InputStream
import java.util.UUID
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

data class SourceFile(
    val name: String,
    val size: Long,
    val type: String,
    val preview: String? = null,
    val open: () -> InputStream,
) {
    val id = UUID.randomUUID().toString()
}

data class SendProgress(val label: String, val sent: Long = 0, val total: Long = 0)
class SendFailure(message: String) : IOException(message)
class PinRequired : IOException()

class Sender {
    private val active = AtomicReference<Call?>()
    @Volatile var cancelled = false
        private set

    fun cancel() {
        cancelled = true
        active.get()?.cancel()
    }

    private fun ensureRunning() {
        if (cancelled) throw SendFailure("Transfer cancelled.")
    }

    private fun <T> execute(call: Call, read: (Response) -> T): T {
        active.set(call)
        try {
            ensureRunning()
            return call.execute().use {
                if (!it.isSuccessful) throw SendFailure(when (it.code) {
                    401 -> throw PinRequired()
                    403 -> "Transfer declined or cancelled."
                    409 -> "The receiver is busy."
                    422 -> "Checksum mismatch."
                    429 -> "Too many requests. Try again later."
                    else -> "Transfer failed (HTTP ${it.code})."
                })
                read(it)
            }
        } finally {
            active.compareAndSet(call, null)
        }
    }

    fun send(
        identity: Identity, local: Peer, device: Nearby, files: List<SourceFile>,
        pin: String? = null,
        progress: (SendProgress) -> Unit,
    ): Int {
        require(files.size in 1..1000)
        val metadata = JSONObject()
        var size = 0L
        for (file in files) {
            require(safeName(file.name) && file.size in 0..(Long.MAX_VALUE - size))
            size += file.size
            metadata.put(file.id, JSONObject().apply {
                put("id", file.id)
                put("fileName", file.name)
                put("size", file.size)
                put("fileType", file.type)
                if (file.preview != null) put("preview", file.preview)
            })
        }
        val body = JSONObject().put("info", JSONObject(local.json())).put("files", metadata)
            .toString().encodeToByteArray()
        if (body.size > MAX_METADATA) throw SendFailure("Select fewer files.")
        val base = "https://${device.ip}:${device.peer.port}$API"
        val pinned = Registration(identity, local).client(device.ip, device.peer)
        val client = pinned.newBuilder().retryOnConnectionFailure(false)
            .callTimeout(0, TimeUnit.SECONDS).readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(120, TimeUnit.SECONDS).build()
        val prepareUrl = "$base/prepare-upload".toHttpUrl().newBuilder().apply {
            if (pin != null) addQueryParameter("pin", pin)
        }.build()
        val prepare = Request.Builder().url(prepareUrl)
            .post(body.toRequestBody("application/json".toMediaType())).build()
        progress(SendProgress("Waiting for ${device.peer.alias} to accept…"))
        val reply = execute(client.newCall(prepare)) { response ->
            if (response.code == 204) return@execute null
            if (response.body.source().request(MAX_METADATA + 1L)) throw SendFailure("Response too large.")
            JSONObject(response.body.string())
        } ?: return if (files.singleOrNull()?.preview != null) 1 else 0
        val session = reply.opt("sessionId") as? String
        if (session.isNullOrBlank() || session.length > 1024) throw SendFailure("Invalid session.")
        try {
            val tokens = reply.getJSONObject("files")
            val accepted = files.filter { tokens.has(it.id) }
            if (accepted.isEmpty() || accepted.size != tokens.length()) throw SendFailure("Invalid file selection.")
            val total = accepted.sumOf { it.size }
            var sent = 0L
            var last = 0L
            val uploads = accepted.map { file ->
                val token = tokens.opt(file.id) as? String
                if (token.isNullOrBlank() || token.length > 1024) throw SendFailure("Invalid upload token.")
                val url = "$base/upload".toHttpUrl().newBuilder()
                    .addQueryParameter("sessionId", session).addQueryParameter("fileId", file.id)
                    .addQueryParameter("token", token).build()
                val content = object : RequestBody() {
                    override fun contentType() = "application/octet-stream".toMediaType()
                    override fun contentLength() = file.size
                    override fun isOneShot() = true
                    override fun writeTo(sink: BufferedSink) {
                        file.open().use { input ->
                            val buffer = ByteArray(65536)
                            var left = file.size
                            while (left > 0) {
                                ensureRunning()
                                val count = input.read(buffer, 0, minOf(left, buffer.size.toLong()).toInt())
                                if (count <= 0) throw SendFailure("File changed while sending.")
                                sink.write(buffer, 0, count)
                                left -= count
                                sent += count
                                val now = System.nanoTime()
                                if (now - last >= 100_000_000L || left == 0L) {
                                    progress(SendProgress("Sending ${file.name}", sent, total))
                                    last = now
                                }
                            }
                            if (input.read() != -1) throw SendFailure("File changed while sending.")
                        }
                    }
                }
                Request.Builder().url(url).post(content).build()
            }
            for (upload in uploads) execute(client.newCall(upload)) { Unit }
            return accepted.size
        } catch (e: Exception) {
            val url = "$base/cancel".toHttpUrl().newBuilder().addQueryParameter("sessionId", session).build()
            val cancel = Request.Builder().url(url).post(ByteArray(0).toRequestBody()).build()
            try { pinned.newCall(cancel).execute().close() } catch (_: IOException) { }
            throw e
        }
    }
}
