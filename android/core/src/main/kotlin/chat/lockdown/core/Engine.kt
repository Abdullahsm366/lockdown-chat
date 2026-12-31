package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** State of my message as shown. It only advances on evidence. */
enum class Status { SAVED, ON_WAY, DELIVERED, /** arrived but no key opened it */ UNREADABLE, /** seven days passed without a receipt */ EXPIRED }

/** An envelope kept for relaying: mine until they arrive, and others' that I carry. */
class Carried(val env: Envelope, val hops: Int, val mine: Boolean, val expiresMs: Long)

data class ChatMessage(
    val key: String, val chatId: String, val senderId: String, val mine: Boolean, val text: String,
    val timeMs: Long, val status: Status, val via: String,
)

interface Store {
    fun isSeen(key: String): Boolean
    /** Short tag of the deduplication key, see PeerSession.tagOf */
    fun isSeenTag(tag: String): Boolean
    fun markSeen(key: String, untilMs: Long)
    fun card(id: String): Card?
    fun putCard(card: Card)
    fun isBlocked(id: String): Boolean
    fun carried(): List<Carried>
    fun carried(key: String): Carried? = carried().firstOrNull { it.env.dedupeKey == key }
    fun putCarried(c: Carried)
    fun dropCarried(key: String)
    fun acks(): List<Ack>
    /** @return false if already known. */
    fun putAck(a: Ack, untilMs: Long): Boolean
    fun addMessage(m: ChatMessage)
    fun message(key: String): ChatMessage?
    fun setStatus(key: String, status: Status, via: String)
    /** The sound of a voice message, kept beside the message. */
    fun putMedia(key: String, data: ByteArray)
    /** A receipt I could not encrypt yet, because the sender's card has not arrived. */
    fun owe(senderId: String, envelopeId: String)
    /** Returns what is owed to this person and forgets it. */
    fun takeOwed(senderId: String): List<String>
    /** This card came from a phone nearby, which can invent people. Keep only so many of them. */
    fun fromNearby(id: String) {}
    /** Did I ever write to this person? */
    fun wroteTo(id: String): Boolean = true
    /** Did this card come from a server or a QR code, not only from a phone nearby? */
    fun vouched(id: String): Boolean = false
    /** What to do with what this person sends me in private. */
    fun reach(id: String): Reach = if (isBlocked(id)) Reach.SHUT else Reach.OPEN
    fun isAccepted(id: String): Boolean = true
    /** Lifts a refusal, and turns this person's request into a conversation. */
    fun accept(id: String) {}
    fun requests(): List<Waiting> = emptyList()
    fun isFamiliar(id: String): Boolean = true
    /** Turns a request into a conversation and leaves the person a stranger. */
    fun release(id: String) {}
    /** Deletes a request without an answer, because newer ones need its place. */
    fun dropRequest(id: String) {}
    /** A message found no place among the requests. */
    fun countLost() {}
    /** What this person sent so far waits as a request. */
    fun ask(id: String, bytes: Int) {}
    /** Everything inside is saved together or not at all. */
    fun <T> atomically(block: () -> T): T
}

/** A transport connected now: a server, or a nearby phone over Bluetooth. */
interface Link {
    val label: String
    /** Offer an envelope to the other side. */
    fun offer(c: Carried)
    fun offerAck(a: Ack)
    /** The mail permissions of phones connected to me have changed. */
    fun grantsChanged() {}
}

/** A nearby phone that let me collect its mail. */
class Grant(val card: Card, val untilMs: Long, val sig: String)

const val ROOM_CHAT = "room"

/** The heart of the app, independent of transports and of Android. Call from one thread. */
class Engine(val me: Identity, private val store: Store, private val now: () -> Long, private val onMessage: (ChatMessage) -> Unit = {}) {
    /** Told of a voice message and the id of its recording instead of [onMessage]. */
    var onVoice: ((ChatMessage, String) -> Unit)? = null
    /** Told of a message that waits as a request, instead of [onMessage]. */
    var onRequest: (ChatMessage) -> Unit = {}
    /** Someone called while I was away. Told besides [onMessage], with the id of the call. */
    var onMissed: (ChatMessage, String) -> Unit = { _, _ -> }
    /** Does this phone carry other people's messages? Its owner decides. */
    var relay = true
    /** My card while I am in hidden mode: it goes inside what I send, because nobody else tells who I am. */
    var hiddenCard: () -> Card? = { null }
    private fun private(to: Card, plain: JSONObject, type: Int = Envelope.PRIVATE): Envelope {
        hiddenCard()?.let { plain.put("card", it.toJson()) }
        return Envelope.private(me, to, plain.toString().toByteArray(), now(), TTL, type)
    }
    private val links = LinkedHashSet<Link>()
    private val roomRate = HashMap<String, ArrayDeque<Long>>()

