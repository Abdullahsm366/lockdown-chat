package chat.lockdown.links.glue

import chat.lockdown.core.*
import chat.lockdown.links.*
import java.io.File
import java.net.InetAddress
import java.nio.file.Files
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.Executors
import kotlin.random.Random
import kotlin.test.*

/** Calls and files between two phones over real sockets, with no server. */
class DirectTest {
    private val t0 = 1_800_000_000_000L
    inner class Phone(name: String, via: String = Via.LAN, /** As 0.6.0 and before. */ old: Boolean = false) {
        val loop = RealLoop(); val store = MemStore(); val me = Identity(Random.nextBytes(32), Random.nextBytes(32)); val card = me.card(name, t0)
        val now = { t0 + loop.now() }
        val engine = Engine(me, store, now)
        val fast = FastGlue(engine, store, { card }, loop, now)
        val hub = StreamHub(loop, fast, seal = if (old) null else LinkSeal)
        val lan = LanPeers(loop, hub, via, beaconPort = 0, targets = { emptyList() })
        val dir: File = Files.createTempDirectory("near").toFile()
        val shelf = Shelf(dir)
        val sound = CopyOnWriteArrayList<ByteArray>(); val pictures = CopyOnWriteArrayList<ByteArray>()
        @Volatile var view: CallView? = null; @Volatile var ended: CallEnd? = null; @Volatile var busy = false
        @Volatile var online = false; val byServer = CopyOnWriteArrayList<Pair<Int, ByteArray>>()
        val named = HashMap<String, FileNote>()
        val route = LiveRoute(fast, now, { online }) { _, p, d -> online.also { if (it) byServer += p to d } }
        val near = NearFiles(fast, shelf, now, loop::post, loop::later, Executors.newSingleThreadExecutor(), object : NearFiles.Host {
            override fun named(to: String, blob: String) = named["$to $blob"]
            override fun busy() = busy
        })
        val calls: Calls = Calls(me, store, now, loop::later, object : Calls.Host {
            override fun live(to: String, priority: Int, data: ByteArray) = route.live(to, priority, data)
            override fun askPath(to: String) {}
            override fun videoBacklog() = view?.let { fast.backlog(it.peerId) } ?: 0
            override fun best() = Level.VIDEO
            override fun changed(v: CallView?) { view = v }
            override fun audio(opus: ByteArray, seq: Long) { sound += opus }
            override fun picture(h264: ByteArray) { pictures += h264 }
            override fun wantWholePicture() {}
            override fun finished(v: CallView) { ended = v.end }
        })
        init { fast.direct = object : FastGlue.Direct {
            override fun onLive(from: String, data: ByteArray) = calls.onLive(from, data)
            override fun onAsk(from: String, blob: String, at: Long, n: Int) = near.onAsk(from, blob, at, n)
            override fun onPart(from: String, blob: String, at: Long, bytes: ByteArray) = near.onPart(from, blob, at, bytes)
            override fun onNone(from: String, blob: String, why: Int) = near.onNone(from, blob, why)
        } }
        fun <T> on(f: () -> T): T = CompletableFuture<T>().also { c -> loop.post { try { c.complete(f()) } catch (e: Throwable) { c.completeExceptionally(e) } } }.get()
    }
    private fun wait(ms: Long = 15_000, f: () -> Boolean): Boolean { val e = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < e) { if (f()) return true; Thread.sleep(10) }; return f() }
    private fun meet(a: Phone, b: Phone) {
        a.on { a.lan.start() }; b.on { b.lan.start() }
        a.on { a.lan.dial(InetAddress.getLoopbackAddress(), b.lan.port) }
        assertTrue(wait { a.on { a.fast.peers().size } == 1 && b.on { b.fast.peers().size } == 1 })
        for ((x, y) in listOf(a to b, b to a)) { x.on { x.store.putCard(y.card); x.engine.accept(y.me.id) } }
    }
    private fun part(p: Phone, blob: String) = File(p.dir, "$blob.part")
    private fun file(p: Phone, to: Phone?, size: Int): FileNote {
        val n = FileNote("a.bin", "application/octet-stream", size.toLong(), Bytes.hex(Random.nextBytes(16)), Random.nextBytes(32).b64(), phone = true)
        val f = File(p.dir, "plain").apply { writeBytes(Random.nextBytes(size)) }
        assertTrue(p.shelf.put(n, f)); if (to != null) p.on { p.named["${to.me.id} ${n.blob}"] = n }
        return n
    }

    @Test fun `a call with sound and pictures, and hanging up`() {
        val a = Phone("a"); val b = Phone("b"); meet(a, b)
        assertTrue(wait { a.on { a.fast.reaches(b.me.id) } && b.on { b.fast.reaches(a.me.id) } })
        a.on { a.calls.dial(b.me.id, true) }
        assertTrue(wait { b.view?.phase == CallPhase.INCOMING && a.view?.phase == CallPhase.RINGING })
        b.on { b.calls.accept(false) }
        assertTrue(wait { a.view?.phase == CallPhase.ACTIVE && b.view?.phase == CallPhase.ACTIVE })
        val picture = byteArrayOf(0, 0, 0, 1, 0x65) + Random.nextBytes(20_000)
        repeat(25) { i -> a.on { a.calls.sendAudio(byteArrayOf(i.toByte(), 1, 2)); a.calls.sendPicture(picture, true) }; b.on { b.calls.sendAudio(byteArrayOf(i.toByte())) }; Thread.sleep(40) }
        assertTrue(wait { b.sound.size == 25 && a.sound.size == 25 }, "sound ${b.sound.size} ${a.sound.size}")
        assertTrue(b.pictures.size >= 20, "pictures ${b.pictures.size}"); assertContentEquals(picture, b.pictures[0])
        assertTrue(wait { a.on { a.fast.backlog(b.me.id) } == 0L }, "video confirmed")
        b.on { b.calls.hangUp() }
        assertTrue(wait { a.ended == CallEnd.HUNG_UP && a.view == null })
        a.on { a.lan.stop() }; b.on { b.lan.stop() }
    }

    @Test fun `a file arrives, continues after a break, and is not given to anyone else`() {
        val a = Phone("a"); val b = Phone("b"); meet(a, b); assertTrue(wait { b.on { b.fast.reaches(a.me.id) } })
        val n = file(a, b, 5_000_000); var end: NearFiles.End? = null
        // It stops half way, as when someone takes it back or walks out
        b.on { b.near.get(a.me.id, n, part(b, n.blob), { it < 2_000_000 }) { end = it } }
        assertTrue(wait { end == NearFiles.End.LATER }); assertTrue(part(b, n.blob).length() in 2_000_000..2_300_000)
        end = null; val from = part(b, n.blob).length(); var first = 0L
        b.on { b.near.get(a.me.id, n, part(b, n.blob), { if (first == 0L) first = it; true }) { end = it } }
        assertTrue(wait { end == NearFiles.End.DONE }); assertTrue(first > from)
        assertTrue(Crypto.checkFile(n.key.unb64()!!, part(b, n.blob)))
        // Not named to b, and not there at all: the same answer
        for (x in listOf(file(a, null, 1000), n.copy(blob = "ab".repeat(16)))) { end = null; b.on { b.near.get(a.me.id, x, part(b, x.blob), { true }) { end = it } }; assertTrue(wait { end == NearFiles.End.GONE }) }
        // While a call is on
        a.busy = true
        end = null; b.on { b.near.get(a.me.id, n.copy(blob = "cd".repeat(16)), part(b, "cd".repeat(16)), { true }) { end = it } }; assertTrue(wait { end == NearFiles.End.GONE }, "a call is nobody's business")
        end = null; val m = file(a, b, 1000)
        b.on { b.near.get(a.me.id, m, part(b, m.blob), { true }) { end = it } }; assertTrue(wait { end == NearFiles.End.LATER }); assertFalse(part(b, m.blob).exists())
        // Parts nobody asked for are not written
        a.on { a.fast.part(b.me.id, m.blob, 0, ByteArray(100)) }; Thread.sleep(200); assertFalse(part(b, m.blob).exists())
        a.on { a.lan.stop() }; b.on { b.lan.stop() }
    }

    @Test fun `sound does not wait behind a file`() {
        val a = Phone("a"); val b = Phone("b"); meet(a, b); assertTrue(wait { a.on { a.fast.reaches(b.me.id) } && b.on { b.fast.reaches(a.me.id) } })
        val got = CopyOnWriteArrayList<Long>()
        b.fast.direct = object : FastGlue.Direct {
            override fun onLive(from: String, data: ByteArray) { got += System.nanoTime() }
            override fun onAsk(from: String, blob: String, at: Long, n: Int) {}
            override fun onPart(from: String, blob: String, at: Long, bytes: ByteArray) {}
            override fun onNone(from: String, blob: String, why: Int) {}
        }
        var late = 0L
        repeat(50) { i -> a.on { repeat(16) { a.fast.part(b.me.id, "ab".repeat(16), 0, ByteArray(NearFiles.PART)) } }
            val t = System.nanoTime(); a.on { a.fast.live(b.me.id, 1, ByteArray(100) { 1 }) }; assertTrue(wait { got.size == i + 1 }); late = maxOf(late, got[i] - t) }
        println("sound behind a file waited at most ${late / 1_000_000} ms"); assertTrue(late < 400_000_000)
        a.on { a.lan.stop() }; b.on { b.lan.stop() }
    }

    @Test fun `a flood of questions is slowed down, and blocking ends the link`() {
        val a = Phone("a"); val b = Phone("b"); meet(a, b); assertTrue(wait { b.on { b.fast.reaches(a.me.id) } && a.on { a.fast.reaches(b.me.id) } })
        val asked = java.util.concurrent.atomic.AtomicInteger(); val d = a.fast.direct!!
        a.fast.direct = object : FastGlue.Direct by d { override fun onAsk(from: String, blob: String, at: Long, n: Int) { asked.incrementAndGet(); d.onAsk(from, blob, at, n) } }
        val end = System.currentTimeMillis() + 2000
        while (System.currentTimeMillis() < end) { b.on { repeat(200) { b.fast.ask(a.me.id, "ab".repeat(16), 0, 1) } }; Thread.sleep(5) }
        assertTrue(asked.get() in 256..1024, "${asked.get()} questions in two seconds")
        a.on { a.fast.drop(b.me.id) }; assertTrue(wait { a.on { a.fast.peers().isEmpty() } && b.on { b.fast.peers().isEmpty() } })
        a.on { a.lan.stop() }; b.on { b.lan.stop() }
    }

    @Test fun `with an older app only messages pass, in both directions`() {
        for (newCalls in listOf(true, false)) {
            val n = Phone("new"); val o = Phone("old", old = true)
            if (newCalls) meet(n, o) else meet(o, n)
            n.on { n.engine.sendText(o.me.id, "one") }; o.on { o.engine.sendText(n.me.id, "two") }
            assertTrue(wait { o.store.msgs.values.any { it.text == "one" } && n.store.msgs.values.any { it.text == "two" } })
            assertFalse(n.on { n.fast.reaches(o.me.id) }); assertFalse(o.on { o.fast.reaches(n.me.id) })
            assertFalse(n.on { n.fast.live(o.me.id, 1, ByteArray(30)) })
            n.on { n.lan.stop() }; o.on { o.lan.stop() }
        }
    }

    /** Copies bytes between two sockets and keeps them. */
    private fun wire(to: Int, seen: java.io.ByteArrayOutputStream): Int {
        val s = java.net.ServerSocket(0)
        kotlin.concurrent.thread(isDaemon = true) { val x = s.accept(); val y = java.net.Socket("127.0.0.1", to)
            for ((i, o) in listOf(x to y, y to x)) kotlin.concurrent.thread(isDaemon = true) { try { val b = ByteArray(8192); while (true) { val n = i.getInputStream().read(b); if (n < 0) break; synchronized(seen) { seen.write(b, 0, n) }; o.getOutputStream().write(b, 0, n) } } catch (_: java.io.IOException) {} } }
        return s.localPort
    }
    private fun ByteArray.holds(x: ByteArray) = (0..size - x.size).any { i -> x.indices.all { this[i + it] == x[it] } }

    @Test fun `who listens on the network sees no names or keys`() {
        val a = Phone("Anna-name"); val b = Phone("Bob-name"); val seen = java.io.ByteArrayOutputStream()
        a.on { a.lan.start() }; b.on { b.lan.start() }
        val port = wire(b.lan.port, seen); a.on { a.lan.dial(InetAddress.getLoopbackAddress(), port) }
        assertTrue(wait { a.on { a.fast.reaches(b.me.id) } && b.on { b.fast.reaches(a.me.id) } })
        a.on { a.store.putCard(b.card); a.engine.accept(b.me.id); a.engine.sendText(b.me.id, "x") }; assertTrue(wait { b.store.msgs.isNotEmpty() })
        val all = synchronized(seen) { seen.toByteArray() }; assertTrue(all.size > 5000)
        for (p in listOf(a, b)) { assertFalse(all.holds(Bytes.unhex(p.me.id))); assertFalse(all.holds(p.card.name.toByteArray())); assertFalse(all.holds(p.card.signKey.toByteArray())) }
    }

    @Test fun `someone in the middle who seals both sides is found out`() {
        val a = Phone("a"); val b = Phone("b"); a.on { a.lan.start() }; b.on { b.lan.start() }
        // Two links of its own, and every frame passed on as it is
        val loop = RealLoop(); val pipes = CopyOnWriteArrayList<Pipe>(); val early = HashMap<Pipe, ArrayList<ByteArray>>(); var passed = 0
        fun other(p: Pipe) = pipes.firstOrNull { it !== p }
        val hub = StreamHub(loop, { p -> pipes += p; other(p)?.let { o -> early.remove(o)?.forEach { p.send(it) {} } }
            object : PipeEvents { override fun onFrame(frame: ByteArray) { passed++; other(p)?.send(frame) {} ?: early.getOrPut(p) { ArrayList() }.add(frame) }; override fun onClosed() { other(p)?.close() } } }, seal = LinkSeal)
        val m = LanPeers(loop, hub, Via.LAN, beaconPort = 0, targets = { emptyList() })
        loop.post { m.start(); m.dial(InetAddress.getLoopbackAddress(), b.lan.port) }
        assertTrue(wait { m.port != 0 }); a.on { a.lan.dial(InetAddress.getLoopbackAddress(), m.port) }
        assertTrue(wait { pipes.size == 2 && passed >= 3 }); Thread.sleep(700)
        assertTrue(a.on { a.fast.peers().isEmpty() } && b.on { b.fast.peers().isEmpty() }, "the signature is for another link")
    }

    @Test fun `two people may give their files the same name`() {
        val blob = "ab".repeat(16); val key = ByteArray(32).b64()
        fun note(from: String) = FileNote.received(FileNote("x", "a/b", 5, blob, key, phone = true).toJson().put("src", "cd".repeat(16)), from, true)!!
        assertNotEquals(note("a").blob, note("b").blob); assertEquals(blob, note("a").src)
        val room = FileNote.received(FileNote("x", "a/b", 5, blob, key, phone = true).toJson(), "a", false)!!
        assertFalse(room.phone); assertEquals("", room.src); assertEquals(note("a"), FileNote.fromText(note("a").toText()))
    }

    /** The same bytes on every platform. Written to build/direct-vector.json */
    @Test fun `vector of the sealed link`() {
        val seed = ByteArray(32) { it.toByte() }; val hellos = "LDS1".toByteArray() + ByteArray(8) { 0x11 } + "LDS1".toByteArray() + ByteArray(8) { 0x22 }
        val o = LinkSeal.from(seed); val (answer, host) = LinkSeal.answer(o.key, hellos)!!; val caller = o.finish(answer, hellos)!!
        assertContentEquals(host.channel, caller.channel); assertContentEquals(host.caller, caller.caller); assertContentEquals(host.host, caller.host); assertFalse(caller.caller.contentEquals(caller.host))
        assertFalse(o.finish(answer.copyOf().also { it[5] = (it[5] + 1).toByte() }, hellos)?.caller.contentEquals(caller.caller)); assertNull(LinkSeal.answer(ByteArray(10), hellos))
        fun sealed(n: Long, kind: Byte, body: ByteArray): String { val head = byteArrayOf(10) + Bytes.u32(body.size + 17L)
            return Bytes.hex(head + javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").run { init(1, javax.crypto.spec.SecretKeySpec(caller.caller, "AES"), javax.crypto.spec.GCMParameterSpec(128, ByteArray(4) + Bytes.u64(n))); updateAAD(head); doFinal(byteArrayOf(kind) + body) }) }
        val live = byteArrayOf(1) + "sound".toByteArray(); val ask = Bytes.unhex("ab".repeat(16)) + Bytes.u64(65536) + Bytes.u32(65536)
        File("build/direct-vector.json").writeText(org.json.JSONObject().put("callerSeed", Bytes.hex(seed)).put("callerKey", Bytes.hex(o.key)).put("callerHello", Bytes.hex(hellos.copyOf(12))).put("hostHello", Bytes.hex(hellos.copyOfRange(12, 24)))
            .put("answer", Bytes.hex(answer)).put("channel", Bytes.hex(caller.channel)).put("callerWrites", Bytes.hex(caller.caller)).put("hostWrites", Bytes.hex(caller.host))
            .put("authText", String(PeerSession.challenge(ByteArray(32) { 0x33 }, caller.channel))).put("records", org.json.JSONArray(listOf(
                org.json.JSONObject().put("n", 0).put("kind", 3).put("content", Bytes.hex(live)).put("sealed", sealed(0, 3, live)), org.json.JSONObject().put("n", 1).put("kind", 5).put("content", Bytes.hex(ask)).put("sealed", sealed(1, 5, ask))))).toString(1))
    }

    @Test fun `Bluetooth links do not offer calls`() {
        val a = Phone("a", Via.BT_CLASSIC); val b = Phone("b", Via.BT_CLASSIC); meet(a, b); Thread.sleep(300)
        assertFalse(a.on { a.fast.reaches(b.me.id) }); assertFalse(a.on { a.fast.live(b.me.id, 1, ByteArray(20)) })
    }

    @Test fun `a silent direct link gives way to the server, reports go both ways`() {
        var t = 100_000L; var reach = true; var heard = t; val near = ArrayList<Int>(); val server = ArrayList<Int>(); var online = true
        val n = object : Near {
            override fun reaches(id: String) = reach; override fun heard(id: String) = heard
            override fun live(to: String, priority: Int, data: ByteArray) = reach.also { if (it) near += data[0].toInt() }
            override fun backlog(id: String) = 0L; override fun ask(to: String, blob: String, from: Long, n: Int) = false
            override fun part(to: String, blob: String, from: Long, bytes: ByteArray) = false; override fun none(to: String, blob: String, why: Int) = false
        }
        val r = LiveRoute(n, { t }, { online }) { _, _, d -> online.also { if (it) server += d[0].toInt() } }
        fun sent(p: Int, kind: Int): String { near.clear(); server.clear(); assertTrue(r.live("x", p, byteArrayOf(kind.toByte()))); return "${near.size}${server.size}" }
        assertEquals("11", sent(0, 0)); assertEquals("10", sent(1, 1)); assertEquals("11", sent(1, 3))
        repeat(4) { t += 1000; sent(1, 1) }
        assertEquals("01", sent(1, 1), "silent for too long"); assertEquals("11", sent(1, 3))
        heard = t; assertEquals("01", sent(2, 2), "it stays for a while")
        repeat(10) { t += 1000; heard = t; sent(1, 1) }; t += 1000; heard = t; assertEquals("10", sent(2, 2), "and comes back")
        t += 10_000; online = false; assertEquals("10", sent(1, 1), "nothing better"); reach = false; assertFalse(r.live("x", 1, byteArrayOf(1)))
    }
}
