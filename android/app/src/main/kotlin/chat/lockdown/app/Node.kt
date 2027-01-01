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
import chat.lockdown.links.glue.FastGlue
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update

class App : Application() {
    override fun onCreate() { Faults.begin(this); super.onCreate() }
    val node by lazy { Node(this) }
}

enum class ServerPhase { /** The owner of the phone turned this way off, or stopped everything. */ OFF, NONE, NO_WIFI, SEARCHING, CONNECTING, ONLINE, STOPPED }

/** Everything the UI needs. Screens know nothing about transports. */
data class NodeState(
    val loaded: Boolean = false,
    /** The person, whom others know by this. */ val myId: String = "", val myName: String? = null,
    /** This phone. The same as [myId], unless it was linked to an account elsewhere. */ val device: String = myId,
    val devices: DevicesView = DevicesView(),
    /** The recovery code brought this account back, and only the name is missing. */ val back: Boolean = false,
    val visible: Boolean = true,
    val phase: ServerPhase = ServerPhase.NONE, val serverName: String = "", val serverId: String? = null,
    val problem: Int? = null,
    /** The person stopped all sending and receiving. */
    val paused: Boolean = false,
    /** Ask once whether people on the same Wi-Fi may find this phone. */
    val askLan: Boolean = false,
    /** Whether the way through a server is on. The one over Bluetooth Low Energy is [visible]. */
    val serverOn: Boolean = true,
    /** Who is connected over Bluetooth Low Energy now. */
    val overBle: Set<String> = emptySet(),
    val servers: List<ServerInfo> = emptyList(), val nearbyServers: List<NearServer> = emptyList(),
    /** Other servers running in the neighbourhood, and how many the network ever knew. */
    val area: List<AreaServer> = emptyList(), val areaKnown: Int = 0,
    val online: Set<String> = emptySet(), val nearby: Set<String> = emptySet(),
    val bluetoothOn: Boolean = false, val bluetoothAllowed: Boolean = false, val bluetoothProblem: Int? = null,
    val wifiListAllowed: Boolean = false, val locationOn: Boolean = false, val wifiOn: Boolean = false,
    val blips: List<Blip> = emptyList(),
    /** Changes with every database change, so screens read again. */
    val revision: Long = 0,
    val relay: Boolean = true, val keepDays: Int = 7,
    /** A neighbourhood computer reached us over Bluetooth and the user has not decided about it yet. */
    val invite: Card? = null,
    /** A newer version of the app that this phone can take. */
    val update: UpdateView? = null,
    /** Whether this phone can make calls at all. */
    val canCall: Boolean = false, val canRecord: Boolean = false,
    val call: CallView? = null,
    /** An unanswered call, kept on screen until the user chooses what to do next. */
    val ended: CallView? = null,
    /** When the call was answered, on the phone's own steady clock. */ val callSince: Long = 0,
    /** A voice message being recorded. [recordingSince] is 0 until sound is really captured. */
    val recording: String? = null, val recordingSince: Long = 0,
    val muted: Boolean = false, val speaker: Boolean = false,
    val talk: TalkState = TalkState(),
    /** Every way to connect besides the server and normal Bluetooth. */
    val links: LinksView = LinksView(),
    val openTo: OpenTo = OpenTo.ASK, val hidden: Boolean = false,
    val help: HelpView = HelpView(),
    /** A server that needs my answer before I join or stay. */
    val serverAsk: ServerAsk? = null,
    /** The record that the connected server keeps, if any. */
    val record: Record? = null,
    /** The database could be encrypted. False only while a full phone prevents it. */
    val sealed: Boolean = true,
    /** The phone lost the key of the store, so nothing in it can be read any more. */
    val broken: Boolean = false,
    val problems: ProblemsView = ProblemsView(),
) {
    /** A way that goes over a Wi-Fi network is turned on. Without one the app does not look for networks. */
    val overWifi get() = serverOn || links.ways.any { it.via == chat.lockdown.links.Via.LAN && it.wanted }
    /** At least one way to connect is turned on. */
    val anyWay get() = serverOn || visible && !hidden || !hidden && (links.ways.any { it.wanted } || links.slow.isNotEmpty() || links.hotspot == chat.lockdown.links.radio.CarrierState.ON)
}

/** The requests for help in the order in which they are shown, and the people in them. */
data class HelpView(val list: List<HelpRequest> = emptyList(), val people: Map<String, HelpPerson> = emptyMap(), val sounds: Set<HelpKind> = HelpKind.entries.filter { it.urgent }.toSet(),
    /** This phone's date is before the day the app was made, and nothing corrected it. */ val lost: Boolean = false,
    /** The time that a request would carry, if it is not this phone's own. */ val borrowed: Long? = null,
    /** A server refused my request for its time and got a copy under its own. */ val redated: Long? = null, /** Other devices of mine that asked for help or offered it. */ val own: Set<String> = emptySet()) {
    operator fun get(key: String) = list.firstOrNull { it.key == key }
    fun name(id: String) = people[id]?.name
    fun isNew(id: String) = (people[id]?.knows ?: Knows.NEW) == Knows.NEW
    fun isBlocked(id: String) = people[id]?.blocked == true
}

/** [record] is what its owner records. Null: the server is too old for hidden mode and would list me. */
data class ServerAsk(val server: ServerInfo, val name: String, val record: Record?)

/** Connects the engine to the transports. All its logic runs on one thread. */
class Node(private val ctx: Context) {
    private val vault = Vault(ctx)
    val db = Db(vault::open)
    private val thread = HandlerThread("node").apply { start() }
    private val handler = Handler(thread.looper)
    private val _state = MutableStateFlow(NodeState())
    val state: StateFlow<NodeState> = _state

    private lateinit var me: Identity
    private lateinit var engine: Engine
    private lateinit var card: Card
    private lateinit var ble: BleMesh
    private lateinit var links: Links
    private val lan = Lan(ctx, handler) { networkChanged -> if (networkChanged) { dropServer(); attempts = 0; nextServer = 0 }; reconnectSoon(300); publish() }
    private val wifi = WifiScanner(ctx, handler) { publish() }

    private lateinit var calls: Calls
    private val gear by lazy { CallGear(ctx, ::post) { calls } }
    val video get() = gear.view
    private var ended: CallView? = null
    val player = VoicePlayer(ctx)
    val updater: Updater = Updater(ctx, { ::calls.isInitialized && calls.view != null }) { post(::publish) }
    @Volatile private var canRecord = false
    private var recorder: VoiceRecorder? = null
    private lateinit var desk: PttDesk
    private lateinit var devices: DeviceDesk
    /** Reports about errors of the app. Null in a test without a journal. */
    private var reports: Reports? = null
    private var recording: String? = null
    private var recordingSince = 0L

