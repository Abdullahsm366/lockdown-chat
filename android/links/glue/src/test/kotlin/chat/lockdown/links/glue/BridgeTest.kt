package chat.lockdown.links.glue

import chat.lockdown.core.*
import chat.lockdown.links.*
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.Socket
import java.net.URI
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread
import kotlin.test.*

/**
 * The real house server as the bridge: one phone has only a slow radio, the other only the server's Wi-Fi.
 * tools/bridge.sh starts the pretended radios and gives LOCKDOWN_SERVER, BRIDGE_MODE, BRIDGE_PORTS.
 */
class BridgeTest {
    private val exec = Executors.newSingleThreadScheduledExecutor()
    private val loop = object : Loop {
        override fun now() = System.nanoTime() / 1_000_000
        override fun post(f: () -> Unit) { exec.execute(f) }
        override fun later(ms: Long, f: () -> Unit) { exec.schedule(f, ms, TimeUnit.MILLISECONDS) }
    }
    private val cursors = object : ServerCursors {
        val m = HashMap<String, Long>()
        override fun cursor(serverId: String, kind: String) = m["$serverId/$kind"] ?: 0
        override fun setCursor(serverId: String, kind: String, seq: Long) { m["$serverId/$kind"] = seq }
    }
    private inner class P(name: String) {
        val store = MemStore(); val me = Identity.generate(); val card = me.card(name, System.currentTimeMillis())
        val engine = Engine(me, store, System::currentTimeMillis)
        fun texts(c: String) = on { store.msgs.values.filter { it.chatId == c && !it.mine }.map { it.text } }
        fun status(m: ChatMessage) = on { store.msgs[m.key]!!.status }
    }
    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun await(what: String, s: Int = 60, c: () -> Boolean) { val t = System.currentTimeMillis(); while (System.currentTimeMillis() - t < s * 1000) { if (c()) { println("$what: ${(System.currentTimeMillis() - t) / 1000} s"); return }; Thread.sleep(100) }; fail("did not happen: $what") }

    @Test fun `a phone with only a slow radio and a phone with only Wi-Fi, through the real server`() {
        val bin = System.getenv("LOCKDOWN_SERVER") ?: return println("skipped")
        val lora = System.getenv("BRIDGE_MODE") == "lora"
        val (forServer, forPhone) = (System.getenv("BRIDGE_PORTS") ?: return println("skipped, tools/bridge.sh runs this")).split(' ').map(String::toInt)
        val dir = File.createTempFile("lds", "").apply { delete(); mkdirs() }; val port = 17543
        val proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "17580", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        val s: Socket
        try {
            for (i in 0..100) try { Socket("127.0.0.1", port).close(); break } catch (_: IOException) { Thread.sleep(100) }
            (URI("http://localhost:17580/admin/api/radio.add").toURL().openConnection() as HttpURLConnection).run {
                requestMethod = "POST"; setRequestProperty("X-LDC-Admin", "1"); setRequestProperty("Content-Type", "application/json"); doOutput = true
                outputStream.write("""{"mode":"${if (lora) "lora" else "kiss"}","addr":"127.0.0.1:$forServer","name":"N0CALL"}""".toByteArray())
                assertEquals(200, responseCode, (errorStream ?: inputStream).readBytes().decodeToString())
            }
            val far = P("far"); val home = P("home")
            // The far phone: only the radio
            s = Socket("127.0.0.1", forPhone)
            val out = s.getOutputStream()
            lateinit var glue: SlowGlue
            val radio: PacketRadio; val input: (ByteArray, Int) -> Unit
            if (lora) {
                val m = Meshtastic(loop, { out.write(MeshtasticStream.wrap(it)) }); radio = m
                val f = MeshtasticStream { b -> loop.post { m.onFromRadio(b) } }; input = { b, n -> f.input(b, n) }
            } else {
                val k = KissRadio(loop, Ax25("N1CALL"), { out.write(it) }) { p -> loop.post { glue.link.onPacket(p) } }
                radio = k; input = { b, n -> k.input(b, n) }
            }
            glue = SlowGlue(far.engine, far.store, { far.card }, radio, loop, { p -> far.store.cards.values.firstOrNull { it.id.startsWith(p) } })
            if (radio is Meshtastic) radio.onPacket = glue.link::onPacket
            thread(isDaemon = true) { val b = ByteArray(700); try { while (true) { val n = s.getInputStream().read(b); if (n < 0) break; input(b, n) } } catch (_: IOException) {} }
            if (radio is Meshtastic) { out.write(MeshtasticStream.WAKE); loop.post { radio.start() }; await("radio ready") { radio.state == Meshtastic.State.READY } }
            on { glue.start() }
            // The phone at home: only the server
            var ready = false
            on {
                ServerClient(home.engine, home.store, cursors, ServerInfo("127.0.0.1", port), { home.card }, System::currentTimeMillis, { exec.execute(it) }, { ms, b -> exec.schedule(b, ms, TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
                    override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { ready = true }
                    override fun onPresence(online: Set<String>) {}
                    override fun onNotice(code: String) { println("notice $code") }
                    override fun onClosed(code: String?, retry: Boolean) { println("closed $code") }
                }).connect()
            }
            await("home is connected") { ready }
            on { far.engine.sendText(ROOM_CHAT, "anyone there?") }
            await("room message from the radio to Wi-Fi") { home.texts(ROOM_CHAT) == listOf("anyone there?") }
            await("the far phone's card reaches the server and home") { on { home.store.card(far.me.id) } != null }
            val m = on { home.engine.sendText(far.me.id, "I am at home")!! }
            await("private message from Wi-Fi to the radio", 180) { far.texts(home.me.id) == listOf("I am at home") }
            await("home's card reaches the far phone", 180) { on { far.store.card(home.me.id) } != null }
            await("receipt back to Wi-Fi", 180) { home.status(m) == Status.DELIVERED }
            val r = on { far.engine.sendText(home.me.id, "good to hear")!! }
            await("private message from the radio to Wi-Fi", 180) { home.texts(far.me.id) == listOf("good to hear") }
            await("receipt back to the radio", 180) { far.status(r) == Status.DELIVERED }
            s.close()
        } finally { proc.destroy(); println(File(dir, "log.txt").readText().takeLast(600)); exec.shutdownNow() }
    }
}
