package chat.lockdown.core

import org.json.JSONObject
import org.junit.jupiter.api.Assertions.*
import org.junit.jupiter.api.Test
import java.io.File

/** Errors kept on the phone, and the reports made of them. */
class ProblemsTest {
    private val f = File.createTempFile("journal", ".json").apply { delete(); deleteOnExit() }
    private var t = 1_798_700_000_000L // 2026-12-31
    private val m = Maker("android", "0.9.0", "11", "Android 16", "Google Pixel 9", "arm64")
    private fun journal(maker: Maker = m) = Journal(f, maker) { t }
    private val kv = HashMap<String, String>()
    private fun reports(j: Journal) = Reports(j, m, kv::get, kv::set) { t }
    private fun list(n: String) = Outside.list(javaClass.getResource("/reports/$n.json")!!.readText()).objects()
    private fun boom(e: Throwable = IllegalStateException("x")) = e
    private fun events(o: JSONObject) = o.getJSONArray("events").objects()

    @Test fun acceptsAndRefusesWhatOthersDo() {
        list("valid").let { assertTrue(it.size >= 5); it.forEach { x -> assertNull(ProblemReport.check(x.getJSONObject("report")), x.getString("name")) } }
        list("invalid").let { assertTrue(it.size >= 28); it.forEach { x -> val bad = try { ProblemReport.check(x.optString("raw").ifEmpty { null }?.let(Outside::obj) ?: x.getJSONObject("report")) } catch (_: org.json.JSONException) { "not JSON" }; assertNotNull(bad, x.getString("reason")) } }
    }

    /** What an exception says can name anything. None of it may reach the journal or a report. */
    @Test fun nothingPrivateGetsIn() {
        val secrets = listOf("Salem", "ab12cd34ef56", "192.168.1.77", "HomeWifi", "meet me at nine", "/data/user/0/files/photo.jpg")
        val e = java.io.IOException(secrets.joinToString(" "), RuntimeException(secrets.reversed().joinToString("/"))).apply { addSuppressed(Exception(secrets[0])) }
        e.cause!!.stackTrace = arrayOf(StackTraceElement("chat.lockdown.X", "go", "/home/Salem/X.kt", 4), StackTraceElement("a.B", "c", "C:\\Users\\Salem\\B.kt", 1), StackTraceElement("a.\u0645", "d", null, -1), StackTraceElement("a.N", "n", null, -2), StackTraceElement("a.At192.168.1.77", "x", "B.kt", 1), StackTraceElement("a.K" + "ab12cd34".repeat(4), "x", "B.kt", 1))
        val j = journal(); j.note("crash", "app", e); j.note("error", "Salem was here", e); j.flush()
        val r = reports(j).draft()
        assertEquals(1, events(r).size)
        (secrets + "Users").forEach { assertFalse(it in f.readText()); assertFalse(it in r.toString()) }
        assertEquals("java.lang.RuntimeException", events(r)[0].getString("type"))
        assertEquals(listOf("chat.lockdown.X.go(X.kt:4)", "a.B.c(B.kt:1)", "a._.d(Unknown)", "a.N.n(Native)"), events(r)[0].getJSONArray("stack").toList())
        assertNull(ProblemReport.check(r))
    }

    @Test fun outlivesARestart() {
        journal().run { val e = boom(); repeat(3) { note("error", "call.audio", e, 5) }; note("crash", "app", e); exitsSeen(77); note("error", "x", e); flush() }
        val j = journal(); assertTrue(j.fresh); assertEquals(77, j.lastExit)
        val l = events(reports(j).draft()); assertEquals(listOf("x", "app", "call.audio"), l.map { it.getString("code") }); assertEquals(3, l[2].getInt("n")); assertEquals("2026-12-31", l[0].getString("day"))
        j.shown(); assertTrue(j.fresh); j.flush(); assertFalse(journal().fresh); j.asked(); assertFalse(j.fresh)
    }

    @Test fun aBrokenJournalIsThrownAway() {
        for (s in listOf("{", "[]", "{\"list\":[{\"ver\":1}]}", "{\"list\":7}", "\u0000", "[".repeat(100_000))) { f.writeText(s); val j = journal(); assertTrue(j.isEmpty); j.note("error", "a"); j.flush(); assertFalse(journal().isEmpty); f.delete() }
        // An entry that a report could not hold is left out alone
        journal().run { note("error", "good"); note("error", "bad"); flush() }; f.writeText(f.readText().replace("\"bad\"", "\"B d\"")); assertEquals(listOf("good"), events(reports(journal()).draft()).map { it.getString("code") })
        // A place that cannot be written stops nothing
        Journal(File("/proc/none/x"), m) { t }.run { note("crash", "app", boom()); flush(); crash(boom()) }
    }

    @Test fun keepsFiftyForThirtyDays() {
        val j = journal(); repeat(60) { j.note("error", "e$it") }; j.note("error", "last"); j.flush()
        assertEquals(50, JSONObject(f.readText()).getJSONArray("list").length()); assertEquals("last", events(reports(journal()).draft())[0].getString("code"))
        // Gone from the disk too, while the app keeps running
        t += 31 * Engine.DAY; j.clean(); assertEquals(0, JSONObject(f.readText()).getJSONArray("list").length()); assertTrue(journal().isEmpty)
        t = 0; assertNull(ProblemReport.check(reports(journal()).draft())); journal().run { note("error", "early"); assertNull(ProblemReport.check(reports(this).draft())) }
    }

