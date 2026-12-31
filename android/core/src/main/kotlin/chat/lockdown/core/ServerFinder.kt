package chat.lockdown.core

import java.io.IOException
import java.net.DatagramPacket
import java.net.DatagramSocket
import java.net.InetAddress
import java.net.InetSocketAddress
import java.util.concurrent.Executors

/**
 * Asks "which servers are here?" over UDP and listens to those that announce themselves. It works where a
 * router drops mDNS. Nothing works where a router keeps its devices apart: there the phone cannot reach the server at all.
 * [prepare] ties the socket to the Wi-Fi network. [found] is called on a thread of its own.
 */
class ServerFinder(private val prepare: (DatagramSocket) -> Unit, private val port: Int = Beacon.PORT, private val found: (Beacon, live: Boolean) -> Unit) {
    private val nonce = Crypto.randomBytes(16)
    private val sender = Executors.newSingleThreadExecutor { Thread(it, "find-ask").apply { isDaemon = true } }
    @Volatile private var closed = false
    // Without the usual port, answers still arrive but announcements do not
    private val socket = try { open(port) } catch (_: IOException) { open(0) }
    private fun open(p: Int) = DatagramSocket(null as java.net.SocketAddress?).apply {
        reuseAddress = true; broadcast = true
        try { bind(InetSocketAddress(p)) } catch (e: IOException) { close(); throw e }
    }

    fun start(): ServerFinder {
        try { prepare(socket) } catch (_: IOException) {} // the network has just gone, and a new one brings a new finder
        Thread({ listen() }, "find-listen").apply { isDaemon = true }.start()
        return this
    }

    private fun listen() {
        val buf = ByteArray(2048); val mine = Bytes.hex(nonce)
        val rate = HashMap<InetAddress, Long>()
        while (!closed) try {
            val p = DatagramPacket(buf, buf.size)
            socket.receive(p)
            if (p.length < 100 || buf[0] != '{'.code.toByte()) continue
            // One sender may not keep the phone busy checking signatures
            val now = System.nanoTime() / 1_000_000
            if (rate.size > 500) rate.clear()
            if (now - (rate[p.address] ?: -1000) < 50) continue
            rate[p.address] = now
            val b = Beacon.fromJson(buf.copyOf(p.length)) ?: continue
            if (b.nonce == mine) found(b, true) else if (b.nonce.isEmpty()) found(b, false)
        } catch (_: IOException) { if (!closed) Thread.sleep(200) }
    }

    /** Sends the question, slowly when there are many addresses. */
    fun ask(targets: List<String>) {
        if (closed) return
        val q = "LDCQ1".toByteArray() + nonce + ByteArray(ASK - 21)
        sender.execute {
            targets.forEachIndexed { i, t ->
                if (closed) return@execute
                try { socket.send(DatagramPacket(q, q.size, InetAddress.getByName(t), port)) } catch (_: IOException) {} // no route to this one, try the next
                if (i >= 8) Thread.sleep(6)
            }
        }
    }

    /** The sender sees [closed] before its next question. Interrupting its pause would end the whole app. */
    fun close() { closed = true; sender.shutdown(); socket.close() }

    companion object {
        /** The server refuses shorter questions, so that it cannot be used to flood others. */
        const val ASK = 900

        /** [known] comes from Bluetooth, where anyone can claim any address, so only a few on this very network are asked. Everyone at once, then the router's address, which is the server itself on a hotspot that a computer broadcasts. */
        fun first(nets: List<MyNet>, gateways: List<String>, known: List<String>): List<String> =
            (listOf("255.255.255.255") + nets.filter { it.prefix < 31 }.map { MyNet.text(MyNet.bits(it.ip) or (-1 ushr it.prefix)) } + gateways + known.filter { k -> nets.any { it.prefix < 31 && it.has(k) } }.take(16)).filter(Beacon::isIpv4).distinct()

        /** One by one, for networks that drop broadcasts: at most the 254 addresses around this phone. */
        fun sweep(nets: List<MyNet>): List<String> = nets.filter { it.prefix < 31 }.take(1).flatMap { n ->
            val size = 32 - n.prefix.coerceAtLeast(24); val mask = -1 shl size; val base = MyNet.bits(n.ip) and mask
            (1 until (1 shl size) - 1).map { MyNet.text(base or it) }.filter { it != n.ip }
        }
    }
}