    /** Limits what people I never wrote to can leave on this phone without a server, whatever names they invent. */
    private inner class Budget(val most: Double) {
        private var left = most; private var at = now()
        fun has(): Boolean { left = minOf(most, left + (now() - at).coerceAtLeast(0) * most * REFILL_PER_HOUR / 3_600_000); at = now(); return left >= 1 }
        fun take() { left-- }
    }
    private val strangerRoom = Budget(STRANGERS); private val strangerPrivate = Budget(STRANGERS)
    private val strangerLinks = HashMap<Link, Budget>()
    /** Refills by the hour, so a flood cannot silence real people for long. The room and private messages do not use up each other's share, nor does one phone use it all. */
    private fun allowStranger(room: Boolean, from: Link?): Boolean {
        val all = if (room) strangerRoom else strangerPrivate
        val one = from?.takeIf { it in links }?.let { strangerLinks.getOrPut(it) { Budget(STRANGERS / 2) } }
        if (!all.has() || one?.has() == false) return false
        all.take(); one?.take(); return true
    }

    private val grants = LinkedHashMap<String, Grant>()

    fun grant(g: Grant) { if (!relay) return; grants[g.card.id] = g; links.toList().forEach(Link::grantsChanged) }
    fun revoke(id: String) { if (grants.remove(id) != null) links.toList().forEach(Link::grantsChanged) }
    fun grants(): List<Grant> { grants.values.removeAll { it.untilMs <= now() }; return grants.values.toList().takeLast(8) }

    fun attach(link: Link) { links += link }
    fun detach(link: Link) { links -= link; strangerLinks -= link }

    /** I accept this person: I said so, wrote to them or called them. Receipts that waited for this go out now. */
    fun accept(id: String) {
        if (id == ROOM_CHAT || store.isBlocked(id) || store.isAccepted(id) && store.reach(id) == Reach.OPEN) return
        store.atomically { store.accept(id); store.card(id)?.let { payOwed(it) } }
    }
    /** The request becomes a conversation because everyone may write to me now. The person is not accepted by that. */
    fun release(id: String) = store.atomically { store.release(id); store.card(id)?.let { payOwed(it) } }
    private fun payOwed(card: Card) = store.takeOwed(card.id).chunked(100).forEach { receipt(card, it) }

    /** Room for one more message that waits? A new person may push out the oldest one that this phone never saw before. */
    private fun hasRoom(id: String, size: Int): Boolean {
        val all = store.requests(); var bytes = all.sumOf { it.bytes } + size
        all.firstOrNull { it.id == id }?.let { return it.messages < Waiting.EACH && bytes <= Waiting.BYTES }
        val unknown = ArrayDeque(all.filter { !it.familiar }.sortedBy { it.sinceMs }); var people = all.size; val familiar = store.isFamiliar(id)
        while (people >= Waiting.PEOPLE || bytes > Waiting.BYTES || !familiar && unknown.size >= Waiting.UNFAMILIAR) {
            val out = unknown.removeFirstOrNull() ?: return false
            store.dropRequest(out.id); people--; bytes -= out.bytes
        }
        return true
    }

    /** @return the saved message, or null if the recipient's card is unknown. */
    fun sendText(chatId: String, text: String): ChatMessage? {
        val plain = JSONObject().put("k", "text").put("text", text)
        val env = if (chatId == ROOM_CHAT) Envelope.room(me, plain.toString().toByteArray(), now(), TTL) else private(store.card(chatId) ?: return null, plain)
        val m = ChatMessage(env.dedupeKey, chatId, me.id, true, text, env.createdMs, Status.SAVED, "")
        launch(env, m)
        return m
    }

    /** Tells someone who did not answer that I called. Stored like any message. */
    fun sendMissed(peerId: String, callId: String): ChatMessage? {
        val plain = JSONObject().put("k", "missed").put("call", callId)
        val env = private(store.card(peerId) ?: return null, plain)
        return ChatMessage(env.dedupeKey, peerId, me.id, true, MISSED, env.createdMs, Status.SAVED, "").also { launch(env, it) }
    }

