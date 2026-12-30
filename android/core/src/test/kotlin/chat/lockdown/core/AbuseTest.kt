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

    @Test fun aCardFromTheFarFutureIsRefused() { assertFalse(Identity.generate().card("me", (1L shl 53) + 1).isValid()); assertTrue(Identity.generate().card("me", 1L shl 53).isValid()) }

    @Test fun keysRecoverAfterTheClockWasWrong() {
        val real = 1_800_000_000_000L; val me = Identity(Crypto.randomBytes(32), listOf(BoxKey(Crypto.randomBytes(32), real)))
        val waiting = Envelope.private(Identity.generate(), me.card("me", real), "hello".toByteArray(), real, Engine.TTL)
        assertTrue(me.rotate(real + 4000 * Engine.DAY)); assertTrue(me.rotate(real + Engine.DAY)); assertFalse(me.rotate(real + 2 * Engine.DAY)); assertTrue(me.rotate(real + 9 * Engine.DAY))
        assertNotNull(waiting.plaintext(me))
    }
}
