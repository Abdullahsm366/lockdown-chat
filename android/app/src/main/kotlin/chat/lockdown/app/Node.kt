package chat.lockdown.app

import android.Manifest
import android.app.Application
import android.bluetooth.BluetoothAdapter
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import androidx.core.content.ContextCompat
import chat.lockdown.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

class App : Application() {
    val node by lazy { Node(this) }
}

enum class ServerPhase { NONE, NO_WIFI, SEARCHING, CONNECTING, ONLINE, STOPPED }

/** Everything the UI needs. Screens know nothing about transports. */
data class NodeState(
    val loaded: Boolean = false,
    val myId: String = "", val myName: String? = null,
    val visible: Boolean = true,
    val phase: ServerPhase = ServerPhase.NONE, val serverName: String = "", val serverId: String? = null,
    val problem: Int? = null,
    val servers: List<ServerInfo> = emptyList(), val nearbyServers: List<ServerInfo> = emptyList(),
    /** Other servers running in the neighbourhood, and how many the network ever knew. */
    val area: List<AreaServer> = emptyList(), val areaKnown: Int = 0,
    val online: Set<String> = emptySet(), val nearby: Set<String> = emptySet(),
    val bluetoothOn: Boolean = false, val bluetoothAllowed: Boolean = false, val bluetoothProblem: Int? = null,
    val wifiListAllowed: Boolean = false, val locationOn: Boolean = false,
    val blips: List<Blip> = emptyList(),
    /** Changes with every database change, so screens read again. */
    val revision: Long = 0,
    val relay: Boolean = true, val keepDays: Int = 7,
    /** A neighbourhood computer reached us over Bluetooth and the user has not decided about it yet. */
    val invite: Card? = null,
)

/** Connects the engine to the transports. All its logic runs on one thread. */
class Node(private val ctx: Context) {
    val db = Db(ctx)
    private val thread = HandlerThread("node").apply { start() }
    private val handler = Handler(thread.looper)
    private val _state = MutableStateFlow(NodeState())
    val state: StateFlow<NodeState> = _state

    private lateinit var me: Identity
    private lateinit var engine: Engine
    private lateinit var card: Card
    private lateinit var ble: BleMesh
    private val lan = Lan(ctx, handler) { networkChanged -> if (networkChanged) { dropServer(); attempts = 0 }; reconnectSoon(300); publish() }
    private val wifi = WifiScanner(ctx, handler) { publish() }

    private var client: ServerClient? = null
    private var phase = ServerPhase.NONE
    private var current: ServerInfo? = null
    private var problem: Int? = null
    private var online = emptySet<String>()
    private var area = emptyList<AreaServer>()
    private var areaKnown = 0
    private var attempts = 0
    private var nextServer = 0
    /** Servers we stopped retrying until the user asks. */
    private val halted = HashSet<String>()
    private var running = false
    private var radar = false
    @Volatile var openChat: String? = null
    @Volatile var foreground = false

    init { post { boot() } }

    /** Difference from the server's clock when it is large. Messages from a phone with a wrong clock would otherwise be refused or lost. */
    @Volatile private var clockGap = 0L
    private fun now() = System.currentTimeMillis() + clockGap

    private fun tr(id: Int, vararg a: Any) = Lang.wrap(ctx).getString(id, *a)
    private fun post(block: () -> Unit) { handler.post(block) }
    private fun later(ms: Long, block: () -> Unit) { handler.postDelayed(block, ms) }

    private fun boot() {
        db.cleanup(now())
        me = Keys.loadOrCreate(db)
        engine = Engine(me, db, ::now) { m -> touch(); if (m.chatId != ROOM_CHAT && !(foreground && openChat == m.chatId)) Notices.message(ctx, m, db.card(m.senderId)?.name) }
        engine.relay = db["relay"] != "0"
        ble = BleMesh(ctx, handler, object : BleMesh.Host {
            override fun session(send: (ByteArray, (Boolean) -> Unit) -> Unit, ready: (Card) -> Unit, close: () -> Unit, hosting: Boolean) =
                PeerSession(engine, db, { card }, ::now, BLE, { f, d -> send(f) { ok -> d(ok); if (ok && f[0] == PeerSession.ENV) touch() } }, { ready(it); touch() }, close, hosting, ::mayJoin)
            override fun myId() = me.id
            override fun changed() = publish()
        })
        db["name"]?.let { card = me.card(it, db["nameTs"]!!.toLong()); db.putCard(card) }
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { post { refreshBluetooth() } }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        _state.update { it.copy(loaded = true, myId = me.id) }
        publish()
        rotateKeys()
        housekeeping()
    }

    private fun housekeeping() { later(3_600_000) { db.cleanup(now()); rotateKeys(); housekeeping() } }

    private fun rotateKeys() {
        val before = me.boxKeys.size
        val fresh = me.rotate(now())
        if (!fresh && me.boxKeys.size == before) return
        Keys.save(db, me)
        if (fresh) db["name"]?.let { publishCard(it) }
    }

