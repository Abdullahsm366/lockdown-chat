package chat.lockdown.core

import kotlin.random.Random
import kotlin.test.*

class MemStore : Store {
    val seen = HashMap<String, Long>(); val tags = HashSet<String>(); val cards = HashMap<String, Card>()
    val carry = LinkedHashMap<String, Carried>(); val msgs = LinkedHashMap<String, ChatMessage>(); val blocked = HashSet<String>(); val ackMap = LinkedHashMap<String, Ack>()
    override fun acks() = ackMap.values.toList()
    override fun putAck(a: Ack, untilMs: Long) = ackMap.putIfAbsent(a.key, a) == null
    override fun isSeen(key: String) = key in seen
    override fun isSeenTag(tag: String) = tag in tags
    override fun markSeen(key: String, untilMs: Long) { seen[key] = untilMs; tags += Bytes.hex(PeerSession.tagOf(key)) }
    override fun card(id: String) = cards[id]
    override fun putCard(card: Card) { cards[card.id] = card }
    override fun isBlocked(id: String) = id in blocked
    override fun carried() = carry.values.toList()
    override fun putCarried(c: Carried) { carry[c.env.dedupeKey] = c }
    override fun dropCarried(key: String) { carry -= key }
    override fun addMessage(m: ChatMessage) { msgs[m.key] = m }
    override fun message(key: String) = msgs[key]
    override fun setStatus(key: String, status: Status, via: String) { msgs[key] = msgs[key]!!.copy(status = status, via = via) }
    val owed = ArrayList<Pair<String, String>>()
    override fun owe(senderId: String, envelopeId: String) { owed += senderId to envelopeId }
    override fun takeOwed(senderId: String) = owed.filter { it.first == senderId }.map { it.second }.also { owed.removeAll { it.first == senderId } }
    val media = HashMap<String, ByteArray>()
    override fun putMedia(key: String, data: ByteArray) { media[key] = data }
    override fun <T> atomically(block: () -> T) = block()
    var openTo = OpenTo.EVERYONE; val accepted = HashSet<String>(); val refused = HashSet<String>(); val requests = LinkedHashMap<String, Int>()
    override fun reach(id: String) = when { id in blocked || id in refused -> Reach.SHUT; id in accepted || openTo == OpenTo.EVERYONE -> Reach.OPEN; openTo == OpenTo.ASK -> Reach.ASK; else -> Reach.SHUT }
    override fun isAccepted(id: String) = id in accepted
    override fun accept(id: String) { accepted += id; refused -= id; requests -= id }
    override fun isRefused(id: String) = id in refused
    override fun unaccept(id: String) { accepted -= id }
    val helpMap = LinkedHashMap<String, String>()
    override fun helps() = helpMap.values.map { HelpRequest.from(org.json.JSONObject(it)) }
    override fun putHelp(h: HelpRequest) { helpMap[h.key] = h.toJson().toString() }
    override fun dropHelp(key: String) { helpMap -= key }
    val familiar = HashSet<String>()
    override fun isFamiliar(id: String) = id in familiar
    override fun requests() = requests.entries.mapIndexed { i, (id, b) -> Waiting(id, i.toLong(), msgs.values.count { it.chatId == id }, b.toLong(), id in familiar) }
    override fun dropRequest(id: String) { requests -= id; msgs.values.removeAll { it.chatId == id } }
    override fun release(id: String) { requests -= id }
    override fun ask(id: String, bytes: Int) { requests.merge(id, bytes, Int::plus) }
    val fam = HashMap<String, LinkedHashMap<String, String>>()
    override fun family(kind: String) = fam[kind].orEmpty().toMap()
    override fun putFamily(kind: String, k: String, v: String?) { fam.getOrPut(kind) { LinkedHashMap() }.let { if (v == null) it -= k else it[k] = v } }
    override fun isPersonal(id: String) = id in accepted || id in refused || id in blocked || msgs.values.any { it.chatId == id }
    override fun dropCard(id: String) { cards -= id }
    override fun decisions() = (accepted + refused + blocked).map(::decision)
    override fun decide(d: Decision) { accepted -= d.id; refused -= d.id; blocked -= d.id; if (d.accepted) accepted += d.id; if (d.bar == "blocked") blocked += d.id; if (d.bar == "refused") refused += d.id }
    override fun media(key: String) = media[key]
    val read = HashSet<String>()
    override fun markRead(chat: String) { read += chat }
    override fun history(sinceMs: Long, chat: String?) = msgs.values.filter { it.chatId != ROOM_CHAT && it.timeMs >= sinceMs && if (chat == null) it.chatId !in requests else it.chatId == chat }.sortedBy { it.timeMs }
    override fun dropChat(id: String) { msgs.values.removeAll { it.chatId == id } }
    private fun change(f: (ChatMessage) -> ChatMessage) { val all = msgs.values.map { it.key to f(it) }; msgs.clear(); all.forEach { (k, m) -> msgs[m.key] = m; if (k != m.key) media.remove(k)?.let { media[m.key] = it } } }
    override fun rename(from: String, to: String) = change { if (it.senderId == from) it.copy(key = to + it.key.removePrefix(from), senderId = to) else it }
    override fun joinPeople(from: String, to: String, mine: Boolean) {
        if (mine) dropChat(from) else if (from in blocked) { blocked += to; accepted -= to } else if (from in accepted && to !in blocked) { accepted += to; refused -= to }
        rename(from, to); change { it.copy(chatId = if (it.chatId == from) to else it.chatId, mine = it.mine || mine && it.senderId == to) }
        accepted -= from; refused -= from; blocked -= from; requests -= from; cards -= from
    }
}

