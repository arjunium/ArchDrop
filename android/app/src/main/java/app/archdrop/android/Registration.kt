package app.archdrop.android

import io.ktor.http.ContentType
import io.ktor.http.HttpStatusCode
import io.ktor.server.engine.embeddedServer
import io.ktor.server.engine.sslConnector
import io.ktor.server.netty.Netty
import io.ktor.server.request.receiveChannel
import io.ktor.server.response.respond
import io.ktor.server.response.respondText
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import io.ktor.utils.io.readRemaining
import kotlinx.io.readByteArray
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.Proxy
import java.security.cert.X509Certificate
import java.util.concurrent.TimeUnit
import javax.net.ssl.KeyManagerFactory
import javax.net.ssl.SSLContext

class Registration(private val identity: Identity, private val local: Peer) {
    private val keys = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm()).apply {
        init(identity.store, charArrayOf())
    }.keyManagers

    fun server(ip: String, receiver: Receiver? = null, found: (String, Peer) -> Unit) = embeddedServer(Netty, configure = {
        connectionGroupSize = 1
        workerGroupSize = 2
        callGroupSize = 2
        enableHttp2 = false
        requestReadTimeoutSeconds = 120
        sslConnector(identity.store, "archdrop", { charArrayOf() }, { charArrayOf() }) {
            host = ip
            port = local.port
        }
    }) {
        routing {
            receiver?.routes(this)
            post(REGISTER) {
                val bytes = call.receiveChannel().readRemaining(MAX_MESSAGE + 1L).readByteArray()
                val peer = if (bytes.size <= MAX_MESSAGE) Peer.parse(bytes.decodeToString(), local.fingerprint) else null
                if (peer == null) {
                    call.respond(HttpStatusCode.BadRequest)
                    return@post
                }
                // The body describes a candidate. Only a pinned connection can authenticate it.
                found(call.request.local.remoteAddress, peer)
                call.respondText(local.json(response = true), ContentType.Application.Json)
            }
        }
    }

    internal fun client(ip: String, peer: Peer): OkHttpClient {
        val trust = PeerTrust(peer.fingerprint)
        val ssl = SSLContext.getInstance("TLS").apply { init(keys, arrayOf(trust), null) }
        return OkHttpClient.Builder()
            .proxy(Proxy.NO_PROXY)
            .followRedirects(false)
            .callTimeout(3, TimeUnit.SECONDS)
            .sslSocketFactory(ssl.socketFactory, trust)
            .hostnameVerifier { host, session ->
                val leaf = session.peerCertificates.firstOrNull() as? X509Certificate
                host == ip && peer.fingerprint.equals(leaf?.fingerprint(), ignoreCase = true)
            }
            .build()
    }

    fun reply(ip: String, peer: Peer): Boolean {
        val client = client(ip, peer)
        val request = Request.Builder().url("https://$ip:${peer.port}$REGISTER")
            .header("Connection", "close")
            .post(local.json().toRequestBody("application/json".toMediaType())).build()
        return client.newCall(request).execute().use { it.isSuccessful }
    }
}
