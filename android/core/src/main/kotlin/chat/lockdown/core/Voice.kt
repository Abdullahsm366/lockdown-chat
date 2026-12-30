package chat.lockdown.core

/** Packs two Opus packets of the same kind into one (RFC 6716, section 3.2), so a call sends fewer and larger frames. */
object OpusPack {
    fun pair(a: ByteArray, b: ByteArray): ByteArray? {
        // Only plain packets of one frame, with the same settings
        if (a.isEmpty() || b.isEmpty() || a[0] != b[0] || a[0].toInt() and 3 != 0) return null
        val toc = a[0].toInt(); val n = a.size - 1
        if (n == b.size - 1) return byteArrayOf((toc or 1).toByte()) + a.copyOfRange(1, a.size) + b.copyOfRange(1, b.size)
        val length = if (n < 252) byteArrayOf(n.toByte()) else { val first = 252 + (n and 3); byteArrayOf(first.toByte(), ((n - first) / 4).toByte()) }
        return byteArrayOf((toc or 2).toByte()) + length + a.copyOfRange(1, a.size) + b.copyOfRange(1, b.size)
    }
}

/**
 * Smooths the arrival of voice packets. Waits for a few before it starts, and waits for one more
 * each time it runs dry, up to [MAX]. Goes back down after a long smooth stretch.
 */
class JitterBuffer {
    enum class Kind { PLAY, LOST, WAIT }
    class Next(val kind: Kind, val packet: ByteArray? = null)

    private val held = java.util.TreeMap<Long, ByteArray>()
    private var next = -1L
    private var filling = true
    private var smooth = 0
    var target = START; private set

    @Synchronized fun put(seq: Long, packet: ByteArray) {
        if (seq < next) return
        held[seq] = packet
        // After a long gap, or when the clocks drift, old packets only add delay
        while (held.size > target + SLACK) { held.pollFirstEntry(); next = held.firstKey() }
    }

    @Synchronized fun next(): Next {
        if (filling) { if (held.size < target) return Next(Kind.WAIT); filling = false; next = held.firstKey() }
        if (held.isEmpty()) { filling = true; smooth = 0; target = minOf(target + 1, MAX); return Next(Kind.WAIT) }
        if (++smooth >= SMOOTH && target > MIN) { target--; smooth = 0 }
        return held.remove(next++)?.let { Next(Kind.PLAY, it) } ?: Next(Kind.LOST)
    }

    companion object { const val START = 3; const val MIN = 2; const val MAX = 10; const val SLACK = 3; const val SMOOTH = 750 }
}

/** A recorded voice message: Opus packets one after another, each preceded by its size in two bytes. */
object VoiceClip {
    const val MAX_MS = 30_000
    /** The protocol's limit is 64 KiB. */
    const val MAX_BYTES = 65_536

    fun pack(packets: List<ByteArray>): ByteArray {
        val out = java.io.ByteArrayOutputStream()
        packets.forEach { out.write(it.size ushr 8); out.write(it.size); out.write(it) }
        return out.toByteArray()
    }

    /** @return null if damaged. */
    fun unpack(b: ByteArray): List<ByteArray>? {
        val all = ArrayList<ByteArray>(); var i = 0
        while (i < b.size) {
            if (i + 2 > b.size) return null
            val n = (b[i].toInt() and 0xff shl 8) or (b[i + 1].toInt() and 0xff); i += 2
            if (n == 0 || i + n > b.size) return null
            all += b.copyOfRange(i, i + n); i += n
        }
        return all.takeIf { it.isNotEmpty() }
    }
}
