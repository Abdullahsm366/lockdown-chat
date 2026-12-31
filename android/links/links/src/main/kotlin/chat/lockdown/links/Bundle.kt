package chat.lockdown.links

import java.io.ByteArrayOutputStream

/**
 * Messages as a file, for a memory card, a USB stick, a cable, or any app that shares files. It holds what a phone
 * carries: cards, envelopes and acknowledgements.
 *   "LDX1", then items: kind(1) || length(4) || bytes, then the first 8 bytes of SHA-256 of everything before
 */
object Bundle {
    class Item(val kind: Byte, val bytes: ByteArray)
    private val MAGIC = "LDX1".toByteArray()
    const val MAX = 64 * 1024 * 1024

    fun write(items: List<Item>): ByteArray {
        val o = ByteArrayOutputStream()
        o.write(MAGIC)
        items.forEach { o.write(it.kind.toInt()); o.write(put32(it.bytes.size.toLong())); o.write(it.bytes) }
        o.write(sha256(o.toByteArray()).copyOf(8))
        return o.toByteArray()
    }

    fun read(b: ByteArray): List<Item>? {
        if (b.size !in 12..MAX || !b.copyOf(4).contentEquals(MAGIC)) return null
        val end = b.size - 8
        if (!sha256(b.copyOf(end)).copyOf(8).contentEquals(b.copyOfRange(end, b.size))) return null
        val l = ArrayList<Item>(); var i = 4
        while (i < end) {
            if (i + 5 > end) return null
            val n = u32(b, i + 1)
            if (n > end - i - 5) return null
            l += Item(b[i], b.copyOfRange(i + 5, i + 5 + n.toInt())); i += 5 + n.toInt()
        }
        return l
    }
}

/**
 * The same bytes as a series of QR codes that one screen shows in turn and another phone's camera reads, in any order.
 * Text of each code: "LDQ1" || tag(8 hex digits) || number(4 hex digits) || count(4 hex digits) || Base32 letters.
 * All of it fits the QR alphanumeric mode, which needs fewer dots than Base64.
 */
object QrSeries {
    private const val ABC = "ABCDEFGHIJKLMNOPQRSTUVWXYZ234567"
    const val STEP = 500
    const val MAX_CODES = 200

    fun split(b: ByteArray): List<String>? {
        val count = (b.size + STEP - 1) / STEP
        if (count !in 1..MAX_CODES) return null
        val tag = hex(sha256(b).copyOf(4)).uppercase()
        return List(count) { "LDQ1%s%04X%04X%s".format(tag, it, count, base32(b.copyOfRange(it * STEP, minOf(b.size, (it + 1) * STEP)))) }
    }

    class Reader {
        private var tag = ""; private var parts = arrayOfNulls<ByteArray>(0)
        val have get() = parts.count { it != null }
        val count get() = parts.size
        /** @return everything, once the last missing code was read. */
        fun add(text: String): ByteArray? {
            if (text.length < 21 || !text.startsWith("LDQ1")) return null
            val t = text.substring(4, 12)
            val i = text.substring(12, 16).toIntOrNull(16) ?: return null
            val n = text.substring(16, 20).toIntOrNull(16) ?: return null
            if (n !in 1..MAX_CODES || i !in 0 until n) return null
            if (t != tag || n != parts.size) { tag = t; parts = arrayOfNulls(n) }
            parts[i] = unbase32(text.substring(20)) ?: return null
            if (parts.any { it == null }) return null
            val all = parts.fold(ByteArrayOutputStream()) { o, p -> o.apply { write(p!!) } }.toByteArray()
            if (hex(sha256(all).copyOf(4)).uppercase() != tag) { parts = arrayOfNulls(n); return null }
            return all
        }
    }

    private fun base32(b: ByteArray) = buildString {
        var v = 0; var n = 0
        for (x in b) { v = (v shl 8) or (x.toInt() and 0xff); n += 8; while (n >= 5) { append(ABC[(v shr (n - 5)) and 31]); n -= 5 } ; v = v and 0xff }
        if (n > 0) append(ABC[(v shl (5 - n)) and 31])
    }
    private fun unbase32(s: String): ByteArray? {
        val o = ByteArrayOutputStream(); var v = 0; var n = 0
        for (c in s) { val k = ABC.indexOf(c); if (k < 0) return null; v = ((v shl 5) or k) and 0xfff; n += 5; if (n >= 8) { o.write(v shr (n - 8)); n -= 8 } }
        return o.toByteArray()
    }
}
