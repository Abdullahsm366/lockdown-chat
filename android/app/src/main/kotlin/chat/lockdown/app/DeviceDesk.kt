package chat.lockdown.app

import android.content.Context
import android.os.Build
import android.util.Log
import chat.lockdown.core.*
import java.io.File
import java.util.concurrent.Executors

/** My devices, linking them, and joining two accounts, as the screens show it. */
data class DevicesView(
    /** This phone is a further device, and the account's key is elsewhere. */ val linked: Boolean = false,
    /** It was removed from its account. */ val gone: Boolean = false,
    val list: List<MyDevice> = emptyList(),
    /** Added lately, and whether the notice about it may be closed. */ val news: List<Pair<MyDevice, Boolean>> = emptyList(),
    /** Some server still goes by an older list. */ val untold: Boolean = false,
    val joining: List<Joining> = emptyList(),
    /** The attempt to link that is under way or just ended. */ val flow: LinkFlow.View? = null,
    /** Why no attempt began, see [Family.cannotLink]. */ val why: String? = null, /** When another attempt may begin. */ val waitMs: Long = 0,
    /** Devices that may still get what was written before they were linked. */ val mayGive: Set<String> = emptySet(),
    /** Parts sent, and all of them. Null in place of all: it stopped. */ val giving: Map<String, Pair<Int, Int?>> = emptyMap(),
    /** Old messages for this phone still wait on a server. */ val taking: Boolean = false,
)

/** Several devices of one person on this phone: joins [Family] and [LinkFlow] to the server, the store and the screens. Runs on the engine thread. */
class DeviceDesk(private val ctx: Context, private val host: Host) : Family.Host, LinkFlow.Host {
    interface Host {
        val db: Db; val me: Identity; val engine: Engine
        /** Null before this phone has a name. */
        fun myCard(): Card?
        val isHidden: Boolean
        fun now(): Long
        fun post(b: () -> Unit)
        fun later(ms: Long, b: () -> Unit)
        /** The connection, if it is ready. */
        fun server(): ServerClient?
        fun here(): ServerInfo?
        fun near(): List<NearServer>
        /** A connection for linking alone. */
        fun open(s: ServerInfo, f: LinkFlow): ServerClient
        fun rename(name: String)
        fun take(c: Common)
        fun arrived(m: ChatMessage)
        /** Begins the session with the server again. [s]: a server to ask for first. */
        fun again(s: ServerInfo?)
        fun touch()
        fun erase()
    }
    private val db = host.db
    private val family get() = host.engine.family
    private val worker = Executors.newSingleThreadExecutor { r -> Thread(r, "parcels") }
    private val parcels = Parcels(File(ctx.cacheDir, "parcels").apply { deleteRecursively() }, host::post, worker)

    private var flow: LinkFlow? = null
    private var alone: ServerClient? = null
    private var via: ServerInfo? = null
    private var why: String? = null
    private val giving = HashMap<String, Pair<Int, Int?>>()

    val view: DevicesView get() = family.let { f -> DevicesView(f.linked, f.gone, f.mine(), f.news(), f.untold, f.joinings(), flow?.view(), why, maxOf(0, f.waitUntil - host.now()),
        f.mine().map { it.id }.filter(f::mayGiveHistory).toSet(), giving.toMap(), f.histories().isNotEmpty()) }

    // ---- Linking ----

    /**
     * Begins an attempt. @param isNew this phone goes into the account of the other device @param text a code that was scanned or typed. Null: show one here
     * @param at the server where the two meet, or null for the one of the code or the connected one
     */
    fun begin(use: String, isNew: Boolean, text: String?, at: ServerInfo?) {
        stop(); why = null; flow = null
        val fresh = host.myCard() == null
        val typed = text?.let { LinkCode.read(it) ?: return refuse("bad_code") }
        // A scanned code says what it is for
        if (typed != null && typed.use.isNotEmpty() && typed.use != use) return refuse(if (typed.use == Linking.MERGE) "code_merge" else "code_link")
        family.cannotLink(use, isNew, host.isHidden)?.let { return refuse(it) }
        val id = typed?.server.orEmpty()
        val s = if (!fresh) host.here()?.takeIf { host.server() != null } ?: return refuse("away") else host.near().filter { it.id != null }.let { l -> at ?: (l.firstOrNull { it.id == id } ?: l.singleOrNull().takeIf { id.isEmpty() })?.info() } ?: return refuse(if (id.isEmpty()) "no_server" else "other_server")
        if (id.isNotEmpty() && id != s.serverId) return refuse("other_server")
        val f = LinkFlow(host.engine, use, isNew, typed, s.serverId!!, host::now, this)
        flow = f; via = s
        if (isNew) alone = host.open(s, f) else host.server()!!.link(f)
        host.touch()
    }
    private fun refuse(w: String) { why = w; host.touch() }
    fun type(digits: String) { flow?.type(digits); host.touch() }
    fun agree() { flow?.agree(); host.touch() }
    /** Ends the attempt, or puts the last one away. */
    fun stop() { flow?.stop(); flow = null; why = null; host.touch() }
    override fun chats() = db.chats().size
    override fun over(done: Boolean) {
        val c = alone; alone = null
        // The last word is still on its way
        host.later(if (done) 700 else 200) { c?.close(); if (done && c != null) host.again(via) }
    }

