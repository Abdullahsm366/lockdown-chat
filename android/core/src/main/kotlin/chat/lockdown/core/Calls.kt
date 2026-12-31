package chat.lockdown.core

import org.json.JSONException
import org.json.JSONObject

class PathLink(val name: String, val ms: Int)

enum class CallPhase { DIALING, RINGING, INCOMING, ACTIVE, ENDED }
enum class CallEnd { /** Another device of the same person took it. */ ELSEWHERE, HUNG_UP, REJECTED, BUSY, NO_ANSWER, OFFLINE, LOST, /** Their app knows only my main device. */ MAIN_ONLY }

/** A call as the screen shows it. */
data class CallView(
    val peerId: String, val outgoing: Boolean, val phase: CallPhase, val video: Boolean,
    val level: Level = Level.CHAT, /** The best level the path allows now. */ val possible: Level = Level.CHAT, val cap: Level = Level.VIDEO,
    val id: String = "", val startedMs: Long = 0, val route: List<PathLink>? = null, val videoKbps: Int = 0, val end: CallEnd? = null,
    /** The device that takes part. [peerId] is the person. */ val device: String = peerId,
)

/**
 * One call at a time, over the neighbourhood servers' live traffic. Knows nothing about microphones
 * or cameras: [Host] feeds it encoded frames and plays what it returns. Call from the engine thread.
 */
class Calls(private val me: Identity, private val store: Store, private val now: () -> Long, private val later: (Long, () -> Unit) -> Unit, private val host: Host, private val family: Family? = null) {
    interface Host {
        /** A card that came with a call from someone in hidden mode. */
        fun learn(card: Card) {}
        /** My own card while I am in hidden mode, see [Engine.hiddenCard]. */
        fun hiddenCard(): Card? = null
        /** @return false when no server is connected. */
        fun live(to: String, priority: Int, data: ByteArray): Boolean
        fun askPath(to: String)
        /** Nothing came from the other phone for a while. Find out if the way to the server is dead, and look for another. */
        fun doubt(to: String) {}
        /** Bytes of video sent and not confirmed yet. */
        fun videoBacklog(): Long
        /** What this phone can do: null if it cannot make calls at all. */
        fun best(): Level?
        fun changed(v: CallView?)
        fun audio(opus: ByteArray, seq: Long)
        fun picture(h264: ByteArray)
        fun wantWholePicture()
        fun finished(v: CallView)
    }

    private inner class Call(val id: String, /** The person. */ val who: String, /** Their devices that were called, or the one that calls. */ val devices: List<Card>, val outgoing: Boolean, val video: Boolean) {
        /** The device that takes part, or the main one until one does. */
        var peer = devices.first()
        val off = HashSet<String>(); val busy = HashSet<String>()
        fun has(id: String) = devices.any { it.id == id }
        val taken get() = !outgoing || phase == CallPhase.ACTIVE
        val myKey = Crypto.randomBytes(32)
        val sealer = FrameSealer(myKey)
        var opener: FrameOpener? = null
        var phase = if (outgoing) CallPhase.DIALING else CallPhase.INCOMING
        val born = now()
        var started = 0L
        var cap = Level.VIDEO
        var both = Level.VOICE
        var theirs = Level.CHAT
        var picker = LevelPicker(Level.VOICE)
        val stats = ArrivalStats()
        val joiner = PictureJoiner(PictureJoiner::hasIdr)
        var lastReportIn = 0L
        var lastReportOut = 0L
        var heard = false
        var pictures = 0L
        var skipping = true
        var kbps = START_KBPS
        var kbpsAt = 0L
        var route: List<PathLink>? = null
        var askedPath = 0L; var gotPath = 0L
        var end: CallEnd? = null
        var ticking = false
        val mine get() = minOf(picker.level, cap, both)
        val level get() = if (phase == CallPhase.ACTIVE) minOf(mine, theirs) else Level.CHAT
        fun view() = CallView(who, outgoing, phase, video, level, minOf(picker.level, both), cap, id, started, route, if (level == Level.VIDEO) kbps else 0, end, peer.id)
    }

    private var call: Call? = null
    /** Finished calls, so a late repeated offer does not ring again. */
    private val done = LinkedHashSet<String>()
    val view get() = call?.view()

    // ---- User ----

    fun dial(peerId: String, video: Boolean) {
        val best = host.best() ?: return
        val who = family?.person(peerId) ?: peerId
        val card = cardOf(who) ?: return
        if (call != null || cannot(who)) return
        val c = Call(Bytes.hex(Crypto.randomBytes(16)), who, listOf(card) + family?.targets(who)?.first.orEmpty(), true, video && best == Level.VIDEO)
        call = c
        if (!c.video) c.cap = Level.VOICE
        offer(c); tick(c); publish()
    }

