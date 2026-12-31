package chat.lockdown.links

import kotlin.random.Random

/** A shared, lossy, slow medium: every packet may reach nobody, one device or many. */
interface PacketRadio {
    val via: String
    /** Largest packet it carries, in bytes. */
    val mtu: Int
    /** Time on the air of a packet of this size. Paces sending and retries. */
    fun airMs(bytes: Int): Long
    /** `done` when the radio is ready for the next packet. false means that it was not sent. */
    fun send(packet: ByteArray, done: (Boolean) -> Unit)
}

/** What the app does with things that arrive. */
interface SlowHost {
    fun envelope(bytes: ByteArray, hops: Int)
    fun ack(key: String, sig: ByteArray)
    fun card(bytes: ByteArray)
    /** A card in the short binary form, by the first 8 bytes of its key, or null. */
    fun cardFor(idPrefix: ByteArray): ByteArray?
}

/**
 * Carries message envelopes over radios that are too slow for a handshake, such as LoRa, packet radio, sound and SMS.
 * Envelopes are signed and private ones are encrypted, so nothing here has to be trusted.
 *
 * Item:   kind(1) || body
 *   1 envelope: hops(1) || envelope     2 acknowledgement: from 3 x 32/16 bytes and signature     3 card
 * Packet: type(1) || tag(4) || ...      tag = first 4 bytes of SHA-256(item)
 *   0xA1 part:  index(1) || count(1) || bytes
 *   0xA2 need:  count(1) || bit map of the missing parts
 *   0xA3 got:   (nothing)
 *   0xA4 ask:   count(1)                "who has parts of this, and what is missing?"
 *   0xA5 card wanted: here the tag is empty and 8 bytes of the owner's key follow
 *   0xA6 list:  the tag is empty, then up to 40 times tag(4) || count(1) of items this device sent and still holds
 *
 * A device that missed every part does not know that there was anything, so the sender repeats its list, less and less
 * often. Receivers ask only for what they missed. Answers wait a random moment, and are dropped if another device gave them.
 */
class SlowLink(private val loop: Loop, private val radio: PacketRadio, private val host: SlowHost, private val random: Random = Random.Default) {
    private class Out(val item: ByteArray, val tag: String, val parts: List<ByteArray>, val mine: Boolean, val done: ((Boolean) -> Unit)?) {
        var tries = 0
        var got = false
        var told = false
        var until = 0L
        var timer = 0
        val pending = LinkedHashSet<Int>()
        var probe = false
    }
    private class In(val count: Int, val tag: ByteArray) {
        val parts = arrayOfNulls<ByteArray>(count)
        var last = 0L
        var asks = 0
        var timer = 0
    }

    private val out = LinkedHashMap<String, Out>()
    private val incoming = LinkedHashMap<String, In>()
    private val known = LinkedHashMap<String, Long>()
    private val control = ArrayDeque<ByteArray>()
    private val silenced = HashSet<String>()
    private val wantedCards = HashMap<String, Long>()
    private val gaveCards = HashMap<String, Long>()
    private var busy = false
    private var open = true

    var sentPackets = 0; private set
    var heardPackets = 0; private set
    var lastHeard = 0L; private set

    /** How long the parts now waiting will take to send. */
    fun queuedMs() = out.values.sumOf { it.pending.size.toLong() } * radio.airMs(radio.mtu)

    fun close() { open = false; out.values.toList().forEach { tell(it, false) }; out.clear(); incoming.clear(); control.clear() }

    /**
     * done(true) once any device confirms the whole item. What is [mine] goes before everything carried for others.
     * @return false if there is no place for it now, so it has to be offered again.
     */
    fun sendEnvelope(envelope: ByteArray, hops: Int, mine: Boolean = true, done: (Boolean) -> Unit = {}) = offer(byteArrayOf(ENVELOPE, hops.toByte()) + envelope, mine, if (mine) MAX_OUT else MAX_OTHERS, done)

