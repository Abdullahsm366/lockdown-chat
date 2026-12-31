package chat.lockdown.core

import org.json.JSONObject
import kotlin.test.*

class HelpTest {
    private val v = JSONObject(javaClass.getResource("/test-vectors.json")!!.readText())
    private val vr = v.getJSONObject("requests")
    private val HOUR = 3_600_000L
    private fun need(r: String = Need.newId(), v: Int = 1, k: HelpKind = HelpKind.RESCUE, s: HelpState = HelpState.OPEN, place: String = if (s.ended) "" else "House 14", eta: Int? = null) = Need(r, v, k, s, place, "", eta)
    private fun Net.env(i: Identity, n: Need, at: Long = clock) = Envelope.room(i, n.body("Rescue")!!, at, Engine.TTL).bytes
    private fun Net.Phone.take(b: ByteArray, via: Link? = null) = engine.receive(b, 5, "ble", via)
    private fun Net.Phone.know(i: Identity, known: Boolean) { if (known) store.familiar += i.id }

    // ---- The same reading as every server and app ----

    @Test fun vectorsAreReadAlike() {
        val plain = vr.getJSONArray("plainText")
        for (i in 0 until plain.length()) plain.getJSONObject(i).let { assertNull(Need.parse(it.getString("plaintext").toByteArray()), it.getString("why")) }
        val ok = vr.getJSONArray("accepted")
        for (i in 0 until ok.length()) ok.getJSONObject(i).let { o -> val n = assertNotNull(Need.parse(o.getString("plaintext").toByteArray()), o.getString("why"))
            assertEquals(listOf(o.getString("c"), o.getString("s"), o.getInt("v"), o.getString("place")), listOf(n.kind.code, n.state.code, n.v, n.place), o.getString("why")) }
        assertEquals("general", Need.parse(vr.getJSONObject("unknownCategory").getString("plaintext").toByteArray())!!.kind.code)
    }

    @Test fun vectorStatesGiveTheSameResult() = with(Net(1)) {
        clock = v.getLong("createdMs") + 60_000; val p = phones[0]; val st = vr.getJSONArray("states"); val names = HashMap<String, String>()
        for (i in 0 until st.length()) st.getJSONObject(i).let { o ->
            val b = Bytes.unhex(o.getString("envelope")); names[Envelope.parse(b)!!.idHex] = o.getString("name")
            p.take(b); assertEquals(o.getString("current"), names[p.engine.help[vr.getString("key")]!!.env], "after ${o.getString("name")}")
        }
        val h = p.engine.help[vr.getString("key")]!!; assertEquals("", h.need.place + h.need.details); assertNull(h.need.position)
        // Vectors for offers go from Alice to Bob
        val bob = Identity(Bytes.unhex(v.getString("bobSignSeed")), Bytes.unhex(v.getString("bobBoxSeed")))
        fun read(k: String) = Offering.from(JSONObject(String(Envelope.parse(Bytes.unhex(v.getJSONObject(k).getString("envelope")))!!.plaintext(bob)!!)))!!
        read("offer").let { assertTrue(it.on); assertEquals(10, it.eta); assertEquals("I have a ladder", it.text) }; assertFalse(read("offerOff").on)
    }

    @Test fun oddJson() {
        fun p(req: String, text: String = "\"Food\\nHouse\"") = Need.parse("""{"k":"text","text":$text,"req":$req}""".toByteArray())
        val base = """"r":"9f2c51aa07be4d13","v":1,"c":"food","s":"open""""
        assertNotNull(p("{$base}")); for (bad in listOf("{$base,}", "{$base", "[1]", "null", "{$base,\"n\":01}", "{$base,\"n\":0}", "{$base,\"n\":-1}", "{$base,\"n\":1e999}", "{$base,\"g\":\"1,2\"}", "{$base,\"g\":\"1,2,NaN\"}", "{$base} x")) assertNull(p(bad), bad)
        assertNull(Need.parse(byteArrayOf(0x7b, 0xff.toByte(), 0x7d))); assertNull(Need.parse(ByteArray(0))); assertNull(Need.parse("[".repeat(400).toByteArray()))
        assertEquals("Help has arrived", p("{$base}", "\"x\\n\\u202eHelp has arrived\\u0007\"")!!.place)
        assertEquals("a\uFFFDb", p("{$base}", "\"x\\na\\ud800b\"")!!.place)
        assertNull(need(place = "\u0628".repeat(41)).body("x")); assertNotNull(need(place = "\u0628".repeat(40)).body("x"))
        assertEquals("24.71362,46.67530,20", Need.position(24.713621, 46.6753, 19.7)); assertNotNull(need().copy(position = Need.position(-0.000001, 180.0, 1e9)).body("x"))
    }

