package chat.lockdown.links.radio

import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.net.*
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.net.wifi.WifiNetworkSpecifier
import android.net.wifi.aware.*
import android.net.wifi.p2p.WifiP2pConfig
import android.net.wifi.p2p.WifiP2pManager
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceInfo
import android.net.wifi.p2p.nsd.WifiP2pDnsSdServiceRequest
import android.os.Build
import android.os.Handler
import androidx.annotation.RequiresApi
import chat.lockdown.links.*
import java.io.IOException
import java.net.InetAddress
import kotlin.random.Random

private fun hexOf(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
private fun tokenOf(s: String?) = s?.takeIf { it.length == 16 && it.all { c -> c in '0'..'9' || c in 'a'..'f' } }?.let { t -> ByteArray(8) { t.substring(it * 2, it * 2 + 2).toInt(16).toByte() } }

/**
 * Phones on the same network, with no server: a home router without internet, a phone's hotspot joined in the settings,
 * a cable, or any radio bridge that carries a network, such as Wi-Fi HaLow.
 */
class LanCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, changed: () -> Unit) : Carrier(ctx, loop, changed) {
    override val via = Via.LAN
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private val nsd = ctx.getSystemService(NsdManager::class.java)
    private val lock = ctx.getSystemService(WifiManager::class.java)?.createMulticastLock("links")?.apply { setReferenceCounted(false) }
    private val nets = HashMap<Network, LanPeers>()
    private val listening = ArrayList<ConnectivityManager.NetworkCallback>()
    private var shown: NsdManager.RegistrationListener? = null
    private var looking: NsdManager.DiscoveryListener? = null

    override fun supported() = true
    override fun permissions() = if (Build.VERSION.SDK_INT >= 37) listOf("android.permission.ACCESS_LOCAL_NETWORK") else emptyList()

    override fun begin() {
        lock?.acquire()
        for (t in listOf(NetworkCapabilities.TRANSPORT_WIFI, NetworkCapabilities.TRANSPORT_ETHERNET)) {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) = joined(n)
                override fun onLost(n: Network) { nets.remove(n)?.stop(); if (nets.isEmpty()) hide() }
            }
            listening += cb
            cm.registerNetworkCallback(NetworkRequest.Builder().addTransportType(t).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).build(), cb, loop.handler)
        }
        state = CarrierState.ON
    }

    private fun joined(n: Network) {
        if (!running || n in nets) return
        val p = LanPeers(loop, hub, via, n.socketFactory, { n.bindSocket(it) })
        try { p.start() } catch (_: IOException) { return }
        nets[n] = p
        hide(); show(p.port)
    }

    override fun end() { listening.forEach(cm::unregisterNetworkCallback); listening.clear(); hide(); nets.values.forEach { it.stop() }; nets.clear(); if (lock?.isHeld == true) lock.release() }

    /** mDNS besides the broadcast, because an iPhone may only use mDNS. */
    private fun show(port: Int) {
        val i = NsdServiceInfo().apply { serviceName = "ld-${hexOf(hub.token)}"; serviceType = TYPE; setPort(port); setAttribute("t", hexOf(hub.token)) }
        shown = object : NsdManager.RegistrationListener {
            override fun onRegistrationFailed(s: NsdServiceInfo, code: Int) = Unit
            override fun onUnregistrationFailed(s: NsdServiceInfo, code: Int) = Unit
            override fun onServiceRegistered(s: NsdServiceInfo) = Unit
            override fun onServiceUnregistered(s: NsdServiceInfo) = Unit
        }.also { nsd.registerService(i, NsdManager.PROTOCOL_DNS_SD, it) }
        looking = object : NsdManager.DiscoveryListener {
            override fun onDiscoveryStarted(t: String) = Unit
            override fun onDiscoveryStopped(t: String) = Unit
            override fun onStartDiscoveryFailed(t: String, code: Int) = Unit
            override fun onStopDiscoveryFailed(t: String, code: Int) = Unit
            override fun onServiceLost(s: NsdServiceInfo) = Unit
            override fun onServiceFound(s: NsdServiceInfo) { loop.post { resolve(s, 0) } }
        }.also { nsd.discoverServices(TYPE, NsdManager.PROTOCOL_DNS_SD, it) }
    }

    @Suppress("DEPRECATION")
    private fun resolve(s: NsdServiceInfo, tries: Int) {
        val token = tokenOf(s.serviceName.removePrefix("ld-")) ?: return
        if (looking == null || token.contentEquals(hub.token) || hub.has(via, token)) return
        nsd.resolveService(s, object : NsdManager.ResolveListener {
            override fun onResolveFailed(i: NsdServiceInfo, code: Int) { if (tries < 3) loop.later(1000L + Random.nextLong(2000)) { resolve(s, tries + 1) } }
            override fun onServiceResolved(i: NsdServiceInfo) { loop.post { i.host?.let { a -> nets.values.forEach { it.found(token, a, i.port) } } } }
        })
        // the other phone may be the one that should call, or a call may fail, so look again
        loop.later(20_000) { if (looking != null && !hub.has(via, token) && tries < 20) resolve(s, tries + 1) }
    }

    private fun hide() {
        shown?.let { try { nsd.unregisterService(it) } catch (_: IllegalArgumentException) {} }; shown = null
        looking?.let { try { nsd.stopServiceDiscovery(it) } catch (_: IllegalArgumentException) {} }; looking = null
    }

    private companion object { const val TYPE = "_lockdownpeer._tcp" }
}