    /** [key] is "to|from|id" as 160 hex digits without separators or with them. */
    fun sendAck(key: String, sig: ByteArray, mine: Boolean = true) {
        val k = key.filter { it.isLetterOrDigit() }
        if (k.length != 160 || sig.size != 64) return
        offer(byteArrayOf(ACK) + ByteArray(80) { k.substring(it * 2, it * 2 + 2).toInt(16).toByte() } + sig, mine, if (mine) MAX_OUT else MAX_OTHERS, null)
    }

    fun wantCard(idPrefix: ByteArray) {
        val k = hex(idPrefix)
        if (!open || idPrefix.size != 8 || (wantedCards[k] ?: 0) > loop.now()) return
        wantedCards[k] = loop.now() + 3 * 60_000
        // Everyone here learned of this sender at the same moment. One question is enough, and two at once destroy each other
        silenced -= "want $k"
        loop.later(random.nextLong(answerWindow() * 2)) {
            if (open && !silenced.remove("want $k")) { control += byteArrayOf(WANT_CARD, 0, 0, 0, 0) + idPrefix; pump() }
        }
    }

    private fun offer(item: ByteArray, mine: Boolean, most: Int, done: ((Boolean) -> Unit)?): Boolean {
        val step = radio.mtu - HEAD
        val count = (item.size + step - 1) / step
        if (!open || count !in 1..MAX_PARTS) { done?.invoke(false); return true }
        val tag = sha256(item).copyOf(4); val k = hex(tag)
        if (k in out) { done?.invoke(false); return true }
        // someone on this radio already sent it here, so everyone in range had the same chance to hear it
        if ((known[k] ?: 0) > loop.now()) { done?.invoke(true); return true }
        if (out.size >= most) (out.values.firstOrNull { it.got && it.pending.isEmpty() && (mine || !it.mine) } ?: if (mine) out.values.firstOrNull { !it.mine } else null)?.let { out.remove(it.tag); tell(it, false) }
        if (out.size >= most) { done?.invoke(false); return false }
        val parts = List(count) { i -> byteArrayOf(PART) + tag + byteArrayOf(i.toByte(), count.toByte()) + item.copyOfRange(i * step, minOf(item.size, (i + 1) * step)) }
        out[k] = Out(item, k, parts, mine, done).apply { pending += parts.indices; until = loop.now() + KEEP_MS }
        pump()
        return true
    }

    // ---- sending, one packet at a time ----

    private fun pump() {
        if (busy || !open) return
        val p = next() ?: return
        busy = true
        radio.send(p) { ok ->
            if (ok) sentPackets++
            // leave gaps, so that others get a turn
            loop.later(if (ok) radio.airMs(8) / 2 + random.nextLong(radio.airMs(8) + 1) else 2000) { busy = false; pump() }
        }
    }

    private fun next(): ByteArray? {
        control.removeFirstOrNull()?.let { return it }
        // my own first, then the shortest: one line of text must not wait behind a long item
        val o = out.values.filter { it.pending.isNotEmpty() || it.probe }.minWithOrNull(compareBy({ !it.mine }, { it.pending.size })) ?: return null
        if (o.probe) { o.probe = false; waitForAnswer(o); return byteArrayOf(ASK) + unhex(o.tag) + byteArrayOf(o.parts.size.toByte()) }
        val i = o.pending.first()
        o.pending -= i
        if (o.pending.isEmpty()) waitForAnswer(o)
        return o.parts[i]
    }

    private fun waitForAnswer(o: Out) {
        val t = ++o.timer
        val base = radio.airMs(radio.mtu) * 2 + answerWindow() * 2 + 2000
        val wait = (base shl o.tries.coerceAtMost(8)).coerceAtMost(30 * 60_000L)
        loop.later(wait + random.nextLong(wait / 4 + 1)) {
            if (!open || o.timer != t || out[o.tag] !== o || o.pending.isNotEmpty()) return@later
            if (o.got) return@later
            if (++o.tries >= MAX_TRIES || loop.now() > o.until) { tell(o, false); out.remove(o.tag) } else { o.probe = true; pump() }
        }
    }

