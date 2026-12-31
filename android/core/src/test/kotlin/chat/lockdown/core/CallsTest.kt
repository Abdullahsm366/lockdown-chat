package chat.lockdown.core

import java.util.PriorityQueue
import kotlin.random.Random
import kotlin.test.*

/** Whole calls between two phones on a virtual clock, over a path whose loss and delay the test controls. */
class CallsTest {
    private inner class World(var loss: Double = 0.0, var delay: Long = 40, var jitter: Long = 5) {
        var clock = 1_800_000_000_000L
        private var n = 0L
        private inner class Job(val at: Long, val order: Long, val run: () -> Unit)
        private val jobs = PriorityQueue<Job>(compareBy<Job> { it.at }.thenBy { it.order })
        fun later(ms: Long, b: () -> Unit) { jobs += Job(clock + ms, n++, b) }
        fun run(ms: Long) { val end = clock + ms; while (jobs.isNotEmpty() && jobs.peek().at <= end) jobs.poll().let { clock = it.at; it.run() }; clock = end }
        val rnd = Random(4)
        val a = Phone(this, "a"); val b = Phone(this, "b"); val c = Phone(this, "c")
        val all = listOf(a, b, c)
        init { for (x in all) for (y in all) x.store.putCard(y.card) }
        fun pass(from: Phone, to: String, data: ByteArray) {
            val y = all.first { it.me.id == to }
            if (!y.online) return later(10) { from.calls.onNotOnline(to) }
            if (rnd.nextDouble() >= loss) later(delay + rnd.nextLong(jitter + 1)) { y.calls.onLive(from.me.id, data) }
        }
    }

    private inner class Phone(val w: World, name: String) : Calls.Host {
        val me = Identity.generate(); val card = me.card(name, 1); val store = MemStore()
        val calls = Calls(me, store, { w.clock }, w::later, this)
        var online = true; var able: Level? = Level.VIDEO
        var view: CallView? = null; var ended: CallView? = null
        var heard = 0; var seen = 0; var backlog = 0L; var wanted = 0
        val levels = ArrayList<Level>()
        override fun live(to: String, priority: Int, data: ByteArray): Boolean { assertTrue(data.size <= 16 * 1024); w.pass(this, to, data); return true }
        override fun askPath(to: String) = w.later(20) { calls.onPath(to, listOf(PathLink("House", 12), PathLink("", 9))) }
        override fun videoBacklog() = backlog
        override fun best() = able
        override fun changed(v: CallView?) { view = v; if (v?.phase == CallPhase.ACTIVE && levels.lastOrNull() != v.level) levels += v.level }
        var hidden = false
        override fun hiddenCard() = card.takeIf { hidden }
        override fun learn(card: Card) = store.putCard(card)
        override fun audio(opus: ByteArray, seq: Long) { assertEquals(60, opus.size); heard++ }
        override fun picture(h264: ByteArray) { seen++ }
        override fun wantWholePicture() { wanted++ }
        override fun finished(v: CallView) { ended = v }

        /** Stands in for the microphone and camera. */
        fun media() {
            var i = 0
            fun audio() { w.later(40) { if (ended == null) { calls.sendAudio(ByteArray(60)); audio() } } }
            fun video() { w.later(66) { if (ended == null) { val whole = wanted > 0 || i % 30 == 0; if (whole) wanted = 0; i++
                calls.sendPicture(byteArrayOf(0, 0, 0, 1, if (whole) 0x65 else 0x41) + ByteArray(if (whole) 20_000 else 1500), whole); video() } } }
            audio(); video()
        }
    }

    private fun World.connected(video: Boolean = true) = apply {
        a.calls.dial(b.me.id, video); run(500)
        assertEquals(CallPhase.RINGING, a.view?.phase); assertEquals(CallPhase.INCOMING, b.view?.phase)
        b.calls.accept(false); run(300)
        assertEquals(CallPhase.ACTIVE, a.view?.phase); assertEquals(CallPhase.ACTIVE, b.view?.phase)
        a.media(); b.media()
    }

    @Test fun hiddenPeopleCallAndAreNotCalled() = with(World()) {
        a.hidden = true; b.store.cards -= a.me.id; a.calls.dial(b.me.id, false); run(500); assertEquals(CallPhase.INCOMING, b.view?.phase); assertEquals("a", b.store.card(a.me.id)?.name)
        b.calls.accept(false); run(300); assertEquals(CallPhase.ACTIVE, a.view?.phase); a.calls.hangUp(); run(500)
        c.calls.dial(a.me.id, false); run(50_000); assertNull(a.view); assertEquals(CallEnd.NO_ANSWER, c.ended?.end)
    }