    @Test fun aLargeReportGetsSmaller() {
        fun deep(n: Int): Throwable = Exception().apply { stackTrace = Array(40) { StackTraceElement("chat.lockdown.app.$n." + "Long".repeat(40), "<init>", "A.kt", it) } }
        val j = journal(); repeat(30) { j.note("error", "e$it", deep(it)) }
        val r = reports(j).draft(); assertNull(ProblemReport.check(r)); assertEquals(15, events(r)[0].getJSONArray("stack").length()); assertEquals("e29", events(r)[0].getString("code"))
        assertNull(ProblemReport.check(Reports.with(r, "\uD83D\uDE00".repeat(501) + "\u0001")))
    }

    /** An error of the old version is not blamed on the new one. */
    @Test fun anUpdateKeepsTheVersionOfAnError() {
        journal().run { note("crash", "app", boom()); flush() }; val j = journal(m.copy(ver = "0.9.1", build = "12")); j.note("error", "b", boom())
        val q = reports(j); val first = q.draft(); assertEquals("0.9.1", first.getString("ver")); assertEquals(1, events(first).size); q.drop(first)
        assertEquals("0.9.0", q.draft().getString("ver")); assertEquals("crash", events(q.draft())[0].getString("kind"))
    }

    private val home = Recipient("a".repeat(64), "Home"); private val other = Recipient("b".repeat(64), "Other")

    /** Told by the ending app, read by the next one. A second error inside the first writes nothing. */
    @Test fun aCrashIsFoundAfterTheRestart() {
        journal().run { note("error", "a", boom()); flush(); crash(boom(IllegalStateException("Salem")), 7); crash(RuntimeException()) }
        val c = File(f.path + ".crash"); assertTrue(c.exists()); assertFalse("Salem" in c.readText())
        val j = journal(); assertTrue(j.fresh); assertFalse(c.exists()); val e = events(reports(j).draft()); assertEquals(listOf("app", "a"), e.map { it.getString("code") }); assertEquals("java.lang.IllegalStateException", e[0].getString("type")); assertEquals(7, e[0].getInt("num"))
        assertEquals(2, events(reports(journal()).draft()).size)
        c.writeText("{\"ver\":"); assertEquals(2, events(reports(journal()).draft()).size); assertFalse(c.exists())
    }

    @Test fun errorsNeverPushOutACrash() {
        val j = journal(); repeat(3) { j.note("crash", "c$it") }; repeat(80) { j.note("error", "e$it") }; j.flush()
        val l = JSONObject(f.readText()).getJSONArray("list").objects().map { it.getJSONObject("e").getString("code") }; assertEquals(50, l.size); assertTrue(l.containsAll(listOf("c0", "c1", "c2"))); assertEquals("e79", l[0])
    }

    @Test fun whatHappensAgainStays() {
        val j = journal(); val e = boom(); repeat(2) { j.note("error", "a", e) }; val q = reports(j); val d = q.draft(); j.note("error", "a", e); j.note("error", "b", e)
        assertTrue(q.keep(d, " it\tbroke ", false, home)); assertEquals("itbroke", q.kept.single().report.getString("note")); assertFalse(q.site)
        assertEquals(mapOf("b" to 1, "a" to 1), events(q.draft()).associate { it.getString("code") to it.getInt("n") })
        // Kept through a restart
        assertEquals(home, reports(j).kept.single().to); q.setMode(Reporting.NEVER, null); assertEquals(0, reports(j).kept.size)
    }

    /** Without a server to name it stays a draft, and approving it later replaces the draft. */
    @Test fun aDraftWaitsForApproval() {
        val j = journal(); j.note("error", "a"); val q = reports(j); q.keep(q.draft(), "one", true, null); assertNull(q.kept.single().to); assertTrue(j.isEmpty)
        j.note("error", "b"); val k = q.kept.single(); q.asked(k.id); assertTrue(q.kept.single().asked); q.keep(k.report, "two", true, other)
        assertEquals(other, q.kept.single().to); assertEquals("two", q.kept.single().report.getString("note")); assertEquals(k.id, q.kept.single().id); assertFalse(j.isEmpty)
        q.drop(q.kept.single().report); assertTrue(q.kept.isEmpty()); assertFalse(j.isEmpty)
    }

    @Test fun automaticSendingBelongsToOneServer() {
        val q = reports(journal()); q.setMode(Reporting.AUTO, null); assertEquals(Reporting.ASK, q.mode); q.setMode(Reporting.AUTO, home); assertEquals(home, reports(journal()).auto); q.setMode(Reporting.ASK, other); assertNull(q.auto)
    }

    @Test fun aReportWithoutAnyErrorIsFine() {
        val q = reports(journal()); val d = q.draft(); assertNull(ProblemReport.check(d)); assertEquals(Reports.BY_HAND, events(d)[0].getString("code")); assertTrue(q.keep(d, "The map is empty", true, home)); assertEquals(Reporting.ASK, q.mode)
        repeat(12) { q.keep(q.draft(), "", true, null) }; assertEquals(10, q.kept.size); t += 31 * Engine.DAY; q.go(null); assertEquals(0, q.kept.size)
    }

    @Test fun erasingLeavesNothing() {
        val j = journal(); j.note("crash", "app", boom()); j.flush(); assertTrue(f.exists()); j.erase(); j.note("crash", "app", boom()); j.crash(boom()); j.flush(); assertFalse(File(f.path + ".crash").exists()); assertFalse("crash" in f.readText()); assertFalse(j.fresh); journal().run { assertTrue(isEmpty); assertFalse(fresh); assertEquals(t, lastExit) }
    }
}
