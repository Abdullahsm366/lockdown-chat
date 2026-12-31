package chat.lockdown.links

import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread
import kotlin.random.Random
import kotlin.test.*

class StreamTest {
    class App(val loop: RealLoop = RealLoop(), token: ByteArray = Random.nextBytes(8)) {
        val pipes = CopyOnWriteArrayList<Pipe>(); val frames = CopyOnWriteArrayList<ByteArray>(); val closed = CopyOnWriteArrayList<Pipe>()
        val hub = StreamHub(loop, { p -> pipes += p; object : PipeEvents { override fun onFrame(frame: ByteArray) { frames += frame }; override fun onClosed() { pipes -= p; closed += p } } }, token)
    }
    private fun wait(ms: Long = 15_000, f: () -> Boolean): Boolean { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { if (f()) return true; Thread.sleep(20) }; return f() }

    @Test fun `two phones find each other by broadcast and exchange frames`() {
        val port = 41000 + Random.nextInt(2000)
        val a = App(); val b = App()
        // one computer cannot bind one port twice for unicast, so each has its own port and calls the other
        val la = LanPeers(a.loop, a.hub, Via.LAN, beaconPort = port, targets = { listOf(InetSocketAddress("127.0.0.1", port + 1)) })
        val lb = LanPeers(b.loop, b.hub, Via.LAN, beaconPort = port + 1, targets = { listOf(InetSocketAddress("127.0.0.1", port)) })
        a.loop.post { la.start() }; b.loop.post { lb.start() }
        assertTrue(wait { a.pipes.size == 1 && b.pipes.size == 1 }, "not found")
        val big = Random.nextBytes(StreamHub.MAX_FRAME); val done = CopyOnWriteArrayList<Boolean>()
        a.loop.post { repeat(20) { a.pipes[0].send(big) { done += it } } }
        b.loop.post { b.pipes[0].send(byteArrayOf(1, 2, 3)) { done += it } }
        assertTrue(wait { done.size == 21 && b.frames.size == 20 && a.frames.size == 1 })
        assertTrue(done.all { it }); b.frames.forEach { assertContentEquals(big, it) }
        b.loop.post { lb.stop() }
        assertTrue(wait { a.closed.size == 1 })
        a.loop.post { la.stop() }
    }

    @Test fun `calls that cross leave one link on both sides`() {
        repeat(15) {
            val a = App(); val b = App()
            val la = LanPeers(a.loop, a.hub, Via.LAN, beaconPort = 0, targets = { emptyList() }); val lb = LanPeers(b.loop, b.hub, Via.LAN, beaconPort = 0, targets = { emptyList() })
            a.loop.post { la.start() }; b.loop.post { lb.start() }
            assertTrue(wait { la.port != 0 && lb.port != 0 })
            val me = InetAddress.getLoopbackAddress()
            a.loop.post { la.dial(me, lb.port) }; b.loop.post { lb.dial(me, la.port) }
            assertTrue(wait { a.pipes.size + b.pipes.size + a.closed.size + b.closed.size >= 2 && a.pipes.size == 1 && b.pipes.size == 1 })
            Thread.sleep(150)
            assertEquals(1, a.pipes.size); assertEquals(1, b.pipes.size)
            a.loop.post { a.pipes[0].send(byteArrayOf(9)) {} }
            assertTrue(wait { b.frames.size == 1 })
            a.loop.post { la.stop() }; b.loop.post { lb.stop() }
        }
    }

    @Test fun `strangers and dead links are dropped, unsent frames are reported`() {
        val a = App(); val la = LanPeers(a.loop, a.hub, Via.LAN, beaconPort = 0, targets = { emptyList() })
        a.loop.post { la.start() }; assertTrue(wait { la.port != 0 })
        Socket("127.0.0.1", la.port).use { s -> s.soTimeout = 5000
            val b = ByteArray(100); var n = s.getInputStream().readNBytes(12).size // our hello comes first, before the stranger speaks
            s.getOutputStream().write("GET / HTTP/1.1\r\n\r\n".toByteArray()); while (true) { val r = s.getInputStream().read(b); if (r < 0) break; n += r }; assertEquals(12, n) }
        assertEquals(0, a.pipes.size)
        val s = Socket("127.0.0.1", la.port)
        s.getOutputStream().write("LDS1".toByteArray() + Random.nextBytes(8))
        assertTrue(wait { a.pipes.size == 1 })
        var r: Boolean? = null
        a.loop.post { a.pipes[0].send(ByteArray(10)) { r = it } }
        Thread.sleep(300); assertNull(r, "written is not delivered")
        s.close()
        assertTrue(wait { r == false && a.closed.size == 1 })
        a.loop.post { la.stop() }
    }

    @Test fun `NFC rounds carry a two way stream`() {
        val a = App(); val b = App(); val reader = NfcEnd(); val card = NfcEnd()
        assertTrue(NfcEnd.isSelect(NfcEnd.SELECT))
        a.loop.post { a.hub.adopt(Via.NFC, reader.input, reader.output, { reader.close() }, true) }
        b.loop.post { b.hub.adopt(Via.NFC, card.input, card.output, { card.close() }, false) }
        var rounds = 0; var on = true
        thread { while (on) { try { if (!reader.round { c -> assertTrue(c.size <= 246); rounds++; card.answer(c) }) Thread.sleep(5) } catch (_: java.io.IOException) { break } } }
        assertTrue(wait { a.pipes.size == 1 && b.pipes.size == 1 })
        val x = Random.nextBytes(20_000); val y = Random.nextBytes(3000)
        a.loop.post { a.pipes[0].send(x) {} }; b.loop.post { b.pipes[0].send(y) {} }
        assertTrue(wait { b.frames.size == 1 && a.frames.size == 1 })
        assertContentEquals(x, b.frames[0]); assertContentEquals(y, a.frames[0]); on = false
    }

    @Test fun `bundle and QR series`() {
        val items = List(30) { Bundle.Item((it % 3 + 1).toByte(), Random.nextBytes(Random.nextInt(1, 2000))) }
        val b = Bundle.write(items)
        assertEquals(items.map { it.kind to hex(it.bytes) }, Bundle.read(b)!!.map { it.kind to hex(it.bytes) })
        for (i in b.indices step 97) assertNull(Bundle.read(b.copyOf().also { it[i] = (it[i] + 1).toByte() }))
        val codes = QrSeries.split(b)!!
        assertTrue(codes.all { c -> c.all { it in '0'..'9' || it in 'A'..'Z' } })
        val r = QrSeries.Reader(); var all: ByteArray? = null
        (codes.shuffled() + codes.shuffled()).forEach { r.add(it)?.let { x -> all = x } }
        assertContentEquals(b, all)
    }
}