    /** @param clip see [VoiceClip]. Null if it does not fit or the recipient's card is unknown. */
    fun sendVoice(peerId: String, ms: Int, clip: ByteArray, id: String = Bytes.hex(Crypto.randomBytes(16))): ChatMessage? {
        if (clip.size > VoiceClip.MAX_BYTES || ms !in 1..VoiceClip.MAX_MS + 1000) return null
        val plain = JSONObject().put("k", "voice").put("id", id).put("ms", ms).put("data", clip.b64())
        val env = private(store.card(peerId) ?: return null, plain)
        return ChatMessage(env.dedupeKey, peerId, me.id, true, VOICE + ms, env.createdMs, Status.SAVED, "").also { store.atomically { store.putMedia(it.key, clip); launch(env, it) } }
    }

    /** Only to one person. There is no way to send it to the room, which is not encrypted. */
    fun sendWifi(peerId: String, w: WifiShare): ChatMessage? {
        if (!w.isValid) return null
        val env = private(store.card(peerId) ?: return null, w.toJson().put("k", "wifi"))
        return ChatMessage(env.dedupeKey, peerId, me.id, true, WIFI + w.toJson(), env.createdMs, Status.SAVED, "").also { launch(env, it) }
    }

    /** The file must be on a server already. */
    fun sendFile(chatId: String, n: FileNote): ChatMessage? {
        val env = if (chatId == ROOM_CHAT) Envelope.room(me, n.toJson().toString().toByteArray(), now(), TTL) else private(store.card(chatId) ?: return null, n.toJson())
        return ChatMessage(env.dedupeKey, chatId, me.id, true, n.toText(), env.createdMs, Status.SAVED, "").also { launch(env, it) }
    }

    private fun launch(env: Envelope, m: ChatMessage?) {
        // Whoever I write to may answer
        if (m != null) accept(m.chatId)
        val c = Carried(env, MAX_HOPS, true, expiry(env))
        store.atomically {
            store.markSeen(env.dedupeKey, c.expiresMs + SEEN_EXTRA)
            store.putCarried(c)
            m?.let(store::addMessage)
        }
        links.toList().forEach { it.offer(c) }
    }

    /** The next hop refused it for good, or its time ran out. */
    fun expired(key: String) {
        store.dropCarried(key)
        val m = store.message(key) ?: return
        if (m.mine && (m.status == Status.SAVED || m.status == Status.ON_WAY)) store.setStatus(key, Status.EXPIRED, m.via)
    }

    enum class Outcome { NEW, DUPLICATE, REJECTED, /** Dated over a day ahead of this phone's clock. */ TOO_EARLY }

