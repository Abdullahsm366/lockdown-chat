package chat.lockdown.links.glue

import chat.lockdown.core.*
import chat.lockdown.links.*
import kotlin.random.Random

/** Fast links: every [Pipe] gets the same [PeerSession] that Bluetooth uses. */
class FastGlue(
    private val engine: Engine, private val store: Store, private val myCard: () -> Card, private val loop: Loop, private val now: () -> Long,
    private val allowServer: (Card) -> Boolean = { true }, private val changed: () -> Unit = {},
) : PipeHost, Near {
    private class Open(val pipe: Pipe, var session: PeerSession? = null, var card: Card? = null)
    private val open = LinkedHashSet<Open>()

    /** Who is connected right now, and over which technologies. */
    fun peers(): Map<Card, List<String>> = open.filter { it.card != null }.groupBy { it.card!!.id }.values.associate { l -> l.last().card!! to l.map { it.pipe.via }.distinct() }

    /** Ends every link to someone, after the owner blocked them. */
    fun drop(id: String) = open.filter { it.card?.id == id }.forEach { it.pipe.close() }

    // ---- Live sound and files ----

    interface Direct { fun onLive(from: String, data: ByteArray); fun onAsk(from: String, blob: String, at: Long, n: Int); fun onPart(from: String, blob: String, at: Long, bytes: ByteArray); fun onNone(from: String, blob: String, why: Int) }
    var direct: Direct? = null
    /** The link that was heard last, of those that carry sound. */
    private fun best(id: String) = open.filter { it.card?.id == id && it.session?.able == true }.maxByOrNull { it.pipe.heard }
    fun able(): Set<String> = open.filter { it.session?.able == true }.mapNotNull { it.card?.id }.toSet()
    override fun reaches(id: String) = best(id) != null
    override fun heard(id: String) = best(id)?.pipe?.heard ?: 0
    override fun live(to: String, priority: Int, data: ByteArray) = best(to)?.pipe?.live(priority, data) == true
    override fun backlog(id: String) = best(id)?.pipe?.videoBacklog ?: 0
    override fun ask(to: String, blob: String, from: Long, n: Int) = best(to)?.pipe?.file(Pipe.ASK, Bytes.unhex(blob) + Bytes.u64(from) + Bytes.u32(n.toLong())) == true
    override fun part(to: String, blob: String, from: Long, bytes: ByteArray) = best(to)?.pipe?.file(Pipe.PART, Bytes.unhex(blob) + Bytes.u64(from) + bytes) == true
    override fun none(to: String, blob: String, why: Int) = best(to)?.pipe?.file(Pipe.NONE, Bytes.unhex(blob) + why.toByte()) == true

    private fun onFile(o: Open, kind: Byte, b: ByteArray) {
        val who = o.card?.id?.takeIf { o.session?.able == true } ?: return
        if (b.size < 17) return
        val blob = Bytes.hex(b.copyOf(16))
        when (kind) {
            Pipe.ASK -> if (b.size == 28) { val n = Bytes.readU32(b, 24); if (n in 1..NearFiles.ASK) direct?.onAsk(who, blob, Bytes.readU64(b, 16), n.toInt()) else none(who, blob, Near.NOT_HERE) }
            Pipe.PART -> if (b.size > 24) direct?.onPart(who, blob, Bytes.readU64(b, 16), b.copyOfRange(24, b.size))
            Pipe.NONE -> if (b.size == 17) direct?.onNone(who, blob, b[16].toInt())
        }
    }

    override fun opened(pipe: Pipe): PipeEvents {
        val o = Open(pipe)
        open += o
        val s = PeerSession(engine, store, myCard, now, pipe.via,
            { f, done -> pipe.send(f) { ok -> done(ok); if (ok && f[0] == PeerSession.ENV) changed() } },
            { c -> o.card = c; renew(o); changed() }, pipe::close, hosting = !pipe.weCalled, allowServer = allowServer, channel = pipe.channel, fast = pipe.channel != null && pipe.via in IP, onAble = changed)
        o.session = s
        s.start()
        loop.later(30_000) { if (o in open && o.card == null) pipe.close() }
        return object : PipeEvents {
            override fun onFrame(frame: ByteArray) { s.onFrame(frame); if (frame.isNotEmpty() && frame[0] == PeerSession.ENV) changed() }
            private var second = 0L
            private var signals = 0
            override fun onLive(priority: Int, data: ByteArray) {
                if (!s.able) return
                // Opening a signal costs more than sending one
                if (data[0].toInt() == FrameOpener.SIGNAL) { val t = loop.now() / 1000; if (t != second) { second = t; signals = 0 }; if (++signals > MAX_SIGNALS) return }
                o.card?.let { direct?.onLive(it.id, data) }
            }
            override fun onFile(kind: Byte, bytes: ByteArray) = onFile(o, kind, bytes)
            override fun onClosed() { open -= o; s.stop(); changed() }
        }
    }

    private fun renew(o: Open) { loop.later(30 * 60_000L) { if (o in open) { o.session?.renewGrant(); renew(o) } } }

    companion object { private const val MAX_SIGNALS = 10; /** Bluetooth and touching phones are too slow for sound. */ val IP = setOf(Via.LAN, Via.HOTSPOT, Via.WIFI_DIRECT, Via.WIFI_AWARE) }
}

