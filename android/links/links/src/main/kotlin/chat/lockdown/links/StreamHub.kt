package chat.lockdown.links

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.Semaphore
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

/**
 * Turns any byte stream (TCP socket, Bluetooth RFCOMM or L2CAP socket) into a [Pipe].
 *
 * On the wire, big-endian:
 *   hello   "LDS1" || 8 random bytes chosen once per run
 *   record  kind(1) || length(4) || bytes
 * kind 0 is a frame, 1 confirms frames with the count taken so far (4 bytes), 2 is an empty sign of life.
 * 3 is live sound or video, 4 confirms the bytes of video, 5 to 7 are parts of files.
 * 8 is the caller's key and 9 the answer; after them every record travels inside a sealed one, 10. See docs/LINKS.md
 */
class StreamHub(private val loop: Loop, private val host: PipeHost, val token: ByteArray = ByteArray(8).also { SecureRandom().nextBytes(it) }, private val seal: Sealing? = null) {
    private val live = HashMap<String, Stream>()
    /** Connections that have not said hello yet, the oldest first. */
    private val fresh = LinkedHashSet<Stream>()

    fun connected(via: String) = live.values.count { it.via == via }
    fun has(via: String, token: ByteArray) = "$via ${hex(token)}" in live
    fun closeAll(via: String) = (live.values + fresh).filter { it.via == via }.forEach { it.close() }

    /**
     * Call on the loop. [weCalled] is true on the side that opened the connection. No more than [most] links stay open
     * over one technology. An honest device says hello at once, so many silent connections only push each other out.
     */
    fun adopt(via: String, input: InputStream, output: OutputStream, socket: Closeable, weCalled: Boolean, most: Int = MAX_LINKS, ended: () -> Unit = {}) {
        fresh.filter { it.via == via }.let { l -> if (l.size >= MAX_FRESH) l.first().close() }
        Stream(via, input, output, socket, weCalled, most, ended).also { fresh += it }.begin()
    }

