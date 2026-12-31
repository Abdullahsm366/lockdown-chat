package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

fun Card.toJson(): JSONObject = JSONObject().put("signKey", signKey).put("boxKey", boxKey).put("name", name).put("ts", ts).put("sig", sig)
fun cardFrom(o: JSONObject): Card? = try {
    Card(o.getString("signKey"), o.getString("boxKey"), o.getString("name"), o.getLong("ts"), o.getString("sig")).takeIf { it.isValid() }
} catch (_: JSONException) { null }

/**
 * Two phones talking over a reliable ordered channel (Bluetooth today, direct Wi-Fi later). See docs/BLE-LINK.md
 *
 * HELLO(1)  32 random bytes
 * AUTH(2)   JSON {card, sig[, server]}, signing "LDC1-peerlink\n" + hex(the other side's random bytes)
 * HAVE(3)   8-byte tags of carried envelopes
 * WANT(4)   8-byte tags requested
 * CARDS(5)  JSON array of cards
 * ENV(6)    hop counter (one byte), then the envelope as is
 * GRANT(7)  JSON {until, sig}: lets the other side collect my mail from the server
 * ACKS(8)   JSON array of {key, sig}: signed proofs of arrival
 * CAN(9)    JSON {live, blob}: this app takes live sound and files on this link. Only on a sealed link over IP
 */
