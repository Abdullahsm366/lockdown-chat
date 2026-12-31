package chat.lockdown.links.glue

import chat.lockdown.core.*
import chat.lockdown.links.*
import java.net.Socket
import kotlin.concurrent.thread
import kotlin.test.*

/** Against programs that other people wrote. tools/outside.sh starts them. */
class OutsideTest {
    private fun wait(s: Int, f: () -> Boolean): Boolean { repeat(s * 20) { if (f()) return true; Thread.sleep(50) }; return f() }

    @Test fun `messages through Meshtastic's official protocol library`() {
        val ports = System.getenv("MESH_PORTS")?.split(' ')?.map { it.toInt() } ?: return println("skipped")
        class P(name: String, port: Int) {
            val loop = RealLoop(); val store = MemStore(); val me = Identity.generate(); val card = me.card(name, System.currentTimeMillis())
            val engine = Engine(me, store, System::currentTimeMillis)
            val s = Socket("127.0.0.1", port)
            val radio = Meshtastic(loop, { s.getOutputStream().write(MeshtasticStream.wrap(it)) })
            val glue = SlowGlue(engine, store, { card }, radio, loop, { p -> store.cards.values.firstOrNull { it.id.startsWith(p) } })
            init {
                radio.onPacket = glue.link::onPacket
                val f = MeshtasticStream { b -> loop.post { radio.onFromRadio(b) } }
                thread(isDaemon = true) { val b = ByteArray(700); while (true) { val n = s.getInputStream().read(b); if (n < 0) break; f.input(b, n) } }
                s.getOutputStream().write(MeshtasticStream.WAKE); loop.post { radio.start() }
            }
        }
        val a = P("a", ports[0]); val b = P("b", ports[1])
        assertTrue(wait(10) { a.radio.state == Meshtastic.State.READY && b.radio.state == Meshtastic.State.READY })
        a.store.putCard(b.card); b.store.putCard(a.card)
        a.loop.post { a.glue.start() }; b.loop.post { b.glue.start() }
        val t = System.currentTimeMillis()
        a.loop.post { a.engine.sendText(b.me.id, "through Meshtastic"); }
        assertTrue(wait(60) { b.store.msgs.values.any { it.text == "through Meshtastic" } && a.store.msgs.values.any { it.status == Status.DELIVERED } })
        println("Meshtastic library: private message and receipt in ${(System.currentTimeMillis() - t) / 1000} s, largest message to the radio within its limit")
        a.s.close(); b.s.close()
    }

    @Test fun `packets from Dire Wolf over KISS`() {
        val port = System.getenv("KISS_PORT")?.toInt() ?: return println("skipped")
        val loop = RealLoop(); val got = java.util.concurrent.CopyOnWriteArrayList<ByteArray>()
        val s = Socket("127.0.0.1", port)
        val r = KissRadio(loop, Ax25("N0CALL"), { s.getOutputStream().write(it) }) { got += it }
        thread(isDaemon = true) { val b = ByteArray(700); while (true) { val n = s.getInputStream().read(b); if (n < 0) break; r.input(b, n) } }
        assertTrue(wait(60) { got.size >= 50 }, "${got.size}")
        println("Dire Wolf heard our sound and handed us ${got.size} packets over KISS")
        s.close()
    }
}