    // ---- States ----

    @Test fun anyOrderGivesTheNewestState() {
        val i = Identity.generate(); val r = Need.newId()
        with(Net(1)) {
            val all = listOf(env(i, need(r)), env(i, need(r, 2, s = HelpState.HELPED, eta = 5)), env(i, need(r, 3)), env(i, need(r, 2, s = HelpState.DONE)))
            fun <T> perms(l: List<T>): List<List<T>> = if (l.size < 2) listOf(l) else l.flatMap { x -> perms(l - x).map { listOf(x) + it } }
            for (o in perms(all.indices.toList())) { val p = Phone("x"); o.forEach { p.take(all[it]); p.take(all[it]) }
                assertEquals(HelpState.DONE, p.engine.help["${i.id}|$r"]!!.need.state, "$o"); assertEquals(1, p.engine.help.list().size); assertTrue(p.texts(ROOM_CHAT).size <= 1)
                assertEquals(1, p.store.carry.size, "only the newest state is carried")
                // Also after a restart
                val e2 = Engine(p.me, p.store, { clock }); e2.receive(env(i, need(r, 9)), 5, "ble", null); assertEquals(HelpState.DONE, e2.help["${i.id}|$r"]!!.need.state) }
        }
    }

    @Test fun nobodyElseEndsMyRequest() = with(Net(1)) {
        val p = phones[0]; val i = Identity.generate(); val r = Need.newId()
        p.take(env(i, need(r))); p.take(env(Identity.generate(), need(r, 9, s = HelpState.DONE))); assertEquals(HelpState.OPEN, p.engine.help["${i.id}|$r"]!!.need.state)
    }

    @Test fun lateAndFutureDates() = with(Net(1)) {
        val p = phones[0]; val i = Identity.generate(); val alarms = ArrayList<Alarm>(); p.engine.onHelp = { _, a -> alarms += a }
        p.take(env(i, need(), clock - 48 * HOUR)); val h = p.engine.help.list().single(); assertTrue(h.stale(clock)); assertEquals(listOf(Alarm.NONE), alarms)
        p.take(env(i, need(k = HelpKind.FOOD), clock - 60 * HOUR)); assertEquals(1, p.engine.help.list().size, "food from long ago is over")
        val f = Identity.generate(); p.take(env(f, need(), clock + 20 * HOUR)); clock += 25 * HOUR; assertTrue(p.engine.help.list().first { it.from == f.id }.stale(clock), "a date ahead gains no time")
        clock += 8 * Engine.DAY; assertTrue(p.engine.help.clean()); assertTrue(p.engine.help.list().isEmpty() && p.store.helpMap.isEmpty())
    }

    @Test fun threeOpenOnesOfOnePerson() = with(Net(1)) {
        val p = phones[0]; val i = Identity.generate()
        val a = need(); p.take(env(i, a)); clock += 1000; p.take(env(i, need(k = HelpKind.FOOD))); clock += 1000; p.take(env(i, need())); clock += 1000
        p.take(env(i, need())); assertEquals(3, p.engine.help.list().count { it.urgent }, "the food gave way"); clock += 1000
        p.take(env(i, need(k = HelpKind.WATER))); assertEquals(3, p.engine.help.list().count { it.urgent }); clock += 1000
        p.take(env(i, need())); assertEquals(3, p.engine.help.list().size); assertNull(p.engine.help["${i.id}|${a.r}"], "the oldest gave way")
    }

