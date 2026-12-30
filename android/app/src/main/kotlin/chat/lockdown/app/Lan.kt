package chat.lockdown.app

import android.annotation.SuppressLint
import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Handler
import chat.lockdown.core.ServerInfo

/** The Wi-Fi network, even without internet, and server discovery on it. All state lives on [handler]. */
class Lan(ctx: Context, private val handler: Handler, private val changed: (networkChanged: Boolean) -> Unit) {
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val nsd = ctx.getSystemService(NsdManager::class.java)
    private val lock = ctx.getSystemService(WifiManager::class.java)?.createMulticastLock("lockdown-mdns")?.apply { setReferenceCounted(false) }
    var network: Network? = null; private set
    val found = LinkedHashMap<String, ServerInfo>()
    private var watching: ConnectivityManager.NetworkCallback? = null
    private var discovery: NsdManager.DiscoveryListener? = null
    private val pending = ArrayDeque<NsdServiceInfo>()
    private var resolving = false

    fun start() {
        if (watching != null) return
        // Without NET_CAPABILITY_INTERNET, otherwise Android ignores a network with no internet
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) { if (n != network) { network = n; found.clear(); restartDiscovery(); changed(true) } }
            override fun onLost(n: Network) { if (n == network) { network = null; found.clear(); stopDiscovery(); changed(true) } }
        }
        // requestNetwork, not registerNetworkCallback: asks Android to keep Wi-Fi up alongside mobile data
        cm.requestNetwork(req, cb, handler)
        watching = cb
    }

    fun stop() {
        watching?.let(cm::unregisterNetworkCallback); watching = null
        stopDiscovery(); network = null; found.clear()
    }

    private fun restartDiscovery() {
        stopDiscovery()
        lock?.acquire()
        val l = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) = Unit
            override fun onDiscoveryStopped(t: String) = Unit
            override fun onStartDiscoveryFailed(t: String, code: Int) { handler.post { if (discovery === this) discovery = null } }
            override fun onStopDiscoveryFailed(t: String, code: Int) = Unit
            override fun onServiceFound(s: NsdServiceInfo) { handler.post { pending.addLast(s); resolveNext() } }
            override fun onServiceLost(s: NsdServiceInfo) { handler.post { if (found.values.removeAll { it.name == s.serviceName }) changed(false) } }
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
                if (network != null && host != null && ServerInfo.isHex64(id) && ServerInfo.isHex64(fp)) {
                    found[id!!] = ServerInfo(host, i.port, id, fp, i.serviceName.take(60)); changed(false)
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