    private fun publishCard(name: String) {
        val ts = maxOf(now(), (db["nameTs"]?.toLong() ?: 0) + 1)
        card = me.card(name, ts)
        db.atomically { db["name"] = name; db["nameTs"] = ts.toString(); db.putCard(card) }
        // Open connections still carry the old card
        if (running) { ble.stop(); refreshBluetooth(); dropServer(); reconnectSoon(200) }
        touch()
    }

    // ---- UI commands ----

    fun setName(name: String) = post {
        val clean = name.trim()
        if (!Card.validName(clean)) return@post
        publishCard(clean)
    }

    /** Starts with the foreground service and is called again after any permission is granted. */
    fun start() = post {
        if (!::card.isInitialized) return@post
        running = true
        if (lanAllowed()) lan.start()
        refreshBluetooth()
        reconnectSoon(0)
        publish()
    }

    fun stop() = post { running = false; ble.stop(); dropServer(); lan.stop(); publish() }

    fun setVisible(on: Boolean) = post { db["hidden"] = if (on) "0" else "1"; refreshBluetooth(); publish() }

    fun setRelay(on: Boolean) = post { db["relay"] = if (on) "1" else "0"; engine.relay = on; publish() }

    fun setRadar(on: Boolean) = post {
        radar = on
        ble.setWide(on)
        if (on) wifi.start() else wifi.stop()
        publish()
    }

    fun send(chat: String, text: String) = post { if (::card.isInitialized && text.isNotBlank()) { engine.sendText(chat, text.trim().take(Engine.MAX_TEXT)); touch() } }
    fun resend(key: String) = post { db.message(key)?.takeIf { it.mine }?.let { m -> if (engine.sendText(m.chatId, m.text) != null) { db.deleteMessage(key); touch() } } }
    fun markRead(chat: String) = post { if (db.unread(chat) > 0) { db.markRead(chat); Notices.cancel(ctx, chat); touch() } }
    fun setBlocked(id: String, on: Boolean) = post { db.setBlocked(id, on); touch() }
    fun deleteChat(id: String) = post { db.deleteChat(id); touch() }

    fun connect(s: ServerInfo) = post {
        s.serverId?.let(halted::remove)
        dropServer(); attempts = 0
        dial(s)
    }
    fun forget(id: String) = post { db.dropServer(id); if (current?.serverId == id) { dropServer(); reconnectSoon(500) }; publish() }

    // ---- Server ----

    private var retry: Runnable? = null
    private fun reconnectSoon(ms: Long) {
        retry?.let(handler::removeCallbacks)
        retry = Runnable { choose() }.also { handler.postDelayed(it, ms) }
    }

    /** A known server visible on the network now comes first, then the last saved addresses. */
    private fun choose() {
        if (!running || client != null || !::card.isInitialized) return
        val saved = db.servers().filter { it.serverId !in halted }
        phase = when { saved.isEmpty() -> ServerPhase.NONE; lan.network == null -> ServerPhase.NO_WIFI; else -> ServerPhase.SEARCHING }
        if (phase == ServerPhase.SEARCHING) {
            val here = saved.mapNotNull { s -> lan.found[s.serverId]?.let { s.copy(host = it.host, tlsPort = it.tlsPort) } }
            // Servers of the same neighbourhood seen here, whose fingerprint they signed and a server we trust passed on
            val hood = lan.found.values.filter { f -> saved.none { it.serverId == f.serverId } && f.serverId !in halted && f.fp != null && db["hood:${f.serverId}"] == f.fp }
            val list = here + hood + saved.filter { s -> here.none { it.serverId == s.serverId } }
            dial(list[nextServer++ % list.size])
        }
        publish()
    }