    private inner class Stream(
        override val via: String, input: InputStream, private val output: OutputStream,
        private val socket: Closeable, override val weCalled: Boolean, private val most: Int, private val ended: () -> Unit,
    ) : Pipe {
        private val input = DataInputStream(input.buffered())
        private val queue = Lanes()
        private var queued = 0L
        private val waiting = ArrayDeque<Pair<Int, (Boolean) -> Unit>>()
        @Volatile private var taken = 0L
        /** A confirmation counts everything so far, so one waiting to be written is enough. */
        private val confirming = AtomicBoolean()
        /** The reader waits here while the app is busy, and so does the sender behind it. */
        private val room = Semaphore(MAX_UNREAD)
        private var events: PipeEvents? = null
        private var key: String? = null
        private var up = true
        override var heard = loop.now(); private set
        private var startedBySmaller = false

        fun begin() {
            queue.put(FIRST, MAGIC + token)
            thread(name = "links-write", isDaemon = true) { write() }
            thread(name = "links-read", isDaemon = true) { read() }
            loop.later(HELLO_MS) { if (up && key == null) close() }
            life()
        }

        private fun life() {
            loop.later(LIFE_MS) {
                if (!up) return@later
                if (loop.now() - heard > SILENCE_MS) return@later close()
                if (key != null && queue.isEmpty()) queue.put(FIRST, record(LIFE, ByteArray(0)))
                life()
            }
        }

        private fun write() {
            try {
                while (true) {
                    var b = queue.take()
                    if (b.isEmpty()) return
                    if (b === CONFIRM) { confirming.set(false); b = record(TAKEN, put32(taken)) }
                    if (b === SEEN) { showing.set(false); b = record(GOT, put32(videoIn)) }
                    val w = writing
                    output.write(if (w == null || b[0] == ANSWER || b[0] == MAGIC[0]) b else w.seal(b))
                    if (queue.isEmpty()) output.flush()
                }
            } catch (_: IOException) { loop.post { close() } }
        }

        private fun read() {
            try {
                val hello = ByteArray(12).also(input::readFully)
                if (!hello.copyOf(4).contentEquals(MAGIC)) throw IOException("not ours")
                var waits = if (seal != null && via != Via.NFC) agree(seal, hello) else null
                loop.post { greeted(hello.copyOfRange(4, 12)) }
                while (true) {
                    val r = waits ?: next(); waits = null
                    val kind = r[0]; val b = r.copyOfRange(5, r.size)
                    if (kind == LIVE && !allowed(b.size + EACH)) continue
                    if (kind == Pipe.ASK || kind == Pipe.NONE) asked()
                    // More than this is not in memory at once, because the reader stops here
                    val cost = b.size + 1024
                    room.acquire(cost)
                    loop.post { try { if (up) arrived(kind, b) } finally { room.release(cost) } }
                }
            } catch (_: IOException) { loop.post { close() } }
        }

        // Sealing. On the reading thread, before anything else is said

        @Volatile private var writing: Gcm? = null
        private var reading: Gcm? = null
        @Volatile override var channel: ByteArray? = null; private set

        /** @return the first record of an app that knows no sealed links. The link then stays open to all on the network, as before. */
        private fun agree(seal: Sealing, hello: ByteArray): ByteArray? {
            val ours = MAGIC + token
            val offer = if (weCalled) seal.offer().also { queue.put(FIRST, record(KEY, it.key)) } else null
            val r = next()
            val body = r.copyOfRange(5, r.size)
            val s = if (offer != null) {
                if (r[0] != ANSWER) return r
                offer.finish(body, ours + hello) ?: throw IOException("wrong answer")
            } else {
                if (r[0] != KEY) return r
                val (answer, s) = seal.answer(body, hello + ours) ?: throw IOException("wrong key")
                queue.put(FIRST, record(ANSWER, answer)); s
            }
            reading = Gcm(if (weCalled) s.host else s.caller); writing = Gcm(if (weCalled) s.caller else s.host); channel = s.channel
            return null
        }

        /** The next record, opened: kind, four bytes, content. */
        private fun next(): ByteArray {
            val head = ByteArray(5).also(input::readFully)
            val size = u32(head, 1)
            val r = reading
            if (r != null && head[0] != SEALED || size !in (if (r != null) 17L..MAX_RECORD.toLong() else sizes(head[0]))) throw IOException("size $size")
            val b = ByteArray(size.toInt()).also(input::readFully)
            if (r == null) return head + b
            val open = r.open(head, b)
            if (open.size - 1L !in sizes(open[0])) throw IOException("size ${open.size}")
            return ByteArray(open.size + 4).also { it[0] = open[0]; open.copyInto(it, 5, 1) }
        }
        private fun sizes(kind: Byte): LongRange = when (kind) {
            TAKEN, GOT -> 4L..4L; LIVE -> 2L..MAX_LIVE + 1L; Pipe.ASK -> 28L..28L; Pipe.PART -> 25L..MAX_PART.toLong(); Pipe.NONE -> 17L..17L; KEY -> 1216L..1216L; ANSWER -> 1120L..1120L
            else -> 0L..MAX_RECORD.toLong()
        }

        /** Two phones can call each other at once. Both keep the call made by the smaller token. */
        private fun greeted(theirs: ByteArray) {
            if (!up || theirs.contentEquals(token)) return close()
            val k = "$via ${hex(theirs)}"
            startedBySmaller = (hex(token) < hex(theirs)) == weCalled
            val old = live[k]
            if (old != null) {
                if (old.startedBySmaller && !startedBySmaller) return close()
                // The token is public. A link that works is not given up for a stranger who repeats it.
                if (old.startedBySmaller == startedBySmaller && loop.now() - old.heard < ALIVE_MS) return close()
                old.close()
            } else if (connected(via) >= most) return close()
            fresh -= this
            key = k
            live[k] = this
            events = host.opened(this)
        }

        private fun arrived(kind: Byte, b: ByteArray) {
            heard = loop.now()
            if (kind in LIVE..Pipe.NONE && channel == null) return
            when (kind) {
                FRAME -> {
                    if (b.isEmpty()) return
                    events?.onFrame(b)
                    taken = (taken + 1) and 0xffffffffL
                    if (up && confirming.compareAndSet(false, true)) queue.put(FIRST, CONFIRM)
                }
                LIVE -> {
                    val p = b[0].toInt()
                    if (p !in 0..2) return
                    if (p == 2) { videoIn = (videoIn + b.size - 1) and 0xffffffffL; if (showing.compareAndSet(false, true)) queue.put(FIRST, SEEN) }
                    events?.onLive(p, b.copyOfRange(1, b.size))
                }
                GOT -> if (b.size == 4) {
                    val open = (videoOut - u32(b, 0)) and 0xffffffffL
                    // Nobody can confirm more than was sent
                    if (open <= videoBacklog) videoBacklog = open
                }
                Pipe.ASK, Pipe.PART, Pipe.NONE -> events?.onFile(kind, b)
                TAKEN -> if (b.size == 4) {
                    val upTo = u32(b, 0)
                    while (confirmed != upTo && waiting.isNotEmpty()) {
                        confirmed = (confirmed + 1) and 0xffffffffL
                        val (size, done) = waiting.removeFirst()
                        queued -= size
                        done(true)
                    }
                }
            }
        }
        private var confirmed = 0L

        // Live traffic and files

        @Volatile private var videoIn = 0L
        private val showing = AtomicBoolean()
        private var videoOut = 0L
        override var videoBacklog = 0L; private set
        private var second = 0L
        private var inSecond = 0
        private var askSecond = 0L
        private var asks = 0
        /** Each question costs a look into the database. Whoever asks too fast is read more slowly, so nothing honest is lost. */
        private fun asked() {
            val t = System.nanoTime() / 1_000_000
            if (t / 1000 != askSecond) { askSecond = t / 1000; asks = 0 }
            if (++asks > MAX_ASKS) Thread.sleep(1000 - t % 1000)
        }
        /** On the reading thread. */
        private fun allowed(size: Int): Boolean {
            val s = System.nanoTime() / 1_000_000_000
            if (s != second) { second = s; inSecond = 0 }
            inSecond += size
            return inSecond <= MAX_LIVE_SECOND
        }

        override fun live(priority: Int, data: ByteArray): Boolean {
            if (!up || channel == null || priority !in 0..2 || data.size !in 1..MAX_LIVE) return false
            val b = record(LIVE, byteArrayOf(priority.toByte()) + data)
            if (priority == 2) {
                videoOut = (videoOut + data.size) and 0xffffffffL; videoBacklog += data.size
                // What is dropped here will never be confirmed
                queue.put(VIDEO, b, LATE_MS) { loop.post { videoOut = (videoOut - data.size) and 0xffffffffL; videoBacklog = (videoBacklog - data.size).coerceAtLeast(0) } }
            } else queue.put(FIRST, b, if (priority == 1) LATE_MS else 0)
            return true
        }

        override fun file(kind: Byte, bytes: ByteArray): Boolean {
            if (!up || channel == null || bytes.size !in 1..MAX_PART || queue.waiting(FILES) > MAX_FILES) return false
            queue.put(FILES, record(kind, bytes))
            return true
        }

        override fun send(frame: ByteArray, done: (Boolean) -> Unit) {
            if (!up || frame.size !in 1..MAX_FRAME || queued + frame.size > MAX_QUEUED) return done(false)
            queued += frame.size
            waiting += frame.size to done
            queue.put(FRAMES, record(FRAME, frame))
        }

        override fun close() {
            if (!up) return
            up = false
            fresh -= this
            key?.let { if (live[it] === this) live.remove(it) }
            queue.end()
            thread(name = "links-close", isDaemon = true) { try { socket.close() } catch (_: IOException) {} }
            val left = waiting.map { it.second }
            waiting.clear()
            left.forEach { it(false) }
            events?.onClosed()
            ended()
        }

        private fun record(kind: Byte, b: ByteArray): ByteArray = byteArrayOf(kind) + put32(b.size.toLong()) + b
    }