    @Test fun aStrangersCallNeitherRingsNorIsAnswered() = with(World()) {
        b.store.openTo = OpenTo.ASK; a.calls.dial(b.me.id, false); run(50_000)
        assertNull(b.view); assertNull(b.ended); assertEquals(CallEnd.NO_ANSWER, a.ended?.end); assertTrue(a.levels.isEmpty())
        // The same as someone whose phone stays silent, so the caller cannot tell
        b.store.accept(a.me.id); a.ended = null; a.calls.dial(b.me.id, false); run(500); assertEquals(CallPhase.INCOMING, b.view?.phase)
    }

    @Test fun videoCallOnAGoodPath() = with(World().connected()) {
        run(20_000)
        assertEquals(listOf(Level.VIDEO), a.levels); assertEquals(Level.VIDEO, b.view!!.level)
        assertTrue(b.heard > 450, "audio ${b.heard}"); assertTrue(b.seen > 250, "pictures ${b.seen}")
        assertEquals(600, a.view!!.videoKbps); assertEquals(2, a.view!!.route!!.size)
        a.calls.hangUp(); run(200)
        assertEquals(CallEnd.HUNG_UP, b.ended!!.end); assertNull(b.view)
    }

    @Test fun degradesToVoiceThenChatThenRecovers() = with(World().connected()) {
        run(5000); assertEquals(Level.VIDEO, a.view!!.level)
        loss = .12; run(8000); assertEquals(Level.VOICE, a.view!!.level); assertEquals(Level.VOICE, b.view!!.level)
        val heardBefore = b.heard; run(3000); assertTrue(b.heard > heardBefore + 40)
        loss = .6; run(8000); assertEquals(Level.CHAT, a.view!!.level); assertEquals(Level.CHAT, b.view!!.level)
        loss = 0.0; run(60_000); assertEquals(Level.VIDEO, a.view!!.level, "${a.levels}"); assertEquals(Level.VIDEO, b.view!!.level)
        val seen = b.seen; run(3000); assertTrue(b.seen > seen + 30)
    }

    @Test fun delayAloneLowersTheLevel() = with(World().connected()) {
        run(5000); delay = 500; run(5000); assertEquals(Level.VOICE, a.view!!.level)
    }

    @Test fun silenceSuspendsThenEnds() = with(World().connected()) {
        run(3000); loss = 1.0; run(8000)
        assertEquals(Level.CHAT, a.view!!.level); assertNull(a.ended)
        run(60_000); assertEquals(CallEnd.LOST, a.ended!!.end); assertEquals(CallEnd.LOST, b.ended!!.end)
    }

    @Test fun voiceOnlyChoices() {
        with(World()) {
            a.calls.dial(b.me.id, true); run(300); b.calls.accept(true); run(300); a.media(); b.media(); run(5000)
            assertEquals(Level.VOICE, a.view!!.level); assertEquals(Level.VIDEO, b.view!!.possible); assertEquals(0, b.seen)
            b.calls.cap(Level.VIDEO); run(3000); assertEquals(Level.VIDEO, a.view!!.level); assertTrue(b.seen > 10)
            a.calls.cap(Level.CHAT); run(1000); assertEquals(Level.CHAT, b.view!!.level)
        }
        with(World()) { b.able = Level.VOICE; connected(); run(15_000); assertEquals(Level.VOICE, a.view!!.level); assertEquals(Level.VOICE, a.view!!.possible) }
    }

    @Test fun waysNotToTalk() {
        with(World()) { a.calls.dial(b.me.id, false); run(300); b.calls.hangUp(); run(300); assertEquals(CallEnd.REJECTED, a.ended!!.end) }
        with(World()) { b.online = false; a.calls.dial(b.me.id, false); run(300); assertEquals(CallEnd.OFFLINE, a.ended!!.end) }
        with(World()) { a.calls.dial(b.me.id, false); run(60_000); assertEquals(CallEnd.NO_ANSWER, a.ended!!.end); assertEquals(CallEnd.NO_ANSWER, b.ended!!.end) }
        with(World()) { loss = 1.0; a.calls.dial(b.me.id, false); run(5000); assertEquals(CallPhase.DIALING, a.view!!.phase); loss = 0.0; run(3000); assertEquals(CallPhase.RINGING, a.view!!.phase) }
        with(World().connected()) { c.calls.dial(a.me.id, false); run(300); assertEquals(CallEnd.BUSY, c.ended!!.end); assertEquals(b.me.id, a.view!!.peerId) }
        with(World()) { b.store.blocked += a.me.id; a.calls.dial(b.me.id, false); run(1000); assertNull(b.view) }
    }

