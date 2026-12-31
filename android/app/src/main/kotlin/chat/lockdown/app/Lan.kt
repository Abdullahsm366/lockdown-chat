package chat.lockdown.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import chat.lockdown.core.*

/** The Wi-Fi network, even without internet, and server discovery on it. All state lives on [handler]. */
class Lan(ctx: Context, private val handler: Handler, private val changed: (networkChanged: Boolean) -> Unit) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val nsd = ctx.getSystemService(NsdManager::class.java)
    private val wifi = ctx.getSystemService(WifiManager::class.java)
    private val lock = ctx.getSystemService(WifiManager::class.java)?.createMulticastLock("lockdown-mdns")?.apply { setReferenceCounted(false) }
    var network: Network? = null; private set
    /** Everything heard of, over Bluetooth too. */
    val book = ServerBook()
    /** This phone's addresses on the Wi-Fi network, and the router's. */
    var nets: List<MyNet> = emptyList(); private set
    private var gateways: List<String> = emptyList()
    /** Signal of the Wi-Fi network itself in dBm. A server on it has no signal of its own. */
    var rssi: Int? = null; private set
    /** Someone is looking at the list of servers, or none is connected. Set by [Node]. */
    var seeking = true
        set(on) { val start = on && !field; field = on; if (start && network != null) { round = 0; askSoon(0) } }
    private var finder: ServerFinder? = null
    private var round = 0
    private var sweptAt = 0L
    private var watching: ConnectivityManager.NetworkCallback? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start() {
        if (watching != null) return
        // Without NET_CAPABILITY_INTERNET, otherwise Android ignores a network with no internet
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { if (n != network) { network = n; nets = emptyList(); gateways = emptyList(); rssi = null; book.newNetwork(); restartDiscovery(); listen(n); changed(true) } }
            override fun onLinkPropertiesChanged(n: Network, p: LinkProperties) { if (n == network) addresses(p) }
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) { if (n == network) rssi = signal(c) }
            override fun onLost(n: Network) { if (n == network) { network = null; nets = emptyList(); rssi = null; book.newNetwork(); stopDiscovery(); deaf(); changed(true) } }
        }
        // requestNetwork, not registerNetworkCallback: asks Android to keep Wi-Fi up alongside mobile data
        cm.requestNetwork(req, cb, handler)
        watching = cb
    }

    fun stop() {
        watching?.let(cm::unregisterNetworkCallback); watching = null
        stopDiscovery(); deaf(); network = null; nets = emptyList(); book.newNetwork()
    }

    // ---- Asking over UDP, where a router drops mDNS ----

    private fun listen(n: Network) {
        deaf()
        val mine = try { ServerFinder(n::bindSocket) { b, live -> handler.post { if (network == n && book.signed(b, live, System.currentTimeMillis())) changed(false) } } } catch (_: java.io.IOException) { return }
        finder = mine.start()
        round = 0; askSoon(200)
    }
    private fun deaf() { handler.removeCallbacks(askTask); finder?.close(); finder = null }
    private val askTask = Runnable { ask() }
    private fun askSoon(ms: Long) { handler.removeCallbacks(askTask); handler.postDelayed(askTask, ms) }

    private fun ask() {
        val f = finder ?: return
        if (!seeking) return
        f.ask(ServerFinder.first(nets, gateways, book.hintedAddresses()))
        val now = System.currentTimeMillis()
        // One by one only when asking everyone brought nothing, and not often
        if (round >= 3 && nets.isNotEmpty() && now - sweptAt > 120_000 && book.list(emptyList(), nets, now).none { it.id != null }) { sweptAt = now; f.ask(ServerFinder.sweep(nets)) }
        askSoon(if (round++ < 3) 1500 else 20_000)
    }

    private fun addresses(p: LinkProperties) {
        val now = p.linkAddresses.filter { it.address is java.net.Inet4Address }.map { MyNet(it.address.hostAddress!!, it.prefixLength) }
        if (now == nets) return
        nets = now
        gateways = p.routes.mapNotNull { r -> r.gateway?.takeIf { it is java.net.Inet4Address && !it.isAnyLocalAddress }?.hostAddress }.distinct()
        sweptAt = 0; round = 0; askSoon(100); changed(false)
    }

    @Suppress("DEPRECATION")
    private fun signal(c: NetworkCapabilities): Int? =
        (if (Build.VERSION.SDK_INT >= 29) c.signalStrength else wifi?.connectionInfo?.rssi)?.takeIf { it in -120..-1 }

    private fun restartDiscovery() {
        stopDiscovery()
        lock?.acquire()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) = Unit
            override fun onDiscoveryStopped(t: String) = Unit
            override fun onStartDiscoveryFailed(t: String, code: Int) { handler.post { if (discovery === this) discovery = null } }
            override fun onStopDiscoveryFailed(t: String, code: Int) = Unit
            override fun onServiceFound(s: NsdServiceInfo) { handler.post { pending.addLast(s); resolveNext() } }
            override fun onServiceLost(s: NsdServiceInfo) { handler.post { if (book.mdnsLost(s.serviceName)) changed(false) } }
        }
        discovery = l
        nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, l)
    }

    private fun stopDiscovery() {
        discovery?.let { try { nsd.stopServiceDiscovery(it) } catch (_: IllegalArgumentException) {} }
        discovery = null; pending.clear(); resolving = false
        if (lock?.isHeld == true) lock.release()
    }

    @Suppress("DEPRECATION") @SuppressLint("NewApi")
    private fun resolveNext() {
        if (resolving) return
        val s = pending.removeFirstOrNull() ?: return
        resolving = true
        nsd.resolveService(s, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) { handler.post { resolving = false; resolveNext() } }
            override fun onServiceResolved(i: NsdServiceInfo) { handler.post {
                resolving = false
                fun txt(k: String) = i.attributes[k]?.let { String(it) }
                val id = txt("id"); val fp = txt("fp"); val host = address(i)
                val b = Beacon.fromTxt(i.port, ::txt)
                if (network != null && b != null) { book.mdns(i.serviceName, b); changed(false) }
                // A broken signature is not an old server
                else if (network != null && txt("sig") == null && host != null && ServerInfo.isHex64(id) && ServerInfo.isHex64(fp)) {
                    book.unsigned(i.serviceName, ServerInfo(host, i.port, id, fp, txt("name").orEmpty().takeIf(Card::validName).orEmpty())); changed(false)
                }
                resolveNext()
            } }
        })
    }

    /** IPv4 first. A link-local IPv6 address (fe80) is useless without its interface number. */
    private fun address(i: NsdServiceInfo): String? {
        @Suppress("DEPRECATION") val all = if (android.os.Build.VERSION.SDK_INT >= 34) i.hostAddresses else listOfNotNull(i.host)
        return (all.firstOrNull { it is java.net.Inet4Address } ?: all.firstOrNull { !it.isLinkLocalAddress })?.hostAddress
    }

    companion object { private const val TYPE = "_lockdownchat._tcp" }
}
