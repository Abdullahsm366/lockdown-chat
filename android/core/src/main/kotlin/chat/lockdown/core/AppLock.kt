package chat.lockdown.core

import org.bouncycastle.crypto.generators.Argon2BytesGenerator
import org.bouncycastle.crypto.params.Argon2Parameters

/**
 * Keeps whoever holds the unlocked phone out of the app. It hides the app and encrypts nothing more than was encrypted before.
 * @param clock milliseconds that no one can set, counted from the phone's start
 * @param boot tells one start of the phone from another
 */
class AppLock(private val read: (String) -> String?, private val write: (String, String) -> Unit, private val clock: () -> Long, private val boot: () -> String) {
    enum class Tried { OPEN, WRONG, WAIT }

    private var secret = read(PIN).orEmpty()
    /** How long the app may be out of sight before it locks. */
    var afterMs = read(AFTER)?.toLongOrNull()?.takeIf { it in AFTERS } ?: 0L; private set
    private var shut = secret.isNotEmpty()
    private var left: Long? = null
    /** One attempt at a time, so that many at once do not pass the wait. */
    private val trying = Any()

    val on @Synchronized get() = secret.isNotEmpty()
    val locked: Boolean @Synchronized get() {
        if (secret.isEmpty()) return false
        left?.let { if (clock() - it >= afterMs) { shut = true; left = null } }
        return shut
    }

    /** The app went out of sight, or came back. */
    @Synchronized fun away() { if (secret.isNotEmpty() && !shut && left == null) left = clock() }
    @Synchronized fun back() { if (!locked) left = null }

    /** How long to wait before the next attempt. It counts on through a restart of the app, and begins again, never longer, when the phone restarts. */
    @Synchronized fun waitMs(): Long {
        val p = read(WAIT).orEmpty().split(' '); if (p.size != 3) return 0
        val from = p[1].toLongOrNull() ?: return 0; val most = p[2].toLongOrNull() ?: return 0
        if (p[0] != boot() || clock() < from) { write(WAIT, "${boot()} ${clock()} $most"); return most }
        val rest = (from + most - clock()).coerceIn(0, most)
        // Over is over, also after the phone starts again
        if (rest == 0L) write(WAIT, "")
        return rest
    }

    /** Takes a moment on purpose, so not for the main thread. */
    fun open(pin: String): Tried = synchronized(trying) {
        val s = synchronized(this) {
            if (waitMs() > 0) return Tried.WAIT
            // Counted before looking, so that closing the app in between gains nothing
            val n = (read(FAILS)?.toIntOrNull() ?: 0) + 1
            write(FAILS, "$n"); if (n >= FREE) write(WAIT, "${boot()} ${clock()} ${WAITS[(n - FREE).coerceAtMost(WAITS.size - 1)]}")
            secret
        }
        if (!matches(pin, s)) return Tried.WRONG
        opened(); Tried.OPEN
    }

    /** The number was right, or the phone knew the finger or the face. */
    @Synchronized fun opened() { write(FAILS, "0"); write(WAIT, ""); shut = false; left = null }

    /** @param pin null turns the lock off */
    fun set(pin: String?) {
        require(pin == null || valid(pin))
        val s = pin?.let { val salt = Crypto.randomBytes(16); "${salt.b64()} ${stretch(it, salt).b64()}" }.orEmpty()
        synchronized(this) { write(PIN, s); secret = s; opened() }
    }
    @Synchronized fun after(ms: Long) { require(ms in AFTERS); afterMs = ms; write(AFTER, "$ms") }

    private fun matches(pin: String, s: String): Boolean {
        val (salt, hash) = s.split(' ').takeIf { it.size == 2 }?.map { it.unb64() ?: return false } ?: return false
        return java.security.MessageDigest.isEqual(stretch(pin, salt), hash)
    }
    private fun stretch(pin: String, salt: ByteArray) = ByteArray(32).also { out ->
        Argon2BytesGenerator().apply { init(Argon2Parameters.Builder(Argon2Parameters.ARGON2_id).withVersion(Argon2Parameters.ARGON2_VERSION_13).withMemoryAsKB(19 * 1024).withIterations(2).withParallelism(1).withSalt(salt).build()) }.generateBytes(pin.toByteArray(), out)
    }

    companion object {
        const val LEAST = 6; const val MOST = 12
        private const val MINUTE = 60_000L
        val AFTERS = listOf(0L, MINUTE, 5 * MINUTE, 15 * MINUTE)
        /** Attempts before the first wait, and the waits after each further one. */
        const val FREE = 5
        val WAITS = listOf(MINUTE / 2, MINUTE, 5 * MINUTE, 15 * MINUTE, 60 * MINUTE)
        fun valid(pin: String) = pin.length in LEAST..MOST && pin.all { it in '0'..'9' }
        /** One digit, a few that repeat, or a row like 123456. */
        fun easy(pin: String) = (1..3).any { n -> pin.indices.all { pin[it] == pin[it % n] } } || listOf(1, 9).any { d -> pin.zipWithNext().all { (a, b) -> (b - a + 10) % 10 == d } }
        private const val PIN = "lock.pin"; private const val AFTER = "lock.after"; private const val FAILS = "lock.fails"; private const val WAIT = "lock.wait"
    }
}
