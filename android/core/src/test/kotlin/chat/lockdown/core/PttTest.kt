package chat.lockdown.core

import org.json.JSONObject
import java.util.PriorityQueue
import kotlin.random.Random
import kotlin.test.*

/** Push-to-talk between phones on a virtual clock. Loss, delay and each phone's own clock are set by the test. */
class PttTest {
    private inner class World(var loss: Double = 0.0, var delay: Long = 40) {
        var clock = 1_800_000_000_000L
        private var n = 0L
        private inner class Job(val at: Long, val order: Long, val run: () -> Unit)
        private val jobs = PriorityQueue<Job>(compareBy<Job> { it.at }.thenBy { it.order })
        fun later(ms: Long, b: () -> Unit) { jobs += Job(clock + ms, n++, b) }
        fun run(ms: Long) { val end = clock + ms; while (jobs.isNotEmpty() && jobs.peek().at <= end) jobs.poll().let { clock = it.at; it.run() }; clock = end }
        val rnd = Random(7)
        val a = Phone(this); val b = Phone(this); val c = Phone(this)
        val all = listOf(a, b, c)
        init { for (x in all) for (y in all) x.store.putCard(y.card) }
        val wire = ArrayList<Triple<Phone, String, ByteArray>>()
        fun pass(from: Phone, to: String, data: ByteArray) {
            wire += Triple(from, to, data)
            val y = all.first { it.me.id == to }
            if (!y.online) return later(10) { from.ptt.onNotOnline(to) }
            if (rnd.nextDouble() >= loss) later(delay) { y.live(from.me.id, data) }
        }
    }

    private inner class Phone(val w: World) : Ptt.Host {
        val me = Identity.generate(); val card = me.card("x", 1); val store = MemStore()
        var skew = 0L
        var ptt = start()
        fun start() = Ptt(me, store, { w.clock + skew }, w::later, this)
        var online = true; var server = true; var call = false; var busy = false
        val allow = HashSet<String>()
        /** What the loudspeaker played, by the first byte after the packet's head. */
        val said = ArrayList<Int>(); var lost = 0; var waited = 0; var opened = 0; var toCalls = 0
        private var now: PttQueue? = null
        override fun live(to: String, priority: Int, data: ByteArray): Boolean { if (server) w.pass(this, to, data); return server }
        override fun inCall() = call
        override fun allowed(from: String) = from in allow
        override fun soundBusy() = busy
        override fun stopPlaying() { now = null }
        override fun changed() {}
        override fun play(q: PttQueue) {
            assertNull(now, "two voices at once"); now = q; opened++
            fun step() { w.later(40) { if (now === q) { val s = q.next(); when (s.kind) {
                PttQueue.Kind.PLAY -> { assertFalse(q.paused); said += s.packet!![1].toInt() and 0xff; step() }
                PttQueue.Kind.LOST -> { lost++; step() }
                PttQueue.Kind.WAIT -> { waited++; step() }
                PttQueue.Kind.END -> { now = null; ptt.played(q, true) }
            } } } }
            step()
        }
        fun live(from: String, data: ByteArray) { if (!ptt.onLive(from, data)) toCalls++ }

        /** Holds the button for [frames] packets of 40 ms. @return the recording's id. */
        fun talk(to: Phone, frames: Int, first: Int = 0): String {
            ptt.hold(); val id = ptt.begin(to.me.id)!!
            repeat(frames) { i -> w.later(40L * (i + 1)) { ptt.frame(byteArrayOf(0x79, (first + i).toByte(), 1, 2)) } }
            w.later(40L * frames + 5) { ptt.release() }
            return id
        }
    }

    private fun Phone.verdict(from: Phone, id: String, frames: Int): Ptt.Heard? { var h: Ptt.Heard? = null; ptt.onClip(from.me.id, id, frames * 40) { h = it }; w.run(1); return h }

    @Test fun packetLengths() {
        fun ms(vararg b: Int) = opusMs(ByteArray(b.size) { b[it].toByte() })
        assertEquals(0, ms()); assertEquals(20, ms(0x78)); assertEquals(40, ms(0x79)); assertEquals(40, ms(0x7a)); assertEquals(60, ms(0x7b, 3)); assertEquals(0, ms(0x7b))
        assertEquals(60, ms(0x18)); assertEquals(20, ms(0x08)); assertEquals(20, ms(0xf8)); assertEquals(10, ms(0x60))
    }

