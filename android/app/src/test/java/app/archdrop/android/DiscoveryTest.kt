package app.archdrop.android

import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.security.cert.CertificateException
import java.io.IOException
import kotlinx.coroutines.runBlocking

class DiscoveryTest {
    private val local = "b".repeat(64)
    private val peer = Peer("Office PC", "a".repeat(64), 53318, "Windows", "desktop")

    @Test fun announcementAndFallback() {
        assertEquals(peer.copy(announce = true), Peer.parse(peer.json(true), local))
        assertEquals(peer, Peer.parse(peer.json(false), local))
        assertEquals(peer, Peer.parse(peer.json(), local))
        assertFalse(JSONObject(peer.json()).has("announce"))
        assertFalse(JSONObject(peer.json(response = true)).has("port"))
    }

    @Test fun rejectsSelfAndMalformedPackets() {
        assertNull(Peer.parse(peer.json(), peer.fingerprint.uppercase()))
        assertNull(Peer.parse("{", local))
        assertNull(Peer.parse(" ".repeat(MAX_MESSAGE) + peer.json(), local))
        assertNull(Peer.parse(peer.copy(alias = "a\nb").json(), local))
        assertNull(Peer.parse(peer.copy(port = 65536).json(), local))
        assertNull(Peer.parse(peer.copy(fingerprint = "z".repeat(64)).json(), local))
        assertNull(Peer.parse(peer.json().replace("https", "http"), local))
        assertNull(Peer.parse(peer.json().replace("2.2", "3.0"), local))
    }

    @Test fun onlyAnnouncedLeafIsTrusted() {
        val leaf = HeldCertificate.Builder().build().certificate
        val other = HeldCertificate.Builder().build().certificate
        val trust = PeerTrust(leaf.fingerprint().uppercase())
        trust.checkServerTrusted(arrayOf(leaf), "EC")
        assertThrows(CertificateException::class.java) {
            trust.checkServerTrusted(arrayOf(other, leaf), "EC")
        }
        assertThrows(CertificateException::class.java) {
            trust.checkServerTrusted(emptyArray(), "EC")
        }
    }

    @Test fun httpsRegistrationRequiresMatchingFingerprint() {
        val receiver = Identity(HeldCertificate.Builder().rsa2048().build())
        val sender = Identity(HeldCertificate.Builder().rsa2048().build())
        val remote = peer.copy(fingerprint = receiver.fingerprint, port = 0)
        val mobile = Peer("Phone", sender.fingerprint, PORT, "Android", "mobile")
        val received = java.util.concurrent.LinkedBlockingQueue<Peer>()
        val server = Registration(receiver, remote).server("127.0.0.1") { _, p -> received.add(p) }
        server.start(wait = false)
        try {
            val port = runBlocking { server.engine.resolvedConnectors().single().port }
            val client = Registration(sender, mobile)
            assertTrue(client.reply("127.0.0.1", remote.copy(port = port)))
            assertEquals(mobile, received.poll())
            assertThrows(IOException::class.java) {
                client.reply("127.0.0.1", peer.copy(port = port))
            }
            assertTrue(received.isEmpty())
        } finally {
            server.stop(0, 1000)
        }
    }
}
