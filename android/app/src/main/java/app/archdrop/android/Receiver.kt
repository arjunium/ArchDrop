package app.archdrop.android

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.Route
import io.ktor.server.routing.post
import io.ktor.utils.io.ByteReadChannel
import io.ktor.utils.io.readBuffer
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.io.readByteArray
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

internal const val MAX_METADATA = 2 * 1024 * 1024
internal const val API = "/api/localsend/v2"

data class Transfer(
    val id: String,
    val ip: String,
    val offer: Offer,
    val accepted: Boolean = false,
    val received: Long = 0,
    val completed: Int = 0,
)

private class Session(val transfer: Transfer) {
    val approval = CompletableDeferred<Boolean>()
    val tokens = transfer.offer.files.mapValues { UUID.randomUUID().toString() }
    val claimed = mutableSetOf<String>()
    val jobs = mutableSetOf<Job>()
    var destination: Destination? = null
    var lastActivity = System.nanoTime()
}

class Receiver(
    private val pinHash: () -> String? = { null },
    private val canPrompt: () -> Boolean = { true },
) {
    private val pins = PinGate()
    private var session: Session? = null
    private val current = MutableStateFlow<Transfer?>(null)
    val transfer = current.asStateFlow()
    val message = MutableStateFlow<String?>(null)

    @Synchronized private fun begin(ip: String, offer: Offer): Session? {
        if (session != null || !canPrompt()) return null
        val next = Session(Transfer(UUID.randomUUID().toString(), ip, offer))
        session = next
        message.value = null
        current.value = next.transfer
        return next
    }

    @Synchronized fun accept(id: String, destination: Destination): Boolean {
        val active = session ?: return false
        if (active.transfer.id != id || active.destination != null) return false
        active.destination = destination
        active.lastActivity = System.nanoTime()
        current.value = active.transfer.copy(accepted = true)
        active.approval.complete(true)
        return true
    }

    @Synchronized fun stop(id: String, reason: String, ip: String? = null): Boolean {
        val active = session ?: return false
        if (active.transfer.id != id || (ip != null && active.transfer.ip != ip)) return false
        session = null
        current.value = null
        message.value = reason
        active.approval.complete(false)
        active.jobs.toList().forEach { it.cancel() }
        return true
    }

    @Synchronized fun expire() {
        val active = session ?: return
        if (System.nanoTime() - active.lastActivity > 110_000_000_000L) {
            stop(active.transfer.id, "Transfer timed out.")
        }
    }

    fun routes(route: Route) = with(route) {
        post("$API/prepare-upload") {
            val ip = call.request.local.remoteAddress
            val expected = pinHash()
            val supplied = call.request.queryParameters["pin"]
            val status = withContext(Dispatchers.Default) { pins.check(ip, supplied, expected) }
            if (status != 200) return@post call.respond(HttpStatusCode.fromValue(status))
            val bytes = call.receiveChannel().readBuffer(MAX_METADATA + 1L).readByteArray()
            val offer = try {
                require(bytes.size <= MAX_METADATA)
                Offer.parse(bytes.decodeToString(throwOnInvalidSequence = true))
            } catch (_: IllegalArgumentException) {
                null
            } catch (_: java.nio.charset.CharacterCodingException) {
                null
            }
            if (offer == null) return@post call.respond(HttpStatusCode.BadRequest)
            if (pinHash() != expected) return@post call.respond(HttpStatusCode.Unauthorized)
            val active = begin(ip, offer)
                ?: return@post call.respond(HttpStatusCode.Conflict)
            val id = active.transfer.id
            var delivered = false
            try {
                if (withTimeoutOrNull(110_000) { active.approval.await() } != true) {
                    return@post call.respond(HttpStatusCode.Forbidden)
                }
                val body = """{"sessionId":"$id","files":${Json.encodeToString(active.tokens)}}"""
                call.respondText(body, ContentType.Application.Json)
                delivered = true
            } finally {
                if (!delivered) stop(id, "Request expired.")
            }
        }
        post("$API/upload") {
            val query = call.request.queryParameters
            val id = query["sessionId"]
            val file = query["fileId"]
            val token = query["token"]
            if (id == null || file == null || token == null) return@post call.respond(HttpStatusCode.BadRequest)
            val status = upload(call.request.local.remoteAddress, id, file, token, call.receiveChannel())
            call.respondText("", status = HttpStatusCode.fromValue(status))
        }
        post("$API/cancel") {
            val id = call.request.queryParameters["sessionId"] ?: return@post call.respond(HttpStatusCode.BadRequest)
            val cancelled = stop(id, "Sender cancelled the transfer.", call.request.local.remoteAddress)
            call.respondText("", status = if (cancelled) HttpStatusCode.OK else HttpStatusCode.Forbidden)
        }
    }

    private suspend fun upload(ip: String, id: String, fileId: String, token: String, input: ByteReadChannel): Int =
        supervisorScope {
            // Cancel the worker independently so the route can still return a protocol status.
            val worker = async(Dispatchers.IO) {
                val job = coroutineContext.job
                val active = synchronized(this@Receiver) {
                    val s = session ?: return@async 403
                    if (s.transfer.id != id) return@async 409
                    if (s.destination == null || s.transfer.ip != ip || s.tokens[fileId] != token ||
                        !s.claimed.add(fileId)) return@async 403
                    s.jobs.add(job)
                    s
                }
                val file = active.transfer.offer.files.getValue(fileId)
                try {
                    active.destination!!.create(file.fileName).use { pending ->
                        pending.open().use { sink ->
                            file.copy(input, sink) { count ->
                                synchronized(this@Receiver) {
                                    ensureActive()
                                    check(session === active)
                                    active.lastActivity = System.nanoTime()
                                    val state = current.value!!
                                    current.value = state.copy(received = state.received + count)
                                }
                            }
                        }
                        synchronized(this@Receiver) {
                            ensureActive()
                            check(session === active)
                            pending.publish()
                            active.jobs.remove(job)
                            val state = current.value!!
                            if (state.completed + 1 == state.offer.files.size) {
                                val count = state.offer.files.size
                                stop(id, if (count == 1) "Saved 1 file." else "Saved $count files.")
                            } else current.value = state.copy(completed = state.completed + 1)
                        }
                    }
                    200
                } catch (e: Exception) {
                    synchronized(this@Receiver) {
                        active.jobs.remove(job)
                        stop(id, if (e is ChecksumMismatch) "Checksum mismatch." else "Transfer interrupted.")
                    }
                    when (e) {
                        is ChecksumMismatch -> 422
                        is IllegalArgumentException -> 400
                        is CancellationException -> 403
                        else -> 500
                    }
                }
            }
            try { worker.await() } catch (_: CancellationException) { 403 }
        }
}
