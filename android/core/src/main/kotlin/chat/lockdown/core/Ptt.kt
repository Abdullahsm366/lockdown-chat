package chat.lockdown.core

import org.json.JSONException
import org.json.JSONObject

/** How long an Opus packet plays, from its first bytes (RFC 6716, section 3.1). 0 if it is not a packet. */
fun opusMs(p: ByteArray): Int {
    if (p.isEmpty()) return 0
    val toc = p[0].toInt() and 0xff; val kind = toc shr 3
    val tenths = when { kind < 12 -> intArrayOf(100, 200, 400, 600)[kind and 3]; kind < 16 -> intArrayOf(100, 200)[kind and 1]; else -> intArrayOf(25, 50, 100, 200)[kind and 3] }
    val frames = when (toc and 3) { 0 -> 1; 3 -> if (p.size < 2) 0 else p[1].toInt() and 0x3f; else -> 2 }
    return tenths * frames / 10
}

/**
 * Live speech from one press, waiting to be played. Unlike a call it never skips to catch up: what
 * is said is heard in full, later if it must be. Filled by the engine thread, emptied by the player's.
 */
class PttQueue(val id: String, val from: String, /** False for a recorded message that plays by itself. */ val live: Boolean = true) {
    enum class Kind { PLAY, LOST, WAIT, END }
    class Step(val kind: Kind, val packet: ByteArray? = null)

    private val held = java.util.TreeMap<Long, ByteArray>()
    private var next = 0L
    private var filling = true
    private var finished = false
    private var inMs = 0
    /** How much was handed to the player. */
    @get:Synchronized var heardMs = 0; private set
    /** Something was lost on the way. */
    @get:Synchronized var gap = false; private set
    /** While this phone's owner talks, so the loudspeaker is not recorded. */
    @Volatile var paused = false

    @Synchronized fun put(seq: Long, packet: ByteArray) {
        val ms = opusMs(packet)
        if (finished || seq < next || seq in held || ms == 0 || inMs + ms > VoiceClip.MAX_MS + 1000) return
        inMs += ms; held[seq] = packet
    }
    @Synchronized fun finish() { finished = true }

    @Synchronized fun next(): Step {
        if (paused) return WAIT
        if (held.isEmpty()) { if (finished) return END; filling = true; return WAIT }
        if (filling && held.size < START && !finished) return WAIT
        filling = false
        // The servers keep the order, so a missing packet will not come any more
        if (held.firstKey() != next) { val begun = heardMs > 0; next = held.firstKey(); gap = true; if (begun) return LOST }
        next++
        return Step(Kind.PLAY, held.pollFirstEntry().value.also { heardMs += opusMs(it) })
    }

    companion object {
        /** Packets of 40 ms to collect before playing, and again after running dry. */
        const val START = 4
        private val WAIT = Step(Kind.WAIT); private val LOST = Step(Kind.LOST); private val END = Step(Kind.END)
    }
}

/** What push-to-talk is doing, as the screen shows it. */
data class PttView(/** Who I am talking to. */ val to: String? = null, /** My words are going out as I speak, as far as this phone can tell. */ val live: Boolean = false, /** Whose live voice is playing, or waits for me to finish. */ val from: String? = null)

/**
 * Push-to-talk between two people over the neighbourhood servers' live traffic. See PROTOCOL.md.
 * Knows nothing about microphones or loudspeakers. One voice sounds at a time: others wait their turn.
 * Call from the engine thread. [now] should follow the server's clock closely, see [START_AGE].
 */
class Ptt(private val me: Identity, private val store: Store, private val now: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val host: Host, private val family: Family? = null) {
    interface Host {
        /** @return false when no server is connected. */
        fun live(to: String, priority: Int, data: ByteArray): Boolean
        fun inCall(): Boolean
        /** Did this phone's owner allow this person's voice to play by itself? */
        fun allowed(from: String): Boolean
        /** Something else is sounding, such as a recorded message. Call [playNext] when it ends. */
        fun soundBusy(): Boolean
        /** Play until END, then call [played]. */
        fun play(q: PttQueue)
        fun stopPlaying()
        fun changed()
    }

    /** How much of a voice message was already heard live. */
    enum class Heard { ALL, PART, NONE }

    // ---- Talking ----

    private class Out(val id: String, val who: String, /** The devices that may be listening. */ val to: MutableList<Card>, val key: ByteArray, val born: Long) { val sealer = FrameSealer(key); var live = true }
    private var out: Out? = null
    private var holding = false

