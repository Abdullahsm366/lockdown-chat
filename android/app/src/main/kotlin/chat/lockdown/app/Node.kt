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
    val servers: List<ServerInfo> = emptyList(), val nearbyServers: List<NearServer> = emptyList(),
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
    /** A server that needs my answer before I join or stay. */
    val serverAsk: ServerAsk? = null,
    /** The record that the connected server keeps, if any. */
    val record: Record? = null,
    /** The database could be encrypted. False only while a full phone prevents it. */
    val sealed: Boolean = true,
    /** The phone lost the key of the store, so nothing in it can be read any more. */
    val broken: Boolean = false,
)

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
    private var recording: String? = null
    private var recordingSince = 0L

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

    init { post { try { boot() } catch (e: Exception) {
        // Anything else may pass, and starting again with nothing would lose what is there
        if (e !is Vault.Lost && e !is java.security.KeyException && e !is javax.crypto.AEADBadTagException) throw e
        android.util.Log.e("lockdown", "the store cannot be opened", e); _state.update { it.copy(broken = true) }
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
        me = Keys.loadOrCreate(db)
        // Videos that were being made smaller when the app was closed
        db.outgoing().forEach { m -> if (FileNote.fromText(m.text)?.let(files.shelf::has) != true) db.deleteMessage(m.key) }
        clearOpen(0)
        val mine = db.files(mine = true)
        db.files().let { all -> files.sweep(all.map { it.blob }.toSet()); sealing.execute { files.shelf.upgrade(all, mine) } }
        engine = Engine(me, db, ::now) { m -> touch(); FileNote.fromText(m.text)?.let { if (m.chatId != ROOM_CHAT && it.isPicture && it.size <= AUTO && db.isAccepted(m.senderId)) files.fetch(it) }; if (m.chatId != ROOM_CHAT && !(foreground && openChat == m.chatId)) Notices.message(ctx, m, db.card(m.senderId)?.name) }
        engine.onRequest = { m -> touch(); if (db.firstNotice(m.senderId)) Notices.request(ctx) }
        engine.onMissed = { m, id -> db.logCall("${m.senderId}:$id", m.senderId, false, false, m.timeMs, 0) }
        engine.hiddenCard = { if (hidden && ::card.isInitialized) card else null }
        hidden = db["hide"] == "1"; engine.relay = db["relay"] != "0" && !hidden
        desk = PttDesk(ctx, object : PttDesk.Host {
            override val db = this@Node.db; override val me = this@Node.me; override val engine = this@Node.engine; override val player = this@Node.player
            override fun exactNow() = clock() + exactGap
            override fun post(b: () -> Unit) = this@Node.post(b)
            override fun later(ms: Long, b: () -> Unit) = this@Node.later(ms, b)
            override fun live(to: String, priority: Int, data: ByteArray) = phase == ServerPhase.ONLINE && client?.live(to, priority, data) == true
            override fun inCall() = calls.view != null
            override fun soundTaken() = this@Node.soundTaken()
            override fun notify(m: ChatMessage) { if (!(foreground && openChat == m.chatId)) Notices.message(ctx, m, this@Node.db.card(m.senderId)?.name) }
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
        links = Links(ctx, handler, db, engine, { card }, ::now, ::mayJoin, { id -> id in online || ble.peers().any { it.id == id } }, ::touch, ::publish).also { it.bar(hidden) }
        calls = Calls(me, db, ::now, ::later, object : Calls.Host {
            override fun live(to: String, priority: Int, data: ByteArray) = phase == ServerPhase.ONLINE && client?.live(to, priority, data) == true
            override fun learn(card: Card) { engine.learnCard(card, nearby = true) }
            override fun hiddenCard() = engine.hiddenCard()
            override fun askPath(to: String) { client?.askPath(to) }
            override fun doubt(to: String) {
                val c = client ?: return
                if (phase != ServerPhase.ONLINE) return
                if (c.dead(to, DEAD_MS)) { dropServer(); attempts = 0; reconnectSoon(0) }
            }
            override fun videoBacklog() = client?.videoBacklog ?: 0
            override fun best() = gear.best
            override fun changed(v: CallView?) { if (v != null) { player.stop(); recorder?.stop(false); desk.callBegan() }; soundTaken(); gear.follow(v); if (v == null || v.phase == CallPhase.ACTIVE) files.next(); Notices.call(ctx, v, v?.let { db.card(it.peerId)?.name }); publish() }
            override fun audio(opus: ByteArray, seq: Long) = gear.play(opus, seq)
            override fun picture(h264: ByteArray) = gear.view.picture(h264)
            override fun wantWholePicture() = gear.whole()
            override fun finished(v: CallView) {
                val unanswered = v.startedMs == 0L
                db.logCall("${v.peerId}:${v.id}", v.peerId, v.outgoing, v.video, if (unanswered) now() else v.startedMs, if (!unanswered) ((now() - v.startedMs) / 1000).toInt().coerceAtLeast(1) else if (!v.outgoing && v.end == CallEnd.HUNG_UP) -1 else 0)
                if (v.outgoing && unanswered && v.end in setOf(CallEnd.NO_ANSWER, CallEnd.OFFLINE, CallEnd.HUNG_UP)) engine.sendMissed(v.peerId, v.id)
                ended = v.takeIf { it.outgoing && unanswered && it.end != CallEnd.HUNG_UP && it.end != CallEnd.REJECTED }
                touch()
            }
        })
        db["name"]?.let { card = me.card(it, db["nameTs"]!!.toLong()); db.putCard(card) }
        ContextCompat.registerReceiver(ctx, object : BroadcastReceiver() {
            override fun onReceive(c: Context, i: Intent) { post { refreshBluetooth() } }
        }, IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED), ContextCompat.RECEIVER_EXPORTED)
        _state.update { it.copy(loaded = true, myId = me.id) }
        publish()
        rotateKeys()
        housekeeping()
        kotlin.concurrent.thread { gear.look(); canRecord = VoiceEncoder.available; post(::publish) }
    }

    private fun housekeeping() { later(3_600_000) { if (packing.isEmpty()) clearOpen(3_600_000); if (clock() > BORN) db.cleanup(clock()); rotateKeys(); updater.check(); housekeeping() } }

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
        publishCard(clean)
    }

    /** Starts with the foreground service and is called again after any permission is granted. */
    fun start() = post {
        if (!::card.isInitialized) return@post
        running = true
        if (lanAllowed()) lan.start()
        refreshBluetooth()
        if (!hidden) links.start()
        reconnectSoon(0)
        publish()
    }

    fun stop() = post { running = false; ble.stop(); links.stop(); dropServer(); lan.stop(); publish() }

    /** Anything the screens ask of the other technologies. */
    fun link(go: (Links) -> Unit) = post { if (::links.isInitialized && ::card.isInitialized) { go(links); publish() } }

    fun setVisible(on: Boolean) = post { db["hidden"] = if (on) "0" else "1"; refreshBluetooth(); publish() }

    fun setRelay(on: Boolean) = post { db["relay"] = if (on) "1" else "0"; engine.relay = on && !hidden; publish() }

    /** Hidden mode, see PROTOCOL.md: nobody discovers this phone, and it opens and accepts no direct links. */
    @Volatile private var hidden = false
    fun setHidden(on: Boolean) = post {
        if (on == hidden) return@post
        hidden = on; db["hide"] = if (on) "1" else "0"; engine.relay = db["relay"] != "0" && !on
        links.bar(on); if (!on && running) links.start()
        refreshBluetooth()
        if (serverAsk?.record == null) serverAsk = null
        // An older server lists whoever is connected, so ask before staying
        client?.let { if (on && !it.canHide) { dropServer(); reconnectSoon(200) } else it.hide(on) }
        if (!on) files.next()
        publish()
    }

    // ---- Who may write to me ----

    fun setOpenTo(to: OpenTo) = post { db.openTo = to; if (to == OpenTo.EVERYONE) db.requests().forEach { engine.release(it.id) }; touch() }
    fun accept(id: String) = post { engine.accept(id); touch() }
    fun refuse(id: String) = post { db.refuse(id); touch() }
    fun undoRefusal(id: String) = post { db.undoRefusal(id); touch() }
    fun requestsSeen() = post { if (db.lost > 0) { db.lost = 0; touch() } }
    fun forgetCalls(id: String?) = post { db.forgetCalls(id); touch() }

    fun setRadar(on: Boolean) = post {
        radar = on
        ble.setWide(on)
        if (on) wifi.start() else wifi.stop()
        publish()
    }

    fun send(chat: String, text: String) = post { if (::card.isInitialized && text.isNotBlank() && !(hidden && chat == ROOM_CHAT)) { engine.sendText(chat, text.trim().take(Engine.MAX_TEXT)); touch() } }
    fun resend(key: String) = post { db.message(key)?.takeIf { it.mine && !(hidden && it.chatId == ROOM_CHAT) }?.let { m ->
        val ms = Engine.voiceMs(m.text)
        val again = if (ms != null) db.media(key)?.let { engine.sendVoice(m.chatId, ms, it) } else if (m.text == Engine.MISSED) null else if (m.text.startsWith(Engine.FILE)) FileNote.fromText(m.text)?.also { files.shelf.upgrade(listOf(it), listOf(it)) }?.takeIf(files.shelf::has)?.let { n ->
            val name = Bytes.hex(Crypto.randomBytes(16)); files.shelf.sealed(n.blob).renameTo(files.shelf.sealed(name))
            // Its copy on the server is gone by now, so it goes up again
            m.also { db.addMessage(it.copy(key = OUT + name, text = n.copy(blob = name).toText(), timeMs = now(), status = Status.SAVED, via = "")); files.next() }
        } else if (m.text.startsWith(Engine.WIFI)) WifiShare.fromText(m.text)?.let { engine.sendWifi(m.chatId, it) } else engine.sendText(m.chatId, m.text)
        if (again != null) { db.deleteMessage(key); touch() }
    } }
    fun markRead(chat: String) = post { if (db.unread(chat) > 0) { db.markRead(chat); Notices.cancel(ctx, chat); touch() } }
    fun setBlocked(id: String, on: Boolean) = post { db.setBlocked(id, on); Notices.cancel(ctx, id); touch() }
    fun deleteChat(id: String) = post { db.files(id).forEach { packing.remove(it.blob)?.invoke(); files.delete(it.blob) }; db.deleteChat(id); touch() }

    fun connect(s: ServerInfo) = post {
        s.serverId?.let(halted::remove)
        dropServer(); attempts = 0; asked = s
        dial(s)
    }
    fun forget(id: String) = post { db.dropServer(id); db["log:$id"] = ""; db["show:$id"] = ""; if (current?.serverId == id) { dropServer(); reconnectSoon(500) }; publish() }

    fun sendWifi(chat: String, w: WifiShare) = post { engine.sendWifi(chat, w); touch() }
    fun keepWifi(w: WifiShare) = post { db["wifi"] = Engine.WIFI + w.toJson() }
    fun forgetWifi() = post { db["wifi"] = "" }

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
    })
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
        db.addMessage(ChatMessage(OUT + name, chat, me.id, true, note.toText(), now(), Status.SAVED, ""))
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
        val n = FileNote.fromText(db.message(key)?.text ?: return@post) ?: return@post
        if (dir.usableSpace < n.size * 2 + 20_000_000) { problem = R.string.e_space; publish() } else files.fetch(n)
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
            if (clip != null && ms >= 500) engine.sendVoice(chat, ms, clip)
            if (ms < 0) problem = R.string.e_mic
            touch()
        } }).also { it.start() }
        publish()
    }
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

    // ---- Calls ----

    fun call(id: String, video: Boolean) = post {
        ended = null
        engine.accept(id)
        if (phase == ServerPhase.ONLINE) calls.dial(id, video) else ended = CallView(id, true, CallPhase.ENDED, video, end = CallEnd.OFFLINE)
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
                touch()
            }
            override fun onPresence(online: Set<String>) { this@Node.online = online; touch() }
            override fun agreed(serverId: String, name: String, r: Record): Boolean = agreement(serverId)?.covers(r) == true ||
                false.also { serverAsk = ServerAsk(s.copy(serverId = serverId), name, r) }
            override fun onRecord(r: Record?) {
                if (r != null && agreement(current?.serverId ?: return)?.covers(r) == true) client?.agree(r)
                else if (r != null) { serverAsk = ServerAsk(current!!, current!!.name, r); Notices.serverAsk(ctx) } else if (serverAsk?.record != null) serverAsk = null
                publish()
            }
            override fun mayShow(serverId: String, name: String) = db["show:$serverId"] == "1" || false.also { serverAsk = ServerAsk(s.copy(serverId = serverId), name, null) }
            override fun onServerTime(ms: Long) = setGap(ms)
            override fun onArea(servers: List<AreaServer>, known: Int) {
                area = servers; areaKnown = known
                servers.forEach { a -> a.fp?.let { db["hood:${a.id}"] = it } }
                publish()
            }
            override fun onLive(from: String, data: ByteArray) { if (!desk.onLive(from, data)) calls.onLive(from, data) }
            override fun onNotOnline(to: String?) { desk.onNotOnline(to); calls.onNotOnline(to) }
            override fun onPath(to: String, links: List<PathLink>) = calls.onPath(to, links)
            override fun onNotice(code: String) { problem = explain(code) ?: problem; publish() }
            override fun onClosed(code: String?, retry: Boolean) {
                updater.server(null)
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
    private fun dropServer() { updater.server(null); client?.close(); client = null; online = emptySet(); area = emptyList(); areaKnown = 0; if (phase != ServerPhase.NONE) phase = ServerPhase.SEARCHING }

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
        if (running && bleAllowed() && adapter()?.isEnabled == true && db["hidden"] != "1" && !hidden) ble.start() else ble.stop()
        publish()
    }

    // ---- Publishing to the UI ----

    private fun touch() { _state.update { it.copy(revision = it.revision + 1) }; publish() }

    private var publishing = false
    /** Many small changes close together are shown once. */
    private fun publish() { if (!publishing) { publishing = true; later(30) { publishing = false; show() } } }

    private fun show() {
        if (!::calls.isInitialized) return
        lan.seeking = radar || phase != ServerPhase.ONLINE
        val peers = ble.peers(); val near = nearServers()
        val more = links.view()
        _state.update {
            it.copy(
                myName = if (::card.isInitialized) card.name else null, visible = db["hidden"] != "1",
                phase = phase, serverName = current?.name.orEmpty(), serverId = current?.serverId, problem = problem,
                servers = db.servers(), nearbyServers = near,
                area = area, areaKnown = areaKnown, online = online, nearby = peers.map(Card::id).toSet() + more.peers.keys, links = more,
                bluetoothOn = adapter()?.isEnabled == true, bluetoothAllowed = bleAllowed(), bluetoothProblem = ble.advertiseProblem,
                wifiListAllowed = granted(Manifest.permission.ACCESS_FINE_LOCATION), locationOn = WifiScanner.locationOn(ctx),
                talk = desk.state, canCall = gear.best != null, canRecord = canRecord, recording = recording, recordingSince = recordingSince, call = calls.view, ended = ended, callSince = gear.since, muted = gear.muted, speaker = gear.speaker,
                openTo = db.openTo, hidden = hidden, serverAsk = serverAsk, record = client?.record.takeIf { phase == ServerPhase.ONLINE }, sealed = vault.sealed,
                invite = invite, update = updater.view, relay = engine.relay, keepDays = db["keepDays"]?.toInt() ?: 7,
                blips = if (radar) blips(peers, near) else emptyList(),
            )
        }
    }

    private fun nearServers() = lan.book.list(db.servers(), lan.nets, System.currentTimeMillis())

    private fun blips(peers: List<Card>, near: List<NearServer>): List<Blip> = buildList {
        peers.forEach { add(Blip("p:${it.id}", Kind.PERSON, it.name, ble.rssiOf(it.id), tr(R.string.d_ble), it.id)) }
        links.peers().filterKeys { id -> peers.none { it.id == id } }.forEach { (id, vias) -> db.card(id)?.let { add(Blip("p:$id", Kind.PERSON, it.name, null, tr(R.string.via, tr(viaName(vias.first()))), id)) } }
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

    companion object { const val BLE = "ble"; private const val OUT = "out:"; /** 1 December 2026. No phone running this app has an earlier date. */ private const val BORN = 1_796_083_200_000L; private const val AUTO = 1L shl 20; private const val DEAD_MS = 5000L; fun of(c: Context) = (c.applicationContext as App).node }
}