    // ---- What the family asks for ----

    override fun card(): Card? = host.myCard() ?: flow?.view()?.name?.takeIf(Card::validName)?.let { host.me.card(it, host.now()) }
    override fun later(ms: Long, block: () -> Unit) = host.later(ms, block)
    override fun label() = Family.clean(Build.MODEL).ifEmpty { "Android" }
    override fun common() = host.myCard()?.let { Common(it.name, db.openTo, host.isHidden, db[AT]?.toLong() ?: 0) }
    override fun apply(c: Common) { db[AT] = "${c.at}"; host.take(c) }
    /** I changed my name, who may write to me or hidden mode here. */
    fun changedCommon() { db[AT] = "${maxOf(host.now(), (db[AT]?.toLong() ?: 0) + 1)}"; family.shareCommon() }
    override fun askList(account: String) { host.server()?.askList(account) }
    override fun putList(list: DeviceList, cards: List<Card>) { host.server()?.putList(list, cards) }
    override fun putMerge(m: Merge) { host.server()?.putMerge(m) }
    override fun putStop(s: MergeStop) { host.server()?.putStop(s) }
    override fun changed() = host.touch()
    override fun added(name: String) = Notices.device(ctx, name)
    override fun removed(erase: Boolean) { Notices.removed(ctx); if (erase) host.erase() else host.touch() }
    override fun joined(name: String) = host.rename(name)
    override fun reconnect() = host.again(null)
    override fun copied(m: ChatMessage) = host.arrived(m)

    /** Every few minutes. */
    fun sweep() { family.sweep(); fetch() }

    /** The server is there. */
    fun online() {
        // Servers keep mail for seven days. Whoever was away for longer asks their other devices
        val seen = db[SEEN]?.toLong() ?: 0
        if (seen > 0 && host.now() - seen > Family.GAP_AFTER && family.rest().isNotEmpty()) family.missed(seen)
        stay(); fetch()
    }
    fun stay() { if (host.server() != null) db[SEEN] = "${host.now()}" }

    // ---- Old messages and long recordings ----

    private var fetching = false
    override fun fetch() {
        val s = host.server() ?: return
        if (fetching) return
        val h = family.histories().firstOrNull(); val c = if (h == null) family.clips().entries.firstOrNull() else null
        val b = h ?: c?.value ?: return
        fetching = true
        parcels.get(s, b) { raw ->
            fetching = false
            if (h != null) family.takeHistory(h, raw) else family.clip(c!!.key, raw?.takeIf { VoiceClip.unpack(it) != null })
            host.touch(); host.later(if (raw != null) 0 else 60_000) { fetch() }
        }
    }

    /** All of it, after two accounts became one. */
    override fun sendHistory(to: String) = give(to, 0)
    /** Gives a new device of mine what is here. @param days 0: everything */
    fun give(to: String, days: Int) {
        if (!family.mayGiveHistory(to) || giving[to]?.let { it.second != null && it.first < it.second!! } == true) return
        val parts = family.history(if (days == 0) 0 else host.now() - days * Engine.DAY)
        fun next(i: Int, tries: Int = 0) {
            giving[to] = i to parts.size; host.touch()
            if (i == parts.size) return
            fun again() { if (tries == 5) { Log.w("lockdown", "old messages did not go to the other device"); giving[to] = i to null; host.touch() } else host.later(30_000) { next(i, tries + 1) } }
            val s = host.server() ?: return again()
            parcels.put(s, parts[i]) { b -> if (b == null) again() else { family.giveHistory(to, b.blob, b.key, b.size.toInt()); next(i + 1) } }
        }
        next(0)
    }

    /** A recording goes to further devices as a file, if it is long and there are any. */
    fun voice(chat: String, clip: ByteArray, send: (Family.Blob?) -> Unit) {
        val s = host.server()
        if (clip.size <= SMALL || s == null || family.rest().isEmpty() && family.devicesOf(chat).isEmpty()) return send(null)
        parcels.put(s, clip, send)
    }

    private companion object { const val AT = "common.at"; const val SEEN = "seen.at"; const val SMALL = 8192 }
}
