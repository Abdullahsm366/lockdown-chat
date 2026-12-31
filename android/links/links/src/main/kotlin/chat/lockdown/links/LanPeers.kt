package chat.lockdown.links

import java.io.IOException
import java.net.*
import java.util.concurrent.Semaphore
import javax.net.SocketFactory
import kotlin.concurrent.thread

/**
 * Phones on one IP network find each other and talk directly, with no server. The network can be a home router
 * without internet, a phone's hotspot, a Wi-Fi Direct group, a cable, Wi-Fi HaLow or a power-line adapter.
 *
 * Each phone listens on TCP and calls out over UDP every few seconds:
 *   "LDB1" || token(8) || tcp port(2)
 * The phone with the smaller token connects. The other one waits, then tries too.
 */
class LanPeers(
    private val loop: Loop, private val hub: StreamHub, private val via: String,
    private val sockets: SocketFactory = SocketFactory.getDefault(),
    /** Ties the UDP socket to the right network on Android. */
    private val bindUdp: (DatagramSocket) -> Unit = {},
    private val beaconPort: Int = BEACON_PORT,
    /** Where to call out, or null for the broadcast address of every interface. */
    private val targets: (() -> List<InetSocketAddress>)? = null,
) {
    private var server: ServerSocket? = null
    private var udp: DatagramSocket? = null
    private var up = false
    private val calling = HashSet<String>()
    private val retryAt = HashMap<String, Long>()
    private val firstSeen = HashMap<String, Long>()
    var port = 0; private set
    /** What the network threads may leave with a busy app. */
    private val gate = Semaphore(32)
    private fun hand(what: () -> Unit) { gate.acquire(); loop.post { try { what() } finally { gate.release() } } }

    @Throws(IOException::class)
    fun start() {
        if (up) return
        val s = try { ServerSocket(TCP_PORT) } catch (_: IOException) { ServerSocket(0) }
        server = s; port = s.localPort; up = true
        thread(name = "links-accept", isDaemon = true) {
            try { while (true) s.accept().let { c -> hand { if (up) take(c, false) else c.close() } } } catch (_: IOException) {}
        }
        try {
            val u = DatagramSocket(null).apply { reuseAddress = true; broadcast = true; bind(InetSocketAddress(beaconPort)) }
            udp = u
            bindUdp(u)
            thread(name = "links-beacon", isDaemon = true) { listen(u) }
            call()
        } catch (_: IOException) { udp?.close(); udp = null } // direct calls still work
    }

    fun stop() {
        if (!up) return
        up = false
        server?.close(); udp?.close(); server = null; udp = null
        hub.closeAll(via)
        calling.clear(); retryAt.clear(); firstSeen.clear()
    }

    private fun call() {
        val u = udp ?: return
        val b = MAGIC + hub.token + byteArrayOf((port ushr 8).toByte(), port.toByte())
        val list = targets?.invoke()
        thread(name = "links-call", isDaemon = true) {
            for (t in list ?: broadcasts()) try { u.send(DatagramPacket(b, b.size, t)) } catch (_: IOException) {} catch (_: SecurityException) {}
        }
        loop.later(CALL_MS) { if (up && udp === u) call() }
    }

    private fun broadcasts() = try {
        NetworkInterface.getNetworkInterfaces().asSequence().filter { it.isUp && !it.isLoopback }
            .flatMap { it.interfaceAddresses }.mapNotNull { it.broadcast }.map { InetSocketAddress(it, beaconPort) }.toList()
    } catch (_: SocketException) { emptyList() }

    private fun listen(u: DatagramSocket) {
        val p = DatagramPacket(ByteArray(64), 64)
        try {
            while (true) {
                p.length = 64
                u.receive(p)
                if (p.length != 14 || !p.data.copyOf(4).contentEquals(MAGIC)) continue
                val token = p.data.copyOfRange(4, 12); val port = u16(p.data, 12); val from = p.address
                hand { found(token, from, port) }
            }
        } catch (_: IOException) {}
    }

    /** Also fed by mDNS, which is how an iPhone is found. */
    fun found(token: ByteArray, address: InetAddress, port: Int) {
        if (!up || token.size != 8 || port !in 1..65535 || token.contentEquals(hub.token) || hub.has(via, token)) return
        val k = hex(token)
        if (firstSeen.size > 1000) { firstSeen.clear(); retryAt.clear() }
        val first = firstSeen.getOrPut(k) { loop.now() }
        if (hex(hub.token) > k && loop.now() - first < WAIT_MS) return
        dial(address, port, k)
    }

    /** Connects to a known address, such as the owner of a Wi-Fi Direct group. */
    fun dial(address: InetAddress, port: Int = TCP_PORT, name: String = "$address:$port") {
        if (!up || !near(address) || calling.size >= 16 || hub.connected(via) >= MAX_PEERS || (retryAt[name] ?: 0) > loop.now() || !calling.add(name)) return
        retryAt[name] = loop.now() + RETRY_MS
        thread(name = "links-dial", isDaemon = true) {
            val s = try { sockets.createSocket().apply { connect(InetSocketAddress(address, port), 8000) } } catch (_: IOException) { null }
            loop.post { calling -= name; if (s != null) if (up) take(s, true) else s.close() }
        }
    }

    private fun take(s: Socket, weCalled: Boolean) {
        if (hub.connected(via) >= MAX_PEERS || !near(s.inetAddress)) return s.close()
        try { s.tcpNoDelay = true; s.sendBufferSize = 64 * 1024; hub.adopt(via, s.getInputStream(), s.getOutputStream(), s, weCalled) } catch (_: IOException) { s.close() }
    }

    companion object {
        /** Private addresses only: nobody reaches this port from the internet, and nobody makes the phone call out to it. */
        fun near(a: InetAddress) = a.isSiteLocalAddress || a.isLinkLocalAddress || a.isLoopbackAddress || a is Inet6Address && a.address[0].toInt() and 0xfe == 0xfc

        private val MAGIC = "LDB1".toByteArray()
        const val BEACON_PORT = 47653
        const val TCP_PORT = 47654
        private const val CALL_MS = 5000L
        private const val WAIT_MS = 12_000L
        private const val RETRY_MS = 8000L
        const val MAX_PEERS = StreamHub.MAX_LINKS
    }
}