/** Seals fast links with HPKE and X-Wing, a new key for every connection. */
object LinkSeal : Sealing {
    private fun info(hellos: ByteArray) = "LDS1-seal".toByteArray() + hellos
    private fun channel(hellos: ByteArray, key: ByteArray, enc: ByteArray) = Crypto.sha256(info(hellos), key, enc)
    private fun labels(channel: ByteArray) = listOf("caller", "host").map { it.toByteArray() + channel }
    override fun offer(): Sealing.Offer = from(Crypto.randomBytes(32))
    internal fun from(seed: ByteArray) = object : Sealing.Offer {
        override val key = Crypto.boxPublic(seed)
        override fun finish(answer: ByteArray, hellos: ByteArray): Sealing.Secret? { val c = channel(hellos, key, answer); return Crypto.agreeWith(seed, answer, info(hellos), labels(c))?.let { Sealing.Secret(c, it[0], it[1]) } }
    }
    override fun answer(key: ByteArray, hellos: ByteArray): Pair<ByteArray, Sealing.Secret>? = Crypto.agreeTo(key, info(hellos)) { labels(channel(hellos, key, it)) }?.let { (enc, k) -> enc to Sealing.Secret(channel(hellos, key, enc), k[0], k[1]) }
}

/**
 * Slow radios: envelopes go out as they are, to everyone in range. My own messages always go. What I carry for others
 * goes only while the radio has time for it, because one private message can take 15 seconds of air on LoRa.
 */
class SlowGlue(
    private val engine: Engine, private val store: Store, private val myCard: () -> Card, private val radio: PacketRadio, private val loop: Loop,
    /** A card by the first 16 hex digits of its id. */
    private val cardByPrefix: (String) -> Card?,
    /** A faster way to this person is open now. Their messages then get a minute to arrive by it before they take the air. */
    private val reachable: (String) -> Boolean = { false }, private val changed: () -> Unit = {}, private val random: Random = Random.Default,
) : Link {
    override val label = radio.via
    val link: SlowLink = SlowLink(loop, radio, object : SlowHost {
        override fun envelope(bytes: ByteArray, hops: Int) {
            val out = engine.receive(bytes, hops, label, this@SlowGlue)
            val sender = Envelope.parse(bytes)?.senderId ?: return
            if (out == Engine.Outcome.NEW && engine.family.card(sender) == null) askCard(sender)
            changed()
        }
        override fun ack(key: String, sig: ByteArray) { engine.receiveAck(Ack(key, sig.b64()), this@SlowGlue) }
        override fun card(bytes: ByteArray) { Cards.read(bytes)?.let { engine.learnCard(it, nearby = true); changed() } }
        override fun cardFor(idPrefix: ByteArray): ByteArray? {
            val p = Bytes.hex(idPrefix)
            return (if (engine.me.id.startsWith(p)) myCard() else cardByPrefix(p))?.let(Cards::write)
        }
    }, random)

    fun start() { engine.attach(this); engine.live().filter { it.mine }.forEach(::offer) }
    private var closed = false
    private val asking = HashSet<String>()
    /** The question or the answer can be lost, so it is asked again after about 4, 8, 16, 32 and 64 minutes, never at the same moment as the others. */
    private fun askCard(id: String, tries: Int = 0) {
        if (tries == 0 && (asking.size >= 50 || !asking.add(id))) return
        if (closed || tries == 6 || engine.family.card(id) != null) { asking -= id; return }
        link.wantCard(Bytes.unhex(id.take(16)))
        val wait = 4 * 60_000L shl tries
        loop.later(wait + random.nextLong(wait / 2)) { askCard(id, tries + 1) }
    }
    fun stop() { closed = true; engine.detach(this); link.close() }

    override fun offer(c: Carried) {
        if (c.hops <= 0 || c.env.bytes.size > MAX_BYTES || engine.family.tooSlowFor(c.env)) return
        if (c.env.type != Envelope.ROOM && reachable(c.env.recipientId)) loop.later(FASTER_MS) { if (!closed && engine.live().any { it.env.dedupeKey == c.env.dedupeKey }) send(c) } else send(c)
    }

    private fun send(c: Carried) {
        // A receipt for someone I never wrote to waits like the messages of others, or a stranger could fill the radio with them
        val mine = c.mine && (c.env.type != Envelope.RECEIPT || store.wroteTo(c.env.recipientId))
        // An urgent request from someone this phone knows goes with my own. Newcomers cost nothing to invent, so theirs wait like the rest, but longer
        val urgent = c.first && engine.help.first(c.env.dedupeKey)
        val front = mine || urgent && store.isFamiliar(c.env.senderId)
        if (!front && !spare(c.env.bytes.size, if (urgent) 3 * OTHERS_MS else OTHERS_MS)) return
        val placed = link.sendEnvelope(c.env.bytes, c.hops, front) { ok -> if (ok) { engine.handedOver(c.env.dedupeKey, label); changed() } }
        if (!placed && front) loop.later(AGAIN_MS) { if (!closed && engine.live().any { it.env.dedupeKey == c.env.dedupeKey }) send(c) }
    }

    override fun drop(e: Envelope) { link.cancel(e.bytes) }

    private fun spare(bytes: Int, most: Long = OTHERS_MS) = link.queuedMs() + radio.airMs(radio.mtu) * (bytes / radio.mtu + 1) <= most

    override fun offerAck(a: Ack) {
        val (to, from, id) = a.key.split('|')
        engine.live().firstOrNull { it.env.dedupeKey == "$from:$id" && it.env.recipientId == to }?.let { link.cancel(it.env.bytes) }
        val mine = to == engine.me.id && store.wroteTo(from)
        if (mine || spare(145)) a.sig.unb64()?.let { link.sendAck(a.key, it, mine) }
    }

    companion object { const val MAX_BYTES = 4096; const val FASTER_MS = 60_000L; const val OTHERS_MS = 60_000L; const val AGAIN_MS = 5 * 60_000L }
}

