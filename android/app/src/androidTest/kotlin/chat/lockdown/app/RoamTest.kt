package chat.lockdown.app

import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import chat.lockdown.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * Two phones in a call while one of them changes networks and servers from outside. Each writes a numbered message every three seconds.
 * Runs only with: -e roam NAME -e partner NAME -e servers HOST:PORT,HOST:PORT -e seconds N, and -e caller 1 on one of them.
 * The last server in the list is the one both start on.
 */
@RunWith(AndroidJUnit4::class)
class RoamTest {
    private val a = InstrumentationRegistry.getArguments()
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val node by lazy { Node.of(c) }
    private fun port(s: NodeState) = s.servers.firstOrNull { it.serverId == s.serverId }?.tlsPort
    private fun say(s: String) = println("ROAM ${System.currentTimeMillis()} $s")
    private fun await(what: String, seconds: Int = 90, ok: () -> Boolean) { val end = SystemClock.elapsedRealtime() + seconds * 1000; while (SystemClock.elapsedRealtime() < end) { if (ok()) return; Thread.sleep(100) }; fail("did not happen: $what (${node.state.value.phase})") }

    @Test fun callOutlivesAChangeOfNetwork() {
        assumeTrue(a.getString("roam") != null); val partner = a.getString("partner")!!
        await("started") { node.state.value.loaded }
        if (node.state.value.myName == null) node.setName(a.getString("roam")!!)
        await("named") { node.state.value.myName != null }; node.start()
        a.getString("servers")!!.split(',').forEach { s ->
            val (h, p) = s.split(':'); node.connect(ServerInfo(h, p.toInt()))
            await("online $s") { node.state.value.run { phase == ServerPhase.ONLINE && port(this) == p.toInt() } }; say("online $s")
        }
        fun other() = node.db.cards().firstOrNull { it.name == partner && it.id in node.state.value.online }?.id
        await("partner", 240) { other() != null }; val id = other()!!; node.accept(id); val before = node.db.messages(id).count { !it.mine }; Thread.sleep(1000)
        // Whoever is ready later says so, and each waits for the other
        val hello = "ready ${System.currentTimeMillis()}"; node.send(id, hello); await("other is ready", 240) { node.db.messages(id).run { count { !it.mine } > before && any { it.mine && it.text == hello && it.status == Status.DELIVERED } } }
        val had = node.db.messages(id).size
        if (a.getString("caller") != null) { await("may call") { node.state.value.canCall }; node.call(id, false) }
        else { await("rings", 120) { node.state.value.call?.phase == CallPhase.INCOMING }; node.acceptCall(true) }
        await("active") { node.state.value.call?.phase == CallPhase.ACTIVE }; say("active")
        val end = SystemClock.elapsedRealtime() + a.getString("seconds")!!.toLong() * 1000
        var last = ""; var n = 0; var next = 0L; var gap = false; var alive = true; val tag = "n${System.currentTimeMillis() % 100000}"
        while (SystemClock.elapsedRealtime() < end) {
            val s = node.state.value; val t = "${s.phase} ${port(s)} call=${s.call?.phase} ${s.call?.level}"; if (t != last) { last = t; say(t) }
            if (s.call == null || s.call.phase != CallPhase.ACTIVE) alive = false
            val quiet = SystemClock.elapsedRealtime() - node.soundAt
            if (!gap && quiet > 600) { gap = true; say("sound stopped") } else if (gap && quiet < 300) { gap = false; say("sound is back") }
            if (SystemClock.elapsedRealtime() > next) { next = SystemClock.elapsedRealtime() + 3000; if (SystemClock.elapsedRealtime() < end - 20_000) node.send(id, "$tag ${n++}") }
            Thread.sleep(100)
        }
        val m = node.db.messages(id).drop(had); val got = m.filter { !it.mine }.map { it.text }; val mine = m.filter { it.mine && it.text.startsWith(tag) }
        say("alive=$alive sent=$n delivered=${mine.count { it.status == Status.DELIVERED }} received=${got.size} twice=${got.size - got.toSet().size} missing=${got.mapNotNull { it.substringAfter(' ').toIntOrNull() }.let { k -> (0..(k.maxOrNull() ?: -1)).count { it !in k } }}")
        if (a.getString("caller") != null) node.hangUp(); await("over") { node.state.value.call == null }
        assertTrue("the call ended", alive)
    }
}