    @Test fun bothDialAtOnce() = with(World()) {
        a.calls.dial(b.me.id, true); b.calls.dial(a.me.id, true); run(3000)
        assertEquals(CallPhase.ACTIVE, a.view!!.phase); assertEquals(CallPhase.ACTIVE, b.view!!.phase); assertEquals(a.view!!.id, b.view!!.id)
        a.media(); b.media(); run(3000); assertTrue(a.heard > 30 && b.heard > 30 && a.seen > 10)
    }

    @Test fun fullQueueDropsPictures() = with(World().connected()) {
        run(3000); a.backlog = 100_000; run(1000); val seen = b.seen; run(3000); assertEquals(seen, b.seen)
        a.backlog = 0; run(2000); assertTrue(b.seen > seen + 10); assertTrue(a.view!!.videoKbps < 600)
    }

    @Test fun framesRefuseTamperingAndReplay() {
        val key = Crypto.randomBytes(32); val s = FrameSealer(key); val o = FrameOpener(key)
        val f = s.seal(1, 77, "x".toByteArray()); val g = s.seal(1, 78, "y".toByteArray())
        assertEquals("y", String(o.open(g)!!.payload)); assertEquals(0, o.open(f)!!.seq); assertNull(o.open(f)); assertNull(o.open(g))
        assertNull(o.open(s.seal(1, 1, ByteArray(9)).also { it[15] = (it[15] + 1).toByte() }))
        assertNull(o.open(s.seal(2, 1, ByteArray(9)).also { it[0] = 1 })); assertNull(FrameOpener(Crypto.randomBytes(32)).open(f))
        val rnd = Random(1); repeat(2000) { assertNull(o.open(rnd.nextBytes(rnd.nextInt(60)))) }
    }

    @Test fun hostileSignalsNeverThrow() = with(World().connected()) {
        val rnd = Random(2); repeat(2000) { b.calls.onLive(a.me.id, byteArrayOf((it % 5).toByte()) + rnd.nextBytes(rnd.nextInt(80))) }
        val fake = Envelope.private(c.me, b.card, """{"k":"call","op":"end","call":"${b.view!!.id}"}""".toByteArray(), clock, 60)
        b.calls.onLive(a.me.id, byteArrayOf(0) + fake.bytes); b.calls.onLive(c.me.id, byteArrayOf(0) + fake.bytes)
        assertEquals(CallPhase.ACTIVE, b.view!!.phase)
    }

    @Test fun voiceReturnsWithTheLink() {
        val p = LevelPicker(Level.VOICE)
        assertEquals(Level.VOICE, p.update(0.0, 50, 1000, 0)); assertEquals(Level.CHAT, p.update(0.0, 50, 6000, 5000))
        assertEquals(Level.CHAT, p.update(0.0, 50, 12_000, 11_000)); assertEquals(Level.VOICE, p.update(0.0, 50, 100, 12_000))
        // A weak link still has to prove itself
        assertEquals(Level.CHAT, p.update(.5, 50, 100, 13_000)); assertEquals(Level.CHAT, p.update(0.0, 50, 100, 14_000))
    }

    // ---- Several devices of one person ----

    /** The phones a and b2 have what a real pair would have after linking: b is the person, b2 a further device. */
    private inner class Two : Calls.Host {
        val w = World(); val new = Phone(w, "b2")
        val a = Dev(w.a); val b = Dev(w.b); val b2 = Dev(new); val c = Dev(w.c); val all = listOf(a, b, b2, c)
        inner class Dev(val p: Phone) : Calls.Host by p {
            val engine = Engine(p.me, p.store, { w.clock }); val f get() = engine.family
            var view: CallView? = null; var ended: CallView? = null; var online = true
            val calls = Calls(p.me, p.store, { w.clock }, w::later, this, f)
            init { f.host = object : Family.Host { override fun card() = p.card } }
            override fun live(to: String, priority: Int, data: ByteArray): Boolean { val y = all.first { it.p.me.id == to }; if (!y.online) w.later(10) { calls.onNotOnline(to) } else w.later(40) { y.calls.onLive(p.me.id, data) }; return true }
            override fun askPath(to: String) {}
            override fun changed(v: CallView?) { view = v }
            override fun finished(v: CallView) { ended = v }
        }
        init {
            for (x in all) for (y in all) if (y !== b2) x.p.store.putCard(y.p.card)
            b.f.add(DeviceEntry.consent(b.p.me.id, b2.p.me, w.clock), b2.p.card); b2.f.join(b.f.list!!, listOf(b.p.card))
            a.f.learn(b.f.list!!, listOf(b.p.card, b2.p.card)); c.f.learn(b.f.list!!, listOf(b.p.card, b2.p.card))
        }
        override fun live(to: String, priority: Int, data: ByteArray) = true
        override fun askPath(to: String) {}; override fun videoBacklog() = 0L; override fun best() = Level.VIDEO; override fun changed(v: CallView?) {}
        override fun audio(opus: ByteArray, seq: Long) {}; override fun picture(h264: ByteArray) {}; override fun wantWholePicture() {}; override fun finished(v: CallView) {}
    }