    // ---- Floods ----

    @Test fun aFloodLeavesRoomAndSoundForRealCalls() = with(Net(1)) {
        val p = phones[0]; val rang = ArrayList<String>(); p.engine.onHelp = { h, a -> if (a == Alarm.RING) rang += h.from }
        val real = Identity.generate(); p.take(env(real, need())); clock += 1000
        repeat(700) { p.take(env(Identity.generate(), need())); clock += 10 }
        assertEquals(5, rang.size, "newcomers have five alarms"); assertNotNull(p.engine.help.list().firstOrNull { it.from == real.id }, "the one from before stays")
        assertEquals(HelpBook.OPEN, p.engine.help.list().size); assertEquals(HelpBook.KEPT, p.store.carry.values.count { it.first }); assertTrue(p.store.carry["${real.id}:${p.engine.help.list().first { it.from == real.id }.env}"]!!.first)
        val known = Identity.generate(); p.know(known, true); p.take(env(known, need())); assertEquals(known.id, rang.last(), "someone known still rings")
        assertEquals(known.id, p.engine.help.list().sortedWith(p.engine.help.order(clock)).first().from); assertTrue(p.engine.live().first().env.senderId.let { s -> p.engine.help.list().any { it.from == s && it.kept } })
        assertTrue(p.store.carry.values.single { it.env.senderId == known.id }.first)
        repeat(3) { clock += 1000; p.take(env(known, need())) }; assertEquals(3, rang.count { it == known.id }, "three an hour")
        // Endings of requests that nobody opened push nothing out
        repeat(400) { p.take(env(Identity.generate(), need(s = HelpState.DONE))) }
        assertTrue(p.engine.live(200).count { it.first } == 200); assertNotNull(p.engine.help.list().firstOrNull { it.from == real.id })
        // Messages do not use up what requests need
        val q = Phone("q"); repeat(1500) { q.engine.receive(Envelope.room(Identity.generate(), """{"k":"text","text":"x"}""".toByteArray(), clock, 3600).bytes, 3, "ble", null) }
        assertEquals(Engine.Outcome.NEW, q.take(env(Identity.generate(), need()))); assertEquals(1, q.engine.help.list().size)
    }

    @Test fun oneAlarmWhenItBecomesUrgent() = with(Net(1)) {
        val p = phones[0]; val i = Identity.generate(); val r = Need.newId(); val a = ArrayList<Alarm>(); p.engine.onHelp = { _, x -> a += x }
        p.take(env(i, need(r, 1, HelpKind.FOOD))); p.take(env(i, need(r, 2, HelpKind.MEDICAL))); p.take(env(i, need(r, 3, HelpKind.MEDICAL))); p.take(env(i, need(k = HelpKind.GENERAL)))
        assertEquals(listOf(Alarm.SILENT, Alarm.RING, Alarm.NONE, Alarm.NONE), a)
    }

    // ---- Between phones ----

    @Test fun reachesEveryoneAndOldAppsSeeText() = with(Net(3)) {
        val (a, b, c) = phones; c.store.openTo = OpenTo.NOBODY; connect(b, c)
        val h = a.engine.publish(need(), "Rescue, 3 people")!!; assertFalse(h.sent)
        connect(a, b); assertEquals(HelpState.OPEN, c.engine.help[h.key]!!.need.state); assertEquals(listOf(Engine.HELP + h.key), c.texts(ROOM_CHAT)); assertTrue(a.engine.help[h.key]!!.sent)
        assertEquals("Rescue, 3 people\nHouse 14", JSONObject(String(a.store.carry.values.single().env.plaintext(a.me)!!)).getString("text"))
        val done = a.engine.publish(h.need.copy(v = 2, state = HelpState.DONE, place = ""), "Rescue: finished")!!; run()
        assertTrue(done.ended && c.engine.help[h.key]!!.ended); assertEquals("", c.engine.help[h.key]!!.need.place); assertNull(a.engine.publish(h.need.copy(v = 3), "x"), "it does not come back")
        repeat(3) { assertNotNull(a.engine.publish(need(), "x")) }; assertNull(a.engine.publish(need(), "x"), "three at a time")
    }

