package chat.lockdown.core

import java.util.Base64

fun ByteArray.b64(): String = Base64.getEncoder().encodeToString(this)
fun String.unb64(): ByteArray? = try { Base64.getDecoder().decode(this) } catch (_: IllegalArgumentException) { null }

/** An encryption key and when it was replaced (zero for the current one). */
class BoxKey(val seed: ByteArray, val createdMs: Long, val retiredMs: Long = 0)

/** The owner's private keys. The first of [boxKeys] is current, the rest open late arrivals. */
class Identity(val signSeed: ByteArray, @Volatile var boxKeys: List<BoxKey>) {
    constructor(signSeed: ByteArray, boxSeed: ByteArray) : this(signSeed, listOf(BoxKey(boxSeed, 0)))
    val signPub: ByteArray = Crypto.signPublic(signSeed)
    val boxPub: ByteArray get() = Crypto.boxPublic(boxKeys.first().seed)
    val id: String = Bytes.hex(signPub)

    fun card(name: String, ts: Long): Card {
        require(Card.validName(name)) { "invalid name" }
        val box = boxPub.b64()
        return Card(signPub.b64(), box, name, ts, Crypto.sign(signSeed, Card.signedText(box, ts, name)).b64())
    }

    fun authSignature(serverId: String, nonce: String): String =
        Crypto.sign(signSeed, "LDC1-auth\n$serverId\n$nonce".toByteArray()).b64()

    /** Holds only for the certificate this phone really sees, so nobody in the middle can pass it on. */
    fun authSignature(serverId: String, nonce: String, fp: String): String =
        Crypto.sign(signSeed, "LDC1-auth-tls\n$serverId\n$nonce\n$fp".toByteArray()).b64()

    /** Empty for a code with no letters or digits, which a bad QR code may hold: there is nothing to prove with it. */
    fun joinProof(code: String, nonce: String): String = if (normalizeCode(code).isEmpty()) "" else Bytes.hex(
        Crypto.hmac(normalizeCode(code).toByteArray(), "LDC1-join\n$nonce\n${signPub.b64()}".toByteArray())
    )

    /** Rotates the encryption key every 7 days and erases keys replaced over 30 days ago. @return whether the current one changed */
    fun rotate(now: Long): Boolean {
        val age = now - boxKeys.first().createdMs
        // A key from the future was made while the clock was wrong, and would otherwise stay for years
        val due = age >= 7 * Engine.DAY || age < -2 * Engine.DAY
        val all = if (due) listOf(BoxKey(Crypto.randomBytes(32), now), boxKeys.first().let { BoxKey(it.seed, it.createdMs, now) }) + boxKeys.drop(1) else boxKeys
        boxKeys = all.filterIndexed { i, k -> i == 0 || now - k.retiredMs < 30 * Engine.DAY }
        return due
    }

    /** Signed permission for a nearby phone to collect my mail from the server for me. */
    fun proxyGrant(courierId: String, until: Long): String = Crypto.sign(signSeed, "LDC1-proxy\n$courierId\n$until".toByteArray()).b64()

    companion object {
        fun generate() = Identity(Crypto.randomBytes(32), Crypto.randomBytes(32))
        fun normalizeCode(code: String) = code.filterNot { it == '-' || it.isWhitespace() }.uppercase(java.util.Locale.ROOT)
    }
}

data class Card(val signKey: String, val boxKey: String, val name: String, val ts: Long, val sig: String) {
    val signPub: ByteArray? get() = signKey.unb64()?.takeIf { it.size == 32 }
    val boxPub: ByteArray? get() = boxKey.unb64()?.takeIf { it.size == Crypto.BOX_PUB }
    val id: String get() = Bytes.hex(signPub!!)

    fun isValid(): Boolean {
        val pub = signPub ?: return false
        if (boxPub == null || ts !in 1..MAX_TS || !validName(name)) return false
        return Crypto.verify(pub, signedText(boxKey, ts, name), sig.unb64() ?: return false)
    }

    companion object {
        /** The largest number that every part of the network reads exactly. */
        const val MAX_TS = 1L shl 53
        fun signedText(boxKey: String, ts: Long, name: String) = "LDC1-card\n$boxKey\n$ts\n$name".toByteArray()
        fun validName(n: String): Boolean =
            n.codePointCount(0, n.length) in 1..40 && n == n.trim() &&
                n.codePoints().noneMatch {
                    when (Character.getType(it).toByte()) { Character.CONTROL, Character.FORMAT, Character.SURROGATE -> true; else -> false }
                }
    }
}

/** The recipient's signed proof of arrival. Stops servers and phones from carrying the envelope. Key: to|from|id */
data class Ack(val key: String, val sig: String) {
    val envelopeKey: String get() = key.split('|').let { "${it[1]}:${it[2]}" }
    fun isValid(): Boolean = FORM.matches(key) && Crypto.verify(Bytes.unhex(key.substringBefore('|')), signed(key), sig.unb64() ?: ByteArray(0))
    companion object {
        private val FORM = Regex("[0-9a-f]{64}\\|[0-9a-f]{64}\\|[0-9a-f]{32}")
        private fun signed(key: String) = "LDC1-ack\n$key".toByteArray()
        fun of(me: Identity, e: Envelope): Ack = "${me.id}|${e.senderId}|${e.idHex}".let { Ack(it, Crypto.sign(me.signSeed, signed(it)).b64()) }
    }
}
