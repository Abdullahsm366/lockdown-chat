package chat.lockdown.links.glue

import chat.lockdown.core.*
import chat.lockdown.links.*
import java.net.InetAddress
import kotlin.random.Random
import kotlin.test.*

/** The real engine, encryption and signatures of the app over these links. */
class GlueTest {
    private val t0 = 1_800_000_000_000L
    inner class Phone(val name: String, val loop: Loop, rnd: Random = Random.Default) {
        val store = MemStore(); val me = Identity(rnd.nextBytes(32), rnd.nextBytes(32)); val card = me.card(name, t0)
        val now = { t0 + loop.now() }
        val engine = Engine(me, store, now)
        fun byPrefix(p: String) = store.cards.values.firstOrNull { it.id.startsWith(p) }
        fun texts(chat: String) = store.msgs.values.filter { it.chatId == chat }.map { it.text }
        val fast = FastGlue(engine, store, { card }, loop, now)
        val hub = StreamHub(loop, fast)
    }

    @Test fun `LoRa - private message, receipt, room and learning a card, with loss`() {
        // The same seeds give the same radio traffic on every computer. In seed 11 all three once asked for the card at the same moments forever
        for (seed in 1..40) {
            val rnd = Random(seed); val loop = SimLoop()
            val radioMath = Meshtastic(loop, {})
            val air = Air(loop, 233, 0.15, rnd) { radioMath.airMs(it) }
            val p = List(4) { Phone("p$it", loop, rnd) }
            val g = p.map { x -> val r = air.radio(); SlowGlue(x.engine, x.store, { x.card }, r, loop, x::byPrefix, random = Random(rnd.nextInt())).also { s -> r.receive = s.link::onPacket; s.start() } }
            p[0].store.putCard(p[1].card) // 1 does not know 0 yet
            val m = p[0].engine.sendText(p[1].me.id, "hello over LoRa")!!
            assertTrue(loop.run(3_600_000) { p[1].texts(p[0].me.id) == listOf("hello over LoRa") }, "seed $seed")
            val arrived = loop.now()
            assertTrue(loop.run(3_600_000) { p[1].store.card(p[0].me.id)?.name == "p0" }, "card, seed $seed")
            val r = p[1].engine.sendText(p[0].me.id, "I hear you")!!
            assertTrue(loop.run(3_600_000) { p[0].texts(p[1].me.id).contains("I hear you") && p[1].store.msgs[r.key]!!.status == Status.DELIVERED })
            val s = loop.now(); p[3].engine.sendText(ROOM_CHAT, "to everyone")
            assertTrue(loop.run(7_200_000) { p.all { it.texts(ROOM_CHAT) == listOf("to everyone") } })
            println("LoRa simulation $seed: private message after ${arrived / 1000} s, room message at all three after ${(loop.now() - s) / 1000} s; sender sees ${p[0].store.msgs[m.key]!!.status}")
            assertTrue(p[2].store.msgs.values.none { it.chatId != ROOM_CHAT }, "others cannot read it")
        }
        val x = Meshtastic(SimLoop(), {}); println("LoRa LongFast time on air: 233 bytes ${x.airMs(233)} ms, 5 bytes ${x.airMs(5)} ms")
    }

    @Test fun `Wi-Fi without a server - message and receipt over real sockets`() {
        val a = Phone("a", RealLoop()); val b = Phone("b", RealLoop())
        val la = LanPeers(a.loop, a.hub, Via.LAN, beaconPort = 0, targets = { emptyList() }); val lb = LanPeers(b.loop, b.hub, Via.LAN, beaconPort = 0, targets = { emptyList() })
        fun wait(f: () -> Boolean): Boolean { repeat(500) { if (f()) return true; Thread.sleep(20) }; return false }
        a.loop.post { la.start() }; b.loop.post { lb.start() }
        assertTrue(wait { la.port != 0 && lb.port != 0 })
        a.loop.post { la.dial(InetAddress.getLoopbackAddress(), lb.port) }
        assertTrue(wait { a.fast.peers().keys.map { it.name } == listOf("b") && b.fast.peers().keys.map { it.name } == listOf("a") })
        val m = java.util.concurrent.CompletableFuture<ChatMessage>()
        a.loop.post { m.complete(a.engine.sendText(b.me.id, "no server here")) }
        assertTrue(wait { b.texts(a.me.id) == listOf("no server here") && a.store.msgs[m.get().key]!!.status == Status.DELIVERED })
        a.loop.post { la.stop() }; b.loop.post { lb.stop() }
    }

    @Test fun `messages as a file and as QR codes`() {
        val loop = SimLoop(); val (a, mule, c) = List(3) { Phone("p$it", loop) }
        a.store.putCard(c.card)
        val m = a.engine.sendText(c.me.id, "by hand")!!; a.engine.sendText(ROOM_CHAT, "news")
        assertEquals(2, Parcel(mule.engine, mule.store) { mule.card }.open(Parcel(a.engine, a.store) { a.card }.pack(), "file"))
        val pack = Parcel(mule.engine, mule.store) { mule.card }.pack(c.me.id)
        val codes = QrSeries.split(pack)!!; val r = QrSeries.Reader(); val all = codes.shuffled().firstNotNullOf { r.add(it) }
        println("one private message as QR: ${pack.size} bytes, ${codes.size} codes")
        assertEquals(1, Parcel(c.engine, c.store) { c.card }.open(all, "qr"))
        assertEquals(listOf("by hand"), c.texts(a.me.id))
        // the receipt goes back the same way
        Parcel(a.engine, a.store) { a.card }.open(Parcel(c.engine, c.store) { c.card }.pack(), "file")
        assertEquals(Status.DELIVERED, a.store.msgs[m.key]!!.status)
        assertEquals(-1, Parcel(a.engine, a.store) { a.card }.open(ByteArray(500), "file"))
    }
}