/**
 * One phone opens a small Wi-Fi network of its own and shows its name and password as a QR code. The others scan it.
 * The code is the standard Wi-Fi one, so an iPhone's camera can join too.
 */
class HotspotCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, private val update: () -> Unit) : Carrier(ctx, loop, update) {
    class Wifi(val name: String, val password: String) {
        fun qr() = "WIFI:T:WPA;S:${esc(name)};P:${esc(password)};;"
        companion object {
            private fun esc(s: String) = s.replace(Regex("([\\\\;,:\"])"), "\\\\$1")
            fun fromQr(t: String): Wifi? {
                if (!t.startsWith("WIFI:")) return null
                val f = Regex("([TSPH]):((?:\\\\.|[^;\\\\])*);").findAll(t.removePrefix("WIFI:")).associate { it.groupValues[1] to it.groupValues[2].replace(Regex("\\\\(.)"), "$1") }
                return f["S"]?.let { s -> f["P"]?.takeIf { it.length in 8..63 }?.let { Wifi(s, it) } }
            }
        }
    }

    override val via = Via.HOTSPOT
    private val wifi = ctx.getSystemService(WifiManager::class.java)
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private var kept: WifiManager.LocalOnlyHotspotReservation? = null
    private var peers: LanPeers? = null
    private var joining: ConnectivityManager.NetworkCallback? = null
    /** The network this phone opened, to show as a QR code. */
    var opened: Wifi? = null; private set
    private var target: Wifi? = null

    override fun supported() = has(PackageManager.FEATURE_WIFI)
    override fun permissions() = wifiPermissions()

    fun open() { stop(); target = null; start() }
    /** Android asks the person to confirm. Below Android 10 the person joins in the phone's settings. */
    fun join(w: Wifi): Boolean { if (Build.VERSION.SDK_INT < 29) return false; stop(); target = w; start(); return true }

    @SuppressLint("MissingPermission") // Carrier.start checked permissions()
    override fun begin() {
        val t = target
        if (t != null && Build.VERSION.SDK_INT >= 29) return joinNow(t)
        wifi.startLocalOnlyHotspot(object : WifiManager.LocalOnlyHotspotCallback() {
            override fun onStarted(r: WifiManager.LocalOnlyHotspotReservation) {
                if (!running) return r.close()
                kept = r
                opened = read(r)
                peers = LanPeers(loop, hub, via).also { try { it.start() } catch (_: IOException) { stop(); state = CarrierState.FAILED; return } }
                state = CarrierState.ON; update()
            }
            override fun onStopped() { if (running) { end(); state = CarrierState.OFF } }
            override fun onFailed(reason: Int) { end(); state = CarrierState.FAILED }
        }, loop.handler)
    }

