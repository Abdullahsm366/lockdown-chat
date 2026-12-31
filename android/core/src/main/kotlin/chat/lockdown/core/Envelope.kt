package chat.lockdown.core

/** An LDC2 envelope. The original bytes are always the reference, relayed exactly as received. */
class Envelope private constructor(val bytes: ByteArray) {
    val type: Int get() = bytes[4].toInt()
    val messageId: ByteArray get() = bytes.copyOfRange(5, 21)
    val sender: ByteArray get() = bytes.copyOfRange(21, 53)
    val recipient: ByteArray get() = bytes.copyOfRange(53, 85)
    val createdMs: Long get() = Bytes.readU64(bytes, 85)
    val ttlSeconds: Long get() = Bytes.readU32(bytes, 93)
    private val header: ByteArray get() = bytes.copyOfRange(0, HEADER)
    private val body: ByteArray get() = bytes.copyOfRange(HEADER, bytes.size - SIG)

    val idHex: String get() = Bytes.hex(messageId)
    val senderId: String get() = Bytes.hex(sender)
    val recipientId: String get() = Bytes.hex(recipient)
    /** Deduplication key from the spec: (sender, id). */
    val dedupeKey: String get() = "$senderId:$idHex"

    /** The plaintext, or null if it is not mine or is damaged. */
    fun plaintext(me: Identity): ByteArray? {
        if (type == ROOM) return body
        if (!recipient.contentEquals(me.signPub)) return null
        return me.boxKeys.firstNotNullOfOrNull { Crypto.openWith(it.seed, INFO, header, body) }
    }

    companion object {
        const val PRIVATE = 1
        const val RECEIPT = 2
        const val ROOM = 3
        const val HEADER = 101
        const val SIG = 64
        const val MAX = 98304
        const val MAX_PLAIN = MAX - HEADER - SIG - Crypto.ENC - 16
        private val INFO = "LDC2-msg".toByteArray()
        private val MAGIC = "LDC2".toByteArray()

        /** Deduplication key from raw bytes, unverified. For sync only. */
        fun keyOf(b: ByteArray): String? = if (b.size < HEADER) null else Bytes.hex(b.copyOfRange(21, 53)) + ":" + Bytes.hex(b.copyOfRange(5, 21))

        /** From our own store, after parse verified it earlier. */
        fun stored(b: ByteArray): Envelope? = if (b.size > HEADER + SIG) Envelope(b) else null

        /** Checks the shape, then the signature. Never returns an unauthenticated envelope. */
        fun parse(b: ByteArray): Envelope? {
            if (b.size !in HEADER + 1 + SIG..MAX || !b.copyOfRange(0, 4).contentEquals(MAGIC)) return null
            if (b[4].toInt() !in PRIVATE..ROOM) return null
            if (Bytes.readU32(b, 97) != (b.size - HEADER - SIG).toLong() || Bytes.readU32(b, 93) == 0L) return null
            val e = Envelope(b.copyOf())
            val recipientZero = e.recipient.all { it == 0.toByte() }
            if ((e.type == ROOM) != recipientZero) return null
            if (e.type != ROOM && e.body.size < Crypto.ENC + 17) return null
            return e.takeIf { Crypto.verify(it.sender, b.copyOfRange(0, b.size - SIG), b.copyOfRange(b.size - SIG, b.size)) }
        }

        fun private(from: Identity, to: Card, plain: ByteArray, nowMs: Long, ttl: Long, type: Int = PRIVATE, id: ByteArray = Crypto.randomBytes(16)): Envelope =
            build(from, type, id, to.signPub!!, to.boxPub!!, plain, nowMs, ttl)

        fun room(from: Identity, plain: ByteArray, nowMs: Long, ttl: Long, id: ByteArray = Crypto.randomBytes(16)): Envelope =
            build(from, ROOM, id, ByteArray(32), null, plain, nowMs, ttl)

        internal fun build(from: Identity, type: Int, id: ByteArray, toSign: ByteArray, toBox: ByteArray?, plain: ByteArray, nowMs: Long, ttl: Long): Envelope {
            require(plain.isNotEmpty() && plain.size <= MAX_PLAIN) { "plaintext size ${plain.size}" }
            val bodySize = plain.size + if (toBox != null) Crypto.ENC + 16 else 0
            val header = MAGIC + type.toByte() + id + from.signPub + toSign + Bytes.u64(nowMs) + Bytes.u32(ttl) + Bytes.u32(bodySize.toLong())
            val unsigned = header + (if (toBox == null) plain else Crypto.sealTo(toBox, INFO, header, plain))
            return Envelope(unsigned + Crypto.sign(from.signSeed, unsigned))
        }
    }
}
