package app.archdrop.android

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import okhttp3.tls.HeldCertificate
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import javax.net.ssl.SSLException

class SenderTest {
    @Test fun sendOverPinnedHttps() = runBlocking {
        val pin = java.util.concurrent.atomic.AtomicReference<String?>(null)
        val receiving = Receiver(pinHash = pin::get)
        val identity = Identity(HeldCertificate.Builder().rsa2048().build())
        val local = Peer("Phone", identity.fingerprint, PORT, "Android", "mobile")
        val remote = Identity(HeldCertificate.Builder().rsa2048().build())
        val peer = Peer("PC", remote.fingerprint, 0, "Windows", "desktop")
        val server = Registration(remote, peer).server("127.0.0.1", receiving) { _, _ -> }
        server.start(wait = false)
        try {
            val port = server.engine.resolvedConnectors().single().port
            val device = Nearby("127.0.0.1", peer.copy(port = port), 0)
            val data = ByteArray(256 * 1024 + 15) { it.toByte() }
            var opens = 0
            val file = SourceFile("photo.jpg", data.size.toLong(), "image/jpeg") {
                opens++
                data.inputStream()
            }
            val empty = SourceFile("empty.txt", 0, "text/plain") { byteArrayOf().inputStream() }
            val saved = mutableMapOf<String, ByteArray>()
            val store = Destination { name ->
                object : PendingFile {
                    val sink = ByteArrayOutputStream()
                    override fun open() = sink
                    override fun publish() { saved[name] = sink.toByteArray() }
                    override fun close() = Unit
                }
            }
            val wrong = device.copy(peer = device.peer.copy(fingerprint = identity.fingerprint))
            assertThrows(SSLException::class.java) { Sender().send(identity, local, wrong, listOf(file)) {} }
            assertNull(receiving.transfer.value)
            suspend fun pending() = withTimeout(5000) { receiving.transfer.filterNotNull().first() }
            val rejected = async(Dispatchers.IO) {
                runCatching { Sender().send(identity, local, device, listOf(file)) {} }
            }
            receiving.stop(pending().id, "Declined")
            assertTrue(rejected.await().exceptionOrNull() is SendFailure)
            assertEquals(0, opens)

            pin.set(Pin.hash("012345"))
            for (incorrect in listOf(null, "123456")) {
                assertThrows(PinRequired::class.java) {
                    Sender().send(identity, local, device, listOf(file), incorrect) {}
                }
                assertNull(receiving.transfer.value)
                assertEquals(0, opens)
            }
            var last = SendProgress("")
            val send = async(Dispatchers.IO) {
                Sender().send(identity, local, device, listOf(file, empty), "012345") { last = it }
            }
            val offer = pending()
            assertEquals(2, offer.offer.files.size)
            assertEquals(0, opens)
            receiving.accept(offer.id, store)
            assertEquals(2, send.await())
            assertArrayEquals(data, saved[file.name])
            assertArrayEquals(byteArrayOf(), saved[empty.name])
            assertEquals(1, opens)
            assertEquals(data.size.toLong(), last.sent)

            pin.set(null)
            val sender = Sender()
            val cancelled = async(Dispatchers.IO) {
                runCatching {
                    sender.send(identity, local, device, listOf(file)) {
                        if (it.sent > 0) sender.cancel()
                    }
                }
            }
            receiving.accept(pending().id, store)
            assertTrue(cancelled.await().isFailure)
            withTimeout(5000) { receiving.transfer.first { it == null } }
            assertEquals(2, saved.size)
        } finally {
            server.stop(0, 1000)
        }
    }
}