    /** The finger went down: other voices pause before the microphone opens. */
    fun hold() { holding = true; playing?.paused = true; host.changed() }
    /** The microphone is closed again. */
    fun release() { end(); holding = false; playing?.paused = false; playNext(); host.changed() }

    /** Sound is being captured. @return the id the recording must be sent with, or null if this person's card is unknown or a call is on. */
    fun begin(to: String): String? {
        if (host.inCall() || out != null) return null
        val o = Out(Bytes.hex(Crypto.randomBytes(16)), to, listeners(to).also { if (it.isEmpty() && family?.linked != true) return null }, Crypto.randomBytes(32), now())
        out = o
        if (o.to.isEmpty()) o.live = false else start(o)
        // Live traffic can be lost, and without the key nothing is heard
        for (ms in START_AGAIN) later(ms) { if (out === o && o.live) start(o) }
        host.changed()
        return o.id
    }

    fun frame(opus: ByteArray) {
        val o = out?.takeIf { it.live } ?: return
        val f = o.sealer.seal(FrameOpener.AUDIO, now() - o.born, opus)
        if (o.to.none { host.live(it.id, 1, f) }) quiet(o)
    }

    /** Nothing more will be said in this press. */
    fun end() {
        val o = out ?: return
        out = null
        if (o.live) signal(o.to, JSONObject().put("k", "ptt").put("op", "end").put("id", o.id))
        host.changed()
    }

    /** The person is not connected, so the recording alone will reach them. */
    fun onNotOnline(to: String?) { val o = out ?: return; if (to != null && o.to.none { it.id == to }) return; if (to != null) o.to.removeAll { it.id == to }; if (to == null || o.to.isEmpty()) quiet(o) }

    private fun quiet(o: Out) { if (o.live) { o.live = false; host.changed() } }
    private fun start(o: Out) { if (!signal(o.to, JSONObject().put("k", "ptt").put("op", "start").put("id", o.id).put("key", o.key.b64()))) quiet(o) }
    private fun signal(to: List<Card>, o: JSONObject) = to.count { c ->
        val body = family?.let { f -> f.mark(o, c.id, f.theirs(f.person(c.id))?.n ?: 0) } ?: o
        host.live(c.id, 0, byteArrayOf(FrameOpener.SIGNAL.toByte()) + Envelope.private(me, c, body.toString().toByteArray(), now(), 60).bytes)
    } > 0
    /** Nobody, if their app would take this phone for a stranger. My main device then brings them the recording. */
    private fun listeners(who: String): MutableList<Card> = (if (family == null) listOfNotNull(store.card(who)) else if (family.linked && family.theirs(who) == null) emptyList() else listOfNotNull(family.card(who)) + family.targets(who).first).toMutableList()

    // ---- Listening ----

    private class In(val q: PttQueue, val opener: FrameOpener?, val born: Long, val device: String = "") { var last = born; var open = true }
    /** In the order they began. The first one plays. */
    private val coming = LinkedHashMap<String, In>()
    private var playing: PttQueue? = null
    private class Past(val heardMs: Int, val gap: Boolean)
    private val past = LinkedHashMap<String, Past>()
    private val waiting = HashMap<String, Pair<Int, (Heard) -> Unit>>()
    private var ticking = false

    private fun name(from: String, id: String) = "$from:$id"

    /** @return false if it is not push-to-talk, so it may belong to a call. */
    fun onLive(from: String, data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        if (data[0].toInt() == FrameOpener.SIGNAL) return onSignal(from, data.copyOfRange(1, data.size))
        if (data[0].toInt() != FrameOpener.AUDIO) return false
        for (i in coming.values) if (i.open && i.device == from) i.opener?.open(data)?.let { i.last = now(); i.q.put(it.seq, it.payload); return true }
        return false
    }

