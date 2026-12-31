package chat.lockdown.core

import org.json.JSONObject
import kotlin.test.*

/** People with several devices, joined by a wire that brings envelopes to whomever they are for. */
class FamilyTest {
    private var clock = 1_800_000_000_000L
    private val phones = ArrayList<Phone>()
    private val lists = HashMap<String, Pair<DeviceList, List<Card>>>()
    /** Does a server give lists to those who ask? */
    private var answers = true
    private val timers = ArrayList<Pair<Long, () -> Unit>>()

    private inner class Phone(name: String) : Link, Family.Host {
        val store = MemStore().apply { openTo = OpenTo.ASK }; val me = Identity.generate(); var card = me.card(name, clock); var on = true
        val shown = ArrayList<ChatMessage>()
        val engine = Engine(me, store, { clock }) { shown += it }
        val f get() = engine.family
        val wait = ArrayDeque<Carried>()
        var common = Common(name, OpenTo.ASK, false, 0); var erased: Boolean? = null; val added = ArrayList<String>(); val asked = ArrayList<String>()
        override val label = "wire"
        override fun offer(c: Carried) { wait += c }
        override fun offerAck(a: Ack) {}
        override fun card() = card
        override fun later(ms: Long, block: () -> Unit) { timers += clock + ms to block }
        override fun common() = common
        override fun apply(c: Common) { common = c }
        override fun askList(account: String) { asked += account; if (answers) lists[account]?.let { (l, c) -> later(1) { f.learn(l, c) } } }
        override fun putList(list: DeviceList, cards: List<Card>) { lists[list.account] = list to cards; if (answers) phones.filter { it !== this && it.f.account == f.account }.forEach { it.f.learn(list, cards) } }
        override fun added(name: String) { added += name }
        override fun removed(erase: Boolean) { erased = erase }
        override fun joined(name: String) { card = me.card(name, clock); common = common.copy(name = name) }
        init { engine.family.host = this; engine.attach(this); phones += this }
        fun texts(chat: String) = store.msgs.values.filter { it.chatId == chat }.map { it.text }
        fun last() = store.msgs.values.last()
    }
    private fun run() { do { var any = false; for (p in phones) if (p.on) while (p.wait.isNotEmpty()) { any = true; send(p.wait.removeFirst().env) } } while (any) }
    private fun send(e: Envelope) { for (q in phones) if (q.on && q.me.id != e.senderId && (e.type == Envelope.ROOM || q.me.id == e.recipientId)) q.engine.receive(e.bytes, 7, "wire", null) }
    private fun pass(ms: Long) { val end = clock + ms; while (true) { val t = timers.filter { it.first <= end }.minByOrNull { it.first } ?: break; timers -= t; clock = maxOf(clock, t.first); t.second(); run() }; clock = end; run() }
    private fun meet(vararg p: Phone) { for (a in p) for (b in p) if (a !== b) a.engine.learnCard(b.card) }
    private fun friends(a: Phone, b: Phone) { meet(a, b); a.engine.accept(b.f.account); b.engine.accept(a.f.account) }
    private fun link(main: Phone, new: Phone, name: String = "Computer") {
        main.f.call(new.me.id, name)
        main.f.add(DeviceEntry.consent(main.me.id, new.me, clock), new.card)
        new.f.join(main.f.list!!, listOf(main.card) + main.f.rest().filter { it != new.me.id }.mapNotNull(main.f::card), main.f.names())
        run(); clock += 1000
    }

    @Test fun oneDeviceEachSaysNothingOfLists() {
        val a = Phone("A"); val b = Phone("B"); friends(a, b)
        a.engine.sendText(b.me.id, "hi")
        val o = JSONObject(String(a.wait.first().env.plaintext(b.me)!!))
        assertEquals(setOf("k", "text"), o.keySet())
        run(); assertEquals(Status.DELIVERED, a.last().status)
    }