/** Simulated phones whose data goes through the real Bluetooth fragmenter. */
class Net(n: Int) {
    var clock = 1_800_000_000_000L
    val queue = ArrayDeque<() -> Unit>()
    inner class Phone(val name: String) {
        val store = MemStore(); val me = Identity.generate(); val card = me.card(name, clock)
        val engine = Engine(me, store, { clock }); val sessions = HashMap<Phone, PeerSession>()
        fun texts(chat: String) = store.msgs.values.filter { it.chatId == chat }.map { it.text }
    }
    val phones = List(n) { Phone("phone $it") }
    fun connect(a: Phone, b: Phone) {
        fun make(x: Phone, y: Phone, hosting: Boolean): PeerSession {
            val r = Reassembler()
            return PeerSession(x.engine, x.store, { x.card }, { clock }, "ble", send = { f, done ->
                queue.addLast {
                    val target = y.sessions[x]
                    if (target != null && x.sessions[y] != null) {
                        Fragmenter.split(f, 182).forEach { c -> r.accept(c)?.let(target::onFrame) }; done(true)
                    } else done(false)
                }
            }, hosting = hosting)
        }
        a.sessions[b] = make(a, b, false); b.sessions[a] = make(b, a, true)
        a.sessions[b]!!.start(); b.sessions[a]!!.start(); run()
    }
    fun cut(a: Phone, b: Phone) { a.sessions.remove(b)?.stop(); b.sessions.remove(a)?.stop(); run() }
    fun run() { var n = 0; while (queue.isNotEmpty()) { queue.removeFirst()(); check(++n < 200_000) { "loop" } } }
}