    private var listTimer = 0
    private var listWait = 0L
    /** Restarts the list with a short wait. After that each wait is twice as long. */
    private fun listSoon() { listWait = radio.airMs(radio.mtu) * 4 + 20_000; list() }
    private fun list() {
        val t = ++listTimer
        loop.later(listWait + random.nextLong(listWait / 4 + 1)) {
            if (!open || t != listTimer) return@later
            out.values.removeAll { it.got && it.pending.isEmpty() && it.until < loop.now() }
            val l = out.values.filter { it.got && it.pending.isEmpty() }.takeLast(minOf(40, (radio.mtu - 5) / 5))
            if (l.isEmpty()) { if (out.values.any { it.got }) list(); return@later }
            control += l.fold(byteArrayOf(LIST, 0, 0, 0, 0)) { a, o -> a + unhex(o.tag) + byteArrayOf(o.parts.size.toByte()) }
            pump()
            listWait = (listWait * 2).coerceAtMost(30 * 60_000L)
            list()
        }
    }

    /** The recipient has it, so stop offering it. */
    fun cancel(envelope: ByteArray) { out.values.firstOrNull { it.item[0] == ENVELOPE && it.item.size == envelope.size + 2 && it.item.copyOfRange(2, it.item.size).contentEquals(envelope) }?.let { out.remove(it.tag); tell(it, true) } }

    private fun tell(o: Out, ok: Boolean) { if (!o.told) { o.told = true; o.done?.invoke(ok) } }

    // ---- receiving ----

    fun onPacket(p: ByteArray) {
        if (!open || p.size < 5 || p[0] !in PART..LIST) return
        heardPackets++; lastHeard = loop.now()
        val tag = p.copyOfRange(1, 5); val k = hex(tag)
        when (p[0]) {
            PART -> if (p.size > HEAD) part(k, tag, p[5].toInt() and 0xff, p[6].toInt() and 0xff, p.copyOfRange(HEAD, p.size))
            ASK -> if (p.size == 6) asked(k, tag, p[5].toInt() and 0xff)
            GOT -> { hush("got $k"); out[k]?.let { o -> if (!o.got) { o.got = true; listSoon() }; tell(o, true) } }
            NEED -> if (p.size >= 7) {
                val o = out[k]
                if (o == null) { hush("need $k"); return }
                val count = p[5].toInt() and 0xff
                if (count != o.parts.size || loop.now() > o.until) return
                for (i in 0 until count) if (6 + i / 8 < p.size && (p[6 + i / 8].toInt() shr (i % 8)) and 1 == 1) o.pending += i
                o.tries = 0; o.timer++
                pump()
            }
            LIST -> {
                var fresh = 0
                for (o in 5..p.size - 5 step 5) {
                    val t = p.copyOfRange(o, o + 4); val name = hex(t)
                    if (name !in out && name !in incoming && (known[name] ?: 0) <= loop.now() && ++fresh <= 4) asked(name, t, p[o + 4].toInt() and 0xff)
                }
            }
            WANT_CARD -> if (p.size == 13) {
                val id = p.copyOfRange(5, 13); val name = hex(id)
                hush("want $name")
                if ((gaveCards[name] ?: 0) > loop.now()) return
                val card = host.cardFor(id) ?: return
                gaveCards[name] = loop.now() + 5 * 60_000
                // the owner or anyone who knows the card; whoever is first silences the rest
                loop.later(random.nextLong(answerWindow() * 2)) {
                    val item = byteArrayOf(CARD) + card
                    val sent = out[hex(sha256(item).copyOf(4))]
                    // It was sent before and someone missed it: ask what is missing instead of staying silent
                    if (sent == null) offer(item, false, MAX_OUT - 20, null) else if (open && sent.pending.isEmpty()) { sent.probe = true; pump() }
                }
            }
        }
    }