    private var client: ServerClient? = null
    private var phase = ServerPhase.NONE
    private var current: ServerInfo? = null
    private var problem: Int? = null
    /** People who are connected to the server, whichever of their devices it is. */
    private var online = emptySet<String>()
    private fun person(id: String) = engine.family.person(id)
    private fun nameOf(id: String) = (db.card(person(id)) ?: engine.family.card(id))?.name
    private fun devicesOf(id: String) = if (engine.family.isMine(id)) engine.family.rest() else listOf(id) + engine.family.devicesOf(id)
    /** Is any device of this person on a direct link? */
    private fun near(id: String) = devicesOf(id).any(links.near::reaches)
    /** People by Bluetooth, without devices of my own. */
    private fun overBle() = ble.peers().map { person(it.id) }.filterNot(engine.family::isMine).toSet()
    private var area = emptyList<AreaServer>()
    private var areaKnown = 0
    private var attempts = 0
    private var nextServer = 0
    /** Servers we stopped retrying until the user asks. */
    private val halted = HashSet<String>()
    private var running = false
    /** Stopped by the person, and kept so through a restart of the phone or an update of the app. */
    @Volatile private var paused = false
    private var serverOn = true
    private val mayServer get() = running && !paused && serverOn
    private var radar = false
    @Volatile var openChat: String? = null
    @Volatile var foreground = false
    private val guard = ctx.getSystemService(android.app.KeyguardManager::class.java)
    /** Whether a lock, the app's or the phone's, hides the pages. */
    val covered get() = gate?.view?.locked == true || guard?.isKeyguardLocked == true
    /** Whether the person has this chat before their eyes, so that no notice is needed. */
    private fun watched(chat: String) = foreground && openChat == chat && !covered
    /** Null until the store is open. */
    @Volatile var gate: Gate? = null; private set

    init { post { try { boot() } catch (e: Exception) {
        // Anything else may pass, and starting again with nothing would lose what is there
        if (e !is Vault.Lost && e !is java.security.KeyException && e !is javax.crypto.AEADBadTagException) throw e
        Faults.note("store.open", "the store cannot be opened", e); _state.update { it.copy(broken = true) }
    } } }
    /** Deletes what cannot be read any more and closes the app, which then starts as new. */
    fun startOver() = post { vault.startOver(); android.os.Process.killProcess(android.os.Process.myPid()) }

    /** Difference from the server's clock when it is large. Messages from a phone with a wrong clock would otherwise be refused or lost. */
    @Volatile private var clockGap = 0L
    /** The difference as it is, however small. Live speech is refused when it seems older than ten seconds. */
    private var exactGap = 0L
    /** Dates messages only. Keys, cleaning and cards follow the phone's own clock, which no server can move. */
    private fun now() = clock() + clockGap
    private fun clock() = System.currentTimeMillis()
    private fun setGap(server: Long) {
        val gap = server - clock()
        // A phone whose battery died may wake up years behind. Otherwise a server may correct by two days at most
        if (server !in BORN..BORN + 20 * 365 * Engine.DAY || clock() > BORN && kotlin.math.abs(gap) > 2 * Engine.DAY) return
        exactGap = gap
        if (kotlin.math.abs(gap - clockGap) > 120_000) clockGap = gap
    }

    /** Links that send by sound let go of the microphone and speaker while something here uses them. */
    private fun soundTaken() = links.micTaken(calls.view != null || recorder != null || desk.usesSound)

    private var words: Pair<String?, Context>? = null
    private fun tr(id: Int, vararg a: Any): String {
        val l = Lang.current(ctx)
        return (words?.takeIf { it.first == l } ?: (l to Lang.wrap(ctx)).also { words = it }).second.getString(id, *a)
    }
    private fun post(block: () -> Unit) { handler.post(block) }
    private fun later(ms: Long, block: () -> Unit) { handler.postDelayed(block, ms) }