    private fun dial(s: ServerInfo) {
        val net = lan.network
        if (net == null) { phase = ServerPhase.NO_WIFI; problem = null; if (s.serverId != null && s.fp != null) save(s); return publish() }
        current = s; phase = ServerPhase.CONNECTING
        client = ServerClient(engine, db, db, s, { card }, ::now, ::post, ::later, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) {
                db["keepDays"] = "$keepDays"
                val full = s.copy(serverId = serverId, name = name, fp = fp)
                save(full); current = full
                phase = ServerPhase.ONLINE; problem = null; attempts = 0; nextServer = 0
                touch()
            }
            override fun onPresence(online: Set<String>) { this@Node.online = online; touch() }
            override fun onServerTime(ms: Long) { val gap = ms - System.currentTimeMillis(); clockGap = if (kotlin.math.abs(gap) > 120_000) gap else 0 }
            override fun onArea(servers: List<AreaServer>, known: Int) {
                area = servers; areaKnown = known
                servers.forEach { a -> a.fp?.let { db["hood:${a.id}"] = it } }
                publish()
            }
            override fun onNotice(code: String) { problem = explain(code) ?: problem; publish() }
            override fun onClosed(code: String?, retry: Boolean) {
                client = null; online = emptySet(); area = emptyList(); areaKnown = 0
                if (code == "closed_by_app") return
                problem = explain(code) ?: problem
                if (!retry) { s.serverId?.let(halted::add); phase = ServerPhase.STOPPED } else phase = ServerPhase.SEARCHING
                attempts++
                reconnectSoon((2000L shl attempts.coerceAtMost(5)).coerceAtMost(60_000))
                publish()
            }
        }, net.socketFactory).also { it.connect() }
        publish()
    }

    private fun save(s: ServerInfo) = db.putServer(s, now())
    private fun dropServer() { client?.close(); client = null; online = emptySet(); area = emptyList(); areaKnown = 0; if (phase != ServerPhase.NONE) phase = ServerPhase.SEARCHING }

    private fun explain(code: String?): Int? = when (code) {
        "unreachable", "timeout" -> R.string.e_unreach
        "bad_code" -> R.string.e_code
        "join_closed" -> R.string.e_closed
        "blocked" -> R.string.e_blocked
        "server_full" -> R.string.e_full
        "rate_limited", "slow_down" -> R.string.e_rate
        "replaced" -> R.string.e_replaced
        "fingerprint_changed", "server_changed" -> R.string.e_fp
        "bad_time" -> R.string.e_time
        "unknown_recipient" -> R.string.e_unknown
        "queue_full" -> R.string.e_queue
        "bad_version" -> R.string.e_ver
        "bad_server", "bad_request", "bad_card", "bad_signature", "server_error" -> R.string.e_other
        else -> null
    }

    // ---- Bluetooth and permissions ----

    private var invite: Card? = null
    /** A computer's network shares my name with all its servers, so the user decides once per computer. */
    private fun mayJoin(c: Card): Boolean {
        val answer = if (db.servers().any { it.serverId == c.id }) "1" else db["join:${c.id}"]
        if (answer == null) { invite = c; publish() }
        return answer == "1"
    }
    fun answerInvite(id: String, join: Boolean) = post { db["join:$id"] = if (join) "1" else "0"; if (invite?.id == id) invite = null; publish() }

    private fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    private fun lanAllowed() = Build.VERSION.SDK_INT < 37 || granted(Manifest.permission.ACCESS_LOCAL_NETWORK)
    private fun bleAllowed() = if (Build.VERSION.SDK_INT >= 31) granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT) && granted(Manifest.permission.BLUETOOTH_ADVERTISE)
        else granted(Manifest.permission.ACCESS_FINE_LOCATION)
    private fun adapter() = ctx.getSystemService(android.bluetooth.BluetoothManager::class.java)?.adapter

    private fun refreshBluetooth() {
        if (running && bleAllowed() && adapter()?.isEnabled == true && db["hidden"] != "1") ble.start() else ble.stop()
        publish()
    }

    // ---- Publishing to the UI ----

    private fun touch() { _state.update { it.copy(revision = it.revision + 1) }; publish() }

    private fun publish() {
        if (!::ble.isInitialized) return
        val peers = ble.peers()
        _state.update {
            it.copy(
                myName = if (::card.isInitialized) card.name else null, visible = db["hidden"] != "1",
                phase = phase, serverName = current?.name.orEmpty(), serverId = current?.serverId, problem = problem,
                servers = db.servers(), nearbyServers = lan.found.values.toList(),
                area = area, areaKnown = areaKnown, online = online, nearby = peers.map(Card::id).toSet(),
                bluetoothOn = adapter()?.isEnabled == true, bluetoothAllowed = bleAllowed(), bluetoothProblem = ble.advertiseProblem,
                wifiListAllowed = granted(Manifest.permission.ACCESS_FINE_LOCATION), locationOn = WifiScanner.locationOn(ctx),
                invite = invite, relay = engine.relay, keepDays = db["keepDays"]?.toInt() ?: 7,
                blips = if (radar) blips(peers) else emptyList(),
            )
        }
    }

    private fun blips(peers: List<Card>): List<Blip> = buildList {
        peers.forEach { add(Blip("p:${it.id}", Kind.PERSON, it.name, ble.rssiOf(it.id), tr(R.string.d_ble), it.id)) }
        val near = ble.computers()
        near.filter { c -> lan.found.values.none { it.serverId == c.id } }.forEach { add(Blip("s:${it.id}", Kind.SERVER, it.name, ble.rssiOf(it.id), tr(R.string.d_srv_ble))) }
        lan.found.values.forEach { add(Blip("s:${it.serverId}", Kind.SERVER, it.name, null, if (it.serverId == current?.serverId && phase == ServerPhase.ONLINE) tr(R.string.d_srv_on) else tr(R.string.d_srv))) }
        wifi.results.groupBy { ssidOf(it) }.forEach { (name, all) ->
            val best = all.maxBy { it.level }
            val lockText = if (listOf("WPA", "WEP", "SAE").any { it in best.capabilities }) R.string.d_locked else R.string.d_open
            add(Blip("w:${name ?: best.BSSID}", Kind.WIFI, name, best.level, tr(lockText, if (best.frequency < 3000) "2.4" else if (best.frequency < 5925) "5" else "6")))
        }
        ble.seen.values.filterNot { ble.isPeer(it.key) }.forEach {
            add(Blip("b:${it.key}", Kind.BLUETOOTH, it.name, it.rssi, if (it.isApp) tr(R.string.d_app) else tr(R.string.d_dev)))
        }
    }

    companion object { const val BLE = "ble"; fun of(c: Context) = (c.applicationContext as App).node }
}
