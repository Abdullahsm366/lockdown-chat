package chat.lockdown.links.glue

import chat.lockdown.core.*
import chat.lockdown.links.*
import kotlin.random.Random

/** Fast links: every [Pipe] gets the same [PeerSession] that Bluetooth uses. */
class FastGlue(
    private val engine: Engine, private val store: Store, private val myCard: () -> Card, private val loop: Loop, private val now: () -> Long,
    private val allowServer: (Card) -> Boolean = { true }, private val changed: () -> Unit = {},
) : PipeHost {
    private class Open(val pipe: Pipe, var session: PeerSession? = null, var card: Card? = null)
    private val open = LinkedHashSet<Open>()

    /** Who is connected right now, and over which technologies. */
    fun peers(): Map<Card, List<String>> = open.filter { it.card != null }.groupBy { it.card!!.id }.values.associate { l -> l.last().card!! to l.map { it.pipe.via }.distinct() }

    override fun opened(pipe: Pipe): PipeEvents {
        val o = Open(pipe)
        open += o
        val s = PeerSession(engine, store, myCard, now, pipe.via,
            { f, done -> pipe.send(f) { ok -> done(ok); if (ok && f[0] == PeerSession.ENV) changed() } },
            { c -> o.card = c; renew(o); changed() }, pipe::close, hosting = !pipe.weCalled, allowServer = allowServer)
        o.session = s
        s.start()
        loop.later(30_000) { if (o in open && o.card == null) pipe.close() }
        return object : PipeEvents {
            override fun onFrame(frame: ByteArray) { s.onFrame(frame); if (frame.isNotEmpty() && frame[0] == PeerSession.ENV) changed() }
            override fun onClosed() { open -= o; s.stop(); changed() }
        }
    }

    private fun renew(o: Open) { loop.later(30 * 60_000L) { if (o in open) { o.session?.renewGrant(); renew(o) } } }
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
            if (out == Engine.Outcome.NEW && store.card(sender) == null && !store.isBlocked(sender)) askCard(sender)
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
        if (closed || tries == 6 || store.card(id) != null) { asking -= id; return }
        link.wantCard(Bytes.unhex(id.take(16)))
        val wait = 4 * 60_000L shl tries
        loop.later(wait + random.nextLong(wait / 2)) { askCard(id, tries + 1) }
    }
    fun stop() { closed = true; engine.detach(this); link.close() }

    override fun offer(c: Carried) {
        if (c.hops <= 0 || c.env.bytes.size > MAX_BYTES) return
        if (c.env.type != Envelope.ROOM && reachable(c.env.recipientId)) loop.later(FASTER_MS) { if (!closed && engine.live().any { it.env.dedupeKey == c.env.dedupeKey }) send(c) } else send(c)
    }

    private fun send(c: Carried) {
        // A receipt for someone I never wrote to waits like the messages of others, or a stranger could fill the radio with them
        val mine = c.mine && (c.env.type != Envelope.RECEIPT || store.wroteTo(c.env.recipientId))
        if (!mine && !spare(c.env.bytes.size)) return
        val placed = link.sendEnvelope(c.env.bytes, c.hops, mine) { ok -> if (ok) { engine.handedOver(c.env.dedupeKey, label); changed() } }
        if (!placed && mine) loop.later(AGAIN_MS) { if (!closed && engine.live().any { it.env.dedupeKey == c.env.dedupeKey }) send(c) }
    }

    private fun spare(bytes: Int) = link.queuedMs() + radio.airMs(radio.mtu) * (bytes / radio.mtu + 1) <= OTHERS_MS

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
        val live = engine.live().filter { it.hops > 0 && (to == null || it.env.recipientId == to || it.env.type == Envelope.ROOM && it.mine) }
        val cards = (listOf(myCard()) + live.map { it.env.senderId }.distinct().filter { it != engine.me.id }.mapNotNull(store::card)).mapNotNull(Cards::write)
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
