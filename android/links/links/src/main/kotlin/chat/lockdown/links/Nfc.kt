package chat.lockdown.links

import java.io.IOException
import java.io.InputStream
import java.io.OutputStream

/**
 * Two phones held together. One acts as a card reader and the other as a card, and only the reader can speak first.
 * So the reader keeps asking, and each question and answer carries the next bytes of a two-way stream.
 *   select   00 A4 04 00 07 F0 4C 44 43 48 41 54 00      answer 90 00
 *   exchange 80 10 00 00 length bytes 00                 answer bytes 90 00
 */
class NfcEnd {
    private val outBox = Bytes(); private val inBox = Bytes()
    val input: InputStream = object : InputStream() {
        override fun read(): Int { val b = ByteArray(1); return if (read(b, 0, 1) < 0) -1 else b[0].toInt() and 0xff }
        override fun read(b: ByteArray, off: Int, len: Int) = inBox.take(b, off, len, wait = true)
        override fun available() = inBox.size()
    }
    val output: OutputStream = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) = outBox.put(b.copyOfRange(off, off + len))
    }
    fun close() { outBox.close(); inBox.close() }

    // ---- reader ----
    /** One round. @return true if any byte moved, so the next round should follow at once. */
    @Throws(IOException::class)
    fun round(transceive: (ByteArray) -> ByteArray): Boolean {
        val out = outBox.chunk(MAX)
        val r = transceive(if (out.isEmpty()) byteArrayOf(0x80.toByte(), 0x10, 0, 0, 0) else byteArrayOf(0x80.toByte(), 0x10, 0, 0, out.size.toByte()) + out + 0)
        if (r.size < 2 || r[r.size - 2] != 0x90.toByte() || r[r.size - 1] != 0.toByte()) throw IOException("card said no")
        inBox.put(r.copyOf(r.size - 2))
        return out.isNotEmpty() || r.size > 2
    }

    // ---- card ----
    fun answer(command: ByteArray): ByteArray {
        if (command.size < 5 || command[0] != 0x80.toByte() || command[1] != 0x10.toByte()) return NO
        val n = if (command.size == 5) 0 else command[4].toInt() and 0xff
        if (command.size < 5 + n) return NO
        inBox.put(command.copyOfRange(5, 5 + n))
        return outBox.chunk(MAX) + OK
    }

    private class Bytes {
        private val q = ArrayDeque<ByteArray>(); private var head = 0; private var total = 0; private var closed = false
        private val lock = Object()
        fun size() = synchronized(lock) { total }
        fun put(b: ByteArray) { if (b.isNotEmpty()) synchronized(lock) { if (closed) throw IOException("closed"); q += b; total += b.size; lock.notifyAll() } }
        fun close() = synchronized(lock) { closed = true; lock.notifyAll() }
        fun take(b: ByteArray, off: Int, len: Int, wait: Boolean): Int = synchronized(lock) {
            while (wait && total == 0 && !closed) lock.wait()
            if (total == 0) return if (closed) -1 else 0
            var n = 0
            while (n < len && q.isNotEmpty()) {
                val f = q.first(); val k = minOf(len - n, f.size - head)
                System.arraycopy(f, head, b, off + n, k); n += k; head += k
                if (head == f.size) { q.removeFirst(); head = 0 }
            }
            total -= n
            n
        }
        fun chunk(max: Int): ByteArray { val b = ByteArray(max); return b.copyOf(take(b, 0, max, false).coerceAtLeast(0)) }
    }

    companion object {
        const val AID = "F04C4443484154"
        val SELECT = byteArrayOf(0, 0xA4.toByte(), 4, 0, 7, 0xF0.toByte(), 0x4C, 0x44, 0x43, 0x48, 0x41, 0x54, 0)
        val OK = byteArrayOf(0x90.toByte(), 0)
        val NO = byteArrayOf(0x6D, 0)
        private const val MAX = 240
        fun isSelect(c: ByteArray) = c.size >= 12 && c.copyOf(12).contentEquals(SELECT.copyOf(12))
    }
}
