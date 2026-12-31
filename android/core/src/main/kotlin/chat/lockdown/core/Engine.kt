package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** State of my message as shown. It only advances on evidence. */
enum class Status { SAVED, ON_WAY, DELIVERED, /** arrived but no key opened it */ UNREADABLE, /** seven days passed without a receipt */ EXPIRED }

/** An envelope kept for relaying: mine until they arrive, and others' that I carry. */
class Carried(val env: Envelope, val hops: Int, val mine: Boolean, val expiresMs: Long, /** An urgent request. It is not dropped to save space. */ val first: Boolean = false)

data class ChatMessage(
    val key: String, val chatId: String, val senderId: String, val mine: Boolean, val text: String,
    val timeMs: Long, val status: Status, val via: String,
)

interface Store : HelpStore {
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
    fun isRefused(id: String): Boolean = false
    /** Takes an acceptance back. The conversation stays. */
    fun unaccept(id: String) {}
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
    // ---- Several devices of one person, see Family ----
    /** What [Family] keeps, by kind and key. */
    fun family(kind: String): Map<String, String> = emptyMap()
    /** @param v null: forget it */
    fun putFamily(kind: String, k: String, v: String?) {}
    /** Is this a person here: accepted, shut out or with a conversation? */
    fun isPersonal(id: String): Boolean = false
    fun dropCard(id: String) {}
    /** Everyone I accepted, refused or blocked. */
    fun decisions(): List<Decision> = emptyList()
    fun decision(id: String): Decision = Decision(id, isAccepted(id), if (isBlocked(id)) "blocked" else if (isRefused(id)) "refused" else "")
    /** Puts what another device of mine decided in place of what was here. */
    fun decide(d: Decision) {}
    fun media(key: String): ByteArray? = null
    fun markRead(chat: String) {}
    /** Private messages from this time on, oldest first. Without [chat], all but those that wait as requests. */
    fun history(sinceMs: Long, chat: String? = null): List<ChatMessage> = emptyList()
    /** @param old it is from before this phone was linked, so it does not count as unread */
    fun addMessage(m: ChatMessage, old: Boolean) = addMessage(m)
    fun dropChat(id: String) {}
    /** What [from] wrote is from [to] now. The conversations stay where they are. */
    fun rename(from: String, to: String) {}
    /** Makes one person of two. @param mine [to] is my own account, so what [from] wrote was mine, and what the two wrote to each other goes. */
    fun joinPeople(from: String, to: String, mine: Boolean) {}
    /** Everything inside is saved together or not at all. */
    fun <T> atomically(block: () -> T): T
}

/** A transport connected now: a server, or a nearby phone over Bluetooth. */
interface Link {
    val label: String
    /** Offer an envelope to the other side. */
    fun offer(c: Carried)
    fun offerAck(a: Ack)
    /** A newer state of the same request replaced it. */
    fun drop(e: Envelope) {}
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
    /** The devices of everyone, and mine. */
    val family = Family(this, me, store, now)
    private fun shut(id: String) = store.isBlocked(id) || family.person(id).let { it != id && store.isBlocked(it) }
    /** Every request for help this phone knows. A request belongs to the device that opened it. */
    val help = HelpBook(me.id, store, { id -> family.person(id).let { if (family.isMine(it) || store.isAccepted(it)) Knows.ACCEPTED else if (store.isFamiliar(it)) Knows.KNOWN else Knows.NEW } }, ::shut, now).also { it.stranger = store::unaccept; it.loosened = ::unprotect }
    /** A request for help came or changed. */
    var onHelp: (HelpRequest, Alarm) -> Unit = { _, _ -> }
    /** Someone offered to help with a request of mine, or withdrew. */
    var onHelper: (HelpRequest, String, Alarm) -> Unit = { _, _, _ -> }
    /** Dates my requests. A phone's own clock counts here even if a server disagrees, see [redate]. */
    var helpNow: () -> Long = now
    /** Does this phone carry other people's messages? Its owner decides. */
    var relay = true
    /** My card while I am in hidden mode: it goes inside what I send, because nobody else tells who I am. */
    var hiddenCard: () -> Card? = { null }
    private fun private(to: Card, plain: JSONObject, type: Int = Envelope.PRIVATE, id: ByteArray = Crypto.randomBytes(16)): Envelope {
        hiddenCard()?.let { plain.put("card", it.toJson()) }
        return Envelope.private(me, to, plain.toString().toByteArray(), now(), TTL, type, id)
    }
    private val links = LinkedHashSet<Link>()
    private val roomRate = HashMap<String, ArrayDeque<Long>>()