    @Test fun heardLiveAndNotPlayedAgain() = with(World()) {
        b.allow += a.me.id
        val id = a.talk(b, 100); run(1000)
        assertEquals(PttView(b.me.id, true, null), a.ptt.view); assertEquals(a.me.id, b.ptt.view.from)
        assertTrue(b.said.size > 15, "it plays while the other still speaks: ${b.said.size}")
        run(5000)
        assertEquals((0 until 100).toList(), b.said); assertEquals(PttView(), b.ptt.view); assertEquals(PttView(), a.ptt.view)
        assertEquals(Ptt.Heard.ALL, b.verdict(a, id, 100))
        // Someone else cannot mark a message as heard by using the same id
        assertEquals(Ptt.Heard.NONE, b.verdict(c, id, 100))
    }

    @Test fun theMessageMayArriveBeforeTheLastWords() = with(World()) {
        b.allow += a.me.id
        val id = a.talk(b, 50); run(1500)
        assertNull(b.verdict(a, id, 50)); var h: Ptt.Heard? = null
        b.ptt.onClip(a.me.id, id, 2000) { h = it }; run(200); assertNull(h); run(3000); assertEquals(Ptt.Heard.ALL, h)
    }

    @Test fun silentUntilTheOwnerAllowsThatPerson() = with(World()) {
        b.allow += c.me.id
        val id = a.talk(b, 50); run(4000)
        assertTrue(b.said.isEmpty()); assertEquals(0, b.opened); assertEquals(Ptt.Heard.NONE, b.verdict(a, id, 50))
    }

    @Test fun lostWordsLeaveTheMessageNew() = with(World()) {
        b.allow += a.me.id
        val id = a.talk(b, 100); run(1000); loss = .3; run(1000); loss = 0.0; run(4000)
        assertTrue(b.lost > 0); assertTrue(b.said.size in 85..99, "${b.said.size}"); assertEquals(Ptt.Heard.PART, b.verdict(a, id, 100))
        // A lost ending alone counts too
        val id2 = a.talk(b, 50); run(1900); loss = 1.0; run(400); loss = 0.0; run(6000)
        assertEquals(PttView(), b.ptt.view, "three silent seconds end it"); assertEquals(Ptt.Heard.PART, b.verdict(a, id2, 50))
    }

    @Test fun aLostStartIsSentAgain() = with(World(loss = 1.0)) {
        b.allow += a.me.id
        val id = a.talk(b, 50); run(100); loss = 0.0; run(5000)
        assertTrue(b.said.first() in 1..8, "${b.said.first()}"); assertEquals(49, b.said.last()); assertEquals(Ptt.Heard.PART, b.verdict(a, id, 50))
        assertEquals(1, b.opened)
    }

    @Test fun nothingHeardWhenEverythingIsLost() = with(World(loss = 1.0)) { b.allow += a.me.id; val id = a.talk(b, 25); run(8000); assertEquals(Ptt.Heard.NONE, b.verdict(a, id, 25)) }

    @Test fun offlineSendsNoSound() = with(World()) {
        b.online = false; a.talk(b, 100); run(200)
        assertFalse(a.ptt.view.live); assertEquals(b.me.id, a.ptt.view.to); val sent = wire.size; run(2000); assertEquals(sent, wire.size)
        run(5000); a.server = false; a.ptt.hold(); assertNotNull(a.ptt.begin(b.me.id)); assertFalse(a.ptt.view.live); a.ptt.release()
    }

    @Test fun bothAtOnceAreBothHeardOneAfterTheOther() = with(World()) {
        a.allow += b.me.id; b.allow += a.me.id
        val x = a.talk(b, 50); run(300); val y = b.talk(a, 50, 100); run(1000)
        assertTrue(b.said.size < 10, "b's loudspeaker is quiet while b talks"); assertTrue(a.said.isEmpty())
        assertEquals(b.me.id, a.ptt.view.from)
        run(8000)
        assertEquals((0 until 50).toList(), b.said); assertEquals((100 until 150).toList(), a.said)
        assertEquals(Ptt.Heard.ALL, b.verdict(a, x, 50)); assertEquals(Ptt.Heard.ALL, a.verdict(b, y, 50))
    }

    @Test fun twoPeopleToOneTakeTurns() = with(World()) {
        b.allow += listOf(a.me.id, c.me.id)
        a.talk(b, 40); run(500); val id = c.talk(b, 40, 100); run(9000)
        assertEquals((0 until 40) + (100 until 140), b.said); assertEquals(Ptt.Heard.ALL, b.verdict(c, id, 40))
    }

    @Test fun waitsForARecordedMessageToFinish() = with(World()) {
        b.allow += a.me.id; b.busy = true
        val id = a.talk(b, 40); run(4000); assertTrue(b.said.isEmpty()); assertTrue(b.ptt.busy)
        b.busy = false; b.ptt.playNext(); run(4000); assertEquals(40, b.said.size); assertEquals(Ptt.Heard.ALL, b.verdict(a, id, 40))
    }

