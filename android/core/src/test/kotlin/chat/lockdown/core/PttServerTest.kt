package chat.lockdown.core

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Push-to-talk through the real server. Runs only when LOCKDOWN_SERVER is set to its path. */
class PttServerTest {
    private val bin = System.getenv("LOCKDOWN_SERVER")
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var proc: Process? = null
    private val port = 17543
    private val dir = File.createTempFile("ldp", "").apply { delete(); mkdirs() }
    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun await(what: String, c: () -> Boolean) { repeat(150) { if (c()) return; Thread.sleep(100) }; fail("did not happen: $what") }
    @AfterTest fun end() { proc?.destroy(); exec.shutdownNow() }

    private inner class P(name: String) : ServerCursors, Ptt.Host {
        val store = MemStore(); val me = Identity.generate(); val card = me.card(name, System.currentTimeMillis())
        val engine = Engine(me, store, System::currentTimeMillis); val seqs = HashMap<String, Long>()
        override fun cursor(serverId: String, kind: String) = seqs["$serverId/$kind"] ?: 0
        override fun setCursor(serverId: String, kind: String, seq: Long) { seqs["$serverId/$kind"] = seq }
        @Volatile var ready = false; @Volatile var allow = true; var client: ServerClient? = null
        val ptt = Ptt(me, store, System::currentTimeMillis, ::later, this)
        val heard = ArrayList<Pair<Int, Long>>(); val verdicts = ArrayList<Ptt.Heard>(); @Volatile var offline = 0
        fun later(ms: Long, b: () -> Unit) { if (!exec.isShutdown) exec.schedule(b, ms, TimeUnit.MILLISECONDS) }
        init { engine.onVoice = { m, id -> ptt.onClip(m.senderId, id, VoiceClip.unpack(store.media[m.key]!!)!!.sumOf(::opusMs)) { verdicts += it } } }
        override fun live(to: String, priority: Int, data: ByteArray) = client?.live(to, priority, data) == true
        override fun inCall() = false
        override fun allowed(from: String) = allow
        override fun soundBusy() = false
        override fun stopPlaying() {}
        override fun changed() {}
        override fun play(q: PttQueue) { fun step() { val s = q.next(); if (s.kind == PttQueue.Kind.PLAY) heard += (s.packet!![1].toInt() and 0xff) to System.nanoTime() / 1_000_000; if (s.kind == PttQueue.Kind.END) ptt.played(q, true) else later(40, ::step) }; step() }
        fun connect() = on { client = ServerClient(engine, store, this, ServerInfo("127.0.0.1", port), { card }, System::currentTimeMillis, { if (!exec.isShutdown) exec.execute(it) }, ::later, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { ready = true }
            override fun onPresence(online: Set<String>) {}
            override fun onNotice(code: String) {}
            override fun onClosed(code: String?, retry: Boolean) { ready = false }
            override fun onLive(from: String, data: ByteArray) { ptt.onLive(from, data) }
            override fun onNotOnline(to: String?) { offline++; ptt.onNotOnline(to) }
        }).also { it.connect() } }
        /** Speaks for [n] packets of 40 ms, then sends the recording. @return when the first word was said */
        fun talk(to: P, n: Int): Long {
            val said = ArrayList<ByteArray>(); val id = on { ptt.hold(); ptt.begin(to.me.id)!! }; val t = System.nanoTime() / 1_000_000
            repeat(n) { i -> val p = byteArrayOf(0x79, i.toByte()) + ByteArray(80); said += p; on { ptt.frame(p) }; Thread.sleep(40) }
            on { ptt.release(); engine.sendVoice(to.me.id, n * 40, VoiceClip.pack(said), id) }
            return t
        }
    }

    @Test fun talksThroughTheServer() {
        if (bin == null) return println("skipped: no server")
        proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "17580", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        await("server") { try { java.net.Socket("127.0.0.1", port).close(); true } catch (_: java.io.IOException) { false } }
        val a = P("Sara"); val b = P("Badr"); a.connect(); b.connect()
        await("cards") { a.ready && b.ready && on { a.store.card(b.me.id) != null && b.store.card(a.me.id) != null } }
        val t = a.talk(b, 75)
        await("verdict") { on { b.verdicts.size == 1 } }
        assertEquals((0 until 75).toList(), on { b.heard.map { it.first } }); assertEquals(Ptt.Heard.ALL, b.verdicts[0])
        println("first word heard after ${b.heard[0].second - t} ms, of which ${PttQueue.START * 40} are collected before playing")
        assertTrue(b.heard[0].second - t < 1000)
        // Not allowed: silence, and the message still comes
        b.allow = false; a.talk(b, 30); await("message") { on { b.verdicts.size == 2 } }
        assertEquals(75, b.heard.size); assertEquals(Ptt.Heard.NONE, b.verdicts[1])
        // Away: the server says so, and the message waits for the return
        b.allow = true; on { b.client!!.close() }; Thread.sleep(300); a.talk(b, 30); await("not online") { a.offline > 0 }
        assertFalse(on { a.ptt.view.live }); b.connect(); await("message after return") { on { b.verdicts.size == 3 } }
        assertEquals(75, b.heard.size); assertEquals(Ptt.Heard.NONE, b.verdicts[2])
    }
}