/** A card without Base64 and JSON: signing key(32) || encryption key(1216) || time(8) || signature(64) || name. */
object Cards {
    fun write(c: Card): ByteArray? {
        val k = c.signKey.unb64() ?: return null; val b = c.boxKey.unb64() ?: return null; val s = c.sig.unb64() ?: return null
        return if (k.size == 32 && b.size == 1216 && s.size == 64) k + b + Bytes.u64(c.ts) + s + c.name.toByteArray() else null
    }
    fun read(b: ByteArray): Card? = if (b.size !in 1321..1600) null else
        Card(b.copyOf(32).b64(), b.copyOfRange(32, 1248).b64(), String(b, 1320, b.size - 1320), Bytes.readU64(b, 1248), b.copyOfRange(1256, 1320).b64()).takeIf { it.isValid() }
}

/** Everything this phone carries as one file or a series of QR codes, and back. */
class Parcel(private val engine: Engine, private val store: Store, private val myCard: () -> Card) {
    /** [to]: only what this person can use, which makes few QR codes. null: everything. */
    fun pack(to: String? = null): ByteArray {
        val live = engine.live().filter { it.hops > 0 && (to == null || engine.family.person(it.env.recipientId) == to || it.env.type == Envelope.ROOM && it.mine) }
        val cards = (listOf(myCard()) + live.map { it.env.senderId }.distinct().filter { it != engine.me.id }.mapNotNull(engine.family::card)).mapNotNull(Cards::write)
        return Bundle.write(cards.map { Bundle.Item(SlowLink.CARD, it) } +
            live.map { Bundle.Item(SlowLink.ENVELOPE, byteArrayOf(it.hops.toByte()) + it.env.bytes) } +
            (if (to == null) store.acks().takeLast(2000) else emptyList()).mapNotNull { a -> a.sig.unb64()?.let { Bundle.Item(SlowLink.ACK, Bytes.unhex(a.key.replace("|", "")) + it) } })
    }

    /** @return how many messages were new, or -1 for a damaged or foreign file. */
    fun open(b: ByteArray, via: String): Int {
        val items = Bundle.read(b) ?: return -1
        var n = 0
        store.atomically {
            items.filter { it.kind == SlowLink.CARD }.forEach { Cards.read(it.bytes)?.let { c -> engine.learnCard(c, nearby = true) } }
            items.filter { it.kind == SlowLink.ENVELOPE && it.bytes.size > 1 }.forEach {
                if (engine.receive(it.bytes.copyOfRange(1, it.bytes.size), it.bytes[0].toInt().coerceIn(0, Engine.MAX_HOPS), via, null) == Engine.Outcome.NEW) n++
            }
            items.filter { it.kind == SlowLink.ACK && it.bytes.size == 144 }.forEach { i ->
                val h = Bytes.hex(i.bytes.copyOf(80))
                engine.receiveAck(Ack("${h.take(64)}|${h.substring(64, 128)}|${h.drop(128)}", i.bytes.copyOfRange(80, 144).b64()), null)
            }
        }
        return n
    }
}