    private fun onSignal(device: String, bytes: ByteArray): Boolean {
        val env = Envelope.parse(bytes)?.takeIf { it.type == Envelope.PRIVATE && it.senderId == device } ?: return false
        val o = try { Outside.obj(String(env.plaintext(me) ?: return false)) } catch (_: JSONException) { return false }
        if (o.optString("k") != "ptt") return false
        val whose = family?.whose(device, o)
        if (whose != null && (!whose.ok || whose.wait)) return true
        val from = whose?.id ?: device
        val id = o.optString("id"); val name = name(from, id)
        when (o.optString("op")) {
            "start" -> {
                val key = o.optString("key").unb64()?.takeIf { it.size == 32 } ?: return true
                if (!ID.matches(id) || name in coming || name in past || kotlin.math.abs(now() - env.createdMs) > START_AGE) return true
                // Kept across restarts, so that a recorded press cannot be played to me again
                val once = Bytes.hex(Crypto.sha256("ptt:$name".toByteArray()))
                if (store.isSeen(once)) return true
                if (store.isBlocked(device) || store.reach(from) != Reach.OPEN || host.inCall() || !host.allowed(from)) return true
                // A new press means the one before it is over, even if its end was lost
                coming.values.filter { it.q.from == from }.forEach(::close)
                if (coming.values.count { it.q.live } >= MAX_COMING) return true
                store.markSeen(once, now() + 5 * Engine.DAY)
                coming[name] = In(PttQueue(id, from), FrameOpener(key), now(), device)
                tick(); playNext(); host.changed()
            }
            "end" -> coming[name]?.let(::close)
        }
        return true
    }

    private fun close(i: In) { i.open = false; i.q.finish() }

    /** Ends presses whose end was lost. */
    private fun tick() {
        if (ticking) return
        ticking = true
        later(500) {
            ticking = false
            for (i in coming.values) if (i.open && (now() - i.last > SILENCE || now() - i.born > VoiceClip.MAX_MS + SILENCE)) close(i)
            if (coming.values.any { it.open }) tick()
        }
    }

    /** Starts the next live voice if nothing else sounds. */
    fun playNext() {
        if (playing != null || holding || host.inCall() || host.soundBusy()) return
        playing = coming.values.firstOrNull()?.q ?: return
        host.play(playing!!)
        host.changed()
    }

    /** The player reached the end, or could not play ([ok] = false). */
    fun played(q: PttQueue, ok: Boolean) {
        val name = name(q.from, q.id)
        if (coming.remove(name) == null) return
        if (playing === q) playing = null
        settle(name, Past(if (ok) q.heardMs else 0, q.gap))
        playNext(); host.changed()
    }

    private fun settle(name: String, p: Past) {
        past[name] = p; while (past.size > 200) past.remove(past.keys.first())
        waiting.remove(name)?.let { (ms, tell) -> tell(judge(p, ms)) }
    }

    /** Stops every live voice: a call began, or the owner muted them. What was cut is left as not heard to the end. */
    fun silence(from: String? = null) {
        val stop = coming.values.filter { from == null || it.q.from == from }
        if (stop.isEmpty()) return
        if (stop.any { it.q === playing }) { host.stopPlaying(); playing = null }
        stop.forEach { i -> val n = name(i.q.from, i.q.id); coming -= n; settle(n, Past(i.q.heardMs, true)) }
        playNext(); host.changed()
    }

    /** A voice message arrived. [tell] is called at once, or after its live part has been played to the end. */
    fun onClip(from: String, id: String, ms: Int, tell: (Heard) -> Unit) {
        val name = name(from, id)
        if (name in coming) waiting[name] = ms to tell else tell(past[name]?.let { judge(it, ms) } ?: Heard.NONE)
    }

    /** Plays a recorded message in its turn, by itself. [tell] says how much of it was really played. */
    fun playClip(from: String, id: String, packets: List<ByteArray>, tell: (Heard) -> Unit) {
        val q = PttQueue("clip:$id", from, false); val name = name(from, q.id)
        if (name in coming) return
        packets.forEachIndexed { i, p -> q.put(i.toLong(), p) }
        coming[name] = In(q, null, now()).also(::close)
        waiting[name] = packets.sumOf(::opusMs) to tell
        playNext()
    }
    private fun judge(p: Past, ms: Int) = when { p.heardMs == 0 -> Heard.NONE; !p.gap && p.heardMs >= ms -> Heard.ALL; else -> Heard.PART }

    val view get() = PttView(out?.who, out?.live == true, (playing ?: coming.values.firstOrNull()?.q)?.takeIf { it.live }?.from)
    /** A live voice is playing or waits its turn. */
    val busy get() = coming.isNotEmpty()

    companion object {
        /** A start that took longer than this is refused, so a recorded one cannot be replayed later. */
        const val START_AGE = 10_000L
        const val SILENCE = 3000L
        val START_AGAIN = listOf(200L, 600L)
        private const val MAX_COMING = 4
        private val ID = Regex("[0-9a-f]{32}")
    }
}