    @Suppress("DEPRECATION")
    private fun read(r: WifiManager.LocalOnlyHotspotReservation): Wifi? = if (Build.VERSION.SDK_INT >= 30) r.softApConfiguration.let { c ->
        val name = if (Build.VERSION.SDK_INT >= 33) c.wifiSsid?.toString()?.removeSurrounding("\"") else c.ssid
        name?.let { n -> c.passphrase?.let { Wifi(n, it) } }
    } else r.wifiConfiguration?.let { Wifi(it.SSID, it.preSharedKey) }

    @RequiresApi(29)
    private fun joinNow(w: Wifi) {
        val spec = WifiNetworkSpecifier.Builder().setSsid(w.name).setWpa2Passphrase(w.password).build()
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).removeCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET).setNetworkSpecifier(spec).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(n: Network) {
                val p = LanPeers(loop, hub, via, n.socketFactory, { n.bindSocket(it) })
                try { p.start() } catch (_: IOException) { return }
                peers?.stop(); peers = p
                state = CarrierState.ON
                callHost(n, p)
            }
            override fun onUnavailable() { end(); state = CarrierState.FAILED }
            override fun onLost(n: Network) { end(); state = CarrierState.OFF }
        }
        joining = cb
        cm.requestNetwork(req, cb, loop.handler, 60_000)
    }

    /** Some phones drop broadcasts on their hotspot, so call its address directly as well. */
    private fun callHost(n: Network, p: LanPeers) {
        if (peers !== p) return
        if (hub.connected(via) == 0) cm.getLinkProperties(n)?.let { l ->
            val gateway = (if (Build.VERSION.SDK_INT >= 30) l.dhcpServerAddress else null) ?: l.routes.firstOrNull { it.gateway?.isAnyLocalAddress == false }?.gateway
            gateway?.let { p.dial(it) }
        }
        loop.later(10_000) { callHost(n, p) }
    }

    override fun end() {
        peers?.stop(); peers = null
        joining?.let { try { cm.unregisterNetworkCallback(it) } catch (_: IllegalArgumentException) {} }; joining = null
        kept?.close(); kept = null; opened = null
    }
}

/**
 * Wi-Fi Direct without any prompt: one phone opens a group and announces its name and password over Wi-Fi Direct's own
 * service discovery, and phones nearby join it. The password keeps nobody out; messages are protected by the app's
 * own encryption. A phone that finds no group after a while opens one.
 */
@RequiresApi(29)
@SuppressLint("MissingPermission") // Carrier.start checked permissions()
class WifiDirectCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, changed: () -> Unit) : Carrier(ctx, loop, changed) {
    override val via = Via.WIFI_DIRECT
    private val p2p: WifiP2pManager? = ctx.getSystemService(WifiP2pManager::class.java)
    private var channel: WifiP2pManager.Channel? = null
    private var peers: LanPeers? = null
    private var round = 0
    private var inGroup = false
    private var busyUntil = 0L

    override fun supported() = p2p != null && has(PackageManager.FEATURE_WIFI_DIRECT)
    override fun permissions() = wifiPermissions()