    /** Limits what people I never wrote to can leave on this phone without a server, whatever names they invent. */
    private inner class Budget(val most: Double) {
        private var left = most; private var at = now()
        fun has(): Boolean { left = minOf(most, left + (now() - at).coerceAtLeast(0) * most * REFILL_PER_HOUR / 3_600_000); at = now(); return left >= 1 }
        fun take() { left-- }
    }
    private enum class Sort { ROOM, PRIVATE, REQUEST, OFFER }
    private val strangers = Sort.entries.associateWith { Budget(STRANGERS) }
    private val strangerLinks = HashMap<Pair<Link, Boolean>, Budget>()
    /** Refills by the hour, so a flood cannot silence real people for long. The room, private messages, requests for help and offers do not use up each other's share, nor does one phone use it all. */
    private fun allowStranger(sort: Sort, from: Link?): Boolean {
        val all = strangers.getValue(sort)
        val one = from?.takeIf { it in links }?.let { strangerLinks.getOrPut(it to (sort >= Sort.REQUEST)) { Budget(STRANGERS / 2) } }
        if (!all.has() || one?.has() == false) return false
        all.take(); one?.take(); return true
    }

    private val grants = LinkedHashMap<String, Grant>()

    fun grant(g: Grant) { if (!relay) return; grants[g.card.id] = g; links.toList().forEach(Link::grantsChanged) }
    fun revoke(id: String) { if (grants.remove(id) != null) links.toList().forEach(Link::grantsChanged) }
    fun grants(): List<Grant> { grants.values.removeAll { it.untilMs <= now() }; return grants.values.toList().takeLast(8) }

    fun attach(link: Link) { links += link }
    fun detach(link: Link) { links -= link; strangerLinks -= link to true; strangerLinks -= link to false }

    /** I accept this person: I said so, wrote to them or called them. Receipts that waited for this go out now. */
    fun accept(id: String) = accept(id, share = true)
    /** @param share tell my other devices */
    internal fun accept(id: String, share: Boolean) {
        if (id == ROOM_CHAT || store.isBlocked(id) || store.isAccepted(id) && store.reach(id) == Reach.OPEN && !help.isGuest(id)) return
        store.atomically {
            val waited = store.requests().any { it.id == id }
            help.answered(id, store.isAccepted(id)); store.accept(id); payOwedTo(id)
            if (share) family.decided(id)
            if (waited) family.passRequest(id)
        }
    }
    private fun payOwedTo(id: String) = (listOf(id) + family.devicesOf(id)).forEach { d -> family.card(d)?.let(::payOwed) }
    /** The request becomes a conversation because everyone may write to me now. The person is not accepted by that. */
    fun release(id: String) = store.atomically { store.release(id); payOwedTo(id); family.passRequest(id) }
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
    fun sendText(chatId: String, text: String): ChatMessage? = say(chatId, JSONObject().put("k", "text").put("text", text), text)

    /** Tells someone who did not answer that I called. Stored like any message. */
    fun sendMissed(peerId: String, callId: String): ChatMessage? = say(peerId, JSONObject().put("k", "missed").put("call", callId), MISSED)