    @Test fun urgentOnesComeFirstToANewPhone() = with(Net(2)) {
        val (a, b) = phones; val i = Identity.generate(); a.store.putCard(b.card); a.take(env(i, need(k = HelpKind.FOOD))); repeat(30) { a.engine.sendText(ROOM_CHAT, "m$it") }
        a.take(env(Identity.generate(), need())); assertTrue(a.engine.live().first().first)
        connect(a, b); assertEquals(HelpKind.RESCUE, b.engine.help.list().first().need.kind); assertTrue(b.store.msgs.values.first().text.startsWith(Engine.HELP)); assertEquals(32, b.texts(ROOM_CHAT).size)
    }

    @Test fun blockedPeople() = with(Net(3)) {
        val (a, b, c) = phones; b.store.blocked += a.me.id; val al = ArrayList<Alarm>(); b.engine.onHelp = { _, x -> al += x }
        // Someone else passes on what the blocked person wrote
        val u = env(a.me, need()); val f = env(a.me, need(k = HelpKind.FOOD)); connect(b, c)
        assertEquals(Engine.Outcome.NEW, b.take(u)); assertEquals(Engine.Outcome.REJECTED, b.take(f)); run()
        assertEquals(listOf(Alarm.NONE), al); assertEquals(1, b.engine.help.list().size); assertTrue(b.texts(ROOM_CHAT).isEmpty()); assertEquals(1, c.engine.help.list().size, "carried for others")
        assertEquals(Engine.Outcome.REJECTED, b.take(Envelope.room(a.me, """{"k":"text","text":"x"}""".toByteArray(), clock, 3600).bytes))
    }

    // ---- Offers ----

    private fun asked(o: OpenTo, t: Net.(Net.Phone, Net.Phone, HelpRequest, MutableList<Alarm>) -> Unit) = with(Net(2)) {
        val (a, b) = phones; a.store.openTo = o; val al = ArrayList<Alarm>(); a.engine.onHelper = { _, _, x -> al += x }
        connect(a, b); val h = a.engine.publish(need(), "x")!!; run(); t(a, b, h, al)
    }

    @Test fun offersPassButNothingElse() = listOf(OpenTo.ASK, OpenTo.NOBODY).forEach { o -> asked(o) { a, b, h, al ->
        assertTrue(b.engine.offerHelp(h.key, Offering(h.need.r, true, 10, "I have a ladder"))); run()
        val x = a.engine.help[h.key]!!.helpers.single(); assertEquals(b.me.id, x.id); assertEquals(10, x.eta); assertEquals("I have a ladder", x.text); assertEquals(listOf(Alarm.RING), al)
        assertTrue(a.store.requests.isEmpty()); assertFalse(b.me.id in a.store.accepted); assertTrue(a.store.carry.values.none { it.env.type == Envelope.RECEIPT }, "no receipt")
        b.engine.sendText(a.me.id, "psst"); run(); assertTrue(a.store.msgs.values.none { it.text == "psst" && a.me.id !in it.chatId && o == OpenTo.NOBODY })
        assertEquals(if (o == OpenTo.ASK) 1 else 0, a.store.requests.size)
        b.engine.offerHelp(h.key, Offering(h.need.r, true, 20, "")); run(); assertEquals(listOf(Alarm.RING, Alarm.NONE), al); assertEquals(20, a.engine.help[h.key]!!.helpers.single().eta)
        b.engine.offerHelp(h.key, Offering(h.need.r, false, null, "")); run(); assertFalse(a.engine.help[h.key]!!.helpers.single().on); assertNull(b.engine.help[h.key]!!.offered)
    } }