    /** Takes envelope bytes from any transport. REJECTED means damaged, expired or refused. */
    fun receive(bytes: ByteArray, hops: Int, via: String, from: Link?): Outcome {
        val env = Envelope.parse(bytes) ?: return Outcome.REJECTED
        val key = env.dedupeKey
        if (store.isSeen(key)) return Outcome.DUPLICATE
        val expires = expiry(env)
        if (env.createdMs > now() + DAY) return Outcome.TOO_EARLY
        if (expires <= now()) return Outcome.REJECTED
        val forMe = env.type != Envelope.ROOM && env.recipient.contentEquals(me.signPub)
        // What a blocked person sends me is taken and dropped below, so that nobody sees a difference
        if (!forMe && store.isBlocked(env.senderId)) return Outcome.REJECTED
        // The server applies its own limit, and its sync after an absence comes in one burst
        if (env.type == Envelope.ROOM && from !is ServerClient && !allowRoom(env.senderId)) return Outcome.REJECTED

        if ((forMe || env.type == Envelope.ROOM) && from !is ServerClient && !store.wroteTo(env.senderId) && !store.vouched(env.senderId) && !allowStranger(env.type == Envelope.ROOM, from)) return Outcome.REJECTED
        val reach = if (!forMe) Reach.OPEN else store.reach(env.senderId)
        if (reach == Reach.SHUT || reach == Reach.ASK && env.type == Envelope.PRIVATE && !hasRoom(env.senderId, env.bytes.size)) {
            store.markSeen(key, expires + SEEN_EXTRA)
            if (reach == Reach.ASK) store.countLost()
            if (from !is ServerClient) receiveAck(Ack.of(me, env), null)
            return Outcome.NEW
        }
        val asks = reach == Reach.ASK && env.type == Envelope.PRIVATE
        val content = if (forMe || env.type == Envelope.ROOM) parse(env.plaintext(me)) else null
        // Servers do not hand out the card of someone in hidden mode, so it comes inside
        if (forMe) content?.optJSONObject("card")?.let(::cardFrom)?.takeIf { it.id == env.senderId }?.let { learnCard(it, nearby = true) }
        var shown: ChatMessage? = null
        var carry: Carried? = null
        store.atomically {
            store.markSeen(key, expires + SEEN_EXTRA)
            if (env.type == Envelope.RECEIPT) { if (forMe && content != null) applyReceipt(env, content, via) }
            else if (content == null && forMe) shown = ChatMessage(key, env.senderId, env.senderId, false, "", minOf(env.createdMs, now()), Status.UNREADABLE, via).also(store::addMessage)
            else if (forMe && content?.optString("k") == "missed") {
                shown = ChatMessage(key, env.senderId, env.senderId, false, MISSED, minOf(env.createdMs, now()), Status.DELIVERED, via).also(store::addMessage)
            }
            else if (content?.optString("k") == "text") {
                // A typed message must not pass for one of the app's own marks
                val text = content.optString("text").take(MAX_TEXT).trimStart('\u0001')
                if (text.isNotBlank()) {
                    val chat = if (env.type == Envelope.ROOM) ROOM_CHAT else env.senderId
                    shown = ChatMessage(key, chat, env.senderId, false, text, minOf(env.createdMs, now()), Status.DELIVERED, via).also(store::addMessage)
                }
            }
            else if (content?.optString("k") == "voice" && content.optString("data").unb64()?.takeIf { it.size <= VoiceClip.MAX_BYTES && VoiceClip.unpack(it) != null }?.also { store.putMedia(key, it) } != null) {
                shown = ChatMessage(key, if (env.type == Envelope.ROOM) ROOM_CHAT else env.senderId, env.senderId, false, VOICE + content.optInt("ms").coerceIn(0, VoiceClip.MAX_MS + 1000), minOf(env.createdMs, now()), Status.DELIVERED, via).also(store::addMessage)
            }
            else if (content?.optString("k") == "wifi" && (!forMe || WifiShare.fromJson(content) != null)) {
                // A password that someone wrote in the public room is not shown
                if (forMe) shown = ChatMessage(key, env.senderId, env.senderId, false, WIFI + WifiShare.fromJson(content)!!.toJson(), minOf(env.createdMs, now()), Status.DELIVERED, via).also(store::addMessage)
            }
            else if (content?.optString("k") == "file" && FileNote.fromJson(content) != null) {
                shown = ChatMessage(key, if (env.type == Envelope.ROOM) ROOM_CHAT else env.senderId, env.senderId, false, FileNote.fromJson(content)!!.toText(), minOf(env.createdMs, now()), Status.DELIVERED, via).also(store::addMessage)
            }
            // A receipt goes out for it, so the recipient must at least see that something came
            else if (content != null && content.optString("k") != "call") {
                shown = ChatMessage(key, if (env.type == Envelope.ROOM) ROOM_CHAT else env.senderId, env.senderId, false, UNSUPPORTED, minOf(env.createdMs, now()), Status.DELIVERED, via).also(store::addMessage)
            }
            if (asks && shown != null) store.ask(env.senderId, env.bytes.size)
            if (!forMe && relay) {
                carry = Carried(env, (hops - 1).coerceIn(0, MAX_HOPS), false, expires).also(store::putCarried)
            }
        }
        shown?.let { m -> if (asks) onRequest(m) else if (forMe && Engine.voiceMs(m.text) != null) onVoice?.invoke(m, content!!.optString("id")) ?: onMessage(m) else onMessage(m) }
        if (!asks) shown?.takeIf { forMe && it.text == MISSED }?.let { onMissed(it, content!!.optString("call")) }
        if (forMe && content != null) {
            // The sender of a request learns nothing before I accept it
            if (asks) store.owe(env.senderId, env.idHex) else if (env.type == Envelope.PRIVATE) acknowledge(env)
            // It reached me outside the server, so tell its carriers it arrived
            if (from !is ServerClient) receiveAck(Ack.of(me, env), null)
        }
        carry?.let { c -> if (c.hops > 0) links.toList().filter { it !== from }.forEach { it.offer(c) } }
        return Outcome.NEW
    }