    private fun boot() {
        if (clock() > BORN) db.cleanup(clock())
        gate = Gate(ctx, db)
        me = Keys.loadOrCreate(db)
        // Videos that were being made smaller when the app was closed
        db.outgoing().forEach { m -> if (FileNote.fromText(m.text)?.let(files.shelf::has) != true) db.deleteMessage(m.key) }
        clearOpen(0)
        val mine = db.files(mine = true)
        db.files().let { all -> files.sweep(all.map { it.blob }.toSet()); sealing.execute { files.shelf.upgrade(all, mine) } }
        engine = Engine(me, db, ::now, ::arrived)
        Faults.journal?.let { j -> reports = Reports(j, Faults.maker, { db[it] }, { k, v -> db[k] = v }, ::clock); j.onChange = { post(::publish) } }
        devices = DeviceDesk(ctx, object : DeviceDesk.Host {
            override val db = this@Node.db; override val me = this@Node.me; override val engine = this@Node.engine
            override fun myCard() = if (::card.isInitialized) card else null
            override val isHidden get() = hidden
            override fun now() = this@Node.now()
            override fun post(b: () -> Unit) = this@Node.post(b)
            override fun later(ms: Long, b: () -> Unit) = this@Node.later(ms, b)
            override fun server() = client.takeIf { phase == ServerPhase.ONLINE }
            override fun here() = current
            override fun near() = nearServers()
            override fun open(s: ServerInfo, f: LinkFlow) = ServerClient(engine, db, db, s, { if (::card.isInitialized) card else me.card("New", clock()) }, this@Node::now, this@Node::post, this@Node::later, object : ServerClient.Listener {
                override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) {}
                override fun onPresence(online: Set<String>) {}
                override fun onNotice(code: String) {}
                override fun onServerTime(ms: Long) = setGap(ms)
                // It keeps nothing of this connection. The question comes when this phone joins
                override fun agreed(serverId: String, name: String, r: Record) = true
                override fun onClosed(code: String?, retry: Boolean) {}
            }, lan.network?.socketFactory, link = f).also { it.connect() }
            override fun rename(name: String) = publishCard(name)
            override fun take(c: Common) { if (c.name != card.name) publishCard(c.name); if (c.openTo != db.openTo) openTo(c.openTo); if (c.hidden) hide(true) }
            override fun arrived(m: ChatMessage) = this@Node.arrived(m)
            override fun again(s: ServerInfo?) { if (s != null) asked = s; dropServer(); attempts = 0; reconnectSoon(200); if (!running) start() }
            override fun touch() = this@Node.touch()
            override fun erase() = startOver()
        })
        engine.family.host = devices
        val sounds = db["help_sounds"]?.split(' ')?.mapNotNull { n -> HelpKind.entries.firstOrNull { it.name == n } }?.toSet()
        if (sounds != null) helpSounds = sounds
        engine.help.sound = { it in helpSounds }
        engine.helpNow = { if (clock() > BORN) clock() else now() }
        engine.onHelp = { h, alarm -> helpChanged(); if (h.ended) Notices.helpOver(ctx, h.key) else if (alarm != Alarm.NONE) Notices.help(ctx, h, nameOf(h.from), alarm == Alarm.RING) }
        engine.onHelper = { h, id, alarm -> helpChanged(); if (alarm != Alarm.NONE) Notices.helper(ctx, h, nameOf(id), id, alarm == Alarm.RING) }
        engine.onRequest = { m -> touch(); if (db.firstNotice(m.senderId)) Notices.request(ctx) }
        engine.onMissed = { m, id -> db.logCall("${m.senderId}:$id", m.senderId, false, false, m.timeMs, 0) }
        engine.hiddenCard = { if (hidden && ::card.isInitialized) card else null }
        paused = db["paused"] == "1"; serverOn = db["way.server"] != "0"
        hidden = db["hide"] == "1"; engine.relay = db["relay"] != "0" && !hidden
        desk = PttDesk(ctx, object : PttDesk.Host {
            override val db = this@Node.db; override val me = this@Node.me; override val engine = this@Node.engine; override val player = this@Node.player
            override fun exactNow() = clock() + exactGap
            override fun post(b: () -> Unit) = this@Node.post(b)
            override fun later(ms: Long, b: () -> Unit) = this@Node.later(ms, b)
            override fun live(to: String, priority: Int, data: ByteArray) = route.live(to, priority, data)
            override fun inCall() = calls.view != null
            override fun soundTaken() = this@Node.soundTaken()
            override fun hushed() = gate?.hushed == true
            override fun notify(m: ChatMessage) { if (!watched(m.chatId)) Notices.message(ctx, m, this@Node.db.card(m.senderId)?.name) }
            override fun touch() = this@Node.touch()
            override fun micFailed() { problem = R.string.e_mic }
            override fun buzz() = this@Node.buzz()
        })
        engine.onVoice = desk::onVoice
        ble = BleMesh(ctx, handler, object : BleMesh.Host {
            override fun session(send: (ByteArray, (Boolean) -> Unit) -> Unit, ready: (Card) -> Unit, close: () -> Unit, hosting: Boolean) =
                PeerSession(engine, db, { card }, ::now, BLE, { f, d -> send(f) { ok -> d(ok); if (ok && f[0] == PeerSession.ENV) touch() } }, { ready(it); touch() }, close, hosting, ::mayJoin)
            override fun myId() = me.id
            override fun heard(hint: BleHint, rssi: Int) { lan.book.bluetooth(hint, rssi, System.currentTimeMillis()); publish() }
            override fun changed() = publish()
        })
        links = Links(ctx, handler, db, engine, { card }, ::now, ::mayJoin, { id -> person(id) in online || ble.peers().any { it.id == id } }, { touch(); linksChanged() }, ::publish).also { it.bar(hidden || paused) }
        links.direct(object : FastGlue.Direct {
            override fun onLive(from: String, data: ByteArray) { if (!desk.onLive(from, data)) calls.onLive(from, data) }
            override fun onAsk(from: String, blob: String, at: Long, n: Int) = nearFiles.onAsk(from, blob, at, n)
            override fun onPart(from: String, blob: String, at: Long, bytes: ByteArray) = nearFiles.onPart(from, blob, at, bytes)
            override fun onNone(from: String, blob: String, why: Int) = nearFiles.onNone(from, blob, why)
        })
        calls = Calls(me, db, ::now, ::later, object : Calls.Host {
            override fun live(to: String, priority: Int, data: ByteArray) = route.live(to, priority, data)
            override fun learn(card: Card) { engine.learnCard(card, nearby = true) }
            override fun hiddenCard() = engine.hiddenCard()
            override fun askPath(to: String) { if (route.direct(to)) calls.onPath(to, emptyList()) else client?.askPath(to) }
            override fun doubt(to: String) {
                val c = client ?: return
                if (phase != ServerPhase.ONLINE) return
                if (c.dead(to, DEAD_MS)) { dropServer(); attempts = 0; reconnectSoon(0) }
            }
            override fun videoBacklog() = calls.view?.device?.takeIf(route::direct)?.let(links.near::backlog) ?: client?.videoBacklog ?: 0
            override fun best() = gear.best
            override fun changed(v: CallView?) { if (v != null) { player.stop(); recorder?.stop(false); desk.callBegan() }; soundTaken(); gear.follow(v); if (v == null || v.phase == CallPhase.ACTIVE) files.next(); Notices.call(ctx, v, v?.let { db.card(it.peerId)?.name }); publish() }
            override fun audio(opus: ByteArray, seq: Long) = gear.play(opus, seq)
            override fun picture(h264: ByteArray) = gear.view.picture(h264)
            override fun wantWholePicture() = gear.whole()
            override fun finished(v: CallView) {
                // Another device of mine took it, and knows how long it lasted
                if (v.end == CallEnd.ELSEWHERE) return touch()
                val unanswered = v.startedMs == 0L
                db.logCall("${v.peerId}:${v.id}", v.peerId, v.outgoing, v.video, if (unanswered) now() else v.startedMs, if (!unanswered) ((now() - v.startedMs) / 1000).toInt().coerceAtLeast(1) else if (!v.outgoing && v.end == CallEnd.HUNG_UP) -1 else 0)
                if (v.outgoing && unanswered && v.end in setOf(CallEnd.NO_ANSWER, CallEnd.OFFLINE, CallEnd.HUNG_UP)) engine.sendMissed(v.peerId, v.id)
                ended = v.takeIf { it.outgoing && unanswered && it.end != CallEnd.HUNG_UP && it.end != CallEnd.REJECTED }
                touch()
            }
        }, engine.family)
        db["name"]?.let { card = me.card(it, db["nameTs"]!!.toLong()); db.putCard(card) }
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { post { refreshBluetooth() } }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        _state.update { it.copy(loaded = true, myId = engine.family.account, device = me.id, paused = paused) }
        publish()
        rotateKeys()
        housekeeping(); askAboutHelp(); lookAfterDevices()
        kotlin.concurrent.thread { gear.look(); canRecord = VoiceEncoder.available; post(::publish) }
    }

    private fun housekeeping() { later(3_600_000) { if (packing.isEmpty()) clearOpen(3_600_000); if (clock() > BORN) { db.cleanup(clock()); engine.help.clean() }; rotateKeys(); updater.check(); sendReports(); housekeeping() } }

    private fun lookAfterDevices() { if (::card.isInitialized) { devices.stay(); devices.sweep() }; later(600_000) { lookAfterDevices() } }

    /** A message for me, straight or through another device of mine. */
    private fun arrived(m: ChatMessage) {
        touch()
        FileNote.fromText(m.text)?.let { if (m.chatId != ROOM_CHAT && (if (it.phone) mayTake(it, m.senderId) else it.isPicture && it.size <= AUTO && db.isAccepted(m.senderId))) files.fetch(it, m.senderId) }
        if (m.chatId != ROOM_CHAT && !watched(m.chatId)) Notices.message(ctx, m, nameOf(m.senderId))
    }

    private fun rotateKeys() {
        // With the clock years behind, keys would look long expired once it is right again
        if (clock() < BORN) return
        val before = me.boxKeys.size
        val fresh = me.rotate(clock())
        if (!fresh && me.boxKeys.size == before) return
        Keys.save(db, me)
        if (fresh) db["name"]?.let { publishCard(it) }
    }

    private fun publishCard(name: String) {
        val ts = maxOf(clock(), (db["nameTs"]?.toLong()?.takeIf { it < Card.MAX_TS } ?: 0) + 1)
        card = me.card(name, ts)
        db.atomically { db["name"] = name; db["nameTs"] = ts.toString(); db.putCard(card) }
        // Open connections still carry the old card
        if (running) { ble.stop(); refreshBluetooth(); links.renew(); dropServer(); reconnectSoon(200) }
        touch()
    }

    // ---- UI commands ----

    fun setName(name: String) = post {
        val clean = name.trim()
        if (!Card.validName(clean)) return@post
        // New here, and told so on the page of the name. Who had an earlier version is asked
        if (!::card.isInitialized && db["lan.auto"] == null) db["lan.auto"] = "1"
        publishCard(clean); devices.changedCommon()
    }

    /** Starts with the foreground service and is called again after any permission is granted. */
    fun start() = post {
        if (!::card.isInitialized) return@post
        running = true
        if (paused) { phase = ServerPhase.OFF; NodeService.off(ctx); return@post publish() }
        if (lanAllowed() && serverOn) lan.start()
        refreshBluetooth()
        if (!hidden) links.start()
        reconnectSoon(0)
        publish()
    }

    fun stop() = post { running = false; ble.stop(); links.stop(); dropServer(); lan.stop(); publish() }

    /** Stops or starts all sending and receiving, over every technology. Reading and writing go on, and what is written waits. */
    fun setPaused(on: Boolean) = post {
        if (!::card.isInitialized || on == paused) return@post
        paused = on; db["paused"] = if (on) "1" else "0"
        if (on) afterCall {
            if (!paused) return@afterCall
            desk.letGo(true); links.bar(true); ble.stop(); wifi.stop(); dropServer(); lan.stop(); updater.server(null)
            Notices.stopped(ctx, true); NodeService.off(ctx)
        } else {
            links.bar(hidden); Notices.stopped(ctx, false); halted.clear(); attempts = 0
            NodeService.startIfAllowed(ctx); start()
        }
        publish()
    }
    /** Ends a call first, and leaves the other phone the moment it takes to hear of it. */
    private fun afterCall(go: () -> Unit) { if (calls.view == null) go() else { calls.hangUp(); later(500, go) } }

    fun setServerWay(on: Boolean) = post { serverWay(on); publish() }
    private fun serverWay(on: Boolean) {
        if (on == serverOn) return
        serverOn = on; db["way.server"] = if (on) "1" else "0"
        if (!on) afterCall { if (!serverOn) { dropServer(); lan.stop(); publish() } }
        else if (running && !paused) { attempts = 0; if (lanAllowed()) lan.start(); reconnectSoon(300) } else dropServer()
    }
    /** Leaves one way on and turns all others off. Null: the two that a new phone starts with. */
    fun onlyWay(via: String?) = post {
        serverWay(via == null || via == ServerClient.VIA)
        db["hidden"] = if (via == null || via == BLE) "0" else "1"; refreshBluetooth()
        links.only(via); links.follow(); publish()
    }

    /** Anything the screens ask of the other technologies. */
    fun link(go: (Links) -> Unit) = post { if (::links.isInitialized && ::card.isInitialized) { go(links); publish() } }

    /** The answer to whether people on the same Wi-Fi may find this phone. */
    fun answerLan(yes: Boolean) = post { db["lan.auto"] = "1"; db["link.${chat.lockdown.links.Via.LAN}"] = if (yes) "" else "0"; links.follow(); publish() }

    fun setVisible(on: Boolean) = post { db["hidden"] = if (on) "0" else "1"; refreshBluetooth(); links.follow(); publish() }

    fun setRelay(on: Boolean) = post { db["relay"] = if (on) "1" else "0"; engine.relay = on && !hidden; publish() }

    /** Hidden mode, see PROTOCOL.md: nobody discovers this phone, and it opens and accepts no direct links. */
    @Volatile private var hidden = false
    fun setHidden(on: Boolean) = post { hide(on); devices.changedCommon() }
    private fun hide(on: Boolean) {
        if (on == hidden) return
        hidden = on; db["hide"] = if (on) "1" else "0"; engine.relay = db["relay"] != "0" && !on
        links.bar(on || paused); if (!on && running && !paused) links.start()
        refreshBluetooth()
        if (serverAsk?.record == null) serverAsk = null
        // An older server lists whoever is connected, so ask before staying
        client?.let { if (on && !it.canHide) { dropServer(); reconnectSoon(200) } else it.hide(on) }
        if (!on) files.next()
        publish()
    }

    // ---- Who may write to me ----

    fun setOpenTo(to: OpenTo) = post { openTo(to); devices.changedCommon() }
    private fun openTo(to: OpenTo) { db.openTo = to; if (to == OpenTo.EVERYONE) db.requests().forEach { engine.release(it.id) }; touch() }
    fun accept(id: String) = post { engine.accept(id); touch() }
    fun refuse(id: String) = post { db.refuse(id); engine.family.decided(id); touch() }
    fun undoRefusal(id: String) = post { db.undoRefusal(id); engine.family.decided(id); touch() }
    fun requestsSeen() = post { if (db.lost > 0) { db.lost = 0; touch() } }
    fun forgetCalls(id: String?) = post { db.forgetCalls(id); touch() }

    fun setRadar(on: Boolean) = post {
        radar = on
        ble.setWide(on)
        publish()
    }

    fun send(chat: String, text: String) = post { if (::card.isInitialized && text.isNotBlank() && !(hidden && chat == ROOM_CHAT)) { engine.sendText(chat, text.trim().take(Engine.MAX_TEXT)); touch() } }
    fun resend(key: String) = post { db.message(key)?.takeIf { it.mine && !(hidden && it.chatId == ROOM_CHAT) }?.let { m ->
        val ms = Engine.voiceMs(m.text)
        val again = if (ms != null) db.media(key)?.let { sendVoice(m.chatId, ms, it); m } else if (m.text == Engine.MISSED || m.text.startsWith(Engine.HELP)) null else if (m.text.startsWith(Engine.FILE)) FileNote.fromText(m.text)?.also { files.shelf.upgrade(listOf(it), listOf(it)) }?.takeIf(files.shelf::has)?.let { n ->
            val name = Bytes.hex(Crypto.randomBytes(16)); files.shelf.sealed(n.blob).renameTo(files.shelf.sealed(name))
            // Its copy on the server is gone by now, so it goes up again
            m.also { db.addMessage(it.copy(key = OUT + name, text = n.copy(blob = name, phone = false).toText(), timeMs = now(), status = Status.SAVED, via = "")); files.next() }
        } else if (m.text.startsWith(Engine.WIFI)) WifiShare.fromText(m.text)?.let { engine.sendWifi(m.chatId, it) } else engine.sendText(m.chatId, m.text)
        if (again != null) { db.deleteMessage(key); touch() }
    } }
    fun markRead(chat: String) = post { if (db.unread(chat) > 0) { db.markRead(chat); engine.family.read(chat); Notices.cancel(ctx, chat); touch() } }
    fun setBlocked(id: String, on: Boolean) = post { db.setBlocked(id, on); engine.family.decided(id); if (on) devicesOf(id).forEach(links::drop); Notices.cancel(ctx, id); touch() }
    fun deleteChat(id: String) = post { db.files(id).forEach { packing.remove(it.blob)?.invoke(); files.delete(it.blob) }; db.deleteChat(id); touch() }

    fun connect(s: ServerInfo) = post {
        s.serverId?.let(halted::remove)
        // Whoever asks for a server wants this way on. While all is stopped it waits
        if (!serverOn) serverWay(true)
        dropServer(); attempts = 0; asked = s
        dial(s)
    }
    fun forget(id: String) = post { db.dropServer(id); db["log:$id"] = ""; db["show:$id"] = ""; if (current?.serverId == id) { dropServer(); reconnectSoon(500) }; publish() }

    fun sendWifi(chat: String, w: WifiShare) = post { engine.sendWifi(chat, w); touch() }
    fun keepWifi(w: WifiShare) = post { db["wifi"] = Engine.WIFI + w.toJson() }
    fun forgetWifi() = post { db["wifi"] = "" }

    // ---- Requests for help ----

    private var helpSounds = HelpKind.entries.filter { it.urgent }.toSet()
    private var helpDirty = true; private var helpList = emptyList<HelpRequest>(); private var helpPeople = emptyMap<String, HelpPerson>(); private var redated: Long? = null
    private fun helpChanged() = touch()
    private fun helpView(): HelpView {
        if (helpDirty) { helpDirty = false; helpPeople = db.helpPeople().mapValues { (id, p) -> if (engine.family.isMine(id)) HelpPerson(card.name, Knows.ACCEPTED, false) else person(id).let { who -> if (who == id) p else HelpPerson(nameOf(id), if (db.isAccepted(who)) Knows.ACCEPTED else if (db.isFamiliar(who)) Knows.KNOWN else Knows.NEW, db.isBlocked(who)) } }; helpList = engine.help.list().sortedWith(engine.help.order(now()) { helpPeople[it]?.knows ?: Knows.NEW }) }
        return HelpView(helpList, helpPeople, helpSounds, now() < BORN, engine.helpNow().takeIf { clock() < BORN && now() > BORN }, redated, engine.family.rest().toSet())
    }
    /** The heading that apps without this section show. */
    private fun heading(n: Need) = if (n.state.ended) tr(R.string.help_over_line, tr(helpName(n.kind))) else headOf(n, { tr(it) }) { id, count -> words!!.second.resources.getQuantityString(id, count, count) }
    fun publishHelp(kind: HelpKind, people: Int?, place: String, details: String, position: String?, done: (String?) -> Unit) = post {
        // A request shows who I am, so there is no way to publish one while hidden
        val h = if (hidden || !::card.isInitialized) null else Need(Need.newId(), 1, kind, HelpState.OPEN, Need.plain(place), Need.plain(details), null, people, position)
            // Its later states are a little longer and must fit too
            .takeIf { it.copy(v = Need.MAX_V, state = HelpState.HELPED, eta = Need.ETA).body("") != null }?.let { engine.publish(it, heading(it)) }
        redated = null; helpChanged(); done(h?.key)
    }
    /** The next state of a request of mine. */
    fun changeHelp(key: String, state: HelpState, eta: Int? = null) = post {
        val n = engine.help[key]?.need ?: return@post
        // Whoever changes it that often starts over with a new one
        val v = (n.v + 1).coerceAtMost(Need.MAX_V)
        val next = if (state.ended) Need(n.r, v, n.kind, state, people = n.people) else n.copy(v = v, state = state, eta = eta.takeIf { state == HelpState.HELPED })
        engine.publish(next, heading(next)); if (state.ended) Notices.helpOver(ctx, key); helpChanged()
    }
    fun offerHelp(key: String, on: Boolean, eta: Int?, text: String) = post { engine.help[key]?.let { engine.offerHelp(key, Offering(it.need.r, on, eta, Offering.clip(Need.plain(text)))) }; Notices.helpOver(ctx, key); helpChanged() }
    fun hideHelp(key: String) = post { engine.help.change(key) { it.copy(hidden = true) }; Notices.helpOver(ctx, key); helpChanged() }
    fun keepHelpers(key: String, ids: Set<String>) = post { db.atomically { engine.help.keep(key, ids) }; helpChanged() }
    fun helpSound(k: HelpKind, on: Boolean) = post { helpSounds = if (on) helpSounds + k else helpSounds - k; db["help_sounds"] = helpSounds.joinToString(" ") { it.name }; publish() }
    /** The person said what time it is. A server that knows better corrects it later. */
    fun setTime(ms: Long) = post { if (clock() < BORN) { clockGap = ms - clock(); exactGap = clockGap }; publish() }
    private fun askAboutHelp() {
        engine.help.list().forEach { h -> val q = engine.help.question(h); if (q > h.asked) { engine.help.change(h.key) { it.copy(asked = q) }; Notices.helpAsk(ctx, h, q) } }
        // The order and what each line says change with time
        if (engine.help.list().isNotEmpty()) { helpDirty = true; publish() }
        later(60_000) { askAboutHelp() }
    }

    // ---- Files ----

    private val dir = java.io.File(ctx.filesDir, "files")
    private val packing = HashMap<String, () -> Unit>()
    @Volatile var maxFile = 25L * 1024 * 1024 - 16; private set
    private val files: Transfers = Transfers(dir, object : Transfers.Notes { override fun get(k: String) = db[k]; override fun set(k: String, v: String) { db[k] = v } }, ::now, ::post, ::later, worker("files-up"), worker("files-down"), object : Transfers.Host {
        override fun server() = client.takeIf { phase == ServerPhase.ONLINE }
        override fun busy() = calls.view != null
        override fun waiting() = db.outgoing().filter { !(hidden && it.chatId == ROOM_CHAT) }.mapNotNull { FileNote.fromText(it.text) }.filter { it.blob !in packing && files.shelf.has(it) }
        override fun uploaded(local: String, note: FileNote) { db.message(OUT + local)?.takeIf { !(hidden && it.chatId == ROOM_CHAT) }?.let { m -> db.atomically { if (engine.sendFile(m.chatId, note) != null) db.deleteMessage(m.key) }; touch() } }
        override fun changed() { _transfers.value = files.snapshot() }
        // With a server the file stays there for later, also when this phone is gone
        override fun straight(n: FileNote) = db.message(OUT + n.blob)?.chatId?.let { it != ROOM_CHAT && near(it) && !(phase == ServerPhase.ONLINE && it in online) } == true
        override fun near() = nearFiles
    })
    /** Live traffic by the direct link or the server. */
    private val route by lazy { LiveRoute(links.near, ::now, { phase == ServerPhase.ONLINE }) { to, p, data -> phase == ServerPhase.ONLINE && client?.live(to, p, data) == true } }
    private val nearFiles by lazy { NearFiles(links.near, files.shelf, ::now, ::post, ::later, worker("files-near"), object : NearFiles.Host {
        // My own devices may have whatever I sent
        override fun named(to: String, blob: String) = person(to).let { if (db.isBlocked(it)) null else db.fileTo(it.takeIf { !engine.family.isMine(to) }, blob) }
        override fun devices(who: String) = devicesOf(who)
        override fun busy() = calls.view != null || desk.usesSound
    }) }
    private var ableBefore = emptySet<String>()
    /** Someone came near who can take what waits, or give what I wait for. */
    private fun linksChanged() { val a = links.able().map(::person).toSet(); val new = a - ableBefore; ableBefore = a; if (new.isNotEmpty()) { files.next(); new.filter(db::isAccepted).forEach(::resume) }; publish() }
    /**
     * By itself only from someone I accepted for good, and so much a day that nobody fills this phone. The rest waits for a tap.
     * Counted once for each file.
     */
    private fun mayTake(n: FileNote, from: String): Boolean {
        if (!db.isAccepted(from) && !engine.family.isMine(from) || engine.help.isGuest(from) || n.size > NEAR_MAX || dir.usableSpace < n.size * 2 + FREE) return false
        val day = "${clock() / Engine.DAY}"
        val o = try { org.json.JSONObject(db["near.taken"].orEmpty()).takeIf { it.optString("day") == day } } catch (_: org.json.JSONException) { null } ?: org.json.JSONObject().put("day", day)
        // The sender chooses name and size, so a larger file under a name that was counted costs the difference, and a tiny one costs something too
        val size = maxOf(n.size, LEAST); val more = size - o.optLong("f:${n.blob}")
        if (more <= 0) return true
        if (o.optLong(from) + more > EACH_DAY || o.optLong("all") + more > ALL_DAY) return false
        db["near.taken"] = o.put(from, o.optLong(from) + more).put("all", o.optLong("all") + more).put("f:${n.blob}", size).toString()
        return true
    }
    /** What did not arrive the last time, also before the app was closed. */
    private fun resume(id: String) = db.messages(id).filter { !it.mine }.forEach { m -> FileNote.fromText(m.text)?.takeIf { it.phone && files.of(it.blob) == null && !files.halted(it.blob) && !shelf.has(it) && mayTake(it, id) }?.let { files.fetch(it, id) } }
    private fun worker(name: String) = java.util.concurrent.Executors.newSingleThreadExecutor { r -> Thread({ android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND); r.run() }, name) }
    private val _transfers = MutableStateFlow(emptyMap<String, Transfers.Progress>())
    /** By the file's name in the message. */
    val transfers: StateFlow<Map<String, Transfers.Progress>> = _transfers
    /** Files lie sealed on this phone, see [Shelf]. */
    val shelf get() = files.shelf
    private val sealing = worker("files-seal")
    /** Open copies, only for as long as something needs them: what is being sent, watched or handed to another app. */
    private fun clearOpen(olderThan: Long) = listOf("new", "open").forEach { d -> java.io.File(ctx.cacheDir, d).listFiles()?.filter { it.lastModified() <= System.currentTimeMillis() - olderThan }?.forEach { it.delete() } }
    /** Blocks. Delete the copy when it is not needed any more. */
    fun openCopy(n: FileNote): java.io.File? = java.io.File(java.io.File(ctx.cacheDir, "open").apply { mkdirs() }, Bytes.hex(Crypto.randomBytes(8))).takeIf { shelf.open(n, it) }

    fun sendFile(chat: String, p: Picked) = post {
        if (hidden && chat == ROOM_CHAT) return@post
        engine.accept(chat)
        val name = Bytes.hex(Crypto.randomBytes(16)); val to = Media.fresh(ctx, ".mp4")
        val note = FileNote(p.name, p.mime, p.file.length(), name, Crypto.randomBytes(32).b64(), p.ms, p.w, p.h, p.thumb?.let(Media::thumb).orEmpty())
        db.addMessage(ChatMessage(OUT + name, chat, engine.family.account, true, note.toText(), now(), Status.SAVED, ""))
        if (p.isVideo) {
            files.show(name, Transfers.Progress(Transfers.State.PACKING, 0, 100))
            packing[name] = Media.shrink(ctx, p, to, maxFile, Media.fits(p, maxFile), { files.show(name, Transfers.Progress(Transfers.State.PACKING, it.toLong(), 100)) }) { ok -> post {
                p.file.delete(); packing -= name
                if (db.message(OUT + name) == null) to.delete()
                else if (ok && to.length() in 1..maxFile) { val n = note.copy(size = to.length()); db.setText(OUT + name, n.toText()); keep(n, to) }
                else { to.delete(); files.show(name, Transfers.Progress(Transfers.State.FAILED)) }
            } }
        } else keep(note, p.file)
        touch()
    }
    /** Seals a file of mine, then sends it. */
    private fun keep(n: FileNote, open: java.io.File) = sealing.execute {
        val ok = files.shelf.put(n, open); if (!ok) open.delete()
        post { if (db.message(OUT + n.blob) == null) files.delete(n.blob) else { files.show(n.blob, if (ok) null else Transfers.Progress(Transfers.State.FAILED)); if (ok) files.next() }; touch() }
    }
    /** Fetches a file that came, or tries one that failed again. */
    fun fetchFile(key: String) = post {
        val m = db.message(key) ?: return@post
        val n = FileNote.fromText(m.text) ?: return@post
        if (dir.usableSpace < n.size * 2 + SPARE) { problem = R.string.e_space; publish() } else files.fetch(n, m.senderId)
    }
    /** Stops a download, or takes back a file that is not on a server yet. */
    fun stopFile(key: String) = post {
        val n = FileNote.fromText(db.message(key)?.text ?: return@post) ?: return@post
        if (!key.startsWith(OUT)) return@post files.stop(n.blob)
        packing.remove(n.blob)?.invoke(); files.delete(n.blob); db.deleteMessage(key); touch()
    }

    // ---- Voice messages ----

    fun recordVoice(chat: String) = post {
        if (recorder != null || calls.view != null || !canRecord) return@post
        player.stop(); links.micTaken(true)
        recording = chat; recordingSince = 0
        recorder = VoiceRecorder({ post { recordingSince = android.os.SystemClock.elapsedRealtime(); buzz(); publish() } }, { clip, ms -> post {
            recorder = null; recording = null; recordingSince = 0; soundTaken()
            // Shorter than half a second is a slip of the finger
            if (clip != null && ms >= 500) sendVoice(chat, ms, clip)
            if (ms < 0) problem = R.string.e_mic
            touch()
        } }).also { it.start() }
        publish()
    }
    private fun sendVoice(chat: String, ms: Int, clip: ByteArray) = devices.voice(chat, clip) { engine.sendVoice(chat, ms, clip, file = it); touch() }
    fun endVoice(send: Boolean) = post { recorder?.stop(send) }
    /** Runs [what] on push-to-talk, on the engine thread. */
    fun talk(what: PttDesk.() -> Unit) = post { if (::card.isInitialized) desk.what() }

    /** Plays it, then the ones after it that were not heard. Tapping the one that plays stops it. */
    fun playVoice(key: String) = post {
        if (player.now.value?.key == key || calls.view != null) return@post player.stop()
        val m = db.message(key) ?: return@post; val clip = db.media(key) ?: return@post
        desk.quiet(); db.markHeard(key); touch()
        player.play(key, clip) {
            if (m.mine) null else db.unheard(m.chatId).firstOrNull()?.let { k -> db.media(k)?.let { db.markHeard(k); post { touch() }; k to it } }
        }
    }
    fun voiceSpeed() { player.speed.value = when (player.speed.value) { 1f -> 1.25f; 1.25f -> 1.5f; else -> 1f } }

    private fun buzz() {
        val v = ctx.getSystemService(android.os.Vibrator::class.java) ?: return
        v.vibrate(android.os.VibrationEffect.createOneShot(40, android.os.VibrationEffect.DEFAULT_AMPLITUDE))
    }

    // ---- My devices ----

    /** Runs [what] on the devices of this account, on the engine thread. */
    fun onDevices(what: DeviceDesk.() -> Unit) = post { if (::devices.isInitialized) devices.what() }
    fun removeDevice(id: String) = post { engine.family.remove(id); touch() }
    fun closeNews() = post { engine.family.closeNews(); touch() }
    fun stopJoining(from: String) = post { engine.family.stop(from); touch() }
    /** Looks for servers before this phone has a name, to link it. */
    fun seek() = post { if (lanAllowed()) lan.start(); publish() }
    /** The words that bring this account back on another phone. They are only shown, and never kept or sent. */
    fun recoveryCode(done: (String?) -> Unit) = post { done(if (engine.family.linked) null else Recovery.code(me.signSeed)) }
    /** Brings an account back on a phone that has none yet. The app begins again with it. */
    fun recover(text: String, done: (Boolean) -> Unit) = post {
        val seed = Recovery.read(text)
        if (seed == null || ::card.isInitialized) return@post done(false)
        db.atomically { Keys.save(db, Identity(seed, listOf(BoxKey(Crypto.randomBytes(32), System.currentTimeMillis())))); engine.family.recovered = true }
        done(true); later(300) { restart() }
    }
    private fun restart() {
        ctx.packageManager.getLaunchIntentForPackage(ctx.packageName)?.component?.let { ctx.startActivity(Intent.makeRestartActivityTask(it)) }
        android.os.Process.killProcess(android.os.Process.myPid())
    }

    // ---- Calls ----

    fun call(id: String, video: Boolean) = post {
        ended = null
        engine.accept(id)
        if ((phase == ServerPhase.ONLINE || near(id)) && !calls.cannot(id)) calls.dial(id, video) else ended = CallView(id, true, CallPhase.ENDED, video, end = if (calls.cannot(id)) CallEnd.MAIN_ONLY else CallEnd.OFFLINE)
        publish()
    }
    fun acceptCall(voiceOnly: Boolean) = post { calls.accept(voiceOnly) }
    fun hangUp() = post { calls.hangUp() }
    fun callLevel(l: Level) = post { calls.cap(l) }
    fun closeEnded() = post { ended = null; publish() }
    val soundAt get() = gear.soundAt
    fun mute(on: Boolean) = post { gear.muted = on; publish() }
    fun speaker(on: Boolean) = post { gear.speaker = on; publish() }
    /** Pictures from the camera, on the camera's own thread. */
    fun cameraPicture(planes: List<Plane>, w: Int, h: Int, timeUs: Long) = gear.camera(planes, w, h, timeUs)
    fun cameraClosed() = gear.cameraClosed()

    // ---- Server ----

    private var retry: Runnable? = null
    private fun reconnectSoon(ms: Long) {
        retry?.let(handler::removeCallbacks)
        retry = Runnable { choose() }.also { handler.postDelayed(it, ms) }
    }

    /** The server the user just asked for. It is not saved before it answers, so a change of network in between must not lose it. */
    private var asked: ServerInfo? = null

    /** A known server visible on the network now comes first, then the last saved addresses. */
    private fun choose() {
        if (!running || !::card.isInitialized) return
        if (!mayServer) { phase = ServerPhase.OFF; return publish() }
        if (client != null) {
            // Still knocking at an address of the network I left, while a known server is here
            val to = current ?: return
            if (phase != ServerPhase.CONNECTING || asked != null || here(to)) return
            if (db.servers().none { it.serverId !in halted && here(it) }) return
            dropServer(); nextServer = 0
        }
        val saved = db.servers().filter { it.serverId !in halted }
        phase = when { saved.isEmpty() && asked == null -> ServerPhase.NONE; lan.network == null -> ServerPhase.NO_WIFI; else -> ServerPhase.SEARCHING }
        if (phase == ServerPhase.SEARCHING) {
            asked?.let { return dial(it) }
            val near = nearServers()
            // Another address of the same server on each try, for a computer that is on several networks
            val here = saved.mapNotNull { s -> near.firstOrNull { it.id == s.serverId }?.info(attempts)?.let { s.copy(host = it.host, tlsPort = it.tlsPort) } }
            // Servers of the same neighbourhood seen here, whose fingerprint they signed and a server we trust passed on
            val hood = near.mapNotNull { it.info(attempts) }.filter { f -> saved.none { it.serverId == f.serverId } && f.serverId !in halted && f.fp != null && db["hood:${f.serverId}"] == f.fp }.map { it.copy(trusted = true) }
            val list = here + hood + saved.filter { s -> here.none { it.serverId == s.serverId } }
            dial(list[nextServer++ % list.size])
        }
        publish()
    }

    private fun here(s: ServerInfo) = nearServers().any { it.id == s.serverId }

    private fun dial(s: ServerInfo) {
        if (paused || !serverOn) { phase = ServerPhase.OFF; return publish() }
        val net = lan.network
        if (net == null) { phase = ServerPhase.NO_WIFI; problem = null; if (s.serverId != null && s.fp != null && s.trusted) save(s); return publish() }
        current = s; phase = ServerPhase.CONNECTING
        client = ServerClient(engine, db, db, s, { card }, ::now, ::post, ::later, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) {
                db["keepDays"] = "$keepDays"
                val full = s.copy(serverId = serverId, name = name, fp = fp, trusted = true)
                save(full); current = full; asked = null
                phase = ServerPhase.ONLINE; problem = null; attempts = 0; nextServer = 0
                maxFile = (client?.maxBlob ?: 0) - 16; files.next()
                updater.server(client?.releases)
                devices.online(); sendReports(); touch()
            }
            override fun onPresence(online: Set<String>) { this@Node.online = online.map(::person).filterNot(engine.family::isMine).toSet(); touch() }
            override fun agreed(serverId: String, name: String, r: Record): Boolean = agreement(serverId)?.covers(r) == true ||
                false.also { serverAsk = ServerAsk(s.copy(serverId = serverId), name, r) }
            override fun onRecord(r: Record?) {
                if (r != null && agreement(current?.serverId ?: return)?.covers(r) == true) client?.agree(r)
                else if (r != null) { serverAsk = ServerAsk(current!!, current!!.name, r); Notices.serverAsk(ctx) } else if (serverAsk?.record != null) serverAsk = null
                publish()
            }
            override fun mayShow(serverId: String, name: String) = db["show:$serverId"] == "1" || false.also { serverAsk = ServerAsk(s.copy(serverId = serverId), name, null) }
            override fun onServerTime(ms: Long) = setGap(ms)
            override fun onReport(id: String, code: String?) { reports?.answered(id, code); publish() }
            override fun onReach(envKey: String, servers: Int) = engine.reach(envKey, servers)
            override fun onRedated(ms: Long) { redated = ms; problem = null; publish() }
            override fun onArea(servers: List<AreaServer>, known: Int) {
                area = servers; areaKnown = known
                servers.forEach { a -> a.fp?.let { db["hood:${a.id}"] = it } }
                publish()
            }
            override fun onLive(from: String, data: ByteArray) { if (!desk.onLive(from, data)) calls.onLive(from, data) }
            override fun onNotOnline(to: String?) { if ((to ?: calls.view?.device ?: desk.state.to)?.let(::near) == true) return; desk.onNotOnline(to); calls.onNotOnline(to) }
            override fun onPath(to: String, links: List<PathLink>) = calls.onPath(to, links)
            override fun onNotice(code: String) { problem = explain(code) ?: problem; publish() }
            override fun onClosed(code: String?, retry: Boolean) {
                updater.server(null); reports?.closed()
                client = null; online = emptySet(); area = emptyList(); areaKnown = 0
                if (code == "closed_by_app") return
                if (code == "record" || code == "no_hide") Notices.serverAsk(ctx)
                problem = explain(code) ?: problem
                if (!retry) { s.serverId?.let(halted::add); phase = ServerPhase.STOPPED } else phase = ServerPhase.SEARCHING
                attempts++
                if (!retry || attempts >= 3) asked = null
                reconnectSoon(if (calls.view != null) 1000 else (2000L shl attempts.coerceAtMost(5)).coerceAtMost(60_000))
                publish()
            }
        }, net.socketFactory, hidden, device, hurry = calls.view != null).also { it.connect() }
        publish()
    }

    // ---- Reports about errors ----

    /** Only to the server this phone is connected to, never over any other way. */
    private fun sendReports() { reports?.go(client.takeIf { phase == ServerPhase.ONLINE }) }
    /** The connected server, if it takes reports. */
    private fun recipient() = client?.takeIf { phase == ServerPhase.ONLINE && it.reports != null }?.let { Recipient(it.id, current?.name.orEmpty()) }
    /** Another server may have taken the place of the one on the screen. Then nothing is turned on. */
    fun setReporting(m: Reporting, to: Recipient?) = post { if (m != Reporting.AUTO || to != null && to.id == recipient()?.id) reports?.setMode(m, to); sendReports(); publish() }
    fun draftSeen(id: String) = post { reports?.asked(id); publish() }
    fun setReportSite(on: Boolean) = post { reports?.site = on; publish() }
    /** What a report would hold now. Whoever looks at it has been asked. */
    fun draftReport(done: (String) -> Unit) = post { reports?.let { r -> done(r.draft().toString()); Faults.journal?.asked() } }
    fun keepReport(draft: String, note: String, site: Boolean, to: Recipient?) = post { reports?.keep(org.json.JSONObject(draft), note, site, to); sendReports(); publish() }
    fun dropReport(draft: String) = post { reports?.drop(org.json.JSONObject(draft)); publish() }

    // ---- Servers that need an answer ----

    private var serverAsk: ServerAsk? = null
    private fun cut(t: String) = t.filterNot(Char::isISOControl).take(40)
    private val device by lazy { org.json.JSONObject().put("os", cut("Android ${Build.VERSION.RELEASE}")).put("model", cut(Build.MODEL)).put("app", BuildConfig.VERSION_NAME) }
    /** What I agreed to on that server. */
    private fun agreement(id: String) = db["log:$id"]?.split(' ')?.takeIf { it.size == 2 }?.let { Record(it[0].toInt(), it[1].toInt()) }
    fun answerServer(yes: Boolean) = post {
        val a = serverAsk ?: return@post; val id = a.server.serverId!!
        serverAsk = null
        val here = client?.takeIf { current?.serverId == id && phase == ServerPhase.ONLINE }
        if (yes) {
            if (a.record != null) { db["log:$id"] = "${a.record.v} ${a.record.days}" } else { db["show:$id"] = "1" }
            if (here != null && a.record != null) here.agree(a.record)
            else { halted.remove(id); dropServer(); attempts = 0; asked = a.server; dial(a.server) }
        } else { halted += id; if (here != null) { dropServer(); phase = ServerPhase.STOPPED; reconnectSoon(500) } }
        publish()
    }

    private fun save(s: ServerInfo) = db.putServer(s, now())
    private fun dropServer() { updater.server(null); reports?.closed(); client?.close(); client = null; online = emptySet(); area = emptyList(); areaKnown = 0; phase = if (paused || !serverOn) ServerPhase.OFF else if (phase == ServerPhase.NONE) phase else ServerPhase.SEARCHING }

    private fun explain(code: String?): Int? = when (code) {
        "unreachable", "timeout" -> R.string.e_unreach
        "bad_code" -> R.string.e_code
        "join_closed" -> R.string.e_closed
        "blocked" -> R.string.e_blocked
        "blocked_sender" -> R.string.e_blocked_help
        "server_full" -> R.string.e_full
        "rate_limited", "slow_down" -> R.string.e_rate
        "replaced" -> R.string.e_replaced
        "fingerprint_changed", "server_changed" -> R.string.e_fp
        "bad_time" -> R.string.e_time
        "unknown_recipient" -> R.string.e_unknown
        "queue_full" -> R.string.e_queue
        "old_server" -> R.string.e_old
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
        if (running && !paused && bleAllowed() && adapter()?.isEnabled == true && db["hidden"] != "1" && !hidden) ble.start() else ble.stop()
        publish()
    }

    // ---- Publishing to the UI ----

    private fun touch() { helpDirty = true; _state.update { it.copy(revision = it.revision + 1) }; publish() }

    private var publishing = false
    /** Many small changes close together are shown once. */
    private fun publish() { if (!publishing) { publishing = true; later(30) { publishing = false; show() } } }

    private fun show() {
        if (!::calls.isInitialized) return
        lan.seeking = radar || phase != ServerPhase.ONLINE
        val peers = ble.peers(); val near = nearServers()
        // The screens know people, not their devices
        val more = links.view().let { v -> v.copy(peers = v.peers.entries.groupBy({ person(it.key) }, { it.value }).filterKeys { !engine.family.isMine(it) }.mapValues { it.value.flatten().distinct() }, able = v.able.map(::person).toSet()) }
        if (radar && !paused && NodeState(serverOn = serverOn, links = more).overWifi) wifi.start() else wifi.stop()
        _state.update {
            it.copy(
                myName = if (::card.isInitialized) card.name else null, myId = engine.family.account, devices = devices.view, back = engine.family.recovered, visible = db["hidden"] != "1",
                askLan = !hidden && db["lan.auto"] == null && db["link.${chat.lockdown.links.Via.LAN}"].isNullOrEmpty(),
                paused = paused, serverOn = serverOn, overBle = overBle(), phase = phase, serverName = current?.name.orEmpty(), serverId = current?.serverId, problem = problem,
                servers = db.servers(), nearbyServers = near,
                area = area, areaKnown = areaKnown, online = online, nearby = overBle() + more.peers.keys, links = more,
                bluetoothOn = adapter()?.isEnabled == true, bluetoothAllowed = bleAllowed(), bluetoothProblem = ble.advertiseProblem,
                wifiListAllowed = granted(Manifest.permission.ACCESS_FINE_LOCATION), locationOn = WifiScanner.locationOn(ctx), wifiOn = wifi.enabled,
                talk = desk.state, canCall = gear.best != null, canRecord = canRecord, recording = recording, recordingSince = recordingSince, call = calls.view, ended = ended, callSince = gear.since, muted = gear.muted, speaker = gear.speaker,
                openTo = db.openTo, hidden = hidden, help = helpView(), serverAsk = serverAsk, record = client?.record.takeIf { phase == ServerPhase.ONLINE }, sealed = vault.sealed,
                invite = invite, update = updater.view, problems = reports?.let { ProblemsView(it.mode, it.site, Faults.journal?.fresh == true, recipient(), client?.reports == true, it.auto, it.kept, it.sent) } ?: ProblemsView(), relay = engine.relay, keepDays = db["keepDays"]?.toInt() ?: 7,
                blips = if (radar && !paused) blips(peers, near) else emptyList(),
            )
        }
    }

    private fun nearServers() = lan.book.list(db.servers(), lan.nets, System.currentTimeMillis())

    private fun blips(peers: List<Card>, near: List<NearServer>): List<Blip> = buildList {
        val people = peers.filterNot { engine.family.isMine(it.id) }.distinctBy { person(it.id) }
        people.forEach { c -> person(c.id).let { id -> add(Blip("p:$id", Kind.PERSON, nameOf(id) ?: c.name, ble.rssiOf(c.id), tr(R.string.d_ble), id)) } }
        links.peers().entries.distinctBy { person(it.key) }.map { person(it.key) to it.value }.filter { (id, _) -> !engine.family.isMine(id) && people.none { person(it.id) == id } }.forEach { (id, vias) -> db.card(id)?.let { add(Blip("p:$id", Kind.PERSON, it.name, null, tr(R.string.via, tr(viaName(vias.first()))), id)) } }
        val computers = ble.computers()
        computers.filter { c -> near.none { it.id == c.id } }.forEach { add(Blip("s:${it.id}", Kind.SERVER, it.name, ble.rssiOf(it.id), tr(R.string.d_srv_ble))) }
        near.forEach { add(Blip(it.key, Kind.SERVER, it.name.ifEmpty { null }, it.rssi ?: lan.rssi, serverLine(it, tr(serverWord(it, it.id != null && it.id == current?.serverId && phase == ServerPhase.ONLINE))), server = it)) }
        wifi.results.groupBy { ssidOf(it) }.forEach { (name, all) ->
            val best = all.maxBy { it.level }
            val known = if (isServerNetwork(name)) R.string.srv_wifi_line else null
            val lockText = if (listOf("WPA", "WEP", "SAE").any { it in best.capabilities }) R.string.d_locked else R.string.d_open
            add(Blip("w:${name ?: best.BSSID}", Kind.WIFI, name, best.level, (known?.let { tr(it) + " · " } ?: "") + tr(lockText, if (best.frequency < 3000) "2.4" else if (best.frequency < 5925) "5" else "6")))
        }
        ble.seen.values.filterNot { ble.isPeer(it.key) }.forEach {
            add(Blip("b:${it.key}", Kind.BLUETOOTH, it.name, it.rssi, if (it.isApp) tr(R.string.d_app) else tr(R.string.d_dev)))
        }
    }

    companion object { const val BLE = "ble"; private const val OUT = "out:"; /** 31 December 2026. No phone running this version has an earlier date. */ const val BORN = 1_798_675_200_000L; private const val AUTO = 1L shl 20; private const val NEAR_MAX = 25L shl 20; private const val SPARE = 20_000_000L; private const val FREE = 1L shl 30; private const val LEAST = 65_536L; private const val EACH_DAY = 100L shl 20; private const val ALL_DAY = 500L shl 20; private const val DEAD_MS = 5000L; fun of(c: Context) = (c.applicationContext as App).node }
}
