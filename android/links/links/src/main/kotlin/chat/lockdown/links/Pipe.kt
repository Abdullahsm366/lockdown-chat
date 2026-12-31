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

    // Live sound and files, only on a sealed link over IP and only to an app that said it understands them. See docs/LINKS.md

    /** [priority]: 0 call signals, 1 audio, 2 video. Not repeated and not confirmed. @return false if it was not taken. */
    fun live(priority: Int, data: ByteArray): Boolean = false
    /** Video given to [live] that the other device has not confirmed yet, in bytes. */
    val videoBacklog: Long get() = 0
    /** One of [ASK], [PART] and [NONE], behind everything else. */
    fun file(kind: Byte, bytes: ByteArray): Boolean = false
    /** When something last came from the other device. */
    val heard: Long get() = 0
    /** On a sealed link, what both sides sign to prove that nobody stands between them. Null on a link that is not sealed. */
    val channel: ByteArray? get() = null

    companion object { const val ASK: Byte = 5; const val PART: Byte = 6; const val NONE: Byte = 7 }
}

interface PipeEvents {
    fun onFrame(frame: ByteArray)
    fun onLive(priority: Int, data: ByteArray) {}
    fun onFile(kind: Byte, bytes: ByteArray) {}
    fun onClosed()
}

/** The handshake that seals a link, supplied by the app because this module holds no cryptography of its own. See docs/LINKS.md */
interface Sealing {
    class Secret(val channel: ByteArray, /** The key for what the caller writes. */ val caller: ByteArray, /** For what the other side writes. */ val host: ByteArray)
    interface Offer { val key: ByteArray; /** Null if the answer is not valid. */ fun finish(answer: ByteArray, hellos: ByteArray): Secret? }
    fun offer(): Offer
    fun answer(key: ByteArray, hellos: ByteArray): Pair<ByteArray, Secret>?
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