    private fun cardOf(id: String) = if (family != null) family.card(id) else store.card(id)
    /** The app of this person knows only one device of mine, and would take this phone for a stranger. */
    fun cannot(who: String) = family?.linked == true && family.theirs(who) == null

    fun accept(voiceOnly: Boolean) {
        val c = call?.takeIf { it.phase == CallPhase.INCOMING } ?: return
        if (voiceOnly) c.cap = Level.VOICE
        activate(c)
        signal(c.peer, "accept", c.id, c.myKey, wireBest())
    }

    fun hangUp() {
        val c = call ?: return
        if (c.taken) signal(c.peer, if (c.phase == CallPhase.INCOMING) "reject" else "end", c.id) else all(c, "end")
        finish(c, CallEnd.HUNG_UP)
    }

    /** The user may choose less than what is possible, never more. */
    fun cap(l: Level) { call?.let { it.cap = l; it.skipping = true; report(it); publish() } }

    /** The screen that shows the picture was opened, so ask for one that decodes by itself. */
    fun refreshPicture() { call?.takeIf { it.level == Level.VIDEO }?.let { it.joiner.restart(); report(it) } }

    // ---- From the microphone and camera ----

    fun sendAudio(opus: ByteArray) {
        val c = call?.takeIf { it.level >= Level.VOICE } ?: return
        host.live(c.peer.id, 1, c.sealer.seal(FrameOpener.AUDIO, now() - c.born, opus))
    }

    fun sendPicture(h264: ByteArray, whole: Boolean) {
        val c = call?.takeIf { it.level == Level.VIDEO } ?: return
        // Drop instead of queueing, then resume from a whole picture
        if (host.videoBacklog() > MAX_BACKLOG) { if (!c.skipping) { c.skipping = true; slower(c) }; return }
        if (c.skipping) { if (!whole) { host.wantWholePicture(); return }; c.skipping = false }
        PictureParts.split(c.pictures, h264)?.also { c.pictures++ }?.forEach { host.live(c.peer.id, 2, c.sealer.seal(FrameOpener.VIDEO, now() - c.born, it)) }
    }

    // ---- From the network ----

    fun onLive(from: String, data: ByteArray) {
        if (data.isEmpty()) return
        if (data[0].toInt() == FrameOpener.SIGNAL) return onSignal(from, data.copyOfRange(1, data.size))
        val c = call?.takeIf { it.peer.id == from && it.phase == CallPhase.ACTIVE } ?: return
        val f = c.opener?.open(data) ?: return
        c.heard = true
        c.stats.arrived(f, data.size, now())
        when (f.kind) {
            FrameOpener.AUDIO -> if (c.level >= Level.VOICE) host.audio(f.payload, f.seq)
            FrameOpener.VIDEO -> c.joiner.add(f.payload)?.let { if (c.level == Level.VIDEO) host.picture(it) }
            FrameOpener.REPORT -> try {
                val o = Outside.obj(String(f.payload))
                c.lastReportIn = now()
                val was = c.level
                c.theirs = Level.of(o.getString("level")) ?: Level.CHAT
                if (o.optBoolean("key")) { c.skipping = true; host.wantWholePicture() }
                rate(c, o.optDouble("loss", 0.0), o.optLong("late"))
                if (c.level != was) publish()
            } catch (_: JSONException) {}
        }
    }

    fun onNotOnline(to: String?) {
        val c = call ?: return
        if (!c.outgoing || c.phase != CallPhase.DIALING || to != null && !c.has(to)) return
        if (to == null) c.off += c.devices.map { it.id } else c.off += to
        nobody(c)
    }

    /** Ends a call that no device can take. */
    private fun nobody(c: Call) {
        if (c.devices.any { it.id !in c.off && it.id !in c.busy }) return
        if (c.busy.isNotEmpty()) finish(c, CallEnd.BUSY) else if (c.phase == CallPhase.DIALING) finish(c, CallEnd.OFFLINE)
    }

    fun onPath(to: String, links: List<PathLink>) { call?.takeIf { it.peer.id == to }?.let { it.route = links; it.gotPath = now(); publish() } }