    /** @param clip see [VoiceClip]. Null if it does not fit or the recipient's card is unknown. @param file the same sound on a server, for further devices */
    fun sendVoice(peerId: String, ms: Int, clip: ByteArray, id: String = Bytes.hex(Crypto.randomBytes(16)), file: Family.Blob? = null): ChatMessage? {
        if (clip.size > VoiceClip.MAX_BYTES || ms !in 1..VoiceClip.MAX_MS + 1000) return null
        val plain = JSONObject().put("k", "voice").put("id", id).put("ms", ms)
        val other = file?.let { JSONObject(plain.toString()).put("blob", it.blob).put("key", it.key).put("size", it.size) }
        return say(peerId, plain.put("data", clip.b64()), VOICE + ms, clip, other)
    }

    /** Only to one person. There is no way to send it to the room, which is not encrypted. */
    fun sendWifi(peerId: String, w: WifiShare): ChatMessage? = if (!w.isValid || peerId == ROOM_CHAT) null else say(peerId, w.toJson().put("k", "wifi"), WIFI + w.toJson())

    /** The file must be on a server already. */
    fun sendFile(chatId: String, n: FileNote): ChatMessage? = say(chatId, n.toJson(), n.toText())

    /** Says something on every device of the recipient, and shows it on mine. @param other the same for further devices */
    private fun say(to: String, plain: JSONObject, text: String, clip: ByteArray? = null, other: JSONObject? = null, id: ByteArray = Crypto.randomBytes(16)): ChatMessage? {
        val chat = family.person(to); val name = Bytes.hex(id); val at = now(); val mine = family.account
        fun message(via: String) = ChatMessage("$mine:$name", chat, mine, true, text, at, Status.SAVED, via)
        if (chat == ROOM_CHAT) return message("").also { launch(listOf(Envelope.room(me, family.mark(plain, ROOM_CHAT).toString().toByteArray(), at, TTL, id)), it) }
        if (family.isMine(chat)) return null
        // Their app would take this phone for a stranger, so my main device writes to them
        if (family.linked && family.theirs(chat) == null) return message(Family.MAIN).also { m ->
            accept(chat)
            store.atomically {
                store.addMessage(m); clip?.let { store.putMedia(m.key, it) }
                family.toMine(listOf(family.account), JSONObject().put("op", "send").put("to", chat).put("m", name).put("ts", at).put("body", plain))
            }
        }
        val main = family.card(chat) ?: return null
        val (devices, n) = family.targets(chat)
        val copies = devices.map { private(it, family.mark(other ?: plain, it.id, n, name)) }
        val all = listOf(private(main, family.mark(plain, chat, n), id = id)) + copies
        return message("").also { m ->
            store.atomically {
                copies.forEach { family.copied(it.idHex, chat, name) }
                clip?.let { store.putMedia(m.key, it) }
                launch(all, m)
                family.tellMine(JSONObject().put("op", "sent").put("to", chat).put("m", name).put("ts", at).put("body", other ?: plain))
            }
        }
    }
    /** A linked device of mine asks for this, because the app of the recipient knows only the main one. */
    internal fun sayFor(to: String, body: JSONObject, m: String) {
        val said = said(body, me.id, true)?.takeIf { it.text != UNSUPPORTED && it.clip == null } ?: return
        say(to, body, said.text, said.sound, id = Bytes.unhex(m))
    }
    internal fun toDevice(to: Card, body: JSONObject) {
        // The largest message fits. Only a damaged one of my own would not
        if (body.toString().toByteArray().size <= Envelope.MAX_PLAIN - 4096) launch(listOf(private(to, JSONObject(body.toString()))), null)
    }

    private fun launch(env: Envelope, m: ChatMessage?) = launch(listOf(env), m)
    private fun launch(envs: List<Envelope>, m: ChatMessage?) {
        // Whoever I write to may answer
        if (m != null) accept(m.chatId)
        val all = envs.map { Carried(it, MAX_HOPS, true, expiry(it)) }
        store.atomically {
            all.forEach { c -> store.markSeen(c.env.dedupeKey, c.expiresMs + SEEN_EXTRA); store.putCarried(c) }
            m?.let(store::addMessage)
        }
        all.forEach { c -> links.toList().forEach { it.offer(c) } }
    }
    /** The message that this envelope of mine carries. */
    private fun messageOf(envKey: String): String = if (!envKey.startsWith(me.id)) envKey else envKey.substringAfter(':').let { "${family.account}:${family.original(it) ?: it}" }

