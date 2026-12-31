package chat.lockdown.core

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

/** Linking and joining through a real server that knows several devices. Runs only when LOCKDOWN_SERVER_DEVICES is set to its path. */
class DevicesServerTest {
    private val bin = System.getenv("LOCKDOWN_SERVER_DEVICES")
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var proc: Process? = null
    private val port = 17843
    private val dir = File.createTempFile("ldd", "").apply { delete(); mkdirs() }
    private var serverId = ""

    private fun startServer() {
        proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "17880", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        repeat(100) { try { java.net.Socket("127.0.0.1", port).close(); return } catch (_: java.io.IOException) { Thread.sleep(100) } }
        fail("server did not start: " + File(dir, "log.txt").readText())
    }
    @AfterTest fun end() { proc?.destroy(); exec.shutdownNow() }
    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun await(what: String, c: () -> Boolean) { repeat(150) { if (on(c)) return; Thread.sleep(100) }; fail("did not happen: $what") }

    private inner class P(val name: String) : Family.Host, LinkFlow.Host {
        val store = MemStore(); val me = Identity.generate(); var card = me.card(name, System.currentTimeMillis())
        val engine = Engine(me, store, System::currentTimeMillis).also { it.family.host = this }; val f get() = engine.family
        var ready = false; var closed: String? = null; val notices = ArrayList<String>(); var client: ServerClient? = null; var flow: LinkFlow? = null; var erased: Boolean? = null
        private val cur = HashMap<String, Long>()
        private val cursors = object : ServerCursors { override fun cursor(serverId: String, kind: String) = cur["$serverId/$kind"] ?: 0; override fun setCursor(serverId: String, kind: String, seq: Long) { cur["$serverId/$kind"] = seq } }
        fun make(link: LinkFlow?) = ServerClient(engine, store, cursors, ServerInfo("127.0.0.1", port), { card }, System::currentTimeMillis, { exec.execute(it) }, { ms, b -> exec.schedule(b, ms, TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
            override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { this@DevicesServerTest.serverId = serverId; ready = true }
            override fun onPresence(online: Set<String>) {}
            override fun onNotice(code: String) { notices += code }
            override fun onClosed(code: String?, retry: Boolean) { if (link == null) { closed = code; ready = false } }
        }, link = link).also { it.connect() }
        fun connect() { on { closed = null; client = make(null) }; await("$name connects") { ready || closed != null } }
        fun texts(c: String) = store.msgs.values.filter { it.chatId == c }.map { it.text }
        fun link(use: String, isNew: Boolean, typed: String? = null): LinkFlow = on { LinkFlow(engine, use, isNew, typed?.let { LinkCode.read(it)!! }, serverId, System::currentTimeMillis, this).also { flow = it; if (isNew) make(it) else client!!.link(it) } }
        val step get() = flow!!.step
        override fun card() = card
        override fun later(ms: Long, block: () -> Unit) { exec.schedule(block, ms, TimeUnit.MILLISECONDS) }
        override fun label() = "Phone of $name"
        override fun common() = Common(card.name, OpenTo.ASK, false, 0)
        override fun askList(account: String) { client?.askList(account) }
        override fun putList(list: DeviceList, cards: List<Card>) { client?.putList(list, cards) }
        override fun putMerge(m: Merge) { client?.putMerge(m) }
        override fun putStop(s: MergeStop) { client?.putStop(s) }
        override fun joined(name: String) { card = me.card(name, System.currentTimeMillis()) }
        override fun removed(erase: Boolean) { erased = erase }
        override fun changed() {}
        override fun chats() = store.msgs.values.map { it.chatId }.filter { it != ROOM_CHAT }.distinct().size
    }

    private fun digits(a: P, n: P) {
        await("both see each other") { a.step == LinkFlow.Step.DIGITS && n.step == LinkFlow.Step.DIGITS }
        assertTrue(on { a.flow!!.type(n.flow!!.view().digits.chunked(3).joinToString(" ")) })
        if (on { n.flow!!.view().type }) assertTrue(on { n.flow!!.type(a.flow!!.view().digits) })
        await("whose account it is") { n.step == LinkFlow.Step.CONFIRM }
    }

    @Test fun linkingAndRemoving() {
        if (bin == null) return println("skipped: no server")
        startServer()
        val a = P("Sara"); val b = P("Badr"); a.connect(); b.connect(); await("an empty list") { a.f.list?.n == 1L && !a.f.untold }
        await("cards") { a.store.card(b.me.id) != null && b.store.card(a.me.id) != null }
        on { a.engine.sendText(b.me.id, "before") }; await("before") { b.texts(a.me.id) == listOf("before") }; on { b.engine.accept(a.me.id) }
        // The main one shows a code, and the new one types it
        val n = P("New"); a.link(Linking.LINK, false); await("a code") { a.flow!!.view().waiting }
        n.link(Linking.LINK, true, on { a.flow!!.view().code }.lowercase()); digits(a, n)
        on { assertEquals("Sara", n.flow!!.view().name); assertEquals("Phone of Sara", n.flow!!.view().label); assertEquals(1, n.flow!!.view().chats); n.flow!!.agree() }
        await("both are done") { a.step == LinkFlow.Step.DONE && n.step == LinkFlow.Step.DONE }
        assertEquals(a.me.id, n.f.account); assertEquals("Phone of New", a.f.mine().last().name); assertEquals("Phone of Sara", n.f.mine().first().name); assertEquals("Sara", n.card.name)
        n.connect(); await("it is accepted") { n.ready && n.store.isAccepted(b.me.id) }
        await("the list is there for others") { b.f.devicesOf(a.me.id) == listOf(n.me.id) }
        // The lists reach B at once, so a message goes straight to both
        on { b.engine.sendText(a.me.id, "to both") }; await("both have it") { "to both" in a.texts(b.me.id) && "to both" in n.texts(b.me.id) }
        val m = on { n.engine.sendText(b.me.id, "from the new one")!! }
        await("it comes from the person") { b.texts(a.me.id).last() == "from the new one" && a.texts(b.me.id).last() == "from the new one" }
        await("received") { n.store.msgs[m.key]!!.status == Status.DELIVERED && a.store.msgs[m.key]!!.status == Status.DELIVERED }
        on { n.engine.sendText(ROOM_CHAT, "room") }; await("in the room it is the person too") { b.store.msgs.values.any { it.text == "room" && it.senderId == a.me.id } && a.store.msgs.values.any { it.text == "room" && it.mine } }
        assertNull(b.store.card(n.me.id), "a device is nobody of its own")
        // Another person links by a QR code of the new device; the other digits are not needed
        val n2 = P("Second"); n2.link(Linking.LINK, true); await("a code") { n2.flow!!.view().waiting }; a.link(Linking.LINK, false, on { n2.flow!!.view().qr }); digits(a, n2); on { n2.flow!!.agree() }
        await("the second") { a.step == LinkFlow.Step.DONE && n2.step == LinkFlow.Step.DONE }; await("every device hears of it") { n.f.news().any { it.first.id == n2.me.id } }
        // And away
        on { a.f.remove(n.me.id) }; await("it erases itself") { n.erased == true }; await("the server closes it") { n.closed == "device_removed" }; await("all know") { b.f.devicesOf(a.me.id) == listOf(n2.me.id) && !a.f.untold }
        assertEquals(emptyList(), a.notices + b.notices)
    }

    @Test fun wrongDigitsAndStrangers() {
        if (bin == null) return println("skipped: no server")
        startServer()
        val a = P("Sara"); a.connect(); await("list") { a.f.list != null }
        repeat(3) { t ->
            val n = P("N$t"); a.link(Linking.LINK, false); await("a code") { a.flow!!.view().waiting }; n.link(Linking.LINK, true, on { a.flow!!.view().qr })
            await("digits") { a.step == LinkFlow.Step.DIGITS && n.step == LinkFlow.Step.DIGITS }; val good = on { n.flow!!.view().digits }.toInt()
            repeat(3) { k -> assertFalse(on { a.flow!!.type(((good + k + 1) % 1_000_000).toString().padStart(6, '0')) }) }
            assertEquals("digits", on { a.flow!!.view().why }); await("the other side ends") { n.step == LinkFlow.Step.FAILED }; assertFalse(n.f.linked)
        }
        assertEquals("link_wait", on { a.f.cannotLink(Linking.LINK, false, false) }); assertTrue(a.f.list!!.devices.isEmpty())
    }

    @Test fun joiningAndStopping() {
        if (bin == null) return println("skipped: no server")
        startServer()
        val a = P("Sara"); val old = P("Old"); a.connect(); old.connect(); await("lists") { !a.f.untold && a.f.list != null && old.f.list != null }; Thread.sleep(300)
        a.link(Linking.MERGE, false); await("a code") { a.flow!!.view().waiting }; old.link(Linking.MERGE, true, on { a.flow!!.view().qr }); digits(a, old); on { old.flow!!.agree() }
        await("both signed") { a.step == LinkFlow.Step.DONE && old.step == LinkFlow.Step.DONE }
        assertTrue(on { a.f.joinings().single().let { !it.goes && it.fromName == "Old" } && old.f.joinings().single().goes }); await("the server took the list") { !a.f.untold && a.f.list!!.devices.size == 1 }; assertFalse(old.f.linked)
        on { old.f.stop(old.me.id) }; await("the other hears of the stop") { a.f.joinings().isEmpty() && a.f.list!!.devices.isEmpty() }
        assertEquals(emptyList(), a.notices + old.notices)
    }
}