class MeshTest {
    @Test fun voiceMessagePassesThroughAThirdPhone() = with(Net(3)) {
        val (a, b, c) = phones; connect(a, b); connect(b, c)
        // Meet once so that A knows C's card
        a.store.putCard(c.card); c.store.putCard(a.card)
        val clip = VoiceClip.pack(List(750) { ByteArray(80) { i -> (it + i).toByte() } })
        val m = a.engine.sendVoice(c.me.id, 30_000, clip)!!; run()
        val got = c.store.msgs.values.single()
        assertEquals(30_000, Engine.voiceMs(got.text)); assertContentEquals(clip, c.store.media[got.key]); assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
        assertTrue(b.store.msgs.isEmpty() && b.store.media.isEmpty())
        assertNull(a.engine.sendVoice(c.me.id, 1000, ByteArray(VoiceClip.MAX_BYTES + 1)))
        assertNull(a.engine.sendVoice(c.me.id, 60_000, clip))
    }
    @Test fun wifiIsSharedWithOnePerson() = with(Net(2)) {
        val (a, b) = phones; connect(a, b); val w = WifiShare("House;14", "pa:ss\\w,ord\"1", WifiShare.WPA)
        a.engine.sendWifi(b.me.id, w); run()
        assertEquals(w, WifiShare.fromText(b.texts(a.me.id).single())); assertEquals(w, WifiShare.fromQr(w.toQr()))
        assertNull(a.engine.sendWifi(ROOM_CHAT, w)); assertNull(a.engine.sendWifi(b.me.id, w.copy(pass = "short")))
        val open = WifiShare("Free", "", WifiShare.OPEN); assertEquals("WIFI:T:nopass;S:Free;;", open.toQr()); assertEquals(open, WifiShare.fromQr(open.toQr()))
        assertEquals(WifiShare("Net", "12345678", WifiShare.WPA), WifiShare.fromQr("WIFI:S:Net;T:WPA2;P:12345678;H:false;;")); assertNull(WifiShare.fromQr("http://x")); assertNull(WifiShare.fromQr("WIFI:T:WEP;S:a;P:12345;;"))
        a.engine.sendText(b.me.id, Engine.WIFI + w.toJson()); run(); assertNull(WifiShare.fromText(b.texts(a.me.id).last()))
    }
    @Test fun receiptWaitsForTheSendersCard() = with(Net(2)) {
        val (a, b) = phones; a.store.putCard(b.card)
        val m = a.engine.sendText(b.me.id, "early")!!
        b.engine.receive(a.store.carried().single().env.bytes, 3, "slow", null)
        assertEquals(listOf("early"), b.texts(a.me.id)); assertTrue(b.store.carried().isEmpty())
        b.engine.learnCard(a.card); a.engine.receive(b.store.carried().single().env.bytes, 3, "slow", null)
        assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status); assertTrue(b.store.owed.isEmpty())
    }
    @Test fun typedTextCannotPassForAVoiceMessage() = with(Net(2)) {
        val (a, b) = phones; connect(a, b); a.engine.sendText(b.me.id, Engine.VOICE + "5000"); run()
        assertNull(Engine.voiceMs(b.texts(a.me.id).single()))
    }
    @Test fun directMessageAndReceipt() = with(Net(2)) {
        val (a, b) = phones; connect(a, b)
        val m = a.engine.sendText(b.me.id, "hello")!!; run()
        assertEquals(listOf("hello"), b.texts(a.me.id))
        assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
        assertFalse(m.key in a.store.carry)
    }

    @Test fun chainOfPhonesRelays() = with(Net(5)) {
        phones.zipWithNext().forEach { (x, y) -> connect(x, y) }
        val (a, e) = phones.first() to phones.last()
        a.store.putCard(e.card); e.store.putCard(a.card)
        val m = a.engine.sendText(e.me.id, "through four")!!; run()
        assertEquals(listOf("through four"), e.texts(a.me.id))
        assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
        phones.forEach { p -> assertTrue(p.store.carry.keys.none { it == m.key }, "carrying stops after arrival") }
        phones.drop(1).dropLast(1).forEach { assertTrue(it.store.msgs.isEmpty(), "the middle cannot read") }
    }

    @Test fun carriedAcrossTimeByWalkingPhone() = with(Net(3)) {
        val (a, mule, c) = phones
        a.store.putCard(c.card)
        val m = a.engine.sendText(c.me.id, "later")!!
        connect(a, mule); assertEquals(Status.ON_WAY, a.store.msgs[m.key]!!.status); cut(a, mule)
        clock += 3_600_000
        connect(mule, c); assertEquals(listOf("later"), c.texts(a.me.id)); cut(mule, c)
        connect(a, mule)
        assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
    }

    @Test fun hopLimitStopsFlood() = with(Net(12)) {
        phones.zipWithNext().forEach { (x, y) -> connect(x, y) }
        phones[0].engine.sendText(ROOM_CHAT, "to all"); run()
        assertEquals(listOf("to all"), phones[Engine.MAX_HOPS].texts(ROOM_CHAT))
        assertTrue(phones[Engine.MAX_HOPS + 1].texts(ROOM_CHAT).isEmpty())
    }

    @Test fun roomInDenseMeshArrivesOnceEverywhere() = with(Net(30)) {
        val rnd = Random(7)
        for (i in 1 until 30) { connect(phones[i], phones[rnd.nextInt(i)]); connect(phones[i], phones[(i + 11) % 30].takeIf { it !== phones[i] } ?: phones[0]) }
        phones[3].engine.sendText(ROOM_CHAT, "hi neighbours"); run()
        phones.forEach { assertEquals(listOf("hi neighbours"), it.texts(ROOM_CHAT)) }
        assertEquals("phone 3", phones[29].store.card(phones[3].me.id)?.name)
    }

    @Test fun expiredAndBlockedAreIgnored() = with(Net(3)) {
        val (a, b, c) = phones
        a.engine.sendText(ROOM_CHAT, "old"); clock += 8 * Engine.DAY
        connect(a, b); assertTrue(b.texts(ROOM_CHAT).isEmpty())
        c.store.blocked += a.me.id; b.engine.learnCard(a.card); connect(b, c)
        a.engine.sendText(ROOM_CHAT, "spam"); run()
        assertTrue(c.texts(ROOM_CHAT).isEmpty()); assertEquals(1, b.texts(ROOM_CHAT).size)
    }

    @Test fun forgedReceiptAndReplayedAuthFail() = with(Net(3)) {
        val (a, b, evil) = phones
        a.store.putCard(b.card)
        val m = a.engine.sendText(b.me.id, "secret")!!
        connect(a, evil)
        val forged = Envelope.private(evil.me, a.card, """{"k":"receipt","ids":["${m.key.substringAfter(':')}"]}""".toByteArray(), clock, 1000, Envelope.RECEIPT)
        a.engine.receive(forged.bytes, 7, "x", null)
        assertEquals(Status.ON_WAY, a.store.msgs[m.key]!!.status)
        // evil shows b's card with a signature for another challenge
        var closed = false
        val s = PeerSession(a.engine, a.store, { a.card }, { clock }, "x", { _, _ -> }, close = { closed = true })
        val o = org.json.JSONObject().put("card", b.card.toJson()).put("sig", Crypto.sign(b.me.signSeed, PeerSession.challenge(ByteArray(32))).b64())
        s.onFrame(byteArrayOf(PeerSession.AUTH) + o.toString().toByteArray())
        assertTrue(closed); assertNull(s.peer)
    }

    /** A phone hosting a computer it did not agree to join must not reveal its card. */
    @Test fun computerNeedsConsent() = with(Net(1)) {
        val phone = phones[0]; val pc = Identity.generate()
        fun run(allow: Boolean): Pair<List<ByteArray>, PeerSession> {
            val sent = ArrayList<ByteArray>()
            val s = PeerSession(phone.engine, phone.store, { phone.card }, { clock }, "ble", { f, d -> sent += f; d(true) }, hosting = true, allowServer = { allow })
            s.start(); s.onFrame(byteArrayOf(PeerSession.HELLO) + ByteArray(32))
            val o = org.json.JSONObject().put("card", pc.card("House", 1).toJson()).put("sig", Crypto.sign(pc.signSeed, PeerSession.challenge(sent[0].copyOfRange(1, 33))).b64()).put("server", true)
            assertEquals(1, sent.size)
            s.onFrame(byteArrayOf(PeerSession.AUTH) + o.toString().toByteArray())
            return sent to s
        }
        run(false).let { (sent, s) -> assertEquals(1, sent.size); assertNull(s.peer) }
        run(true).let { (sent, s) -> assertEquals(PeerSession.AUTH, sent[1][0]); assertTrue(s.isServer); assertEquals(pc.id, s.peer?.id) }
        assertNull(phone.store.card(pc.id), "a computer is not a contact")
    }

    @Test fun hostileFramesNeverThrow() = with(Net(2)) {
        val (a, b) = phones; connect(a, b); val rnd = Random(9)
        repeat(3000) { b.sessions[a]!!.onFrame(byteArrayOf((it % 8).toByte()) + rnd.nextBytes(rnd.nextInt(200))) }
    }
}
