package chat.lockdown.core

object Bytes {
    fun u16(v: Int) = byteArrayOf((v ushr 8).toByte(), v.toByte())
    fun u32(v: Long) = ByteArray(4) { (v ushr (24 - 8 * it)).toByte() }
    fun u64(v: Long) = ByteArray(8) { (v ushr (56 - 8 * it)).toByte() }
    fun readU16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
    fun readU32(b: ByteArray, o: Int): Long = (0 until 4).fold(0L) { a, i -> (a shl 8) or (b[o + i].toLong() and 0xff) }
    fun readU64(b: ByteArray, o: Int): Long = (0 until 8).fold(0L) { a, i -> (a shl 8) or (b[o + i].toLong() and 0xff) }
    fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
    fun unhex(s: String): ByteArray {
        require(s.length % 2 == 0) { "odd hex" }
        return ByteArray(s.length / 2) { s.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
    }
}