    private fun onSignal(from: String, bytes: ByteArray) {
        val env = Envelope.parse(bytes)?.takeIf { it.type == Envelope.PRIVATE && it.senderId == from } ?: return
        // A stranger's call does not ring and gets no answer. The missed call that follows waits as a request
        if (store.isBlocked(from)) return
        val o = try { Outside.obj(String(env.plaintext(me) ?: return)) } catch (_: JSONException) { return }
        val id = o.optString("call")
        if (o.optString("k") != "call" || !ID.matches(id) || family?.isMine(from) == true) return
        // An offer comes again while a list is on its way
        val whose = family?.whose(from, o)
        if (whose != null && (!whose.ok || whose.wait || family.gone)) return
        val who = whose?.id ?: from
        if (store.reach(who) != Reach.OPEN) return
        family?.knownBy(from, o)
        o.optJSONObject("card")?.let(::cardFrom)?.takeIf { it.id == from }?.let(host::learn)
        // While hidden I look away. The missed call that follows tells me
        if (o.optString("op") == "offer" && host.hiddenCard() != null) return
        val key = o.optString("key").unb64()?.takeIf { it.size == 32 }
        val theirBest = if (o.optString("max") == "video") Level.VIDEO else Level.VOICE
        val c = call
        when (o.optString("op")) {
            "offer" -> {
                val card = cardOf(from) ?: return
                if (key == null || id in done || now() - env.createdMs > OFFER_AGE || env.createdMs > now() + OFFER_AGE) return
                val best = host.best()
                when {
                    best == null -> signal(card, "reject", id)
                    // A repeated offer means our answer was lost
                    c?.id == id -> if (c!!.outgoing || c.peer.id != from) {} else if (c.phase == CallPhase.INCOMING) signal(card, "ringing", id) else if (c.phase == CallPhase.ACTIVE) signal(card, "accept", id, c.myKey, wireBest())
                    // Both dialled each other: the call of the smaller identity stands, and the other side joins it
                    c != null && c.outgoing && c.phase != CallPhase.ACTIVE && c.who == who -> if (who < (family?.account ?: me.id)) {
                        done += c.id; all(c, "taken", from)
                        incoming(id, who, card, key, theirBest); call!!.cap = c.cap
                        activate(call!!); signal(card, "accept", id, call!!.myKey, wireBest())
                    }
                    c != null -> signal(card, "busy", id)
                    else -> { incoming(id, who, card, key, theirBest); signal(card, "ringing", id); tick(call!!); publish() }
                }
            }
            "ringing" -> if (mineTo(c, id, from) && c!!.phase == CallPhase.DIALING) { c.phase = CallPhase.RINGING; publish() }
            "accept" -> if (mineTo(c, id, from) && c!!.phase == CallPhase.ACTIVE) { if (c.peer.id != from) signal(c.devices.first { it.id == from }, "taken", id) } else if (mineTo(c, id, from) && key != null) {
                c!!.peer = c.devices.first { it.id == from }; all(c, "taken", from)
                c.opener = FrameOpener(key); c.both = minOf(host.best() ?: Level.VOICE, theirBest, if (c.video) Level.VIDEO else Level.VOICE); activate(c)
            }
            "reject" -> if (mineTo(c, id, from) && c!!.phase != CallPhase.ACTIVE) { all(c, "taken", from); finish(c, CallEnd.REJECTED) }
            "busy" -> if (mineTo(c, id, from) && c!!.phase != CallPhase.ACTIVE) { c.busy += from; nobody(c) }
            "taken" -> if (c != null && c.id == id && !c.outgoing && c.peer.id == from) finish(c, CallEnd.ELSEWHERE)
            // Only the device that takes part ends a call. One that merely rings says reject
            "end" -> if (c != null && c.id == id && c.peer.id == from && (c.taken || c.devices.size == 1)) finish(c, if (c.phase == CallPhase.INCOMING) CallEnd.NO_ANSWER else CallEnd.HUNG_UP)
        }
    }

    private fun mineTo(c: Call?, id: String, from: String) = c != null && c.outgoing && c.id == id && c.has(from)

    // ---- Inside ----

    private fun incoming(id: String, who: String, card: Card, key: ByteArray, theirBest: Level) {
        call = Call(id, who, listOf(card), false, theirBest == Level.VIDEO && host.best() == Level.VIDEO).also {
            it.opener = FrameOpener(key); it.both = minOf(host.best() ?: Level.VOICE, theirBest)
        }
    }

    private fun wireBest() = if (host.best() == Level.VIDEO) "video" else "voice"

    private fun offer(c: Call) = c.devices.forEach { signal(it, "offer", c.id, c.myKey, if (c.video) "video" else "voice") }
    /** Tells every device that was called, except [but]. */
    private fun all(c: Call, op: String, but: String = "") = c.devices.forEach { if (it.id != but) signal(it, op, c.id) }

    private fun signal(to: Card, op: String, id: String, key: ByteArray? = null, max: String? = null) {
        val o = JSONObject().put("k", "call").put("op", op).put("call", id)
        if (key != null) o.put("key", key.b64())
        if (max != null) o.put("max", max)
        if (op == "offer" || op == "accept") host.hiddenCard()?.let { o.put("card", it.toJson()) }
        val body = family?.let { f -> f.mark(o, to.id, f.theirs(f.person(to.id))?.n ?: 0) } ?: o
        host.live(to.id, 0, byteArrayOf(FrameOpener.SIGNAL.toByte()) + Envelope.private(me, to, body.toString().toByteArray(), now(), 60).bytes)
    }