    @Test fun recordedMessagesTakeTheirTurn() = with(World()) {
        b.allow += a.me.id; val told = ArrayList<Ptt.Heard>()
        fun clip(n: Int) = List(20) { byteArrayOf(0x79, (n + it).toByte()) }
        a.talk(b, 20); run(400); b.ptt.playClip(c.me.id, "1", clip(100)) { told += it }; b.ptt.playClip(c.me.id, "2", clip(200)) { told += it }
        run(1200); assertNull(b.ptt.view.from.takeIf { it == c.me.id }); run(2000)
        assertEquals((0 until 20) + (100 until 120) + (200 until 220), b.said); assertEquals(listOf(Ptt.Heard.ALL, Ptt.Heard.ALL), told)
        b.ptt.playClip(c.me.id, "3", clip(0)) { told += it }; run(300); b.ptt.silence(); assertEquals(Ptt.Heard.PART, told.last())
    }

    @Test fun quickPressesPlayInOrder() = with(World()) {
        b.allow += a.me.id
        a.talk(b, 10); run(450); a.talk(b, 10, 10); run(450); a.talk(b, 10, 20); run(5000)
        assertEquals((0 until 30).toList(), b.said); assertEquals(3, b.opened)
    }

    @Test fun aCallStopsIt() = with(World()) {
        b.allow += a.me.id
        val id = a.talk(b, 100); run(1000); b.call = true; b.ptt.silence(); val n = b.said.size; run(5000)
        assertEquals(n, b.said.size); assertEquals(Ptt.Heard.PART, b.verdict(a, id, 100))
        a.talk(b, 10); run(3000); assertEquals(n, b.said.size); a.call = true; assertNull(a.ptt.begin(b.me.id))
    }

    @Test fun replaysForgeriesAndStrangersAreRefused() = with(World()) {
        b.allow += listOf(a.me.id, c.me.id)
        a.talk(b, 20); run(3000); assertEquals(20, b.said.size)
        // A server that repeats what it saw, at once or later
        val old = wire.toList(); old.forEach { b.live(a.me.id, it.third) }; run(3000); assertEquals(20, b.said.size)
        // A server that also turns the clock back, after the app was started again
        b.ptt = b.start(); b.skew = -3000; old.forEach { b.live(a.me.id, it.third) }; run(3000); assertEquals(20, b.said.size); b.skew = 0
        // The same press delivered as if from another person
        old.forEach { b.live(c.me.id, it.third) }; run(3000); assertEquals(20, b.said.size)
        // Held back for longer than ten seconds
        delay = 11_000; a.talk(b, 20); run(20_000); assertEquals(20, b.said.size); delay = 40
        // Blocked
        b.store.blocked += a.me.id; a.talk(b, 20); run(3000); assertEquals(20, b.said.size)
        // A damaged packet, an empty one, and signals of calls go on to the calls
        val before = b.toCalls; b.live(a.me.id, byteArrayOf()); b.live(a.me.id, byteArrayOf(0, 1, 2)); b.live(a.me.id, ByteArray(40) { 2 })
        val call = Envelope.private(c.me, b.card, JSONObject().put("k", "call").toString().toByteArray(), clock, 60); b.live(c.me.id, byteArrayOf(0) + call.bytes)
        assertEquals(before + 4, b.toCalls)
    }

    @Test fun clocksMayDifferALittle() = with(World()) {
        b.allow += a.me.id; b.skew = 9_000; a.talk(b, 20); run(3000); assertEquals(20, b.said.size)
        b.skew = -12_000; a.talk(b, 20); run(3000); assertEquals(20, b.said.size)
    }

    @Test fun oneCannotFloodTheMemory() {
        val q = PttQueue("x", "y"); repeat(5000) { q.put(it.toLong(), byteArrayOf(0x79, 1)) }; q.finish()
        var n = 0; while (q.next().kind == PttQueue.Kind.PLAY) n++; assertEquals(31_000 / 40, n)
    }

    @Test fun theRecordingKeepsItsId() {
        val net = Net(2); val (x, y) = net.phones; x.engine.learnCard(y.card); y.engine.learnCard(x.card)
        val got = ArrayList<String>(); y.engine.onVoice = { m, id -> got += "$id ${Engine.voiceMs(m.text)} ${m.senderId == x.me.id}" }
        net.connect(x, y); val id = "ab".repeat(16)
        x.engine.sendVoice(y.me.id, 1200, VoiceClip.pack(listOf(byteArrayOf(0x79, 1))), id); net.run()
        assertEquals(listOf("$id 1200 true"), got)
    }
}