    /** Publishes a request, or its next state. @param heading its kind in the owner's language, for apps that know nothing of requests. Null if it breaks a limit. */
    fun publish(n: Need, heading: String): HelpRequest? {
        val old = help["${me.id}|${n.r}"]
        if (old == null && help.list().count { it.from == me.id && !it.ended } >= HelpBook.EACH || old?.ended == true) return null
        val env = Envelope.room(me, n.body(heading) ?: n.body("") ?: return null, helpNow(), TTL)
        val c = Carried(env, MAX_HOPS, true, maxOf(expiry(env), now() + DAY), true)
        val got = store.atomically {
            store.markSeen(env.dedupeKey, c.expiresMs + SEEN_EXTRA)
            help.take(me.id, n, env.idHex, env.createdMs).also { t ->
                if (t.request == null || !t.current) return@also
                t.replaced?.let(::superseded)
                store.putCarried(c)
                if (t.first) store.addMessage(ChatMessage("${family.account}:${env.idHex}", ROOM_CHAT, family.account, true, HELP + t.request.key, env.createdMs, Status.SAVED, ""))
            }
        }
        if (got.request == null || !got.current) return null
        links.toList().forEach { it.offer(c) }
        return help[got.request.key]
    }
    private fun superseded(key: String) { val c = store.carried(key) ?: return; store.dropCarried(key); links.toList().forEach { it.drop(c.env) } }

    /** The same state again under the time of a server that refused mine. It is for that server alone: its clock may be the wrong one, and everyone else would refuse it. */
    fun redate(key: String, serverMs: Long): Envelope? {
        val e = store.carried(key)?.takeIf { it.mine && it.env.type == Envelope.ROOM && help.ofEnvelope(key) != null }?.env ?: return null
        return Envelope.room(me, e.plaintext(me)!!, serverMs, TTL).also { store.markSeen(it.dedupeKey, now() + TTL * 1000 + SEEN_EXTRA) }
    }

    /** A private offer to the owner of a request. It never shows as received, because no answer is a sign of nothing. */
    fun offerHelp(key: String, o: Offering): Boolean {
        val h = help[key]?.takeIf { !family.isMine(it.from) && !it.ended } ?: return false
        val who = family.person(h.from)
        // Nothing to take back. A second press must not count as a new contact
        if (shut(h.from) || !o.on && h.offered == null) return false
        val env = private(family.card(h.from) ?: return false, family.mark(o.toJson(), h.from, family.theirs(who)?.n ?: 0))
        // First what I offered: it makes this acceptance last only as long as the request
        if (o.on) store.atomically { help.change(key) { it.copy(offered = o) }; accept(who) }
        launch(env, null)
        if (!o.on) help.withdrawn(key)
        return true
    }

    /** The next hop refused it for good, or its time ran out. */
    fun expired(key: String) {
        if (help.ofEnvelope(key) != null) return
        store.dropCarried(key)
        if (family.isCopy(key.substringAfter(':'))) return
        val m = store.message(messageOf(key)) ?: return
        if (m.mine && (m.status == Status.SAVED || m.status == Status.ON_WAY)) store.setStatus(m.key, Status.EXPIRED, m.via)
    }

    enum class Outcome { NEW, DUPLICATE, REJECTED, /** Dated over a day ahead of this phone's clock. */ TOO_EARLY }

