package chat.lockdown.core

import org.json.JSONObject
import kotlin.random.Random
import kotlin.test.*

/** Byte for byte equality with what the server code (Go) generates. */
class VectorsTest {
    private val v = JSONObject(javaClass.getResource("/test-vectors.json")!!.readText())
    private fun h(k: String) = Bytes.unhex(v.getString(k))
    private val alice = Identity(h("aliceSignSeed"), h("aliceBoxSeed"))
    private val bob = Identity(h("bobSignSeed"), h("bobBoxSeed"))
    private val now = v.getLong("createdMs")
    private val ttl = v.getLong("ttlSeconds")

    @Test fun keys() {
        assertEquals(v.getString("aliceSignPub"), alice.id)
        assertEquals(v.getString("aliceBoxPub"), Bytes.hex(alice.boxPub))
        assertEquals(v.getString("bobBoxPub"), Bytes.hex(bob.boxPub))
    }

    @Test fun card() {
        val c = v.getJSONObject("card")
        val mine = alice.card(c.getString("name"), c.getLong("ts"))
        assertEquals(c.getString("sig"), mine.sig)
        assertEquals(c.getString("signKey"), mine.signKey)
        assertTrue(mine.isValid())
        assertFalse(mine.copy(name = "other").isValid())
        for (bad in listOf("", " Ahmad", "a\u200fb", "a\nb", "\u0627".repeat(41))) assertFalse(Card.validName(bad))
    }

    @Test fun auth() {
        val a = v.getJSONObject("auth")
        assertEquals(a.getString("sigTLS"), alice.authSignature(a.getString("serverId"), a.getString("nonce"), a.getString("fp")))
        assertEquals(a.getString("sig"), alice.authSignature(a.getString("serverId"), a.getString("nonce")))
        assertEquals(a.getString("joinProof"), alice.joinProof("abcd-efgh-jkmn", a.getString("nonce")))
        assertEquals("", alice.joinProof(" - ", a.getString("nonce")))
    }

    @Test fun safety() {
        assertEquals(v.getString("safetyNumber"), Crypto.safetyNumber(alice.signPub, bob.signPub))
        assertEquals(v.getString("safetyNumber"), Crypto.safetyNumber(bob.signPub, alice.signPub))
    }

    @Test fun file() {
        val f = v.getJSONObject("file")
        assertEquals(f.getString("blob"), Bytes.hex(Crypto.sealFile(Bytes.unhex(f.getString("key")), Bytes.unhex(f.getString("plaintext")))))
    }

    @Test fun opensWhatTheServerSealed() {
        for ((name, type) in listOf("private" to 1, "receipt" to 2, "room" to 3)) {
            val o = v.getJSONObject(name)
            val e = assertNotNull(Envelope.parse(Bytes.unhex(o.getString("envelope"))), name)
            assertEquals(o.getString("plaintext"), e.plaintext(bob)?.let { String(it) }, name)
            assertEquals(type, e.type); assertEquals(now, e.createdMs); assertEquals(ttl, e.ttlSeconds); assertEquals(alice.id, e.senderId)
        }
        val room = v.getJSONObject("room")
        val mine = Envelope.build(alice, 3, ByteArray(16) { 0x33 }, ByteArray(32), null, room.getString("plaintext").toByteArray(), now, ttl)
        assertEquals(room.getString("envelope"), Bytes.hex(mine.bytes))
    }

    @Test fun proxyAndAckSignatures() {
        val p = v.getJSONObject("proxy")
        assertEquals(p.getString("sig"), listOf(alice, bob).map { it.proxyGrant(p.getString("courier"), p.getLong("until")) }.first { it == p.getString("sig") })
        val a = v.getJSONObject("ackFor")
        assertTrue(Ack(a.getString("key"), a.getString("sig")).isValid())
        assertFalse(Ack(a.getString("key").replaceRange(140, 141, "x"), a.getString("sig")).isValid())
    }

    @Test fun rotationKeepsOldMailReadableThenErasesKey() {
        val me = Identity(Crypto.randomBytes(32), listOf(BoxKey(Crypto.randomBytes(32), now)))
        val e = Envelope.private(alice, me.card("a", 1), "old".toByteArray(), now, ttl)
        assertFalse(me.rotate(now + Engine.DAY)); assertTrue(me.rotate(now + 7 * Engine.DAY))
        assertEquals("old", String(e.plaintext(me)!!))
        me.rotate(now + 20 * Engine.DAY); me.rotate(now + 37 * Engine.DAY)
        assertNull(e.plaintext(me))
    }

    @Test fun everyFlippedByteIsRejected() {
        val good = Bytes.unhex(v.getJSONObject("private").getString("envelope"))
        for (i in good.indices) assertNull(Envelope.parse(good.copyOf().also { it[i] = (it[i].toInt() xor 1).toByte() }), "byte $i")
        assertNull(Envelope.parse(good.copyOf(good.size - 1)))
        val rnd = Random(4); repeat(2000) { Envelope.parse(rnd.nextBytes(rnd.nextInt(0, 400))) }
    }

    @Test fun strangerCannotReadAndEphemeralIsFresh() {
        val card = bob.card("Badr", 1)
        val a = Envelope.private(alice, card, "x".toByteArray(), now, ttl)
        val b = Envelope.private(alice, card, "x".toByteArray(), now, ttl)
        assertNull(a.plaintext(Identity.generate()))
        assertEquals("x", String(a.plaintext(bob)!!))
        assertFalse(a.bytes.copyOfRange(101, 1221).contentEquals(b.bytes.copyOfRange(101, 1221)))
    }
}