    /** A proof of arrival that stops carrying an envelope. Passes between phones up to the server. */
    fun receiveAck(a: Ack, from: Link?): Boolean {
        if (!a.isValid() || !store.putAck(a, now() + 9 * DAY)) return false
        links.toList().filter { it !== from }.forEach { it.offerAck(a) }
        // It is there, so sending it again is of no use. What I see changes only with the recipient's encrypted receipt, which may wait until I am accepted
        val e = store.carried(a.envelopeKey)?.env
        if (e != null && e.type != Envelope.ROOM && e.recipientId == a.key.substringBefore('|')) store.dropCarried(a.envelopeKey)
        return true
    }

    private fun acknowledge(env: Envelope) {
        val card = store.card(env.senderId) ?: return store.owe(env.senderId, env.idHex)
        receipt(card, listOf(env.idHex))
    }

    private fun receipt(card: Card, ids: List<String>) {
        val plain = JSONObject().put("k", "receipt").put("ids", JSONArray(ids))
        launch(private(card, plain, Envelope.RECEIPT), null)
    }

    private fun applyReceipt(env: Envelope, content: JSONObject, via: String) {
        val ids = content.optJSONArray("ids") ?: return
        for (i in 0 until minOf(ids.length(), 500)) {
            val key = "${me.id}:${ids.optString(i)}"
            val m = store.message(key) ?: continue
            // A receipt from anyone but the recipient is worthless
            if (!m.mine || m.chatId != env.senderId) continue
            store.setStatus(key, Status.DELIVERED, via)
            store.dropCarried(key)
        }
    }

    /** The next hop really has it: a server sent stored, or a phone confirmed the write. */
    fun handedOver(key: String, via: String) {
        val m = store.message(key) ?: return
        if (m.mine && m.status == Status.SAVED) store.setStatus(key, Status.ON_WAY, via)
    }

    fun learnCard(card: Card, nearby: Boolean = false): Boolean {
        if (!card.isValid()) return false
        val old = store.card(card.id)
        val vouched = old != null && store.vouched(card.id)
        if (old == null || card.ts > old.ts) { store.putCard(card); if (nearby && !vouched) store.fromNearby(card.id) }
        else if (!nearby && !vouched) store.putCard(old) // Saved again without the mark of one met nearby
        // On slow links a message can arrive before the card of its sender
        if (old == null && store.reach(card.id) == Reach.OPEN) store.atomically { payOwed(card) }
        return true
    }

    fun live(): List<Carried> = store.carried().filter { it.expiresMs > now() }

    private fun expiry(e: Envelope) = e.createdMs + minOf(e.ttlSeconds, TTL) * 1000

    private fun allowRoom(sender: String): Boolean {
        val q = roomRate.getOrPut(sender) { ArrayDeque() }
        while (q.isNotEmpty() && q.first() < now() - 60_000) q.removeFirst()
        if (q.size >= ROOM_PER_MINUTE) return false
        q.addLast(now())
        if (roomRate.size > 5000) roomRate.entries.removeAll { it.value.isEmpty() || it.value.last() < now() - 60_000 }
        return true
    }

    private fun parse(b: ByteArray?): JSONObject? = try { b?.let { JSONObject(String(it)) } } catch (_: JSONException) { null }

    companion object {
        const val MAX_HOPS = 7
        const val STRANGERS = 1000.0
        const val REFILL_PER_HOUR = .2
        const val DAY = 86_400_000L
        const val TTL = 7 * 86_400L
        const val SEEN_EXTRA = 2 * DAY
        const val MAX_TEXT = 8000
        /** Stands in the text of a missed call. The UI shows its own words for it. */
        const val MISSED = "\u0001missed"
        /** Followed by a [FileNote] as JSON. */
        const val FILE = "\u0001file:"
        /** Followed by a [WifiShare] as JSON. */
        const val WIFI = "\u0001wifi:"
        /** Followed by the length in milliseconds. */
        const val VOICE = "\u0001voice:"
        fun voiceMs(text: String) = if (text.startsWith(VOICE)) text.removePrefix(VOICE).toIntOrNull() else null
        /** A kind of message this version cannot show. */
        const val UNSUPPORTED = "\u0001unsupported"
        /** Above the server's limit (10), because sync after an outage comes in one burst. */
        const val ROOM_PER_MINUTE = 200
    }
}