    /** Takes envelope bytes from any transport. REJECTED means damaged, expired or refused. */
    fun receive(bytes: ByteArray, hops: Int, via: String, from: Link?): Outcome {
        val env = Envelope.parse(bytes) ?: return Outcome.REJECTED
        if (store.isSeen(env.dedupeKey)) return Outcome.DUPLICATE
        return guarded(env, from) { receive(env, hops, via, from) }
    }
    /**
     * One envelope with content that nobody thought of must not end the app, or come again at every connection. It counts as seen.
     * Faults of the storage are not among these: such a message has to come again.
     */
    private fun guarded(env: Envelope, from: Link?, read: () -> Outcome): Outcome = try { read() } catch (e: Exception) {
        when (e) { is NullPointerException, is org.json.JSONException, is IllegalArgumentException, is IndexOutOfBoundsException, is ClassCastException, is ArithmeticException, is NoSuchElementException, is NegativeArraySizeException -> {}; else -> throw e }
        store.markSeen(env.dedupeKey, minOf(expiry(env), now() + TTL * 1000 + DAY) + SEEN_EXTRA)
        if (env.type != Envelope.ROOM && env.recipient.contentEquals(me.signPub) && from !is ServerClient) receiveAck(Ack.of(me, env), null)
        Outcome.NEW
    }
    private fun receive(env: Envelope, hops: Int, via: String, from: Link?): Outcome {
        val need = if (env.type == Envelope.ROOM) Need.parse(env.plaintext(me)!!) else null
        val expires = minOf(expiry(env), now() + TTL * 1000 + DAY)
        // A call for help is not refused for a date ahead of this clock, which may be the wrong one
        if (need == null && env.createdMs > now() + DAY) return Outcome.TOO_EARLY
        if (expires <= now()) return Outcome.REJECTED
        val forMe = env.type != Envelope.ROOM && env.recipient.contentEquals(me.signPub)
        // An urgent request is the one thing that still counts from a blocked person
        if (!forMe && shut(env.senderId) && need?.kind?.urgent != true) return Outcome.REJECTED
        // The server applies its own limit, and its sync after an absence comes in one burst
        if (env.type == Envelope.ROOM && from !is ServerClient && !allowRoom(if (need != null) "help:${env.senderId}" else env.senderId)) return Outcome.REJECTED

        val content = if (forMe || env.type == Envelope.ROOM) parse(env.plaintext(me)) else null
        val offer = if (forMe && env.type == Envelope.PRIVATE) Offering.from(content) else null
        val known = family.person(env.senderId)
        if ((forMe || env.type == Envelope.ROOM) && from !is ServerClient && !family.isMine(known) && !store.wroteTo(known) && !store.vouched(known) && !allowStranger(if (need != null) Sort.REQUEST else if (env.type == Envelope.ROOM) Sort.ROOM else if (offer != null) Sort.OFFER else Sort.PRIVATE, from)) return Outcome.REJECTED
        take(env, hops, via, from, content, need, offer, expires)
        return Outcome.NEW
    }
    /** A message that waited for the list of its account. */
    internal fun again(env: Envelope) { guarded(env, null) {
        val content = parse(env.plaintext(me))
        take(env, 0, "", null, content, null, if (env.type == Envelope.PRIVATE) Offering.from(content) else null, minOf(expiry(env), now() + TTL * 1000 + DAY))
        Outcome.NEW
    } }

    /** What a message says, as it is kept. @property clip the sound is still on a server */
    internal class Said(val text: String, val sound: ByteArray? = null, val clip: Family.Blob? = null)
    /** @param alone it is for me and not in the room. Null: there is nothing to show */
    internal fun said(o: JSONObject, sender: String, alone: Boolean): Said? {
        when (o.optString("k")) {
            // A typed message must not pass for one of the app's own marks
            "text" -> return o.optString("text").take(MAX_TEXT).trimStart('\u0001').takeIf { it.isNotBlank() }?.let { Said(it) }
            "missed" -> if (alone) return Said(MISSED)
            "voice" -> {
                val text = VOICE + o.optInt("ms").coerceIn(0, VoiceClip.MAX_MS + 1000)
                val sound = o.optString("data").unb64()?.takeIf { it.size <= VoiceClip.MAX_BYTES && VoiceClip.unpack(it) != null }
                if (sound != null) return Said(text, sound)
                if (alone && !o.has("data")) Family.Blob.from(o, sender)?.takeIf { it.size <= VoiceClip.MAX_BYTES }?.let { return Said(text, clip = it) }
            }
            // A password that someone wrote in the public room is not shown
            "wifi" -> { if (!alone) return null; WifiShare.fromJson(o)?.let { return Said(WIFI + it.toJson()) } }
            "file" -> FileNote.received(o, sender, alone)?.let { return Said(it.toText()) }
            "call", "self", "receipt" -> return null
        }
        // A receipt goes out for it, so the recipient must at least see that something came
        return Said(UNSUPPORTED)
    }

