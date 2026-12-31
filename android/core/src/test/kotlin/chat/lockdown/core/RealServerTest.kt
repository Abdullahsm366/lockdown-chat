package chat.lockdown.core

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Against the real server binary. Runs only when LOCKDOWN_SERVER is set to its path. */
class RealServerTest {
    private val bin = System.getenv("LOCKDOWN_SERVER")
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var proc: Process? = null
    private val port = 17443
    private val dir = File.createTempFile("lds", "").apply { delete(); mkdirs() }

    private fun startServer() {
        proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "17480", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        repeat(100) { try { java.net.Socket("127.0.0.1", port).close(); return } catch (_: java.io.IOException) { Thread.sleep(100) } }
        fail("server did not start: " + File(dir, "log.txt").readText())
    }

    @AfterTest fun end() { proc?.destroy(); exec.shutdownNow() }

    private class Cursors : ServerCursors {
        val m = HashMap<String, Long>(); var kept: String? = null
        override fun keptFp(serverId: String) = kept
        override fun cursor(serverId: String, kind: String) = m["$serverId/$kind"] ?: 0
        override fun setCursor(serverId: String, kind: String, seq: Long) { m["$serverId/$kind"] = seq }
    }

    private inner class P(val name: String) {
        val store = MemStore(); val me = Identity.generate(); var card = me.card(name, System.currentTimeMillis())
        val engine = Engine(me, store, System::currentTimeMillis); val cur = Cursors()
        @Volatile var ready = false; @Volatile var fp = ""; @Volatile var closed: String? = null; val notices = ArrayList<String>()
        @Volatile var online = emptySet<String>()
        var client: ServerClient? = null
        fun connect(info: ServerInfo = ServerInfo("127.0.0.1", port)) = on {
            ready = false; closed = null
            client = ServerClient(engine, store, cur, info, { card }, System::currentTimeMillis, { exec.execute(it) }, { ms, b -> exec.schedule(b, ms, TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
                override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { this@P.fp = fp; ready = true }
                override fun onPresence(online: Set<String>) { this@P.online = online.toSet() }
                override fun onNotice(code: String) { notices += code }
                override fun onClosed(code: String?, retry: Boolean) { closed = code; ready = false }
            }).also { it.connect() }
        }
        fun texts(c: String) = on { store.msgs.values.filter { it.chatId == c && (!it.mine || c == ROOM_CHAT) }.map { it.text } }
        fun status(m: ChatMessage) = on { store.msgs[m.key]!!.status }
    }

    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun await(what: String, c: () -> Boolean) { repeat(150) { if (c()) return; Thread.sleep(100) }; fail("did not happen: $what") }

    @Test fun messagesRoomOfflineAndPinning() {
        if (bin == null) return println("skipped: no server")
        startServer()
        val a = P("Sara"); val b = P("Badr")
        a.connect(); b.connect()
        await("both connected") { a.ready && b.ready }
        await("cards arrive") { on { a.store.card(b.me.id) != null && b.store.card(a.me.id) != null } }
        await("presence") { b.me.id in a.online && a.me.id !in a.online }
        val m = on { a.engine.sendText(b.me.id, "hello")!! }
        await("private message") { b.texts(a.me.id) == listOf("hello") }
        await("receipt") { a.status(m) == Status.DELIVERED }
        on { b.engine.sendText(ROOM_CHAT, "good morning") }
        await("room") { a.texts(ROOM_CHAT) == listOf("good morning") }

        on { b.client!!.close() }
        val later = on { a.engine.sendText(b.me.id, "while away")!! }
        await("stored on server") { a.status(later) == Status.ON_WAY }
        b.connect(); await("after return") { b.texts(a.me.id) == listOf("hello", "while away") && a.status(later) == Status.DELIVERED }

        // A server whose certificate differs from the saved one
        on { b.client!!.close() }; b.connect(ServerInfo("127.0.0.1", port, fp = "00".repeat(32)))
        await("certificate refused") { b.closed == "fingerprint_changed" }
        // The same server by address alone, while another certificate is kept for its name: an impostor looks just like this
        b.cur.kept = "00".repeat(32); b.connect(); await("impostor refused") { b.closed == "fingerprint_changed" }
        b.connect(ServerInfo("127.0.0.1", port, fp = b.fp, trusted = true)); await("its code was scanned again") { b.ready }; b.cur.kept = b.fp
        on { b.client!!.close() }; b.connect(); await("known certificate") { b.ready }
        // What was uploaded before is not uploaded again
        on { a.client!!.close() }; a.connect(); await("reconnected") { a.ready }
        Thread.sleep(500); assertEquals(1, b.texts(ROOM_CHAT).size); assertTrue(a.notices.isEmpty(), "${a.notices}")
    }

    @Test fun courierServesPersonOutsideWifi() {
        if (bin == null) return println("skipped: no server")
        startServer()
        val inside = P("inside"); val courier = P("courier"); val outside = P("outside")
        inside.connect(); courier.connect(); await("connected") { inside.ready && courier.ready }
        // A channel standing in for Bluetooth between the courier and someone out of range
        lateinit var s1: PeerSession; lateinit var s2: PeerSession
        s1 = PeerSession(courier.engine, courier.store, { courier.card }, System::currentTimeMillis, "ble", { f, d -> exec.execute { s2.onFrame(f); d(true) } })
        s2 = PeerSession(outside.engine, outside.store, { outside.card }, System::currentTimeMillis, "ble", { f, d -> exec.execute { s1.onFrame(f); d(true) } })
        on { s1.start(); s2.start() }
        await("the outside person's card arrives inside") { on { inside.store.card(outside.me.id) != null } }
        on { outside.engine.learnCard(inside.card) }
        val up = on { outside.engine.sendText(inside.me.id, "I am outside")!! }
        await("up") { inside.texts(outside.me.id) == listOf("I am outside") }
        await("receipt comes back up") { outside.status(up) == Status.DELIVERED }
        val down = on { inside.engine.sendText(outside.me.id, "got it")!! }
        await("down") { outside.texts(inside.me.id) == listOf("got it") }
        await("receipt down") { inside.status(down) == Status.DELIVERED }
        on { inside.engine.sendText(ROOM_CHAT, "to the neighbourhood") }
        await("room out of range") { outside.texts(ROOM_CHAT) == listOf("to the neighbourhood") }
        assertTrue(on { courier.store.msgs.values.none { it.chatId != ROOM_CHAT } }, "the courier cannot read private messages")
        assertTrue(courier.notices.isEmpty(), "${courier.notices}")
    }

    /** LOCKDOWN_OLD_SERVER is a version before 0.4.3, which cannot tie the sign-in to its certificate. */
    @Test fun anOldServerNeedsAKnownCertificate() {
        val old = System.getenv("LOCKDOWN_OLD_SERVER") ?: return println("skipped: no old server")
        proc = ProcessBuilder(old, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "17480", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        for (i in 0..100) try { java.net.Socket("127.0.0.1", port).close(); break } catch (_: java.io.IOException) { Thread.sleep(100) }
        val a = P("Sara"); a.connect(); await("refused") { a.closed == "old_server" }
        val fp = Regex("fp=([0-9a-f]{64})").find(File(dir, "log.txt").readText())!!.groupValues[1]
        a.connect(ServerInfo("127.0.0.1", port, fp = fp)); await("still refused") { a.closed == "old_server" }
        a.connect(ServerInfo("127.0.0.1", port, fp = fp, trusted = true)); await("joins") { a.ready }
    }
}