    private val events = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!running) return
            when (i.action) {
                WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION -> if (i.getIntExtra(WifiP2pManager.EXTRA_WIFI_STATE, 0) == WifiP2pManager.WIFI_P2P_STATE_DISABLED) { end(); state = CarrierState.RADIO_OFF }
                WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION -> refresh()
            }
        }
    }

    override fun begin() {
        val m = p2p!!
        channel = m.initialize(ctx, loop.handler.looper) { loop.post { if (running) { end(); state = CarrierState.FAILED } } }
        val f = IntentFilter().apply { addAction(WifiP2pManager.WIFI_P2P_STATE_CHANGED_ACTION); addAction(WifiP2pManager.WIFI_P2P_CONNECTION_CHANGED_ACTION) }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(events, f, null, loop.handler, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(events, f, null, loop.handler)
        registered = true
        m.setDnsSdResponseListeners(channel, { _, _, _ -> }) { domain, record, _ ->
            if (domain.startsWith(NAME) && record["v"] == "1") offered(record["n"], record["p"], tokenOf(record["t"]))
        }
        try { peers = LanPeers(loop, hub, via).also { it.start() } } catch (_: IOException) { end(); state = CarrierState.FAILED; return }
        state = CarrierState.ON
        val r = ++round
        // a group left over from an earlier run would block a new one
        m.removeGroup(channel, then { look(r); loop.later(20_000 + Random.nextLong(25_000)) { if (alive(r) && !inGroup && loop.now() > busyUntil) create() } })
    }
    private var registered = false
    private fun alive(r: Int) = running && r == round

    /** Success and failure continue the same way. */
    private fun then(next: () -> Unit) = object : WifiP2pManager.ActionListener {
        override fun onSuccess() { loop.post(next) }
        override fun onFailure(reason: Int) { loop.post(next) }
    }

    private fun look(r: Int) {
        val m = p2p ?: return; val c = channel ?: return
        if (!alive(r)) return
        search()
        loop.later(30_000) { look(r) }
    }
    private fun search() {
        val m = p2p ?: return; val c = channel ?: return
        if (!inGroup) m.clearServiceRequests(c, then { m.addServiceRequest(c, WifiP2pDnsSdServiceRequest.newInstance(), then { m.discoverServices(c, then {}) }) })
    }

    private fun offered(name: String?, pass: String?, token: ByteArray?) {
        if (inGroup || loop.now() < busyUntil || name == null || pass == null || token == null || !name.startsWith("DIRECT-") || pass.length !in 8..63 || token.contentEquals(hub.token)) return
        busyUntil = loop.now() + 30_000
        val cfg = try { WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(pass).build() } catch (_: IllegalArgumentException) { return }
        p2p?.connect(channel, cfg, then {})
    }

    private fun create() {
        val abc = "ABCDEFGHJKLMNPQRSTUVWXYZabcdefghijkmnpqrstuvwxyz23456789"
        fun word(n: Int) = String(CharArray(n) { abc[Random.nextInt(abc.length)] })
        val name = "DIRECT-${word(2)}-LD"; val pass = word(12)
        busyUntil = loop.now() + 15_000
        val cfg = WifiP2pConfig.Builder().setNetworkName(name).setPassphrase(pass).setGroupOperatingBand(WifiP2pConfig.GROUP_OWNER_BAND_2GHZ).build()
        p2p?.createGroup(channel ?: return, cfg, object : WifiP2pManager.ActionListener {
            override fun onFailure(reason: Int) { val r = round; loop.later(30_000) { if (alive(r) && !inGroup) create() } }
            override fun onSuccess() {
                val info = WifiP2pDnsSdServiceInfo.newInstance(NAME, "_lockdown._tcp", mapOf("v" to "1", "n" to name, "p" to pass, "t" to hexOf(hub.token)))
                p2p.clearLocalServices(channel, then { p2p.addLocalService(channel, info, then { p2p.discoverPeers(channel, then {}) }) })
            }
        })
    }

    private fun refresh() {
        p2p?.requestConnectionInfo(channel ?: return) { i ->
            val was = inGroup
            inGroup = i?.groupFormed == true
            if (inGroup && !i.isGroupOwner) callOwner(i.groupOwnerAddress ?: return@requestConnectionInfo)
            if (inGroup && i.isGroupOwner && !was) { val r = round; loop.later(40_000 + Random.nextLong(50_000)) { giveUp(r) } }
            if (was && !inGroup) { busyUntil = 0; hub.closeAll(via); search(); val r = round; loop.later(30_000 + Random.nextLong(40_000)) { if (alive(r) && !inGroup && loop.now() > busyUntil) create() } }
        }
    }
    /** An owner does not look for other groups. If two phones each opened one, they would wait for each other for ever, so a group nobody joined ends after a while. */
    private fun giveUp(r: Int) {
        if (!alive(r) || !inGroup) return
        if (hub.connected(via) > 0) loop.later(60_000) { giveUp(r) } else p2p?.removeGroup(channel ?: return, then { refresh() })
    }
    private fun callOwner(a: InetAddress) { val r = round; if (!alive(r) || !inGroup) return; if (hub.connected(via) == 0) peers?.dial(a); loop.later(10_000) { if (alive(r)) callOwner(a) } }

    override fun end() {
        round++; inGroup = false; busyUntil = 0
        if (registered) { ctx.unregisterReceiver(events); registered = false }
        peers?.stop(); peers = null
        channel?.let { c ->
            p2p?.clearLocalServices(c, null); p2p?.clearServiceRequests(c, null); p2p?.stopPeerDiscovery(c, null)
            p2p?.removeGroup(c, then { if (Build.VERSION.SDK_INT >= 27) c.close() })
        }
        channel = null
    }

    private companion object { const val NAME = "lockdown" }
}