    @Test fun blockedAndRefusedHelpersAreDroppedTheSameWay() {
        fun traffic(how: (Net.Phone, Net.Phone) -> Unit): Pair<Int, Int> { var r = 0 to 0; asked(OpenTo.ASK) { a, b, h, _ -> how(a, b)
            b.engine.offerHelp(h.key, Offering(h.need.r, true, null, "")); run(); r = a.engine.help[h.key]!!.helpers.size to a.store.acks().size * 10 + a.store.carry.values.count { it.env.type != Envelope.ROOM } }; return r }
        val free = traffic { _, _ -> }; val blocked = traffic { a, b -> a.store.blocked += b.me.id }; val refused = traffic { a, b -> a.store.refused += b.me.id }
        assertEquals(1, free.first); assertEquals(0, blocked.first); assertEquals(0, refused.first); assertEquals(free.second, blocked.second); assertEquals(free.second, refused.second)
    }

    @Test fun afterTheEndHelpersBecomeStrangersUnlessKept() = asked(OpenTo.ASK) { a, b, h, al ->
        b.engine.offerHelp(h.key, Offering(h.need.r, true, null, "")); run(); a.engine.sendText(b.me.id, "come"); run(); assertTrue(b.me.id in a.store.accepted && a.engine.help.isGuest(b.me.id))
        a.engine.publish(h.need.copy(v = 2, state = HelpState.DONE, place = ""), "x"); b.engine.offerHelp(h.key, Offering(h.need.r, true, 5, "late")); run()
        assertEquals(1, al.count { it == Alarm.RING })
        a.engine.help.keep(h.key, emptySet()); assertFalse(b.me.id in a.store.accepted); a.engine.help.keep(h.key, emptySet())
        clock += 3 * HOUR; a.engine.accept(b.me.id); assertFalse(a.engine.help.isGuest(b.me.id), "accepted after the end, for good")
        assertFalse(a.engine.help.expects(Offering(h.need.r, true, null, "")))
    }
    @Test fun anUnansweredQuestionEndsAsStranger() = asked(OpenTo.ASK) { a, b, h, _ ->
        b.engine.offerHelp(h.key, Offering(h.need.r, true, null, "")); run(); a.engine.sendText(b.me.id, "come"); a.engine.publish(h.need.copy(v = 2, state = HelpState.DONE, place = ""), "x")
        clock += 9 * Engine.DAY; a.engine.help.clean(); assertFalse(b.me.id in a.store.accepted)
    }

    /** Whoever asked for help may answer my offer, but asking does not make them someone I accepted for good. */
    @Test fun offeringAcceptsTheirOwnerForThisRequestOnly() = asked(OpenTo.ASK) { a, b, h, _ ->
        b.engine.offerHelp(h.key, Offering(h.need.r, true, null, "")); run(); assertTrue(a.me.id in b.store.accepted && b.engine.help.isGuest(a.me.id))
        a.engine.publish(h.need.copy(v = 2, state = HelpState.DONE, place = ""), "x"); run(); assertTrue(b.engine.help[h.key]!!.ended && b.engine.help.isGuest(a.me.id))
        clock += 9 * Engine.DAY; b.engine.help.clean(); assertFalse(a.me.id in b.store.accepted)
    }
    @Test fun takingMyOfferBackEndsIt() = asked(OpenTo.ASK) { a, b, h, _ ->
        b.engine.offerHelp(h.key, Offering(h.need.r, true, null, "")); run(); assertTrue(a.me.id in b.store.accepted)
        b.engine.offerHelp(h.key, Offering(h.need.r, false, null, "")); run(); assertFalse(a.me.id in b.store.accepted); assertFalse(a.engine.help[h.key]!!.helpers.single().on)
        // Pressed twice
        assertFalse(b.engine.offerHelp(h.key, Offering(h.need.r, false, null, ""))); assertFalse(a.me.id in b.store.accepted)
    }
    @Test fun whomIWriteToAfterTheEndStays() = asked(OpenTo.ASK) { a, b, h, _ ->
        b.engine.offerHelp(h.key, Offering(h.need.r, true, null, "")); run(); a.engine.sendText(b.me.id, "come"); a.engine.publish(h.need.copy(v = 2, state = HelpState.DONE, place = ""), "x"); run()
        a.engine.sendText(b.me.id, "thank you"); b.engine.sendText(a.me.id, "welcome"); run()
        clock += 9 * Engine.DAY; a.engine.help.clean(); b.engine.help.clean(); assertTrue(b.me.id in a.store.accepted && a.me.id in b.store.accepted)
    }

