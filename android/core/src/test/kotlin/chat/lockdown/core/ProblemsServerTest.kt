package chat.lockdown.core

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** A report through a real server that takes them. Runs only when LOCKDOWN_SERVER_REPORTS is set to its path. An older one in LOCKDOWN_SERVER_DEVICES must get nothing. */
class ProblemsServerTest {
    private val exec = Executors.newSingleThreadScheduledExecutor(); private var proc: Process? = null; private val port = 18243
    private val dir = File.createTempFile("ldr", "").apply { delete(); mkdirs() }
    private fun startServer(bin: String) {
        proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "18280", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        repeat(100) { try { java.net.Socket("127.0.0.1", port).close(); return } catch (_: java.io.IOException) { Thread.sleep(100) } }
        fail("server did not start: " + File(dir, "log.txt").readText())
    }
    @AfterTest fun end() { proc?.destroy(); exec.shutdownNow(); dir.deleteRecursively() }
    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun await(what: String, c: () -> Boolean) { repeat(150) { if (on(c)) return; Thread.sleep(100) }; fail("did not happen: $what") }

    private inner class P {
        val me = Identity.generate(); val store = MemStore(); val engine = Engine(me, store, System::currentTimeMillis); val card = me.card("Sara", System.currentTimeMillis())
        val kv = HashMap<String, String>(); val journal = Journal(File(dir, "j-${me.id.take(8)}"), Maker("android", "0.9.0", "11", "Android 16", "Google Pixel 9", "arm64"), System::currentTimeMillis)
        val reports = Reports(journal, Maker("android", "0.9.0", "11", "Android 16", "Google Pixel 9", "arm64"), kv::get, kv::set, System::currentTimeMillis)
        val answers = ArrayList<Pair<String, String?>>(); var client: ServerClient? = null; var ready = false; var closed: String? = null
        private val cur = HashMap<String, Long>()
        private val cursors = object : ServerCursors { override fun cursor(serverId: String, kind: String) = cur["$serverId/$kind"] ?: 0; override fun setCursor(serverId: String, kind: String, seq: Long) { cur["$serverId/$kind"] = seq } }
        fun connect() { on { ready = false; closed = null; client = ServerClient(engine, store, cursors, ServerInfo("127.0.0.1", port), { card }, System::currentTimeMillis, { try { exec.execute(it) } catch (_: java.util.concurrent.RejectedExecutionException) {} }, { ms, b -> exec.schedule(b, ms, TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { ready = true; reports.go(client) }
            override fun onPresence(online: Set<String>) {}
            override fun onNotice(code: String) {}
            override fun onReport(id: String, code: String?) { answers += id to code; reports.answered(id, code) }
            override fun onClosed(code: String?, retry: Boolean) { closed = code ?: "closed"; reports.closed() }
        }).also { it.connect() } }; await("connects") { ready || closed != null }; assertNull(closed) }
        val here get() = Recipient(client!!.id, "Home")
        fun approve(note: String = "", to: Recipient = here) = on { journal.note("error", "call.audio", java.io.IOException("Salem"), 5); val d = reports.draft(); assertTrue(reports.keep(d, note, true, to)); reports.go(client); d.getString("id") }
    }

    @Test fun aReportReachesTheServer() {
        val bin = System.getenv("LOCKDOWN_SERVER_REPORTS") ?: return println("skipped: no server")
        startServer(bin); val a = P(); a.connect(); assertEquals(false, on { a.client!!.reports })
        val id = a.approve("\u0645\u06cc\u200c\u062e\u0648\u0627\u0647\u0645 \ud83d\ude00"); await("an answer") { a.answers.size == 1 }
        assertEquals(id to null, a.answers[0]); on { assertTrue(a.reports.kept.isEmpty()); assertEquals(id, a.reports.sent.single().id) }
        // One a day for whoever came today. The report stays, and so does the connection
        val more = a.approve(); await("a second answer") { a.answers.size == 2 }; assertEquals(more to "slow_down", a.answers[1])
        on { assertEquals(more, a.reports.kept.single().id); assertTrue(a.reports.kept.single().later); a.reports.go(a.client) }; Thread.sleep(500); assertEquals(2, on { a.answers.size }); assertNull(a.closed)
        // One for another server never goes here
        val b = P(); b.connect(); b.approve(to = Recipient("c".repeat(64), "Other")); on { b.client!!.askPath(a.me.id) }; Thread.sleep(500); on { assertTrue(b.answers.isEmpty()); assertEquals(1, b.reports.kept.size); assertNull(b.closed) }
    }

    /** The server refuses one that says it is from another program. It is gone, and the list says so. */
    @Test fun aRefusedReportIsNotSentAgain() {
        val bin = System.getenv("LOCKDOWN_SERVER_REPORTS") ?: return println("skipped: no server")
        startServer(bin); val a = P(); a.connect(); val id = on { val d = a.reports.draft().put("app", "server"); assertTrue(a.reports.keep(d, "", true, a.here)); a.reports.go(a.client); d.getString("id") }
        await("an answer") { a.answers.size == 1 }; assertEquals(id to "bad_report", a.answers[0]); on { assertTrue(a.reports.kept.isEmpty()); assertTrue(a.reports.sent.single().refused) }; assertNull(a.closed)
    }

    @Test fun anOlderServerGetsNothing() {
        val bin = System.getenv("LOCKDOWN_SERVER_DEVICES") ?: return println("skipped: no server")
        startServer(bin); val a = P(); a.connect(); assertNull(on { a.client!!.reports }); a.approve(); Thread.sleep(500); on { assertEquals(1, a.reports.kept.size); assertTrue(a.answers.isEmpty()); assertNull(a.closed) }
    }

    @Test fun automaticSendingIsOnceADay() {
        val bin = System.getenv("LOCKDOWN_SERVER_REPORTS") ?: return println("skipped: no server")
        startServer(bin); val a = P(); a.connect(); on { a.reports.setMode(Reporting.AUTO, a.here); a.journal.note("error", "a"); a.reports.go(a.client) }; await("it went") { a.answers.size == 1 }
        on { a.journal.note("error", "b"); a.reports.go(a.client) }; Thread.sleep(500); on { assertEquals(1, a.answers.size); assertFalse(a.journal.isEmpty) }
    }
}
