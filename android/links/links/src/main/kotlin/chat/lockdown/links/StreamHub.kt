package chat.lockdown.links

import java.io.Closeable
import java.io.DataInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.SecureRandom
import java.util.concurrent.LinkedBlockingQueue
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
 */
class StreamHub(private val loop: Loop, private val host: PipeHost, val token: ByteArray = ByteArray(8).also { SecureRandom().nextBytes(it) }) {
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
        private val queue = LinkedBlockingQueue<ByteArray>()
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
        private var heard = loop.now()
        private var startedBySmaller = false

        fun begin() {
            queue += MAGIC + token
            thread(name = "links-write", isDaemon = true) { write() }
            thread(name = "links-read", isDaemon = true) { read() }
            loop.later(HELLO_MS) { if (up && key == null) close() }
            life()
        }

        private fun life() {
            loop.later(LIFE_MS) {
                if (!up) return@later
                if (loop.now() - heard > SILENCE_MS) return@later close()
                if (key != null && queue.isEmpty()) queue += record(LIFE, ByteArray(0))
                life()
            }
        }

        private fun write() {
            try {
                while (true) {
                    var b = queue.take()
                    if (b.isEmpty()) return
                    if (b === CONFIRM) { confirming.set(false); b = record(TAKEN, put32(taken)) }
                    output.write(b)
                    if (queue.isEmpty()) output.flush()
                }
            } catch (_: IOException) { loop.post { close() } }
        }

        private fun read() {
            try {
                val hello = ByteArray(12).also(input::readFully)
                if (!hello.copyOf(4).contentEquals(MAGIC)) throw IOException("not ours")
                loop.post { greeted(hello.copyOfRange(4, 12)) }
                while (true) {
                    val kind = input.readByte()
                    val size = input.readInt()
                    if (size !in 0..MAX_FRAME) throw IOException("size $size")
                    val cost = size + 1024
                    room.acquire(cost)
                    val b = ByteArray(size).also(input::readFully)
                    loop.post { try { if (up) arrived(kind, b) } finally { room.release(cost) } }
                }
            } catch (_: IOException) { loop.post { close() } }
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
            when (kind) {
                FRAME -> {
                    if (b.isEmpty()) return
                    events?.onFrame(b)
                    taken = (taken + 1) and 0xffffffffL
                    if (up && confirming.compareAndSet(false, true)) queue += CONFIRM
                }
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

        override fun send(frame: ByteArray, done: (Boolean) -> Unit) {
            if (!up || frame.size !in 1..MAX_FRAME || queued + frame.size > MAX_QUEUED) return done(false)
            queued += frame.size
            waiting += frame.size to done
            queue += record(FRAME, frame)
        }

        override fun close() {
            if (!up) return
            up = false
            fresh -= this
            key?.let { if (live[it] === this) live.remove(it) }
            queue.clear(); queue += ByteArray(0)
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
        private val CONFIRM = ByteArray(1)
        const val MAX_FRAME = 256 * 1024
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