class PeerSession(
    private val engine: Engine, private val store: Store, private val myCard: () -> Card, private val now: () -> Long,
    override val label: String,
    /** Sends a frame and calls done(true) once the transport confirms it arrived. */
    private val send: (ByteArray, done: (Boolean) -> Unit) -> Unit,
    private val onReady: (Card) -> Unit = {}, private val close: () -> Unit = {},
    /** The hosting side shows its card only after the connecting side proved who it is. */
    private val hosting: Boolean = false,
    /** Whether to join this computer's network. My card is not sent before that. */
    private val allowServer: (Card) -> Boolean = { true },
    /** On a sealed link, what both sides sign, so that nobody can stand between them. */
    private val channel: ByteArray? = null,
    /** The link is fast enough for calls and files between two people. */
    private val fast: Boolean = false, private val onAble: () -> Unit = {},
) : Link {
    private val nonce = Crypto.randomBytes(32)
    private val sentCards = HashSet<String>()
    private var budget = 0
    private var windowStart = 0L
    private var newCards = 0
    private var gotHello = false
    private var theirNonce = ByteArray(0)
    var peer: Card? = null; private set
    /** The other side is a home server's computer, not a person. */
    var isServer = false; private set

    /** The other side is a person whose app takes live sound and files on this link. */
    var able = false; private set

    fun start() = send(byteArrayOf(HELLO) + nonce) {}
    fun stop() { engine.detach(this); peer?.let { engine.revoke(it.id) } }

    /** Called every half hour while connected. A grant lasts an hour at most. */
    fun renewGrant() {
        val p = peer ?: return
        val until = now() + GRANT_MS
        send(byteArrayOf(GRANT) + JSONObject().put("until", until).put("sig", engine.me.proxyGrant(p.id, until)).toString().toByteArray()) {}
    }

    fun onFrame(f: ByteArray) {
        if (f.isEmpty()) return
        if (now() - windowStart > 60_000) { windowStart = now(); budget = 0 }
        budget += f.size
        if (budget > BYTES_PER_MINUTE) return fail()
        val p = f.copyOfRange(1, f.size)
        when (f[0]) {
            HELLO -> {
                if (p.size != 32 || gotHello) return fail()
                gotHello = true
                theirNonce = p
                if (!hosting) introduce()
            }
            AUTH -> {
                val card = try {
                    val o = Outside.obj(String(p))
                    isServer = o.optBoolean("server")
                    cardFrom(o.getJSONObject("card"))?.takeIf { Crypto.verify(it.signPub!!, challenge(nonce, channel), o.getString("sig").unb64() ?: ByteArray(0)) }
                } catch (_: JSONException) { null }
                if (peer != null || card == null || card.id == engine.me.id || store.isBlocked(card.id) || store.isBlocked(engine.family.person(card.id)) || (hosting && !gotHello)) return fail()
                if (isServer && !allowServer(card)) return fail()
                if (hosting) introduce()
                peer = card
                // A computer's card is not someone to write to
                if (!isServer) engine.learnCard(card, true)
                sentCards += card.sig
                engine.attach(this)
                renewGrant()
                store.acks().takeLast(200).chunked(50).forEach(::sendAcks)
                onReady(card)
                val have = engine.live(MAX_IDS)
                if (have.isNotEmpty()) send(have.fold(byteArrayOf(HAVE)) { a, c -> a + tag(c.env) }) {}
            }
            HAVE -> if (peer != null) {
                // Tags are requested, not stored; duplicates are dropped on receipt
                val wanted = tags(p).filterNot { store.isSeenTag(it) }
                if (wanted.isNotEmpty()) send(wanted.fold(byteArrayOf(WANT)) { a, t -> a + Bytes.unhex(t) }) {}
            }
            WANT -> if (peer != null) {
                val want = tags(p).toSet()
                engine.live().filter { it.hops > 0 && Bytes.hex(tag(it.env)) in want }.forEach(::offer)
            }
            CARDS -> if (peer != null) try {
                val a = Outside.list(String(p))
                for (i in 0 until minOf(a.length(), 50)) a.optJSONObject(i)?.let(::cardFrom)?.let { if (engine.family.card(it.id) != null || newCards++ < MAX_NEW_CARDS) engine.learnCard(it, true) }
            } catch (_: JSONException) {}
            GRANT -> peer?.let { c -> try {
                val o = Outside.obj(String(p)); val until = o.getLong("until")
                val ok = Crypto.verify(c.signPub!!, "LDC1-proxy\n${engine.me.id}\n$until".toByteArray(), o.getString("sig").unb64() ?: ByteArray(0))
                if (ok && until in now()..now() + 2 * GRANT_MS) engine.grant(Grant(c, until, o.getString("sig")))
            } catch (_: JSONException) {} }
            CAN -> if (fast && peer != null && !isServer) try { Outside.obj(String(p)).let { able = it.optInt("live") == 1 && it.optInt("blob") == 1 }; if (able) onAble() } catch (_: JSONException) {}
            ACKS -> if (peer != null) try {
                val a = Outside.list(String(p))
                for (i in 0 until minOf(a.length(), 50)) a.optJSONObject(i)?.let { engine.receiveAck(Ack(it.getString("key"), it.getString("sig")), this) }
            } catch (_: JSONException) {}
            ENV -> if (peer != null && p.size > 1) engine.receive(p.copyOfRange(1, p.size), (p[0].toInt() and 0xff).coerceAtMost(Engine.MAX_HOPS), label, this)
        }
    }

    private fun introduce() {
        val sig = Crypto.sign(engine.me.signSeed, challenge(theirNonce, channel)).b64()
        sentCards += myCard().sig
        send(byteArrayOf(AUTH) + JSONObject().put("card", myCard().toJson()).put("sig", sig).toString().toByteArray()) {}
        if (fast) send(byteArrayOf(CAN) + """{"live":1,"blob":1}""".toByteArray()) {}
    }

    override fun offer(c: Carried) {
        if (peer == null || c.hops <= 0) return
        val sender = c.env.senderId
        val card = if (sender == engine.me.id) myCard() else engine.family.card(sender)
        // A card is about 2 KB, so each version is sent once per connection
        if (card != null && sentCards.add(card.sig)) {
            card.let { send(byteArrayOf(CARDS) + JSONArray().put(it.toJson()).toString().toByteArray()) {} }
        }
        send(byteArrayOf(ENV, c.hops.toByte()) + c.env.bytes) { ok -> if (ok) engine.handedOver(c.env.dedupeKey, label) }
    }

    override fun offerAck(a: Ack) { if (peer != null) sendAcks(listOf(a)) }
    private fun sendAcks(l: List<Ack>) =
        send(byteArrayOf(ACKS) + JSONArray(l.map { JSONObject().put("key", it.key).put("sig", it.sig) }).toString().toByteArray()) {}

    private fun fail() { stop(); close() }

    companion object {
        const val HELLO: Byte = 1; const val AUTH: Byte = 2; const val HAVE: Byte = 3
        const val WANT: Byte = 4; const val CARDS: Byte = 5; const val ENV: Byte = 6
        const val GRANT: Byte = 7; const val ACKS: Byte = 8; const val CAN: Byte = 9
        const val GRANT_MS = 55 * 60_000L
        /** Unknown people one connection may introduce. */
        const val MAX_NEW_CARDS = 300
        const val MAX_IDS = 1000
        const val BYTES_PER_MINUTE = 8 * 1024 * 1024
        fun challenge(nonce: ByteArray, channel: ByteArray? = null) = (if (channel == null) "LDC1-peerlink\n${Bytes.hex(nonce)}" else "LDS1-sealed\n${Bytes.hex(channel)}\n${Bytes.hex(nonce)}").toByteArray()
        fun tag(e: Envelope) = tagOf(e.dedupeKey)
        fun tagOf(key: String) = Crypto.sha256(key.toByteArray()).copyOf(8)
        private fun tags(p: ByteArray) = (0 until minOf(p.size / 8, MAX_IDS)).map { Bytes.hex(p.copyOfRange(it * 8, it * 8 + 8)) }
    }
}