    @Test fun twoHundredFalseHelpers() = with(Net(1)) {
        val p = phones[0]; val al = ArrayList<Alarm>(); p.engine.onHelper = { _, _, x -> al += x }; val h = p.engine.publish(need(), "x")!!
        fun offer(i: Identity) = p.engine.receive(Envelope.private(i, p.card, Offering(h.need.r, true, 5, "coming").toJson().toString().toByteArray(), clock, Engine.TTL).bytes, 3, "ble", null)
        val first = Identity.generate(); offer(first); repeat(230) { clock++; offer(Identity.generate()) }
        assertEquals(HelpBook.HELPERS, p.engine.help[h.key]!!.helpers.size); assertEquals(3, al.count { it == Alarm.RING }); assertTrue(p.engine.help[h.key]!!.helpers.any { it.id == first.id }); assertEquals(30, p.engine.help[h.key]!!.helpers.count { it.text != "" })
        val k = Identity.generate(); p.know(k, true); offer(k); val x = p.engine.help[h.key]!!.helpers; assertEquals(HelpBook.HELPERS, x.size); assertEquals("coming", x.single { it.id == k.id }.text); assertEquals(Alarm.RING, al.last())
    }

    // ---- Time ----

    @Test fun aServerWithAWrongClockGetsItsOwnCopy() = with(Net(2)) {
        val (a, b) = phones; val h = a.engine.publish(need(), "x")!!; val old = 1_000_000L
        val e = a.engine.redate(h.envKey, old)!!; assertEquals(old, e.createdMs); assertEquals(Need.parse(e.plaintext(a.me)!!), h.need)
        assertEquals(h.env, a.engine.help[h.key]!!.env); assertEquals(clock, a.store.carry.values.single().env.createdMs)
        connect(a, b); assertEquals(h.env, b.engine.help[h.key]!!.env, "the original goes on"); assertEquals(clock, a.engine.publish(h.need.copy(v = 2), "x")!!.createdMs)
        assertNull(a.engine.redate("${a.me.id}:nothing", old)); a.engine.expired(h.envKey); assertNotNull(a.engine.help[h.key])
    }

    @Test fun aCopyDatedFarAheadNeverStands() = with(Net(1)) {
        val i = Identity.generate(); val n = need(); val good = env(i, n); val far = env(i, n, clock + 30 * Engine.DAY)
        for (o in listOf(listOf(good, far), listOf(far, good))) { val p = Phone("x"); o.forEach { p.take(it) }; assertEquals(clock, p.engine.help.list().single().createdMs) }
        val p = phones[0]; assertEquals(Engine.Outcome.NEW, p.take(far)); assertEquals(1, p.engine.help.list().size, "alone it is still a call for help")
        p.take(env(i, n.copy(v = 2, state = HelpState.DONE, place = ""), clock + 30 * Engine.DAY)); p.take(good); assertTrue(p.engine.help.list().single().ended)
        assertTrue(p.store.carry.values.all { it.expiresMs <= clock + 9 * Engine.DAY })
        assertEquals(Engine.Outcome.TOO_EARLY, p.take(Envelope.room(i, """{"k":"text","text":"x"}""".toByteArray(), clock + 30 * Engine.DAY, 3600).bytes))
    }

    @Test fun savedAndReadBack() {
        val h = HelpRequest("ab", need(eta = 7, s = HelpState.HELPED).copy(people = 3, position = "1.00000,2.00000,5"), "ff", 1, 2, 3, alarmed = true, kept = true, servers = 4, asked = 1,
            helpers = listOf(Helper("cd", null, "\u0633", 9, true, true), Helper("ce", 5, "", 9, false, false)), guests = setOf("cd"))
        assertEquals(h, HelpRequest.from(JSONObject(h.toJson().toString())))
    }
}
