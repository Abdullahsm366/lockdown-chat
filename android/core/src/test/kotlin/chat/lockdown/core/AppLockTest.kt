package chat.lockdown.core

import chat.lockdown.core.AppLock.Tried.*
import kotlin.test.*

class AppLockTest {
    private val kept = HashMap<String, String>()
    private var time = 1_000_000L; private var start = "1"
    private fun lock() = AppLock(kept::get, kept::set, { time }, { start })
    private val s = 1000L; private val m = 60 * s

    @Test fun offAtFirst() { val l = lock(); assertFalse(l.on); assertFalse(l.locked); l.away(); time += 60 * m; assertFalse(l.locked) }

    @Test fun everyStartIsLocked() {
        lock().apply { set("123456"); assertTrue(on); assertFalse(locked) }
        val l = lock(); assertTrue(l.locked); assertEquals(WRONG, l.open("654321")); assertTrue(l.locked); assertEquals(OPEN, l.open("123456")); assertFalse(l.locked)
        assertTrue(kept.values.none { "123456" in it })
        l.set(null); assertFalse(lock().locked)
    }

    @Test fun locksAfterLeaving() {
        val l = lock(); l.set("123456"); l.away(); assertTrue(l.locked, "at once"); l.open("123456")
        l.after(5 * m); l.away(); time += 5 * m - 1; assertFalse(l.locked); l.back(); time += 60 * m; assertFalse(l.locked, "in sight it stays open")
        l.away(); time += 3 * m; l.away(); time += 2 * m; assertTrue(l.locked, "leaving twice does not begin again"); l.back(); assertTrue(l.locked)
        assertEquals(5 * m, lock().afterMs)
    }

    @Test fun waitsGrow() {
        lock().set("123456"); var l = lock()
        repeat(4) { assertEquals(WRONG, l.open("000000")); assertEquals(0, l.waitMs()) }
        for (w in listOf(30 * s, m, 5 * m, 15 * m, 60 * m, 60 * m)) {
            assertEquals(WRONG, l.open("000000")); assertEquals(w, l.waitMs())
            assertEquals(WAIT, l.open("123456"), "also the right one waits"); time += w - 1; assertEquals(WAIT, l.open("123456"))
            l = lock(); assertEquals(1, l.waitMs(), "goes on after a restart of the app"); time += 1
        }
        assertEquals(OPEN, l.open("123456")); assertEquals(WRONG, l.open("000000")); assertEquals(0, l.waitMs(), "counted anew")
    }

    @Test fun restartOfThePhone() {
        lock().set("123456"); repeat(5) { lock().open("000000") }
        time += 20 * s; start = "2"; time = 50 * s; assertEquals(30 * s, lock().waitMs(), "begins again")
        time += 10 * s; start = "3"; time = 5 * s; assertEquals(30 * s, lock().waitMs(), "never longer")
        time += 30 * s; assertEquals(OPEN, lock().open("123456"))
    }

    @Test fun aWaitThatPassedStaysPassed() { lock().set("246810"); repeat(5) { lock().open("000000") }; time += 30 * s; assertEquals(0, lock().waitMs()); start = "2"; time = 5 * s; assertEquals(0, lock().waitMs()) }
    @Test fun theWaitIsWrittenBeforeTheAnswer() {
        lock().set("123456"); repeat(4) { lock().open("000000") }
        val l = AppLock(kept::get, { k, v -> kept[k] = v; if (k == "lock.wait") throw IllegalStateException("closed") }, { time }, { start })
        assertFails { l.open("000000") }; assertEquals(WAIT, lock().open("123456"))
    }

    @Test fun manyAtOnce() {
        lock().set("123456"); val l = lock(); val r = java.util.concurrent.ConcurrentLinkedQueue<AppLock.Tried>()
        List(12) { kotlin.concurrent.thread { r += l.open("000000") } }.forEach { it.join() }
        assertEquals(5, r.count { it == WRONG }); assertEquals(7, r.count { it == WAIT })
    }

    @Test fun onlyNumbersOfSixOrMore() { listOf("12345", "1234567890123", "12345a", "\u0661\u0662\u0663\u0664\u0665\u0666", "").forEach { assertFalse(AppLock.valid(it), it); assertFails { lock().set(it) } }; assertTrue(AppLock.valid("000000")) }
    @Test fun easyNumbers() { listOf("111111", "123456", "654321", "789012", "121212", "123123").forEach { assertTrue(AppLock.easy(it), it) }; listOf("246810", "112233", "123457", "908172").forEach { assertFalse(AppLock.easy(it), it) } }
    @Test fun brokenValues() { kept["lock.pin"] = "x"; kept["lock.wait"] = "a b"; kept["lock.after"] = "7"; val l = lock(); assertTrue(l.locked); assertEquals(0, l.afterMs); assertEquals(WRONG, l.open("123456")) }
}