    private fun part(k: String, tag: ByteArray, index: Int, count: Int, bytes: ByteArray) {
        if (count == 0 || index >= count || k in out) return
        if ((known[k] ?: 0) > loop.now()) { if (index == count - 1) answerGot(k, tag); return }
        val box = incoming.getOrPut(k) {
            if (incoming.size >= MAX_IN) incoming.remove(incoming.minByOrNull { it.value.last }!!.key)
            In(count, tag)
        }
        if (box.count != count) return
        box.parts[index] = bytes; box.last = loop.now()
        if (box.parts.none { it == null }) {
            incoming.remove(k)
            val item = box.parts.fold(ByteArray(0)) { a, b -> a + b!! }
            if (!sha256(item).copyOf(4).contentEquals(tag)) return
            remember(k)
            answerGot(k, tag)
            deliver(item)
        } else {
            // the sender went quiet with parts missing
            val left = count - 1 - index
            nag(k, box, radio.airMs(radio.mtu) * 2 * (left + 1) + answerWindow())
        }
    }

    private fun nag(k: String, box: In, wait: Long) {
        val t = ++box.timer
        loop.later(wait) {
            if (!open || box.timer != t || incoming[k] !== box) return@later
            if (++box.asks > MAX_ASKS) { incoming.remove(k); return@later }
            answerNeed(k, box)
            nag(k, box, (wait * 2).coerceAtMost(10 * 60_000))
        }
    }

    private fun asked(k: String, tag: ByteArray, count: Int) {
        if (count == 0 || k in out) return
        if ((known[k] ?: 0) > loop.now()) return answerGot(k, tag)
        val box = incoming.getOrPut(k) { if (incoming.size >= MAX_IN) return; In(count, tag) }
        if (box.count == count) { box.last = loop.now(); answerNeed(k, box); nag(k, box, radio.airMs(radio.mtu) * 2 * count + answerWindow()) }
    }

    private fun answerNeed(k: String, box: In) = answer("need $k") {
        if (incoming[k] !== box) null else {
            val map = ByteArray((box.count + 7) / 8)
            box.parts.forEachIndexed { i, b -> if (b == null) map[i / 8] = (map[i / 8].toInt() or (1 shl (i % 8))).toByte() }
            byteArrayOf(NEED) + box.tag + byteArrayOf(box.count.toByte()) + map
        }
    }
    private fun answerGot(k: String, tag: ByteArray) = answer("got $k") { byteArrayOf(GOT) + tag }

    private fun answer(name: String, packet: () -> ByteArray?) {
        silenced -= name
        loop.later(random.nextLong(answerWindow())) { if (open && !silenced.remove(name)) packet()?.let { control += it; pump() } }
    }

    private fun answerWindow() = radio.airMs(12) * 4 + 50

    private fun deliver(item: ByteArray) {
        when (item[0]) {
            ENVELOPE -> if (item.size > 2) host.envelope(item.copyOfRange(2, item.size), (item[1].toInt() and 0xff).coerceAtMost(7))
            ACK -> if (item.size == 145) host.ack(listOf(1..32, 33..64, 65..80).joinToString("|") { hex(item.copyOfRange(it.first, it.last + 1)) }, item.copyOfRange(81, 145))
            CARD -> host.card(item.copyOfRange(1, item.size))
        }
    }

    private fun hush(name: String) { if (silenced.size > 1000) silenced.clear(); silenced += name }

    private fun remember(k: String) {
        if (known.size > 5000) known.keys.take(1000).toList().forEach(known::remove)
        known[k] = loop.now() + 24 * 3_600_000L
    }

    private fun unhex(s: String) = ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }

    companion object {
        const val ENVELOPE: Byte = 1; const val ACK: Byte = 2; const val CARD: Byte = 3
        private const val PART = 0xA1.toByte(); private const val NEED = 0xA2.toByte(); private const val GOT = 0xA3.toByte()
        private const val ASK = 0xA4.toByte(); private const val WANT_CARD = 0xA5.toByte(); private const val LIST = 0xA6.toByte()
        private const val HEAD = 7
        private const val MAX_PARTS = 64
        private const val MAX_OUT = 200
        /** The rest is kept for my own messages and for cards. */
        private const val MAX_OTHERS = 140
        private const val MAX_IN = 64
        private const val MAX_TRIES = 8
        private const val MAX_ASKS = 6
        private const val KEEP_MS = 12 * 3_600_000L
    }
}
