package chat.lockdown.core

import java.io.ByteArrayOutputStream
import java.util.zip.CRC32

/**
 * Splits a message for Bluetooth Low Energy, where one write is at most MTU-3 bytes.
 *
 * Chunk layout (big-endian numbers):
 *   flags(1) | seq(2) | payload
 * flags: 0x01 first chunk, 0x02 last chunk.
 * The first chunk's payload starts with total(4) | crc32(4).
 * Chunks are ordered within one connection; any gap drops the whole message in progress.
 */
object Fragmenter {
    const val FIRST = 0x01
    const val LAST = 0x02
    const val HEADER = 3
    const val MAX_FRAME = 256 * 1024

    fun split(frame: ByteArray, maxChunk: Int): List<ByteArray> {
        require(maxChunk >= HEADER + 9) { "chunk too small" }
        require(frame.size in 1..MAX_FRAME) { "frame size ${frame.size}" }
        val body = Bytes.u32(frame.size.toLong()) + Bytes.u32(CRC32().apply { update(frame) }.value) + frame
        val step = maxChunk - HEADER
        val count = (body.size + step - 1) / step
        require(count <= 0x10000) { "too many chunks" }
        return List(count) { i ->
            val from = i * step
            val part = body.copyOfRange(from, minOf(from + step, body.size))
            var flags = 0
            if (i == 0) flags = flags or FIRST
            if (i == count - 1) flags = flags or LAST
            byteArrayOf(flags.toByte(), (i ushr 8).toByte(), i.toByte()) + part
        }
    }
}

/** Collects chunks from one connection. Not thread-safe; one instance per connection. */
class Reassembler(private val maxFrame: Int = Fragmenter.MAX_FRAME) {
    private var buffer: ByteArrayOutputStream? = null
    private var next = 0
    private var total = 0
    private var crc = 0L

    /** Returns the whole message when its last valid chunk arrives, otherwise null. */
    fun accept(chunk: ByteArray): ByteArray? {
        if (chunk.size < Fragmenter.HEADER) return reset()
        val flags = chunk[0].toInt()
        val seq = Bytes.readU16(chunk, 1)
        var offset = Fragmenter.HEADER
        if (flags and Fragmenter.FIRST != 0) {
            reset()
            if (seq != 0 || chunk.size < offset + 8) return null
            val size = Bytes.readU32(chunk, offset)
            if (size !in 1..maxFrame.toLong()) return null
            total = size.toInt()
            crc = Bytes.readU32(chunk, offset + 4)
            offset += 8
            buffer = ByteArrayOutputStream(minOf(total, 8192))
        }
        val out = buffer ?: return null
        if (seq != next || out.size() + chunk.size - offset > total) return reset()
        out.write(chunk, offset, chunk.size - offset)
        next++
        if (flags and Fragmenter.LAST == 0) return null
        val frame = out.toByteArray()
        val expectedCrc = crc
        val complete = frame.size == total
        reset()
        return frame.takeIf { complete && CRC32().apply { update(it) }.value == expectedCrc }
    }

    private fun reset(): ByteArray? {
        buffer = null; next = 0; total = 0; crc = 0
        return null
    }
}
