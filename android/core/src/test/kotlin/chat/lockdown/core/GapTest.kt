package chat.lockdown.core
import java.io.File
import java.util.concurrent.*
import kotlin.test.*
import org.json.JSONObject
class Bind(val ip: String) : javax.net.SocketFactory() {
    override fun createSocket() = java.net.Socket().also { it.bind(java.net.InetSocketAddress(ip, 0)) }
    override fun createSocket(h: String?, p: Int) = createSocket().also { it.connect(java.net.InetSocketAddress(h, p)) }
    override fun createSocket(h: String?, p: Int, l: java.net.InetAddress?, lp: Int) = createSocket(h, p)
    override fun createSocket(h: java.net.InetAddress?, p: Int) = createSocket().also { it.connect(java.net.InetSocketAddress(h, p)) }
    override fun createSocket(h: java.net.InetAddress?, p: Int, l: java.net.InetAddress?, lp: Int) = createSocket(h, p)
}
/** Cases found by the architecture review, against the real server. */
class GapTest {
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private val procs = ArrayList<Process>()
    private fun server(port: Int): File? {
        if (System.getenv("LOCKDOWN_SERVER") == null) return null
        val dir = File.createTempFile("lds", "").apply { delete(); mkdirs() }
        procs += ProcessBuilder(System.getenv("LOCKDOWN_SERVER"), "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "${port + 100}", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        repeat(100) { try { java.net.Socket("127.0.0.1", port).close(); return dir } catch (_: java.io.IOException) { Thread.sleep(100) } }
        fail("no server")
    }
    @AfterTest fun end() { procs.forEach { it.destroy() }; exec.shutdownNow() }
    private class Cur : ServerCursors { val m = HashMap<String, Long>(); override fun cursor(serverId: String, kind: String) = m["$serverId/$kind"] ?: 0; override fun setCursor(serverId: String, kind: String, seq: Long) { m["$serverId/$kind"] = seq } }
    private inner class P(name: String, val port: Int, var skew: Long = 0, val src: String? = null) {
        val now = { System.currentTimeMillis() + skew }
        val store = MemStore(); val me = Identity.generate(); val card = me.card(name, now()); val engine = Engine(me, store, now)
        @Volatile var ready = false; @Volatile var serverTime = 0L; @Volatile var closed: String? = null; val notices = CopyOnWriteArrayList<String>(); var client: ServerClient? = null
        fun connect() = on { client = ServerClient(engine, store, Cur(), ServerInfo("127.0.0.1", port), { card }, now, { exec.execute(it) }, { ms, b -> exec.schedule(b, ms, TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { ready = true }
            override fun onPresence(online: Set<String>) {}
            override fun onNotice(code: String) { notices += code }
            override fun onServerTime(ms: Long) { serverTime = ms }
            override fun onClosed(code: String?, retry: Boolean) { closed = "$code retry=$retry" }
        }, src?.let { Bind(it) }).also { it.connect() } }
    }
    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun until(ms: Int, c: () -> Boolean): Boolean { repeat(ms / 100) { if (c()) return true; Thread.sleep(100) }; return c() }

    @Test fun moreThanFiftyMembers() {
        server(18443) ?: return
        fun probe(tag: String, least: Int) { val x = P("probe", 18443, 0, "127.0.0.9"); x.connect(); until(5000) { x.closed != null || on { x.store.cards.size >= least } }; assertTrue(x.ready && x.closed == null, "$tag: ${x.closed}"); on { assertTrue(x.store.cards.size >= least, "$tag: ${x.store.cards.size}") }; on { x.client!!.close() } }
        (1..45).forEach { i -> val p = P("p$i", 18443, 0, "127.0.0.${2 + i % 3}"); p.connect(); check(until(5000) { p.ready }) { "${p.closed}" }; on { p.client!!.close() } }
        probe("46 members", 45)
        (46..60).forEach { i -> val p = P("p$i", 18443, 0, "127.0.0.${2 + i % 3}"); p.connect(); until(5000) { p.ready }; on { p.client!!.close() } }
        probe("62 members", 60)
    }
    @Test fun unknownKindGetsReceiptAndIsNamed() {
        server(18444) ?: return
        val a = P("a", 18444); val b = P("b", 18444); a.connect(); b.connect()
        until(8000) { on { a.store.card(b.me.id) != null && b.store.card(a.me.id) != null } }
        val plain = JSONObject().put("k", "hologram").put("name", "x.jpg").put("mime", "image/jpeg").put("size", 5).put("blob", "0".repeat(32)).put("key", ByteArray(32).b64()).toString().toByteArray()
        val env = Envelope.private(a.me, b.card, plain, System.currentTimeMillis(), Engine.TTL)
        val key = env.dedupeKey
        on { a.store.addMessage(ChatMessage(key, b.me.id, a.me.id, true, "file", env.createdMs, Status.SAVED, "")); val c = Carried(env, 7, true, env.createdMs + 86400000); a.store.putCarried(c); a.client!!.offer(c) }
        until(8000) { a.store.msgs[key]!!.status == Status.DELIVERED }
        assertEquals(Status.DELIVERED, a.store.msgs[key]!!.status); assertEquals(listOf(Engine.UNSUPPORTED), on { b.store.msgs.values.map { it.text } })
    }
    @Test fun slowReceiverClockLosesMessage() {
        server(18445) ?: return
        val a = P("a", 18445); val b = P("b", 18445, -2 * Engine.DAY); a.connect(); b.connect()
        until(8000) { on { a.store.card(b.me.id) != null && b.store.card(a.me.id) != null } }
        val m = on { a.engine.sendText(b.me.id, "hi")!! }
        Thread.sleep(3000)
        val b2 = ServerClient(b.engine, b.store, Cur(), ServerInfo("127.0.0.1", 18445), { b.card }, System::currentTimeMillis, { exec.execute(it) }, { ms, x -> exec.schedule(x, ms, TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) {}
            override fun onPresence(online: Set<String>) {}; override fun onNotice(code: String) {}; override fun onClosed(code: String?, retry: Boolean) {} })
        on { b.client!!.close(); assertTrue(b.store.msgs.isEmpty()); b.skew = 0; b2.connect() }; Thread.sleep(3000)
        assertEquals(listOf("hi"), on { b.store.msgs.values.map { it.text } })
    }
    @Test fun fastPhoneOrSlowServer() {
        server(18446) ?: return
        val a = P("a", 18446, 2 * Engine.DAY); val b = P("b", 18446); a.connect(); b.connect()
        until(8000) { on { a.store.card(b.me.id) != null } }
        val m = on { a.engine.sendText(b.me.id, "hi")!! }; Thread.sleep(2000)
        assertEquals(Status.SAVED, a.store.msgs[m.key]!!.status); assertTrue("bad_time" in a.notices); assertTrue(kotlin.math.abs(a.serverTime - System.currentTimeMillis()) < 5000)
    }
}
