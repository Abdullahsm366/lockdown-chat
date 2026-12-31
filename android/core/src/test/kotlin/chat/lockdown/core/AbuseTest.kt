package chat.lockdown.core

import org.json.JSONArray
import kotlin.test.*

/** What a hostile or broken neighbour must not be able to do. */
class AbuseTest {
    @Test fun aStrangerNearbyCannotFillThePhone() = with(Net(2)) {
        val (a, b) = phones; connect(a, b)
        val before = b.store.cards.size; val box = Crypto.randomBytes(Crypto.BOX_PUB).b64()
        repeat(10) {
            val l = JSONArray()
            repeat(50) { val s = Crypto.randomBytes(32); l.put(Card(Crypto.signPublic(s).b64(), box, "x", clock, Crypto.sign(s, Card.signedText(box, clock, "x")).b64()).toJson()) }
            b.sessions[a]!!.onFrame(byteArrayOf(PeerSession.CARDS) + l.toString().toByteArray())
        }
        assertEquals(PeerSession.MAX_NEW_CARDS, b.store.cards.size - before)
    }

    @Test fun aFloodDoesNotSilenceRealPeople() = with(Net(3)) {
        val (v, bad, good) = phones; connect(v, bad); connect(v, good); val friends = HashSet<String>()
        // The test store says I wrote to everyone. A real one does not
        val store = object : Store by v.store { override fun wroteTo(id: String) = false; override fun vouched(id: String) = id in friends }
        val me = Engine(v.me, store, { clock }); val links = listOf(bad, good).map { p -> object : Link { override val label = p.name; override fun offer(c: Carried) {}; override fun offerAck(a: Ack) {} }.also(me::attach) }
        fun room(from: Identity, l: Link?) = me.receive(Envelope.room(from, "{\"k\":\"text\",\"text\":\"x\"}".toByteArray(), clock, Engine.TTL).bytes, 3, "ble", l)
        fun private(from: Identity, l: Link?) = me.receive(Envelope.private(from, v.card, "{\"k\":\"text\",\"text\":\"x\"}".toByteArray(), clock, Engine.TTL).bytes, 3, "ble", l)
        val taken = (1..1500).count { room(Identity.generate(), links[0]) == Engine.Outcome.NEW }
        assertEquals(500, taken, "one phone gets half at most")
        val ann = Identity.generate()
        assertEquals(Engine.Outcome.NEW, room(ann, links[1])); assertEquals(Engine.Outcome.NEW, private(ann, links[1]))
        repeat(1500) { room(Identity.generate(), null) } // Everything for the room is used up, whatever phone it came through
        assertEquals(Engine.Outcome.REJECTED, room(ann, links[1])); assertEquals(Engine.Outcome.NEW, private(ann, links[1]))
        friends += ann.id; assertEquals(Engine.Outcome.NEW, room(ann, links[1])); friends.clear()
        clock += 3_600_000; assertEquals(Engine.Outcome.NEW, room(ann, links[1]), "an hour later")
    }

    @Test fun aCardIsVouchedForOnlyByAServerOrCode() = with(Net(1)) {
        val near = HashSet<String>(); val base = phones[0].store
        val store = object : Store by base { override fun putCard(card: Card) { base.putCard(card); near -= card.id }; override fun fromNearby(id: String) { near += id }; override fun vouched(id: String) = base.card(id) != null && id !in near }
        val e = Engine(phones[0].me, store, { clock }); val x = Identity.generate()
        e.learnCard(x.card("x", 1), true); e.learnCard(x.card("x", 2), true); assertFalse(store.vouched(x.id), "a newer card from nearby changes nothing")
        e.learnCard(x.card("x", 2)); assertTrue(store.vouched(x.id)); e.learnCard(x.card("x", 3), true); assertTrue(store.vouched(x.id))
    }

    @Test fun aCardFromTheFarFutureIsRefused() { assertFalse(Identity.generate().card("me", (1L shl 53) + 1).isValid()); assertTrue(Identity.generate().card("me", 1L shl 53).isValid()) }

    @Test fun keysRecoverAfterTheClockWasWrong() {
        val real = 1_800_000_000_000L; val me = Identity(Crypto.randomBytes(32), listOf(BoxKey(Crypto.randomBytes(32), real)))
        val waiting = Envelope.private(Identity.generate(), me.card("me", real), "hello".toByteArray(), real, Engine.TTL)
        assertTrue(me.rotate(real + 4000 * Engine.DAY)); assertTrue(me.rotate(real + Engine.DAY)); assertFalse(me.rotate(real + 2 * Engine.DAY)); assertTrue(me.rotate(real + 9 * Engine.DAY))
        assertNotNull(waiting.plaintext(me))
    }
}
