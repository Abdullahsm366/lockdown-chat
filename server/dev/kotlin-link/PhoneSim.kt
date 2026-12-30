// Copy into the Android project at core/src/main/kotlin/chat/lockdown/core, compile, and set
// LDC_KOTLIN_PHONE to the class path. Then: go test -run TestKotlinPhone .
package chat.lockdown.core

import java.io.*
import java.net.*
import java.util.concurrent.*
import org.json.JSONObject

class MemStore : Store {
    val seen = HashMap<String, Long>(); val tags = HashSet<String>(); val cards = HashMap<String, Card>()
    val carry = LinkedHashMap<String, Carried>(); val msgs = LinkedHashMap<String, ChatMessage>(); val blocked = HashSet<String>(); val ackMap = LinkedHashMap<String, Ack>()
    override fun acks() = ackMap.values.toList()
    override fun putAck(a: Ack, untilMs: Long) = ackMap.putIfAbsent(a.key, a) == null
    override fun isSeen(key: String) = key in seen
    override fun isSeenTag(tag: String) = tag in tags
    override fun markSeen(key: String, untilMs: Long) { seen[key] = untilMs; tags += Bytes.hex(PeerSession.tagOf(key)) }
    override fun card(id: String) = cards[id]
    override fun putCard(card: Card) { cards[card.id] = card }
    override fun isBlocked(id: String) = id in blocked
    override fun carried() = carry.values.toList()
    override fun putCarried(c: Carried) { carry[c.env.dedupeKey] = c }
    override fun dropCarried(key: String) { carry -= key }
    override fun addMessage(m: ChatMessage) { msgs[m.key] = m }
    override fun message(key: String) = msgs[key]
    override fun setStatus(key: String, status: Status, via: String) { msgs[key] = msgs[key]!!.copy(status = status, via = via) }
    override fun <T> atomically(block: () -> T) = block()
}

/** A phone made of the app's own link code, with TCP in place of Bluetooth: length(2) then a chunk; length 0 is the answer. */
class SimPhone(val name: String) {
    val exec = Executors.newSingleThreadExecutor()
    val store = MemStore(); val me = Identity.generate(); val card = me.card(name, System.currentTimeMillis())
    val engine = Engine(me, store, System::currentTimeMillis)
    val server = ServerSocket(0, 5, InetAddress.getByName("127.0.0.1"))
    var session: PeerSession? = null; var sock: Socket? = null
    @Volatile var peer = ""; @Volatile var enabled = true
    fun <T> on(f: () -> T): T = exec.submit(Callable { f() }).get()
    fun texts(chat: String) = on { store.msgs.values.filter { it.chatId == chat }.map { it.text } }
    fun serve() = Thread { while (true) handle(server.accept()) }.apply { isDaemon = true }.start()
    private fun handle(s: Socket) {
        if (!enabled) { s.close(); return }
        sock = s
        val out = DataOutputStream(s.getOutputStream()); val inp = DataInputStream(s.getInputStream())
        val acks = LinkedBlockingQueue<Int>(); val frames = LinkedBlockingQueue<Pair<ByteArray, (Boolean) -> Unit>>()
        val r = Reassembler()
        val ps = PeerSession(engine, store, { card }, System::currentTimeMillis, "bluetooth", send = { f, d -> frames.add(f to d) }, onReady = { peer = it.name }, close = { s.close() })
        session = ps
        Thread { try { while (true) { val (f, d) = frames.take()
            Fragmenter.split(f, 182).forEach { c -> synchronized(out) { out.writeShort(c.size); out.write(c); out.flush() }; acks.take() }
            exec.execute { d(true) } } } catch (_: Exception) {} }.apply { isDaemon = true }.start()
        exec.execute { ps.start() }
        try { while (true) { val n = inp.readUnsignedShort(); if (n == 0) { acks.add(1); continue }
            val c = ByteArray(n); inp.readFully(c); on { r.accept(c)?.let(ps::onFrame) }
            synchronized(out) { out.writeShort(0); out.flush() } } } catch (_: IOException) {}
        on { ps.stop() }; peer = ""
    }
}

fun main() {
    val a = SimPhone("Zoë"); val b = SimPhone("Huda")
    val o = PrintStream(FileOutputStream(FileDescriptor.out), true, "UTF-8")
    o.println(JSONObject().put("Phones", listOf(a, b).map { "127.0.0.1:${it.server.localPort}" }))
    fun step(note: String, ok: () -> Boolean) {
        val end = System.currentTimeMillis() + 40_000
        while (!ok()) { if (System.currentTimeMillis() > end) { o.println(JSONObject().put("OK", false).put("Note", "failed: $note")); System.exit(1) }; Thread.sleep(50) }
        o.println(JSONObject().put("OK", true).put("Note", note))
    }
    a.on { a.engine.sendText(ROOM_CHAT, "hello everyone") } // before any link
    b.enabled = false
    a.serve(); b.serve()
    step("first phone linked to the computer") { a.peer != "" }
    b.enabled = true
    step("second phone linked") { b.peer != "" }
    step("public message written before any link arrived") { "hello everyone" in b.texts(ROOM_CHAT) }
    step("cards passed both ways") { a.on { a.store.cards.containsKey(b.me.id) } && b.on { b.store.cards.containsKey(a.me.id) } }
    val m = a.on { a.engine.sendText(b.me.id, "private message") }!!
    step("private message arrived") { b.texts(a.me.id) == listOf("private message") }
    step("receipt came back") { a.on { a.store.msgs[m.key]!!.status } == Status.DELIVERED }
    b.enabled = false; b.sock!!.close()
    step("second phone left") { b.peer == "" }
    val big = a.on { a.engine.sendText(b.me.id, "word ".repeat(1500)) }!!
    step("the computer holds a long message") { a.on { a.store.msgs[big.key]!!.status } == Status.ON_WAY }
    Thread.sleep(1500); b.enabled = true
    step("it arrived after the phone came back") { b.texts(a.me.id).size == 2 }
    step("its receipt came back") { a.on { a.store.msgs[big.key]!!.status } == Status.DELIVERED }
    step("no private message is still carried") { a.on { a.store.carry.values.none { it.env.type == Envelope.PRIVATE } } && b.on { b.store.carry.values.none { it.env.type == Envelope.PRIVATE } } }
    Thread.sleep(1500)
    o.println(JSONObject().put("OK", true).put("Note", "done"))
}