    private fun activate(c: Call) {
        c.phase = CallPhase.ACTIVE; c.started = now(); c.lastReportIn = now()
        // Start with what was agreed, and let the measurements correct it within seconds
        c.picker = LevelPicker(c.both); c.theirs = c.both
        report(c)
        tick(c)
        publish()
    }

    /** One heartbeat a second for as long as the call lives. */
    private fun tick(c: Call) { if (!c.ticking) { c.ticking = true; again(c) } }
    private fun again(c: Call) { later(1000) { if (call === c) { beat(c); again(c) } } }

    private fun beat(c: Call) {
        val age = now() - c.born
        when (c.phase) {
            CallPhase.DIALING, CallPhase.RINGING -> {
                if (age >= RING_MS) { all(c, "end"); return finish(c, CallEnd.NO_ANSWER) }
                // Every device until one answers, because not all may have heard
                if ((c.phase == CallPhase.DIALING || c.devices.size > 1 && age < 10_000) && age / 1000 % 2 == 0L) offer(c)
            }
            CallPhase.INCOMING -> if (age >= RING_MS + 5000) finish(c, CallEnd.NO_ANSWER)
            CallPhase.ACTIVE -> {
                val silent = now() - c.lastReportIn
                if (silent > LOST_MS) { signal(c.peer, "end", c.id); return finish(c, CallEnd.LOST) }
                if (silent > DOUBT_MS) host.doubt(c.peer.id)
                // Our accept may have been lost
                if (!c.outgoing && !c.heard) signal(c.peer, "accept", c.id, c.myKey, wireBest())
                val r = measured(c)
                // Opening the microphone and speaker takes a while on slow phones, so sound is late at first
                c.picker.update(r.loss, if (now() - c.started < SETTLE_MS) 0 else r.lateMs, silent, now())
                if (c.level != Level.CHAT || now() - c.lastReportOut >= 2000) report(c)
                if (now() - c.askedPath >= 5000) { c.askedPath = now(); host.askPath(c.peer.id) }
                if (c.route != null && now() - c.gotPath > 8000) c.route = null
                publish()
            }
            CallPhase.ENDED -> {}
        }
    }

    private fun measured(c: Call): ArrivalStats.Result {
        val voice = c.level >= Level.VOICE
        val r = c.stats.over(3000, FrameOpener.AUDIO, now())
        // With no audio, two reports in three seconds say little about loss, so look further back
        return if (voice && r.frames > 0) r else c.stats.over(10_000, FrameOpener.REPORT, now())
    }

    private fun report(c: Call) {
        if (c.phase != CallPhase.ACTIVE) return
        val r = measured(c)
        c.lastReportOut = now()
        val o = JSONObject().put("loss", Math.round(r.loss * 1000) / 1000.0).put("late", r.lateMs).put("kbps", r.kbps).put("level", c.mine.wire)
        if (c.level == Level.VIDEO && c.joiner.needKey) o.put("key", true)
        host.live(c.peer.id, 1, c.sealer.seal(FrameOpener.REPORT, now() - c.born, o.toString().toByteArray()))
    }

    /** Lower the picture's rate well before the limits that would turn it off. */
    private fun rate(c: Call, loss: Double, late: Long) {
        if (loss > .02 || late > 120) slower(c)
        else if (now() - c.kbpsAt > 10_000 && c.kbps < RATES.last()) { c.kbps = RATES.first { it > c.kbps }; c.kbpsAt = now() }
    }
    private fun slower(c: Call) {
        if (now() - c.kbpsAt < 2000 || c.kbps == RATES.first()) return
        c.kbps = RATES.last { it < c.kbps }; c.kbpsAt = now(); publish()
    }

    private fun publish() = host.changed(call?.view())

    private fun finish(c: Call, why: CallEnd) {
        if (call !== c) return
        c.end = why
        val last = c.view().copy(phase = CallPhase.ENDED)
        call = null
        done += c.id; while (done.size > 200) done.remove(done.first())
        host.changed(null)
        host.finished(last)
    }

    companion object {
        const val RING_MS = 45_000L
        const val OFFER_AGE = 60_000L
        const val LOST_MS = 60_000L
        const val DOUBT_MS = 2500L
        const val SETTLE_MS = 5000L
        const val MAX_BACKLOG = 32 * 1024L
        val RATES = listOf(150, 300, 600)
        const val START_KBPS = 300
        private val ID = Regex("[0-9a-f]{32}")
    }
}
