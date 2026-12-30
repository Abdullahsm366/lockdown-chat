package chat.lockdown.core

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** A call in real time through the real server, with sound and pictures at their true pace. Needs LOCKDOWN_SERVER. */
class LiveCallTest {
    private val dir = File.createTempFile("call", "").apply { delete(); mkdirs() }
    private var proc: Process? = null
    private val phones = ArrayList<P>()
    @AfterTest fun end() { phones.forEach { it.exec.shutdownNow() }; proc?.destroy() }
    private fun await(what: String, c: () -> Boolean) { repeat(200) { if (c()) return; Thread.sleep(50) }; fail("did not happen: $what") }

    private inner class P(name: String) : Calls.Host {
        /** Each phone has one engine thread of its own, as the app does. */
        val exec = Executors.newSingleThreadScheduledExecutor()
        fun post(b: () -> Unit) { try { exec.execute(b) } catch (_: java.util.concurrent.RejectedExecutionException) {} }
        fun later(ms: Long, b: () -> Unit) { try { exec.schedule(b, ms, TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.RejectedExecutionException) {} }
        fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
        val store = MemStore(); val me = Identity.generate(); val card = me.card(name, System.currentTimeMillis())
        val engine = Engine(me, store, System::currentTimeMillis); val calls = Calls(me, store, System::currentTimeMillis, ::later, this)
        var client: ServerClient? = null
        @Volatile var view: CallView? = null; @Volatile var heard = 0; @Volatile var seen = 0; val levels = java.util.concurrent.CopyOnWriteArrayList<Level>()
        private val cursors = object : ServerCursors { val m = HashMap<String, Long>(); override fun cursor(serverId: String, kind: String) = m[serverId + kind] ?: 0; override fun setCursor(serverId: String, kind: String, seq: Long) { m[serverId + kind] = seq } }
        fun connect() = on { client = ServerClient(engine, store, cursors, ServerInfo("127.0.0.1", 17643), { card }, System::currentTimeMillis, ::post, ::later, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) {}
            override fun onPresence(online: Set<String>) {}
            override fun onNotice(code: String) {}
            override fun onLive(from: String, data: ByteArray) = calls.onLive(from, data)
            override fun onClosed(code: String?, retry: Boolean) {}
        }).also { it.connect() } }
        override fun live(to: String, priority: Int, data: ByteArray) = client!!.live(to, priority, data)
        override fun askPath(to: String) { client!!.askPath(to) }
        override fun videoBacklog() = client!!.videoBacklog
        override fun best() = Level.VIDEO
        override fun changed(v: CallView?) { view = v; if (v?.phase == CallPhase.ACTIVE && levels.lastOrNull() != v.level) levels += v.level }
        override fun audio(opus: ByteArray, seq: Long) { heard++ }
        override fun picture(h264: ByteArray) { seen++ }
        override fun wantWholePicture() {}
        override fun finished(v: CallView) {}
    }

    @Test fun holdsVideoForHalfAMinute() {
        val bin = System.getenv("LOCKDOWN_SERVER") ?: return println("skipped: no server")
        proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "17643", "-port", "17680", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        for (i in 0..100) try { java.net.Socket("127.0.0.1", 17643).close(); break } catch (_: java.io.IOException) { Thread.sleep(100) }
        val a = P("Sara"); val b = P("Badr"); phones += a; phones += b; a.connect(); b.connect()
        await("cards") { a.on { a.store.card(b.me.id) != null } && b.on { b.store.card(a.me.id) != null } }
        a.post { a.calls.dial(b.me.id, true) }; await("rings") { b.view?.phase == CallPhase.INCOMING }
        b.post { b.calls.accept(false) }; await("answered") { a.view?.phase == CallPhase.ACTIVE && b.view?.phase == CallPhase.ACTIVE }
        val pace = Executors.newScheduledThreadPool(1); var n = 0
        pace.scheduleAtFixedRate({ for (p in phones) p.post { p.calls.sendAudio(ByteArray(120)) } }, 0, 40, TimeUnit.MILLISECONDS)
        pace.scheduleAtFixedRate({ val whole = n++ % 30 == 0; for (p in phones) p.post { p.calls.sendPicture(byteArrayOf(0, 0, 0, 1, if (whole) 0x65 else 0x41) + ByteArray(if (whole) 20_000 else 2000), whole) } }, 0, 66, TimeUnit.MILLISECONDS)
        Thread.sleep(30_000); pace.shutdownNow()
        println("LIVE levels ${a.levels} ${b.levels}, heard ${a.heard} ${b.heard}, seen ${a.seen} ${b.seen}, route ${a.view?.route}")
        for (p in phones) { assertEquals(listOf(Level.VIDEO), p.levels.toList()); assertTrue(p.heard > 700, "${p.heard}"); assertTrue(p.seen > 400, "${p.seen}") }
    }
}