    @Test fun everyDeviceRingsAndOneTakesTheCall() = with(Two()) {
        a.calls.dial(b.p.me.id, true); w.run(500)
        for (x in listOf(b, b2)) { assertEquals(CallPhase.INCOMING, x.view?.phase); assertEquals(a.p.me.id, x.view?.peerId) }
        b2.calls.accept(false); w.run(500)
        assertEquals(CallPhase.ACTIVE, a.view?.phase); assertEquals(b.p.me.id, a.view?.peerId); assertEquals(b2.p.me.id, a.view?.device); assertEquals(CallEnd.ELSEWHERE, b.ended?.end); assertNull(b.view)
        val heard = b2.p.heard; a.calls.sendAudio(ByteArray(60)); w.run(100); assertEquals(heard + 1, b2.p.heard); assertEquals(0, b.p.heard)
        // The other device cannot end it
        w.run(12_000); assertEquals(CallPhase.ACTIVE, a.view?.phase); b2.calls.hangUp(); w.run(200); assertEquals(CallEnd.HUNG_UP, a.ended?.end)
    }

    @Test fun aDeviceThatIsAwayOrRefuses() = with(Two()) {
        b.online = false; a.calls.dial(b.p.me.id, false); w.run(500); assertEquals(CallPhase.RINGING, a.view?.phase); assertEquals(CallPhase.INCOMING, b2.view?.phase)
        b.online = true; w.run(3000); assertEquals(CallPhase.INCOMING, b.view?.phase, "it comes back while the other one rings")
        b.calls.hangUp(); w.run(500); assertEquals(CallEnd.REJECTED, a.ended?.end); assertEquals(CallEnd.ELSEWHERE, b2.ended?.end)
        for (x in listOf(b, b2)) x.online = false; a.ended = null; a.calls.dial(b.p.me.id, false); w.run(500); assertEquals(CallEnd.OFFLINE, a.ended?.end)
        for (x in listOf(b, b2)) x.online = true; a.ended = null; b.ended = null; a.calls.dial(b.p.me.id, false); w.run(500); a.calls.hangUp(); w.run(200); assertNull(b.view); assertNull(b2.view); assertEquals(CallEnd.NO_ANSWER, b2.ended?.end)
        // One is in a call already, and the other still rings
        c.calls.dial(b.p.me.id, false); w.run(300); b.calls.accept(false); w.run(300); a.ended = null; a.calls.dial(b.p.me.id, false); w.run(500)
        assertNull(a.ended); b2.calls.accept(false); w.run(300); assertEquals(CallPhase.ACTIVE, a.view?.phase); assertEquals(CallPhase.ACTIVE, c.view?.phase)
    }

    @Test fun aLinkedDeviceCallsAsThePerson() = with(Two()) {
        // C's app has no list of its own, but A's has
        a.f.connected(); a.f.unknown(); b2.calls.dial(a.p.me.id, false); w.run(300); assertNull(b2.view, "without a list of theirs it says so"); assertTrue(b2.calls.cannot(a.p.me.id))
        b2.f.learn(a.f.list!!, listOf(a.p.card)); b2.calls.dial(a.p.me.id, false); w.run(300)
        assertEquals(b.p.me.id, a.view?.peerId); a.calls.accept(false); w.run(300); assertEquals(CallPhase.ACTIVE, b2.view?.phase); b2.calls.hangUp(); w.run(200); assertNull(a.view)
        // Both call at once: the smaller account decides, whichever device it is
        a.calls.dial(b.p.me.id, false); b2.calls.dial(a.p.me.id, false); w.run(3000)
        assertEquals(CallPhase.ACTIVE, a.view?.phase); assertEquals(CallPhase.ACTIVE, b2.view?.phase); assertEquals(a.view?.id, b2.view?.id); assertNull(b.view)
    }
}
