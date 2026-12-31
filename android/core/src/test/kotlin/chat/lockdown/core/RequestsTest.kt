package chat.lockdown.core

import kotlin.test.*

/** Nobody reaches me before I accept them, and they are not told. */
class RequestsTest {
    private fun two(b: OpenTo = OpenTo.ASK, test: Net.(Net.Phone, Net.Phone, MutableList<ChatMessage>) -> Unit) = with(Net(2)) {
        val (x, y) = phones; x.store.openTo = OpenTo.ASK; y.store.openTo = b; val asked = ArrayList<ChatMessage>(); y.engine.onRequest = { asked += it }
        connect(x, y); test(x, y, asked)
    }

    @Test fun aStrangerWaitsUntilAccepted() = two { a, b, asked ->
        val m = a.engine.sendText(b.me.id, "hello")!!; run()
        assertEquals(listOf("hello"), asked.map { it.text }); assertEquals(setOf(a.me.id), b.store.requests.keys)
        assertEquals(Status.ON_WAY, a.store.msgs[m.key]!!.status, "the sender learns nothing"); assertTrue(b.store.carry.isEmpty(), "no receipt")
        b.engine.accept(a.me.id); run()
        assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status); assertTrue(b.store.requests.isEmpty())
        // From now on as usual, in both directions
        val n = a.engine.sendText(b.me.id, "again")!!; run(); assertEquals(Status.DELIVERED, a.store.msgs[n.key]!!.status); assertEquals(1, asked.size)
        val back = b.engine.sendText(a.me.id, "hi")!!; run(); assertEquals(Status.DELIVERED, b.store.msgs[back.key]!!.status, "I wrote first, so the answer needs no request")
    }

    @Test fun answeringAcceptsToo() = two { a, b, _ ->
        val m = a.engine.sendText(b.me.id, "hello")!!; run(); b.engine.sendText(a.me.id, "yes"); run()
        assertTrue(a.me.id in b.store.accepted); assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
    }

    @Test fun onlyTheFirstFiveOfFiftyPeopleAreKept() = with(Net(1)) {
        val b = phones[0]; b.store.openTo = OpenTo.ASK
        fun send(i: Identity, n: Int) = repeat(n) { b.engine.receive(Envelope.private(i, b.card, """{"k":"text","text":"$it"}""".toByteArray(), clock, 3600).bytes, 3, "ble", null) }
        val known = List(16) { Identity.generate() }; known.forEach { b.store.familiar += it.id }; known.take(15).forEach { send(it, 7) }
        assertEquals(5, b.texts(known[0].id).size)
        // Invented people push out each other only, and never someone this phone knew before
        val invented = List(60) { Identity.generate() }; invented.forEach { send(it, 1) }
        assertEquals(50, b.store.requests.size); assertTrue(known.take(15).all { it.id in b.store.requests }); assertTrue(invented.takeLast(35).all { it.id in b.store.requests })
        send(known[15], 1); assertTrue(known[15].id in b.store.requests); assertEquals(50, b.store.requests.size)
        assertEquals(15 * 7 + 60 + 1, b.store.acks().size, "the rest is taken from the network as well")
    }

    @Test fun aProofOfArrivalEndsTheResendingAndShowsNothing() = two { a, b, _ ->
        val m = a.engine.sendText(b.me.id, "hello")!!; run()
        assertFalse(m.key in a.store.carry); assertEquals(Status.ON_WAY, a.store.msgs[m.key]!!.status)
    }

    @Test fun refusedBlockedAndNobodyLookTheSame() {
        for (how in 0..3) two { a, b, asked ->
            when (how) { 0 -> b.store.refused += a.me.id; 1 -> b.store.blocked += a.me.id; 2 -> b.store.openTo = OpenTo.NOBODY; else -> {} }
            val m = a.engine.sendText(b.me.id, "hello")!!; run()
            assertEquals(if (how == 3) 1 else 0, b.store.msgs.size); assertEquals(b.store.msgs.size, asked.size)
            assertEquals(Status.ON_WAY, a.store.msgs[m.key]!!.status); assertEquals(1, b.store.acks().size); assertTrue(b.store.carry.isEmpty())
        }
    }

    @Test fun writingLiftsARefusalButNotABlock() = two { a, b, _ ->
        b.store.refused += a.me.id; b.engine.sendText(a.me.id, "sorry"); run(); assertEquals(Reach.OPEN, b.store.reach(a.me.id))
        b.store.blocked += a.me.id; b.engine.accept(a.me.id); assertEquals(Reach.SHUT, b.store.reach(a.me.id))
    }

    @Test fun openToEveryoneAcceptsNobodyByItself() = two { a, b, asked ->
        val m = a.engine.sendText(b.me.id, "first")!!; run(); assertEquals(1, asked.size)
        b.store.openTo = OpenTo.EVERYONE; b.engine.release(a.me.id); run(); assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
        val n = a.engine.sendText(b.me.id, "second")!!; run(); assertEquals(Status.DELIVERED, a.store.msgs[n.key]!!.status); assertEquals(1, asked.size)
        b.store.openTo = OpenTo.ASK; a.engine.sendText(b.me.id, "third"); run(); assertEquals(2, asked.size)
    }

    @Test fun someoneHiddenBringsTheirCardAlong() {
        val a = Net(1).phones[0]; val b = Net(1).phones[0]; b.store.openTo = OpenTo.ASK; a.store.putCard(b.card); a.engine.hiddenCard = { a.card }
        val m = a.engine.sendText(b.me.id, "hello")!!
        b.engine.receive(a.store.carry.values.single().env.bytes, 1, "server", null)
        assertEquals("phone 0", b.store.card(a.me.id)?.name); assertEquals(setOf(a.me.id), b.store.requests.keys)
        b.engine.accept(a.me.id); a.engine.receive(b.store.carry.values.single().env.bytes, 1, "server", null); assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
        // A card of someone else is not taken from it
        val c = Identity.generate(); val bad = """{"k":"text","text":"x","card":${c.card("Fake", 5).toJson()}}"""
        b.engine.receive(Envelope.private(a.me, b.card, bad.toByteArray(), a.card.ts, 3600).bytes, 1, "server", null); assertNull(b.store.card(c.id))
    }

    @Test fun theRoomStaysOpen() = two { a, b, asked ->
        b.store.refused += a.me.id; a.engine.sendText(ROOM_CHAT, "all"); run(); assertEquals(listOf("all"), b.texts(ROOM_CHAT)); assertTrue(asked.isEmpty())
        b.store.blocked += a.me.id; a.engine.sendText(ROOM_CHAT, "more"); run(); assertEquals(1, b.texts(ROOM_CHAT).size)
    }

    @Test fun missedCallsAreToldWithTheirId() = two(OpenTo.EVERYONE) { a, b, _ ->
        val got = ArrayList<String>(); b.engine.onMissed = { m, id -> got += "${m.senderId}$id" }
        a.engine.sendMissed(b.me.id, "ab".repeat(16)); run(); assertEquals(listOf(a.me.id + "ab".repeat(16)), got)
        b.store.accepted -= a.me.id; b.store.openTo = OpenTo.ASK; a.engine.sendMissed(b.me.id, "cd".repeat(16)); run()
        assertEquals(1, got.size); assertEquals(setOf(a.me.id), b.store.requests.keys)
    }
}