    private fun take(env: Envelope, hops: Int, via: String, from: Link?, content: JSONObject?, need: Need?, offer: Offering?, expires: Long) {
        val key = env.dedupeKey; val device = env.senderId
        val forMe = env.type != Envelope.ROOM
        if (forMe && !env.recipient.contentEquals(me.signPub)) return carry(env, hops, from, expires, false)
        /** Nothing of it is shown, and nobody sees a difference. */
        fun done() { store.markSeen(key, expires + SEEN_EXTRA); if (from !is ServerClient) receiveAck(Ack.of(me, env), null) }

        if (forMe && (content?.optString("k") == "self" || family.isMine(device))) {
            if (content?.optString("k") == "self" && env.type == Envelope.PRIVATE) store.atomically { store.markSeen(key, expires + SEEN_EXTRA); family.fromMine(device, content) }
            return done()
        }
        if (forMe && shut(device)) return done()
        val whose = family.whose(device, content)
        if (forMe && (!whose.ok || store.isBlocked(whose.id))) return done()
        if (forMe && whose.wait) { family.hold(env, whose.id); return done() }
        // A room message is shown even if its account cannot be found out
        val who = if (whose.ok && !whose.wait) whose.id else device
        if (env.type == Envelope.ROOM && need == null && who != device && store.isBlocked(who)) return store.markSeen(key, expires + SEEN_EXTRA)
        val shut = env.type == Envelope.ROOM && store.isBlocked(who)
        if (offer != null && !store.isRefused(who)) return takeOffer(env, content!!, who, offer, expires, from)

        val reach = if (!forMe) Reach.OPEN else store.reach(who)
        if (reach == Reach.SHUT || reach == Reach.ASK && env.type == Envelope.PRIVATE && !hasRoom(who, env.bytes.size)) {
            if (reach == Reach.ASK) store.countLost()
            return done()
        }
        val asks = reach == Reach.ASK && env.type == Envelope.PRIVATE
        // Servers do not hand out the card of someone in hidden mode, so it comes inside
        if (forMe) content?.optJSONObject("card")?.let(::cardFrom)?.takeIf { it.id == device }?.let { learnCard(it, nearby = true) }
        if (forMe) family.knownBy(device, content)
        val refs = content?.optJSONObject("as")
        val name = refs?.optString("m").orEmpty().ifEmpty { env.idHex }.takeIf { forMe } ?: env.idHex
        val shownKey = "$who:$name"
        // The sender chooses the name of a message, so it must never replace one that is here, not even from the room
        val again = store.message(shownKey) != null
        val knew = refs?.optLong("to") ?: 0
        var shown: ChatMessage? = null
        var got: HelpBook.Taken? = null
        var silent = false
        store.atomically {
            store.markSeen(key, expires + SEEN_EXTRA)
            val mine = !forMe && family.isMine(who)
            fun show(text: String, status: Status = if (mine) Status.ON_WAY else Status.DELIVERED) =
                ChatMessage(shownKey, if (forMe) who else ROOM_CHAT, who, mine, text, minOf(env.createdMs, now()), status, via).also(store::addMessage)
            if (env.type == Envelope.RECEIPT) { if (content != null) applyReceipt(device, who, content, via) }
            else if (need != null) {
                val t = help.take(device, need, env.idHex, env.createdMs).also { got = it }
                t.replaced?.let(::superseded)
                t.pushed?.let(::unprotect)
                val text = if (t.request == null) content?.optString("text").orEmpty().trimStart('\u0001') else HELP + t.request.key
                // The room has one line for each request. One that found no place in the list is an ordinary message
                if (!again && !shut && text.isNotBlank() && (if (t.request == null) t.full else t.first && !t.request.ended))
                    show(text).let { if (t.request == null) shown = it }
            }
            // It came through another device of mine first
            else if (again) {}
            else if (content == null) { if (forMe) shown = show("", Status.UNREADABLE) }
            else said(content, who, forMe)?.let { said ->
                shown = show(said.text); silent = said.clip != null
                family.keep(shownKey, said)
            }
            if (asks && shown != null) store.ask(who, env.bytes.size)
        }
        shown?.takeIf { !it.mine }?.let { m -> if (asks) onRequest(m) else if (forMe && !silent && voiceMs(m.text) != null) onVoice?.invoke(m, content!!.optString("id")) ?: onMessage(m) else onMessage(m) }
        if (!asks) shown?.takeIf { forMe && it.text == MISSED }?.let { onMissed(it, content!!.optString("call")) }
        if (forMe && content != null) {
            // The sender of a request learns nothing before I accept it
            if (asks) store.owe(device, env.idHex) else if (env.type == Envelope.PRIVATE) {
                acknowledge(env, who, knew)
                shown?.takeIf { it.text != MISSED && it.text != UNSUPPORTED }?.let { family.passOn(it, content, knew) }
            }
        }
        // It reached me outside the server, so tell its carriers it arrived
        if (forMe && content != null && from !is ServerClient) receiveAck(Ack.of(me, env), null)
        got?.takeIf { it.current && it.request != null }?.let { onHelp(it.request!!, if (family.isMine(device)) Alarm.NONE else it.alarm) }
        if (!forMe && got?.current != false) carry(env, hops, from, expires, got?.request?.kept == true)
    }
    /** Passes on what is for others. */
    private fun carry(env: Envelope, hops: Int, from: Link?, expires: Long, first: Boolean) {
        val c = Carried(env, (hops - 1).coerceIn(0, MAX_HOPS), false, expires, first)
        store.atomically { store.markSeen(env.dedupeKey, expires + SEEN_EXTRA); if (relay) store.putCarried(c) }
        if (relay && c.hops > 0) links.toList().filter { it !== from }.forEach { it.offer(c) }
    }

