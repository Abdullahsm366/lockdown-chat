package chat.lockdown.links

import kotlin.random.Random
import kotlin.test.*

class SlowLinkTest {
    class Node(loop: Loop, val radio: Air.Radio, rnd: Random) : SlowHost {
        val got = ArrayList<ByteArray>(); val acks = ArrayList<String>(); val cards = ArrayList<ByteArray>()
        var card: ByteArray? = null
        val link = SlowLink(loop, radio, this, rnd)
        init { radio.receive = link::onPacket }
        override fun envelope(bytes: ByteArray, hops: Int) { got += bytes }
        override fun ack(key: String, sig: ByteArray) { acks += key }
        override fun card(bytes: ByteArray) { cards += bytes }
        override fun cardFor(idPrefix: ByteArray) = card?.takeIf { it.copyOf(8).contentEquals(idPrefix) }
    }
    private val lora = { n: Int -> 300L + n * 8 }

    @Test fun `everything arrives through 30 percent loss at five listeners`() {
        for (seed in 1..20) {
            val rnd = Random(seed); val loop = SimLoop(); val air = Air(loop, 233, 0.3, rnd, lora)
            val n = List(6) { Node(loop, air.radio(), rnd) }
            val msgs = List(5) { rnd.nextBytes(if (it % 2 == 0) 1350 else 210) }
            val ok = BooleanArray(5)
            msgs.forEachIndexed { i, m -> n[i % 3].link.sendEnvelope(m, 7) { ok[i] = it } }
            assertTrue(loop.run(3_600_000) { n.withIndex().all { (k, x) -> x.got.size == msgs.indices.count { it % 3 != k } } }, "seed $seed: ${n.map { it.got.size }}")
            if (seed <= 3) println("seed $seed: all delivered after ${loop.now() / 1000} s, ${air.packets} packets, ${air.collisions} lost to collisions")
            loop.run(600_000)
            assertTrue(ok.all { it }, "seed $seed confirmations")
            n.forEachIndexed { k, x -> assertEquals(msgs.filterIndexed { i, _ -> i % 3 != k }.map(::hex).toSet(), x.got.map(::hex).toSet()); assertEquals(x.got.size, x.got.map(::hex).toSet().size) }
        }
    }

    @Test fun `nobody there means not confirmed, and a late radio still gets it`() {
        val rnd = Random(3); val loop = SimLoop(); val air = Air(loop, 233, 0.0, rnd, lora)
        val a = Node(loop, air.radio(), rnd); val b = Node(loop, air.radio(), rnd)
        b.radio.off = true
        var r: Boolean? = null
        a.link.sendEnvelope(rnd.nextBytes(1350), 7) { r = it }
        loop.run(120_000)
        assertNull(r); assertEquals(0, b.got.size)
        b.radio.off = false
        assertTrue(loop.run(3_600_000) { b.got.size == 1 && r == true })
        val c = SimLoop(); val alone = Node(c, Air(c, 233, 0.0, rnd, lora).radio(), rnd)
        var s: Boolean? = null
        alone.link.sendEnvelope(ByteArray(300), 7) { s = it }
        c.run(24 * 3_600_000)
        assertEquals(false, s)
    }

    @Test fun `card on request and acknowledgement`() {
        val rnd = Random(4); val loop = SimLoop(); val air = Air(loop, 120, 0.1, rnd, lora)
        val n = List(3) { Node(loop, air.radio(), rnd) }
        val card = rnd.nextBytes(1330); n[1].card = card; n[2].card = card
        n[0].link.wantCard(card.copyOf(8))
        assertTrue(loop.run(600_000) { n[0].cards.size == 1 })
        assertContentEquals(card, n[0].cards[0])
        val key = List(3) { hex(rnd.nextBytes(if (it == 2) 16 else 32)) }.joinToString("|")
        n[0].link.sendAck(key, rnd.nextBytes(64))
        assertTrue(loop.run(600_000) { n[1].acks == listOf(key) && n[2].acks == listOf(key) })
    }

    @Test fun `junk is harmless`() {
        val rnd = Random(5); val loop = SimLoop(); val a = Node(loop, Air(loop, 233, 0.0, rnd, lora).radio(), rnd)
        repeat(200_000) { val p = rnd.nextBytes(rnd.nextInt(0, 40)); if (p.isNotEmpty()) p[0] = (0xA0 + rnd.nextInt(7)).toByte(); a.link.onPacket(p) }
        loop.run(3_600_000)
        assertEquals(0, a.got.size)
    }
}
