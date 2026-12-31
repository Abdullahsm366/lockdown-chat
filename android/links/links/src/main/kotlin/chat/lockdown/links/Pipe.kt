package chat.lockdown.links

/**
 * A connected, ordered, reliable link to one nearby device. It carries whole frames of the phone link protocol
 * (docs/BLE-LINK.md) and knows nothing about their content. Every call and callback runs on the loop's thread.
 */
interface Pipe {
    /** Which technology carries it, one of the [Via] values. */
    val via: String
    /** True on the side that opened the connection. The other side is the host and shows its card second. */
    val weCalled: Boolean
    /** `done(true)` only after the other device confirmed that it took the frame. */
    fun send(frame: ByteArray, done: (Boolean) -> Unit)
    fun close()
}

interface PipeEvents {
    fun onFrame(frame: ByteArray)
    fun onClosed()
}

/** The app: gets every new pipe and answers with the object that listens to it. */
fun interface PipeHost { fun opened(pipe: Pipe): PipeEvents }

/** The one thread that owns all state. On Android a Handler, in tests an executor. */
interface Loop {
    fun now(): Long
    fun post(block: () -> Unit)
    fun later(ms: Long, block: () -> Unit)
}

object Via {
    const val LAN = "lan"
    const val HOTSPOT = "hotspot"
    const val WIFI_DIRECT = "wifi-direct"
    const val WIFI_AWARE = "wifi-aware"
    const val BT_CLASSIC = "bt-classic"
    const val BT_LONG_RANGE = "bt-long-range"
    const val NFC = "nfc"
    const val LORA = "lora"
    const val RADIO = "radio"
    const val SOUND = "sound"
    const val SMS = "sms"
}

internal fun hex(b: ByteArray) = b.joinToString("") { "%02x".format(it) }
internal fun u16(b: ByteArray, o: Int) = ((b[o].toInt() and 0xff) shl 8) or (b[o + 1].toInt() and 0xff)
internal fun u32(b: ByteArray, o: Int) = (u16(b, o).toLong() shl 16) or u16(b, o + 2).toLong()
internal fun put32(v: Long) = ByteArray(4) { (v ushr (24 - 8 * it)).toByte() }
internal fun sha256(b: ByteArray): ByteArray = java.security.MessageDigest.getInstance("SHA-256").digest(b)