    private fun unprotect(key: String) { store.carried(key)?.let { store.putCarried(Carried(it.env, it.hops, it.mine, it.expiresMs)) } }

    /** An offer never waits among the requests to write to me. Whoever I did not accept gets no receipt, which would tell those I blocked apart. */
    private fun takeOffer(env: Envelope, content: JSONObject, who: String, o: Offering, expires: Long, from: Link?) {
        content.optJSONObject("card")?.let(::cardFrom)?.takeIf { it.id == env.senderId }?.let { learnCard(it, nearby = true) }
        var alarm: Alarm? = null
        store.atomically { store.markSeen(env.dedupeKey, expires + SEEN_EXTRA); alarm = help.offer(who, o) }
        if (store.isAccepted(who)) acknowledge(env, who, content.optJSONObject("as")?.optLong("to") ?: 0)
        if (from !is ServerClient) receiveAck(Ack.of(me, env), null)
        alarm?.let { a -> onHelper(help["${me.id}|${o.r}"]!!, who, a) }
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

    private fun acknowledge(env: Envelope, who: String, knew: Long) {
        val card = family.card(env.senderId) ?: return store.owe(env.senderId, env.idHex)
        receipt(card, listOf(env.idHex), who, knew)
    }

    private fun receipt(card: Card, ids: List<String>, who: String = family.person(card.id), knew: Long = 0) {
        val plain = JSONObject().put("k", "receipt").put("ids", JSONArray(ids))
        launch(private(card, family.markReceipt(plain, who, knew), Envelope.RECEIPT), null)
    }

    private fun applyReceipt(device: String, who: String, content: JSONObject, via: String) {
        val ids = content.optJSONArray("ids") ?: return
        for (i in 0 until minOf(ids.length(), 500)) {
            val env = "${me.id}:${ids.optString(i)}"
            val m = store.message(messageOf(env)) ?: continue
            // A receipt from anyone but the recipient is worthless
            if (!m.mine || m.chatId != who) continue
            // Each device needs its own copy, so only the one that arrived is not carried any more
            if (store.carried(env)?.env?.recipientId.let { it == null || it == device }) store.dropCarried(env)
            if (m.status == Status.DELIVERED) continue
            store.setStatus(m.key, Status.DELIVERED, via)
            family.got(who, m.key.substringAfter(':'))
        }
    }

    /** The next hop really has it: a server sent stored, or a phone confirmed the write. */
    fun handedOver(key: String, via: String) {
        help.ofEnvelope(key)?.takeIf { it.from == me.id && !it.sent }?.let { h -> help.change(h.key) { it.copy(sent = true) }?.let { onHelp(it, Alarm.NONE) } }
        val m = store.message(messageOf(key)) ?: return
        if (m.mine && m.status == Status.SAVED) store.setStatus(m.key, Status.ON_WAY, via)
    }

    /** A server does not take this from me. It goes on by every other way. */
    fun refused(key: String) { help.ofEnvelope(key)?.takeIf { it.from == me.id && !it.refused }?.let { h -> help.change(h.key) { it.copy(refused = true) }?.let { onHelp(it, Alarm.NONE) } } }
    fun reach(key: String, servers: Int) { help.ofEnvelope(key)?.takeIf { it.from == me.id && servers > it.servers }?.let { h -> help.change(h.key) { it.copy(servers = servers) }?.let { onHelp(it, Alarm.NONE) } } }

    fun learnCard(card: Card, nearby: Boolean = false): Boolean {
        if (!card.isValid()) return false
        if (family.isDevice(card.id)) {
            val old = family.card(card.id); family.learnDevice(card)
            if (old == null && store.reach(family.person(card.id)) == Reach.OPEN) store.atomically { payOwed(card) }
            return true
        }
        val old = store.card(card.id)
        val vouched = old != null && store.vouched(card.id)
        if (old == null || card.ts > old.ts) { store.putCard(card); if (nearby && !vouched) store.fromNearby(card.id) }
        else if (!nearby && !vouched) store.putCard(old) // Saved again without the mark of one met nearby
        // On slow links a message can arrive before the card of its sender
        if (old == null && store.reach(card.id) == Reach.OPEN) store.atomically { payOwed(card) }
        return true
    }

    /** Urgent requests that are open come first. The end of one never does, or invented endings would fill the front. */
    fun live(): List<Carried> = store.carried().filter { it.expiresMs > now() }.sortedByDescending { help.first(it.env.dedupeKey) }
    /** At most [max] of them: the urgent ones, then the newest. */
    fun live(max: Int): List<Carried> = live().filter { it.hops > 0 }.partition { help.first(it.env.dedupeKey) }.let { (first, rest) -> first.take(max).let { it + rest.takeLast(max - it.size) } }

    private fun expiry(e: Envelope) = e.createdMs + minOf(e.ttlSeconds, TTL) * 1000

    private fun allowRoom(sender: String): Boolean {
        val q = roomRate.getOrPut(sender) { ArrayDeque() }
        while (q.isNotEmpty() && q.first() < now() - 60_000) q.removeFirst()
        if (q.size >= ROOM_PER_MINUTE) return false
        q.addLast(now())
        if (roomRate.size > 5000) roomRate.entries.removeAll { it.value.isEmpty() || it.value.last() < now() - 60_000 }
        return true
    }

    private fun parse(b: ByteArray?): JSONObject? = try { b?.let { Outside.obj(String(it)) } } catch (_: JSONException) { null }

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
        /** Followed by the key of a [HelpRequest]. */
        const val HELP = "\u0001help:"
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
