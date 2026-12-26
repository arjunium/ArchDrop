package app.archdrop.android

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.tls.HeldCertificate
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.security.MessageDigest

class ReceiverTest {
    @Test fun unsafeNames() {
        for (name in listOf("../a", "a\\b", "/tmp/file", "C:abc", "COM1.txt", "CON", "nul .txt",
            "a\u202Etxt", "a\nb", "a.", ".", "..", " ", "💡".repeat(80))) {
            assertFalse(name, safeName(name))
        }
        assertTrue(safeName("Picture (2).jpg"))
    }

    private val metadata = """{"info":{"alias":"PC","version":"2.2","protocol":"https"},
        "files":{"a":{"id":"a","fileName":"test.txt","size":3,"fileType":"text/plain"}}}"""

    @Test fun invalidMetadata() {
        for (bad in listOf(metadata.replace("test.txt", "../file"), metadata.replace(":3", ":-1"),
            metadata.replace("\"id\":\"a\"", "\"id\":\"b\""), metadata.replace(":3", ":1.5"))) {
            assertThrows(IllegalArgumentException::class.java) { Offer.parse(bad) }
        }
    }

    @Test fun uploadRoutes() = runBlocking {
        val target = Receiver()
        val identity = Identity(HeldCertificate.Builder().rsa2048().build())
        val peer = Peer("Android", identity.fingerprint, 0, "Android", "mobile")
        val registration = Registration(identity, peer)
        val server = registration.server("127.0.0.1", target) { _, _ -> }
        server.start(wait = false)
        try {
            val port = server.engine.resolvedConnectors().single().port
            val client = registration.client("127.0.0.1", peer)
            fun post(path: String, body: String = ""): Pair<Int, String> {
                val request = Request.Builder().url("https://127.0.0.1:$port/api/localsend/v2/$path")
                    .post(body.toRequestBody()).build()
                return client.newCall(request).execute().use { it.code to it.body.string() }
            }
            var created = 0
            val published = java.util.Collections.synchronizedList(mutableListOf<String>())
            val storage = Destination {
                created++
                object : PendingFile {
                    val data = ByteArrayOutputStream()
                    override fun open() = data
                    override fun publish() { published.add(data.toString("UTF-8")) }
                    override fun close() = Unit
                }
            }
            suspend fun pending() = withTimeout(2500) { target.transfer.filterNotNull().first() }
            suspend fun approve(body: String): String {
                val reply = async(Dispatchers.IO) { post("prepare-upload", body) }
                val transfer = pending()
                assertTrue(target.accept(transfer.id, storage))
                val response = JSONObject(reply.await().second)
                assertEquals(transfer.id, response.getString("sessionId"))
                val token = response.getJSONObject("files").getString("a")
                return "upload?sessionId=${transfer.id}&fileId=a&token=$token"
            }

            assertEquals(400, post("prepare-upload", metadata.replace("test.txt", "../test")).first)
            val rejected = async(Dispatchers.IO) { post("prepare-upload", metadata) }
            val waiting = pending()
            assertEquals(409, post("prepare-upload", metadata).first)
            assertFalse(target.accept("stale", storage))
            target.stop(waiting.id, "Rejected")
            assertEquals(403, rejected.await().first)
            val path = approve(metadata)
            assertEquals(403, post(path + "wrong", "abc").first)
            assertEquals(409, post(path.replace("sessionId=", "sessionId=x"), "abc").first)
            assertEquals(0, created)
            val id = target.transfer.value!!.id
            assertFalse(target.stop(id, "Wrong IP", "192.168.1.11"))
            assertEquals(200, post("cancel?sessionId=$id").first)
            assertEquals(403, post(path, "abc").first)
            assertEquals(400, post(approve(metadata), "ab").first)
            assertEquals(400, post(approve(metadata), "abcd").first)
            val sha = MessageDigest.getInstance("SHA-256").digest("abc".encodeToByteArray()).toHexString()
            val checked = metadata.replace("\"size\":3", "\"size\":3,\"sha256\":\"$sha\"")
            assertEquals(422, post(approve(checked), "xyz").first)
            assertTrue(published.isEmpty())
            val valid = approve(checked)
            assertEquals(200, post(valid, "abc").first)
            assertEquals(403, post(valid, "abc").first)
            assertEquals(listOf("abc"), published)

            val multi = JSONObject(metadata)
            multi.getJSONObject("files").put("b", JSONObject("""{"id":"b","fileName":"test.txt","size":0}"""))
            val reply = async(Dispatchers.IO) { post("prepare-upload", multi.toString()) }
            val request = pending()
            assertTrue(target.accept(request.id, storage))
            val tokens = JSONObject(reply.await().second).getJSONObject("files")
            fun route(file: String) = "upload?sessionId=${request.id}&fileId=$file&token=${tokens.getString(file)}"
            assertEquals(403, post(route("a").replace("fileId=a", "fileId=b"), "abc").first)
            val first = async(Dispatchers.IO) { post(route("a"), "123").first }
            val second = async(Dispatchers.IO) { post(route("b")).first }
            assertEquals(listOf(200, 200), awaitAll(first, second))
            assertEquals(listOf("", "123", "abc"), published.sorted())
            assertNull(target.transfer.value)
        } finally {
            server.stop(0, 1000)
        }
    }
}