/**
 * Wi-Fi Aware: phones find each other and connect in pairs, with no network and no prompt. Only some phones have it.
 * Between Android phones. An iPhone cannot take part this way: iOS allows it only after pairing.
 */
@RequiresApi(29)
@SuppressLint("MissingPermission") // Carrier.start checked permissions()
class WifiAwareCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, changed: () -> Unit) : Carrier(ctx, loop, changed) {
    override val via = Via.WIFI_AWARE
    private val aware: WifiAwareManager? = ctx.getSystemService(WifiAwareManager::class.java)
    private val cm = ctx.getSystemService(ConnectivityManager::class.java)
    private var session: WifiAwareSession? = null
    private var show: PublishDiscoverySession? = null
    private var find: SubscribeDiscoverySession? = null
    private var peers: LanPeers? = null
    private val paths = HashMap<String, ConnectivityManager.NetworkCallback>()
    private val retryAt = HashMap<String, Long>()
    private var round = 0
    private var registered = false

    override fun supported() = aware != null && has(PackageManager.FEATURE_WIFI_AWARE)
    override fun permissions() = wifiPermissions()

    private val events = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!running) return
            if (aware?.isAvailable == true) { if (session == null) attach() } else { drop(); state = CarrierState.STARTING }
        }
    }

    override fun begin() {
        val f = IntentFilter(WifiAwareManager.ACTION_WIFI_AWARE_STATE_CHANGED)
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(events, f, null, loop.handler, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(events, f, null, loop.handler)
        registered = true
        if (aware!!.isAvailable) attach()
    }

    private fun attach() {
        val r = ++round
        aware?.attach(object : AttachCallback() {
            override fun onAttached(s: WifiAwareSession) { if (!running || r != round) return s.close(); session = s; open(s) }
            override fun onAttachFailed() { if (running && r == round) { end(); state = CarrierState.FAILED } }
        }, loop.handler)
    }

    private fun open(s: WifiAwareSession) {
        val p = LanPeers(loop, hub, via)
        try { p.start() } catch (_: IOException) { end(); state = CarrierState.FAILED; return }
        peers = p
        s.publish(PublishConfig.Builder().setServiceName(SERVICE).setServiceSpecificInfo(hub.token).build(), object : DiscoverySessionCallback() {
            override fun onPublishStarted(x: PublishDiscoverySession) { show = x; state = CarrierState.ON }
            override fun onMessageReceived(h: PeerHandle, m: ByteArray) {
                // someone with a smaller token wants to connect: open our end first, then say so
                val x = show ?: return
                if (m.size != 8) return
                if (path(hexOf(m), WifiAwareNetworkSpecifier.Builder(x, h).setPskPassphrase(pass(m, hub.token)).setPort(p.port).build(), false)) x.sendMessage(h, 1, hub.token)
            }
        }, loop.handler)
        s.subscribe(SubscribeConfig.Builder().setServiceName(SERVICE).build(), object : DiscoverySessionCallback() {
            override fun onSubscribeStarted(x: SubscribeDiscoverySession) { find = x }
            override fun onServiceDiscovered(h: PeerHandle, info: ByteArray, filter: List<ByteArray>) = ask(h, info, round, 0)
            override fun onMessageReceived(h: PeerHandle, m: ByteArray) {
                val x = find ?: return
                if (m.size == 8) path(hexOf(m), WifiAwareNetworkSpecifier.Builder(x, h).setPskPassphrase(pass(hub.token, m)).build(), true)
            }
        }, loop.handler)
    }

    /** The phone with the smaller token starts. It asks again while the other stays in range and unconnected. */
    private fun ask(h: PeerHandle, token: ByteArray, r: Int, tries: Int) {
        if (!running || r != round || token.size != 8 || hexOf(hub.token) >= hexOf(token) || tries > 30) return
        if (!hub.has(via, token) && hexOf(token) !in paths) find?.sendMessage(h, 2, hub.token)
        loop.later(20_000) { ask(h, token, r, tries + 1) }
    }

    private fun path(name: String, spec: WifiAwareNetworkSpecifier, weCall: Boolean): Boolean {
        if (name in paths || paths.size >= MAX || (retryAt[name] ?: 0) > loop.now()) return false
        val req = NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI_AWARE).setNetworkSpecifier(spec).build()
        val cb = object : ConnectivityManager.NetworkCallback() {
            private var called = false
            override fun onCapabilitiesChanged(n: Network, c: NetworkCapabilities) {
                val i = c.transportInfo as? WifiAwareNetworkInfo ?: return
                if (!weCall || called || i.port == 0) return
                val a = i.peerIpv6Addr ?: return
                called = true
                dial(n, a, i.port)
            }
            override fun onLost(n: Network) = gone(name)
            override fun onUnavailable() = gone(name)
        }
        paths[name] = cb
        cm.requestNetwork(req, cb, loop.handler, 30_000)
        return true
    }

    private fun dial(n: Network, a: InetAddress, port: Int) {
        if (!LanPeers.near(a)) return
        kotlin.concurrent.thread(isDaemon = true) {
            val s = try { n.socketFactory.createSocket(a, port) } catch (_: IOException) { null }
            loop.post { if (s != null) try { if (running) { s.tcpNoDelay = true; s.sendBufferSize = 64 * 1024; hub.adopt(via, s.getInputStream(), s.getOutputStream(), s, true) } else s.close() } catch (_: IOException) {} }
        }
    }

    private fun gone(name: String) { paths.remove(name)?.let(::release); retryAt[name] = loop.now() + 5000 }
    private fun release(cb: ConnectivityManager.NetworkCallback) { try { cm.unregisterNetworkCallback(cb) } catch (_: IllegalArgumentException) {} }
    /** Not a secret, only what the radio needs to encrypt the link. Messages have the app's own encryption. */
    private fun pass(a: ByteArray, b: ByteArray) = "ld-${hexOf(a)}-${hexOf(b)}"

    private fun drop() { round++; paths.values.toList().forEach(::release); paths.clear(); show?.close(); find?.close(); session?.close(); show = null; find = null; session = null; peers?.stop(); peers = null }
    override fun end() { if (registered) { ctx.unregisterReceiver(events); registered = false }; drop() }

    private companion object { const val SERVICE = "lockdown-chat"; const val MAX = 6 }
}
