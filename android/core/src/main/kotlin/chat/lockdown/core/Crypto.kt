package chat.lockdown.core

import org.bouncycastle.crypto.InvalidCipherTextException
import org.bouncycastle.crypto.hpke.HPKE
import org.bouncycastle.crypto.modes.ChaCha20Poly1305
import org.bouncycastle.crypto.params.AEADParameters
import org.bouncycastle.crypto.params.Ed25519PrivateKeyParameters
import org.bouncycastle.crypto.params.Ed25519PublicKeyParameters
import org.bouncycastle.crypto.params.KeyParameter
import org.bouncycastle.crypto.signers.Ed25519Signer
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/** A thin wrapper over BouncyCastle. No hand-written algorithms here. */
object Crypto {
    private val random = SecureRandom()
    fun randomBytes(n: Int) = ByteArray(n).also(random::nextBytes)
    fun sha256(vararg parts: ByteArray): ByteArray =
        MessageDigest.getInstance("SHA-256").run { parts.forEach(::update); digest() }
    fun hmac(key: ByteArray, data: ByteArray): ByteArray =
        Mac.getInstance("HmacSHA256").run { init(SecretKeySpec(key, "HmacSHA256")); doFinal(data) }

    fun signPublic(seed: ByteArray): ByteArray = Ed25519PrivateKeyParameters(seed, 0).generatePublicKey().encoded

    fun sign(seed: ByteArray, data: ByteArray): ByteArray = Ed25519Signer().run {
        init(true, Ed25519PrivateKeyParameters(seed, 0)); update(data, 0, data.size); generateSignature()
    }

    fun verify(pub: ByteArray, data: ByteArray, sig: ByteArray): Boolean = try {
        pub.size == 32 && sig.size == 64 && Ed25519Signer().run {
            init(false, Ed25519PublicKeyParameters(pub, 0)); update(data, 0, data.size); verifySignature(sig)
        }
    } catch (_: RuntimeException) { false }

    // ---- Seal and open: HPKE (RFC 9180) with post-quantum X-Wing. The only place to change if the algorithm changes ----
    const val ENC = 1120
    const val BOX_PUB = 1216
    private const val TAG = 16
    private val NONE = ByteArray(0)
    private fun hpke() = HPKE(HPKE.mode_base, HPKE.kem_X_WING, HPKE.kdf_HKDF_SHA256, HPKE.aead_AES_GCM256)

    fun boxPublic(seed: ByteArray): ByteArray = hpke().run { serializePublicKey(deserializePrivateKey(seed, null).public) }

    /** enc || ciphertext */
    fun sealTo(boxPub: ByteArray, info: ByteArray, aad: ByteArray, plain: ByteArray): ByteArray = hpke().run {
        val out = seal(deserializePublicKey(boxPub), info, aad, plain, NONE, NONE, null)
        // The library returns the ciphertext, then enc
        require(out[1].size == ENC && out[0].size == plain.size + TAG)
        out[1] + out[0]
    }

    fun openWith(seed: ByteArray, info: ByteArray, aad: ByteArray, sealed: ByteArray): ByteArray? = if (sealed.size < ENC + TAG) null else try {
        hpke().run { open(sealed.copyOf(ENC), deserializePrivateKey(seed, null), info, aad, sealed.copyOfRange(ENC, sealed.size), NONE, NONE, null) }
    } catch (_: InvalidCipherTextException) { null } catch (_: IllegalArgumentException) { null }

    // ---- Sealed links: the same HPKE, only to agree on keys ----

    /** @return enc and what [export] gives for each label. */
    fun agreeTo(boxPub: ByteArray, info: ByteArray, export: (enc: ByteArray) -> List<ByteArray>): Pair<ByteArray, List<ByteArray>>? = try {
        hpke().run { setupBaseS(deserializePublicKey(boxPub), info) }.let { x -> val enc = x.encapsulation; enc to export(enc).map { x.export(it, 32) } }
    } catch (_: RuntimeException) { null }
    fun agreeWith(seed: ByteArray, enc: ByteArray, info: ByteArray, export: List<ByteArray>): List<ByteArray>? = if (enc.size != ENC) null else try {
        hpke().run { setupBaseR(enc, deserializePrivateKey(seed, null), info) }.let { x -> export.map { x.export(it, 32) } }
    } catch (_: RuntimeException) { null } catch (_: InvalidCipherTextException) { null }

    // ---- Files ----

    /** Zero nonce, as the spec says: call only with a fresh key for each file. */
    fun sealFile(key: ByteArray, plain: ByteArray): ByteArray = aead(true, key, plain)!!
    fun openFile(key: ByteArray, sealed: ByteArray): ByteArray? = if (sealed.size < TAG) null else aead(false, key, sealed)

    /** The same for files on disk, without holding them in memory. */
    fun sealFile(key: ByteArray, from: java.io.File, to: java.io.File) { check(aead(true, key, from, to)) }
    /** @return false if the file was changed. [to] then holds nothing that may be used. */
    fun openFile(key: ByteArray, from: java.io.File, to: java.io.File) = from.length() >= TAG && aead(false, key, from, to)

    /** Is the whole file as it was sealed? Writes nothing. */
    fun checkFile(key: ByteArray, sealed: java.io.File) = sealed.length() >= TAG && sealed.inputStream().use { aead(false, key, it, object : java.io.OutputStream() { override fun write(b: Int) {}; override fun write(b: ByteArray, from: Int, n: Int) {} }) }

    private fun aead(encrypt: Boolean, key: ByteArray, from: java.io.File, to: java.io.File) = from.inputStream().use { i -> to.outputStream().use { o -> aead(encrypt, key, i, o) } }
    private fun aead(encrypt: Boolean, key: ByteArray, i: java.io.InputStream, o: java.io.OutputStream): Boolean {
        val c = ChaCha20Poly1305().apply { init(encrypt, AEADParameters(KeyParameter(key), 128, ByteArray(12))) }
        val b = ByteArray(64 * 1024); val out = ByteArray(b.size + 128)
        while (true) { val n = i.read(b); if (n < 0) break; o.write(out, 0, c.processBytes(b, 0, n, out, 0)) }
        return try { o.write(out, 0, c.doFinal(out, 0)); true } catch (_: InvalidCipherTextException) { false }
    }

    private fun aead(encrypt: Boolean, key: ByteArray, input: ByteArray): ByteArray? = try {
        val c = ChaCha20Poly1305()
        c.init(encrypt, AEADParameters(KeyParameter(key), 128, ByteArray(12), NONE))
        val out = ByteArray(c.getOutputSize(input.size))
        val n = c.processBytes(input, 0, input.size, out, 0)
        c.doFinal(out, n)
        out
    } catch (_: InvalidCipherTextException) { null }

    fun safetyNumber(a: ByteArray, b: ByteArray): String {
        val aFirst = Bytes.hex(a) <= Bytes.hex(b)
        val h = sha256("LDC1-safety".toByteArray(), if (aFirst) a else b, if (aFirst) b else a)
        return (0 until 6).joinToString(" ") { "%05d".format(java.util.Locale.ROOT, Bytes.readU32(h, it * 4) % 100000) }
    }
}