    @Test fun everyDeviceGetsEverythingOnce() {
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); val b2 = Phone("B2"); friends(a, b); link(a, a2); link(b, b2)
        assertTrue(a2.store.isAccepted(b.me.id), "a new device knows whom I accepted")
        val m = a.engine.sendText(b.me.id, "one")!!; run()
        for (p in listOf(b, b2)) { assertEquals(listOf("one"), p.texts(a.me.id)); assertEquals("${a.me.id}:${m.key.substringAfter(':')}", p.last().key); assertFalse(p.last().mine) }
        assertEquals(listOf("one"), a2.texts(b.me.id)); assertTrue(a2.last().mine)
        pass(5000)
        assertEquals(Status.DELIVERED, a.last().status); assertEquals(Status.DELIVERED, a2.last().status)
        // And from a linked device, to and from both
        b2.engine.sendText(a.me.id, "two"); run(); pass(5000)
        for (p in listOf(a, a2)) { assertEquals(listOf("one", "two"), p.texts(b.me.id)); assertEquals(b.me.id, p.last().senderId) }
        assertEquals(listOf("one", "two"), b.texts(a.me.id)); assertTrue(b.last().mine); assertEquals(Status.DELIVERED, b.last().status); assertEquals(Status.DELIVERED, b2.last().status)
        a.engine.sendText(b.me.id, "2b"); run()
        // Now both know the lists, so a message to two devices carries none
        val before = a.wait.size; a.engine.sendText(b.me.id, "three")
        a.wait.drop(before).filter { it.env.recipientId == b2.me.id }.forEach { assertFalse(JSONObject(String(it.env.plaintext(b2.me)!!)).has("devs")) }
        run(); assertEquals(listOf("one", "two", "2b", "three"), b2.texts(a.me.id)); assertEquals(3, b.shown.size, "what I wrote on my other device makes no sound")
    }

    /** Someone whose app knows nothing of lists writes only to the main device. */
    @Test fun oldAppsReachAllMyDevicesThroughTheMainOne() {
        val a = Phone("A"); val a2 = Phone("A2"); val old = Phone("Old"); friends(a, old); link(a, a2)
        val e = Envelope.private(old.me, a.card, """{"k":"text","text":"from an old app"}""".toByteArray(), clock, Engine.TTL)
        a.engine.receive(e.bytes, 7, "wire", null); run()
        assertEquals(listOf("from an old app"), a2.texts(old.me.id)); assertEquals(Family.DEVICE.isEmpty(), a2.last().via == Family.DEVICE)
        // The linked one lets the main one write, because they would take it for a stranger
        val m = a2.engine.sendText(old.me.id, "answer")!!
        assertEquals(Family.MAIN, m.via); assertEquals(old.me.id, m.chatId)
        a2.wait.forEach { assertEquals(a.me.id, it.env.recipientId) }
        run(); assertEquals("answer", old.last().text); assertEquals(a.me.id, old.last().chatId)
        pass(5000)
        assertEquals(Status.DELIVERED, a2.store.msgs[m.key]!!.status); assertEquals(1, a2.texts(old.me.id).count { it == "answer" })
    }

    @Test fun aStolenDeviceCannotSpeakForOthers() {
        val a = Phone("A"); val a2 = Phone("A2"); val a3 = Phone("A3"); val b = Phone("B"); friends(a, b); link(a, a2); link(a, a3)
        val fake = JSONObject().put("k", "self").put("op", "in").put("from", b.me.id).put("m", "0".repeat(32)).put("ts", clock).put("body", JSONObject().put("k", "text").put("text", "false"))
        for (p in listOf(a, a3)) a2.engine.toDevice(a2.f.card(p.me.id)!!, fake)
        a2.engine.toDevice(a2.f.card(a3.me.id)!!, JSONObject().put("k", "self").put("op", "out"))
        // A stranger who says "self"
        val x = Phone("X"); meet(x, a); x.engine.toDevice(a.card, JSONObject().put("k", "self").put("op", "sent").put("to", b.me.id).put("m", "1".repeat(32)).put("ts", clock).put("body", fake.getJSONObject("body")))
        run()
        for (p in listOf(a, a3)) assertTrue(p.texts(b.me.id).isEmpty()); assertNull(a3.erased)
        // A person who claims to be a device of A without being in the list
        x.engine.toDevice(a.card, JSONObject().put("k", "text").put("text", "I am B").put("as", JSONObject().put("acct", b.me.id).put("n", 1)))
        run(); assertTrue(a.texts(b.me.id).isEmpty()); assertEquals(listOf(b.me.id), a.asked)
    }

    /** A list without the card of its sender, and content of the wrong shape, harm nobody. */
    @Test fun oddContentNeverStopsTheApp() {
        val a = Phone("A"); val b = Phone("B"); val b2 = Phone("B2"); friends(a, b); link(b, b2)
        val devs = b.f.list!!.toJson(); val on = JSONObject().put("acct", b.me.id).put("n", b.f.list!!.n).put("m", "5".repeat(32))
        val body = JSONObject().put("k", "text").put("text", "no card").put("devs", devs).put("as", on)
        a.engine.receive(Envelope.room(b2.me, body.toString().toByteArray(), clock, Engine.TTL).bytes, 7, "wire", null)
        a.engine.receive(Envelope.private(b2.me, a.card, body.toString().toByteArray(), clock, Engine.TTL).bytes, 7, "wire", null)
        assertEquals(listOf("no card"), a.texts(ROOM_CHAT)); assertEquals(listOf(b2.me.id), a.f.devicesOf(b.me.id))
        val wrong = listOf(JSONObject.NULL, 5, "x", true, JSONObject(), org.json.JSONArray(), JSONObject().put("list", 1).put("id", JSONObject()))
        for (k in listOf("card", "devs", "as", "to", "body", "text", "m", "op", "names", "blob", "key", "ms", "size", "ts")) for (v in wrong) for (kind in listOf("text", "voice", "file", "self", "receipt", "wifi", "call")) {
            val o = JSONObject(body.toString()).put("k", kind).put(k, v).toString().toByteArray()
            for (e in listOf(Envelope.private(b2.me, a.card, o, clock, Engine.TTL), Envelope.room(b.me, o, clock, Engine.TTL))) { a.engine.receive(e.bytes, 7, "wire", null); assertTrue(a.store.isSeen(e.dedupeKey) || e.type == Envelope.ROOM) }
        }
    }

    /** The sender names a message, and must not replace one with it that is here already. */
    @Test fun aNameTakenStaysWithItsMessage() {
        val a = Phone("A"); val b = Phone("B"); friends(a, b)
        // An envelope has its own number, so the second one is no duplicate of the first
        val name = "5".repeat(32); val o = JSONObject().put("k", "text").put("text", "private").put("as", JSONObject().put("acct", b.me.id).put("n", 0).put("m", name))
        a.engine.receive(Envelope.private(b.me, a.card, o.toString().toByteArray(), clock, Engine.TTL).bytes, 7, "wire", null); assertEquals("${b.me.id}:$name", a.last().key)
        a.engine.receive(Envelope.room(b.me, """{"k":"text","text":"over it"}""".toByteArray(), clock, Engine.TTL, Bytes.unhex(name)).bytes, 7, "wire", null)
        assertEquals(listOf("private"), a.texts(b.me.id)); assertEquals(emptyList(), a.texts(ROOM_CHAT))
    }

    /** A list that a server gives after a recovery is known there, so nothing warns that it is not. */
    @Test fun aRecoveredAccountFindsItsListAgain() {
        val a = Phone("A"); val a2 = Phone("A2"); link(a, a2); val back = Engine(a.me, MemStore(), { clock }).family; back.recovered = true
        back.unknown(); assertNull(back.list, "no list before a server was asked")
        assertTrue(back.learn(a.f.list!!, listOf(a2.card))); clock += 60_000
        assertEquals(listOf(a2.me.id), back.rest()); assertFalse(back.untold); assertFalse(back.linked)
    }

    @Test fun aRemovedDeviceHearsNoMore() {
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); friends(a, b); link(a, a2)
        a.engine.sendText(b.me.id, "x"); run()
        a.f.remove(a2.me.id); run(); assertEquals(true, a2.erased)
        a.engine.sendText(b.me.id, "news"); run()
        b.engine.sendText(a.me.id, "secret"); assertTrue(b.wait.none { it.env.recipientId == a2.me.id }); run()
        assertFalse(a2.texts(b.me.id).contains("secret"))
        // What it still says is refused: the list no longer names it
        a2.engine.toDevice(b.card, JSONObject().put("k", "text").put("text", "me again").put("as", JSONObject().put("acct", a.me.id).put("n", 2)))
        a2.engine.toDevice(a.card, JSONObject().put("k", "self").put("op", "read").put("to", b.me.id)); a.store.read.clear(); run()
        assertFalse(b.texts(a.me.id).contains("me again")); assertTrue(a.store.read.isEmpty()); assertTrue(b.texts(a2.me.id).isEmpty())
    }

    @Test fun decisionsAndNamesAreShared() {
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); link(a, a2); meet(a, b); meet(b, a)
        b.engine.accept(a.me.id); b.engine.sendText(a.me.id, "may I?"); run()
        assertTrue(a2.texts(b.me.id).isEmpty(), "a request waits on the main device")
        a.engine.accept(b.me.id); run()
        assertTrue(a2.store.isAccepted(b.me.id)); assertEquals(listOf("may I?"), a2.texts(b.me.id)); assertEquals(Status.DELIVERED, b.last().status)
        clock += 1000; a2.store.blocked += b.me.id; a2.f.decided(b.me.id); run(); assertTrue(a.store.isBlocked(b.me.id))
        // An older word does not undo it, also if it claims to come from far ahead
        a.f.fromMine(a2.me.id, JSONObject("""{"op":"people","list":[{"id":"${b.me.id}","ok":true,"ts":5}]}""")); assertTrue(a.store.isBlocked(b.me.id))
        a.common = Common("New name", OpenTo.EVERYONE, false, clock); a.f.shareCommon(); run()
        assertEquals("New name", a2.common.name); assertEquals(OpenTo.EVERYONE, a2.common.openTo)
        a.common = a.common.copy(hidden = true, at = clock + 5); a.f.shareCommon(); run(); assertTrue(a2.common.hidden)
        a.common = a.common.copy(hidden = false, at = clock + 9); a.f.shareCommon(); run(); assertTrue(a2.common.hidden, "only a press on the phone itself ends it")
        a.f.read(b.me.id); run(); assertTrue(b.me.id in a2.store.read)
    }

    @Test fun aMessageAheadOfItsListWaits() {
        answers = false
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); friends(a, b); link(a, a2)
        a2.engine.toDevice(b.card, JSONObject().put("k", "text").put("text", "early").put("as", JSONObject().put("acct", a.me.id).put("n", 1).put("m", "a".repeat(32)))); run()
        assertTrue(b.store.msgs.isEmpty()); assertEquals(listOf(a.me.id), b.asked)
        assertTrue(b.f.learn(a.f.list!!, listOf(a.card, a2.card))); assertEquals(listOf("early"), b.texts(a.me.id))
        // At most twenty wait from one sender
        val x = Phone("X"); repeat(25) { x.engine.toDevice(b.card, JSONObject().put("k", "text").put("text", "$it").put("as", JSONObject().put("acct", x.me.id.reversed()).put("n", 1))) }; run()
        assertEquals(20, b.store.fam["held"]!!.size); pass(8 * Engine.DAY); b.f.sweep(); assertTrue(b.store.fam["held"]!!.isEmpty())
    }

    @Test fun missedMessagesComeOnRequest() {
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); friends(a, b); a.engine.sendText(b.me.id, "before"); run(); clock += 1000; link(a, a2)
        a2.on = false; b.engine.sendText(a.me.id, "while away"); run(); clock += 5; a.engine.sendText(b.me.id, "mine"); run(); a2.wait.clear(); a2.on = true
        assertTrue(a2.store.msgs.isEmpty())
        a2.f.missed(0); run(); assertEquals(listOf("while away", "mine"), a2.texts(b.me.id), "nothing from before it was linked")
        // Old messages only by the file that the main device gives
        val parts = a.f.history(0, 200); assertTrue(parts.size > 1)
        assertTrue(a.f.mayGiveHistory(a2.me.id)); val key = Crypto.randomBytes(32).b64()
        a.f.giveHistory(a2.me.id, "c".repeat(32), key, 10); run()
        parts.forEach { a2.f.takeHistory(a2.f.histories().first(), it); a.f.giveHistory(a2.me.id, "c".repeat(32), key, 10); run() }
        assertEquals(3, a2.texts(b.me.id).size); assertTrue("before" in a2.texts(b.me.id))
        pass(8 * Engine.DAY); assertFalse(a.f.mayGiveHistory(a2.me.id))
    }

    @Test fun voiceComesWholeOrFromAServer() {
        val a = Phone("A"); val b = Phone("B"); val b2 = Phone("B2"); friends(a, b); link(b, b2); b.engine.sendText(a.me.id, "list"); a.engine.sendText(b.me.id, "asks"); run(); pass(10)
        val clip = VoiceClip.pack(listOf(ByteArray(30) { 7 })); a.engine.sendVoice(b.me.id, 900, clip); run()
        for (p in listOf(b, b2)) assertContentEquals(clip, p.store.media[p.last().key])
        val blob = Family.Blob("d".repeat(32), Crypto.randomBytes(32).b64(), clip.size.toLong(), "")
        a.engine.sendVoice(b.me.id, 900, clip, file = blob); run()
        assertContentEquals(clip, b.store.media[b.last().key]); val k = b2.last().key
        assertNull(b2.store.media[k]); assertEquals(setOf(k), b2.f.clips().keys); assertEquals(900, Engine.voiceMs(b2.last().text))
        b2.f.clip(k, clip); assertContentEquals(clip, b2.store.media[k]); assertTrue(b2.f.clips().isEmpty())
    }

    @Test fun everythingIsThereAfterARestart() {
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); friends(a, b); link(a, a2); a.engine.sendText(b.me.id, "x"); run()
        for (p in listOf(a, a2, b)) { val f = Engine(p.me, p.store, { clock }).family; f.host = p
            assertEquals(p.f.account, f.account); assertEquals(p.f.list, f.list); assertEquals(p.f.mine().map { it.id to it.name }, f.mine().map { it.id to it.name }); assertEquals(a.me.id, f.person(a2.me.id)) }
        assertEquals(listOf(a2.me.id), Engine(b.me, b.store, { clock }).family.devicesOf(a.me.id))
    }

    private fun merge(from: Phone, to: Phone) {
        val half = Merge.propose(from.me, to.me.id, clock)
        val m = to.f.agree(half, DeviceEntry.consent(to.me.id, from.me, half.ts), from.card)
        from.f.learn(m); from.engine.learnCard(to.card); from.f.learn(to.f.list!!, listOf(to.card, from.card)); phones.filter { it !== from && it !== to }.forEach { it.f.learn(m); it.f.learn(to.f.list!!, listOf(to.card, from.card)) }
        run()
    }

    @Test fun twoAccountsBecomeOne() {
        val a = Phone("A"); val old = Phone("Old"); val b = Phone("B"); val c = Phone("C"); friends(a, b); friends(old, b); friends(old, c); friends(a, old)
        a.engine.sendText(b.me.id, "from A"); old.engine.sendText(b.me.id, "from old"); old.engine.sendText(c.me.id, "to C"); a.engine.sendText(old.me.id, "to myself"); run()
        clock += 1000; merge(old, a)
        // Nothing changes during the wait
        assertEquals(listOf(old.me.id), a.f.joinings().map { it.from }); assertTrue(old.f.joinings().single().goes)
        assertFalse(a.f.isMine(old.me.id)); assertEquals(old.me.id, b.f.person(old.me.id))
        old.engine.sendText(b.me.id, "still old"); run(); assertEquals(2, b.texts(old.me.id).size)
        pass(Family.MERGE_WAIT + 1000); listOf(a, old, b, c).forEach { it.f.sweep() }; run()
        assertEquals(a.me.id, old.f.account); assertTrue(old.f.linked); assertTrue(a.f.isMine(old.me.id)); assertTrue(a.f.joinings().isEmpty())
        assertEquals(listOf("from A", "from old", "still old"), b.texts(a.me.id)); assertTrue(b.texts(old.me.id).isEmpty())
        assertTrue(a.store.isAccepted(c.me.id)); assertFalse(a.texts(old.me.id).any()); assertTrue("to C" in old.texts(c.me.id)); assertEquals(a.me.id, old.store.msgs.values.first { it.text == "to C" }.senderId)
        // Now it is one person
        pass(5000); assertTrue(old.f.mayGiveHistory(a.me.id))
        old.engine.sendText(b.me.id, "as one"); run(); assertEquals("as one", b.texts(a.me.id).last()); assertEquals("as one", a.texts(b.me.id).last())
        // Mail to the account that went still arrives, on both
        val late = Envelope.private(c.me, old.card, """{"k":"text","text":"late"}""".toByteArray(), clock, Engine.TTL); old.engine.receive(late.bytes, 7, "wire", null); run()
        assertEquals("late", a.texts(c.me.id).last()); assertEquals("late", old.texts(c.me.id).last())
    }

    @Test fun eitherAccountStopsAMerge() {
        for (stopper in 0..1) {
            phones.clear(); val a = Phone("A"); val old = Phone("Old"); friends(a, old); merge(old, a)
            val s = listOf(a, old)[stopper]; val stops = ArrayList<MergeStop>()
            s.f.host = object : Family.Host by s { override fun putStop(s: MergeStop) { stops += s } }
            s.f.stop(old.me.id); val x = stops.first(); listOf(a, old).filter { it !== s }.forEach { it.f.learn(x); it.f.connected() }
            assertTrue(a.f.list!!.devices.isEmpty()); pass(Family.MERGE_WAIT + 1000); a.f.sweep(); old.f.sweep()
            assertFalse(old.f.linked); assertTrue(a.f.joinings().isEmpty() && old.f.joinings().isEmpty()); assertTrue(old.f.rest().isEmpty())
        }
    }

    @Test fun twoStatementsStandInEachOthersWay() {
        val a = Phone("A"); val b = Phone("B"); val old = Phone("Old"); friends(a, old); friends(b, old); merge(old, a); clock += 5; merge(old, b)
        assertTrue(old.f.joinings().all { it.twice }); pass(Family.MERGE_WAIT + 1000); listOf(a, b, old).forEach { it.f.sweep() }
        assertFalse(old.f.linked); assertFalse(a.f.isMine(old.me.id))
    }

    @Test fun aConsentWithAnotherTimeIsNoMerge() {
        val a = Phone("A"); val old = Phone("Old"); val half = Merge.propose(old.me, a.me.id, clock)
        assertFailsWith<LinkFault> { a.f.agree(half, DeviceEntry.consent(a.me.id, old.me, clock + 1), old.card) }
        assertNull(a.f.list)
        // And someone with a conversation is not linked as if it were new
        friends(a, old); assertFailsWith<LinkFault> { a.f.add(DeviceEntry.consent(a.me.id, old.me, clock), old.card) }
    }

    @Test fun listsAreRenewedAndStaleOnesNotUsed() {
        val a = Phone("A"); val a2 = Phone("A2"); val b = Phone("B"); friends(a, b); link(a, a2); a.engine.sendText(b.me.id, "x"); run(); b.f.targets(a.me.id); pass(10)
        assertEquals(1, b.f.targets(a.me.id).first.size); val n = a.f.list!!.n
        pass(31 * Engine.DAY); a.f.sweep(); assertEquals(n + 1, a.f.list!!.n); pass(5 * Engine.DAY); assertTrue(b.f.targets(a.me.id).first.isEmpty())
        b.engine.sendText(a.me.id, "after long"); run(); pass(10); assertEquals("after long", a2.texts(b.me.id).last(), "the main device passes it on")
    }
}