    companion object {
        private val MAGIC = "LDS1".toByteArray()
        private const val FRAME: Byte = 0
        private const val TAKEN: Byte = 1
        private const val LIFE: Byte = 2
        private const val LIVE: Byte = 3
        private const val GOT: Byte = 4
        private const val KEY: Byte = 8
        private const val ANSWER: Byte = 9
        private const val SEALED: Byte = 10
        private const val FIRST = 0; private const val FRAMES = 1; private const val VIDEO = 2; private const val FILES = 3
        const val MAX_LIVE = 16 * 1024
        /** 4 Mbit/s. */
        private const val MAX_LIVE_SECOND = 500_000
        /** What handling one record costs besides its bytes. */
        private const val EACH = 64
        private const val MAX_ASKS = 256
        private const val LATE_MS = 400L
        const val MAX_PART = 16 * 1024 + 24
        private const val MAX_FILES = 1024 * 1024
        private val SEEN = ByteArray(1)
        private val CONFIRM = ByteArray(1)
        private const val MAX_RECORD = 256 * 1024
        /** With its kind and seal it still fits into one record. */
        const val MAX_FRAME = MAX_RECORD - 17
        const val MAX_LINKS = 24
        private const val MAX_FRESH = 16
        private const val MAX_UNREAD = 512 * 1024
        private const val ALIVE_MS = 20_000L
        private const val MAX_QUEUED = 8L * 1024 * 1024
        private const val HELLO_MS = 10_000L
        private const val LIFE_MS = 15_000L
        private const val SILENCE_MS = 50_000L
    }
}

