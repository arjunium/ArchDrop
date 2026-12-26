package app.archdrop.android

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.wifi.WifiManager
import android.os.Build
import android.os.SystemClock
import android.util.Log
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.net.DatagramPacket
import java.net.BindException
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.MulticastSocket
import java.net.NetworkInterface
import java.net.ServerSocket
import java.net.SocketTimeoutException

data class Nearby(val ip: String, val peer: Peer, val seen: Long = SystemClock.elapsedRealtime())

data class DiscoveryState(
    val status: String = "Connecting to Wi-Fi…",
    val peers: List<Nearby> = emptyList(),
    val local: Peer? = null,
)

private data class WifiLink(val network: Network, val address: Inet4Address)

class Discovery(private val context: ArchDrop, private val receiver: Receiver) {
    val state = MutableStateFlow(DiscoveryState())
    private val refresh = MutableStateFlow(0)
    fun refresh() { refresh.update { it + 1 } }

    private fun wifiLinks() = callbackFlow<WifiLink?> {
        val manager = context.getSystemService(ConnectivityManager::class.java)!!
        val request = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build()
        val callback = object : ConnectivityManager.NetworkCallback() {
            private var current: Network? = null
            override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                current = network
                val ip = linkProperties.linkAddresses.map { it.address }.filterIsInstance<Inet4Address>().firstOrNull()
                trySend(ip?.let { WifiLink(network, it) })
            }
            override fun onLost(network: Network) {
                if (current == network) trySend(null)
            }
        }
        trySend(null)
        manager.registerNetworkCallback(request, callback)
        awaitClose { manager.unregisterNetworkCallback(callback) }
    }.distinctUntilChanged()

    suspend fun run(): Unit = withContext(Dispatchers.IO) {
        refresh.collectLatest {
            try {
                wifiLinks().collectLatest { link ->
                    state.value = DiscoveryState("Connect to Wi-Fi to find devices.")
                    if (link != null) {
                        state.value = DiscoveryState("Starting discovery…")
                        // Serialize restarts across Activity recreation while the old socket closes.
                        listener.withLock { discover(link) }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ArchDrop", "Discovery unavailable", e)
                state.value = DiscoveryState("Discovery unavailable. Check Wi-Fi, close other sharing apps and retry.")
            }
        }
    }

    private fun found(ip: String, peer: Peer) {
        val item = Nearby(ip, peer)
        state.update { current ->
            val others = current.peers.filterNot { it.peer.fingerprint == peer.fingerprint }
            current.copy(peers = (others + item).takeLast(128))
        }
    }

    private suspend fun discover(link: WifiLink) {
        val ip = link.address.hostAddress!!
        val adapter = NetworkInterface.getByInetAddress(link.address) ?: error("Wi-Fi disconnected")
        val identity = Identity.load(context)
        val settings = context.preferences.options.value
        // Another LocalSend-compatible app may already own the default TCP port.
        val port = try {
            ServerSocket(settings.port, 1, link.address).use { it.localPort }
        } catch (_: BindException) {
            ServerSocket(0, 1, link.address).use { it.localPort }
        }
        val local = Peer(settings.alias, identity.fingerprint, port, Build.MODEL, "mobile")
        val registration = Registration(identity, local)
        val server = registration.server(ip, receiver) { remote, peer ->
            Log.d("ArchDrop", "Received HTTPS registration")
            found(remote, peer)
        }
        val lock = context.getSystemService(WifiManager::class.java)!!.createMulticastLock("ArchDrop")
        lock.acquire()
        try {
            server.start(wait = false)
            MulticastSocket(null).use { socket ->
                socket.reuseAddress = true
                socket.bind(InetSocketAddress(settings.port))
                socket.networkInterface = adapter
                socket.soTimeout = 500
                val group = InetSocketAddress("224.0.0.167", settings.port)
                socket.joinGroup(group, adapter)
                state.value = DiscoveryState("$ip:$port", local = local)
                listen(socket, group, local, registration)
            }
        } finally {
            lock.release()
            receiver.transfer.value?.let { receiver.stop(it.id, "Network disconnected.") }
            server.stop(0, 1000)
        }
    }

    private suspend fun listen(
        socket: MulticastSocket, group: InetSocketAddress, local: Peer, registration: Registration,
    ) = coroutineScope {
        fun send(announce: Boolean) {
            val bytes = local.json(announce).encodeToByteArray()
            socket.send(DatagramPacket(bytes, bytes.size, group))
        }
        val buffer = ByteArray(MAX_MESSAGE + 1)
        val replies = Semaphore(4)
        var nextAnnouncement = 0L
        while (isActive) {
            val now = SystemClock.elapsedRealtime()
            if (now >= nextAnnouncement) {
                state.update { s -> s.copy(peers = s.peers.filter { now - it.seen < 90_000 }) }
                send(true)
                nextAnnouncement = now + 30_000
            }
            val packet = DatagramPacket(buffer, buffer.size)
            try {
                socket.receive(packet)
            } catch (_: SocketTimeoutException) {
                continue
            }
            val address = packet.address
            if (packet.length > MAX_MESSAGE || address !is Inet4Address ||
                address.isLoopbackAddress || address.isMulticastAddress || address.isAnyLocalAddress
            ) continue
            val peer = Peer.parse(buffer.decodeToString(0, packet.length), local.fingerprint) ?: continue
            val ip = address.hostAddress!!
            Log.d("ArchDrop", "Received UDP discovery; announce=${peer.announce}")
            found(ip, peer)
            if (peer.announce && replies.tryAcquire()) launch {
                try {
                    val registered = try {
                        registration.reply(ip, peer)
                    } catch (e: java.io.IOException) {
                        Log.d("ArchDrop", "HTTPS registration failed", e)
                        false
                    }
                    if (registered) Log.d("ArchDrop", "Pinned HTTPS registration succeeded")
                    else if (isActive) send(false)
                } finally {
                    replies.release()
                }
            }
        }
    }

    companion object {
        private val listener = Mutex()
    }
}