/** One direction of a sealed link. A record that is missing, repeated or changed does not open, and the link ends. */
private class Gcm(key: ByteArray) {
    private val key = javax.crypto.spec.SecretKeySpec(key, "AES")
    private var n = 0L
    private fun cipher(mode: Int, head: ByteArray) = javax.crypto.Cipher.getInstance("AES/GCM/NoPadding").apply {
        init(mode, key, javax.crypto.spec.GCMParameterSpec(128, java.nio.ByteBuffer.allocate(12).putInt(0).putLong(n++).array())); updateAAD(head)
    }
    /** [record] as it would travel on an open link. */
    fun seal(record: ByteArray): ByteArray {
        val head = byteArrayOf(10) + put32(record.size - 5 + 1 + 16L)
        val c = cipher(javax.crypto.Cipher.ENCRYPT_MODE, head)
        val out = ByteArray(head.size + record.size - 4 + 16); head.copyInto(out)
        val at = 5 + c.update(record, 0, 1, out, 5)
        c.doFinal(record, 5, record.size - 5, out, at)
        return out
    }
    fun open(head: ByteArray, b: ByteArray): ByteArray = try { cipher(javax.crypto.Cipher.DECRYPT_MODE, head).doFinal(b) } catch (_: java.security.GeneralSecurityException) { throw IOException("sealed record") }
}

/** What waits to be written, the most urgent lane first. Within a lane nothing overtakes. */
internal class Lanes {
    private class Item(val bytes: ByteArray, val until: Long, val late: () -> Unit)
    private val lanes = List(4) { ArrayDeque<Item>() }
    private val sizes = LongArray(4)
    private var over = false

    /** [ms]: drop it after waiting this long, and call [late]. 0: never. */
    @Synchronized fun put(lane: Int, bytes: ByteArray, ms: Long = 0, late: () -> Unit = {}) {
        if (over) return
        lanes[lane] += Item(bytes, if (ms == 0L) Long.MAX_VALUE else System.nanoTime() / 1_000_000 + ms, late); sizes[lane] += bytes.size.toLong()
        (this as Object).notifyAll()
    }
    /** Waits for the next one. Empty at the end. */
    @Synchronized fun take(): ByteArray {
        while (true) {
            if (over) return ByteArray(0)
            val lane = lanes.indexOfFirst { it.isNotEmpty() }
            if (lane < 0) { (this as Object).wait(); continue }
            val i = lanes[lane].removeFirst(); sizes[lane] -= i.bytes.size.toLong()
            if (i.until < System.nanoTime() / 1_000_000) i.late() else return i.bytes
        }
    }
    @Synchronized fun waiting(lane: Int) = sizes[lane]
    @Synchronized fun isEmpty() = lanes.all { it.isEmpty() }
    @Synchronized fun end() { over = true; lanes.forEach { it.clear() }; (this as Object).notifyAll() }
}
