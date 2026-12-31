package chat.lockdown.core

import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/** What a call carries now. Each level includes those before it. */
enum class Level { CHAT, VOICE, VIDEO;
    val wire = name.lowercase()
    companion object { fun of(s: String) = entries.firstOrNull { it.wire == s } }
}

/** Encrypts the frames one side sends. See PROTOCOL.md, "What a call contains". */
class FrameSealer(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private val next = LongArray(4)

    @Synchronized fun seal(kind: Int, timeMs: Long, payload: ByteArray): ByteArray {
        val seq = Bytes.u64(next[kind]++)
        val header = byteArrayOf(kind.toByte()) + seq
        val c = Cipher.getInstance(GCM)
        c.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(128, nonce(kind, seq)))
        c.updateAAD(header)
        return header + c.doFinal(Bytes.u32(timeMs and 0xffffffffL) + payload)
    }

    companion object {
        internal const val GCM = "AES/GCM/NoPadding"
        internal fun nonce(kind: Int, seq: ByteArray) = byteArrayOf(kind.toByte(), 0, 0, 0) + seq
    }
}

class MediaFrame(val kind: Int, val seq: Long, val timeMs: Long, val payload: ByteArray)

/** Opens the other side's frames. Refuses damaged, repeated and very old ones. */
class FrameOpener(key: ByteArray) {
    private val key = SecretKeySpec(key, "AES")
    private val seen = Array(4) { HashSet<Long>() }
    private val top = LongArray(4) { -1 }

    @Synchronized fun open(data: ByteArray): MediaFrame? {
        if (data.size < 9 + 4 + 16) return null
        val kind = data[0].toInt(); if (kind !in AUDIO..REPORT) return null
        val seq = Bytes.readU64(data, 1)
        if (seq < 0 || seq <= top[kind] - WINDOW || seq in seen[kind]) return null
        val plain = try {
            val c = Cipher.getInstance(FrameSealer.GCM)
            c.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(128, FrameSealer.nonce(kind, data.copyOfRange(1, 9))))
            c.updateAAD(data, 0, 9)
            c.doFinal(data, 9, data.size - 9)
        } catch (_: AEADBadTagException) { return null }
        seen[kind] += seq
        if (seq > top[kind]) { top[kind] = seq; if (seen[kind].size > 2 * WINDOW) seen[kind].removeAll { it <= seq - WINDOW } }
        return MediaFrame(kind, seq, Bytes.readU32(plain, 0), plain.copyOfRange(4, plain.size))
    }

    companion object { const val SIGNAL = 0; const val AUDIO = 1; const val VIDEO = 2; const val REPORT = 3; private const val WINDOW = 1024 }
}

/** Splits an encoded picture so each part fits in one live frame. */
object PictureParts {
    const val MAX_PART = 15 * 1024
    fun split(number: Long, picture: ByteArray): List<ByteArray>? {
        val n = (picture.size + MAX_PART - 1) / MAX_PART
        if (n !in 1..255) return null
        return List(n) { i -> Bytes.u32(number) + byteArrayOf(i.toByte(), n.toByte()) + picture.copyOfRange(i * MAX_PART, minOf((i + 1) * MAX_PART, picture.size)) }
    }
}

/**
 * Rebuilds pictures. A lost part or picture breaks those that follow it, so nothing more is
 * returned until a whole picture (one that decodes by itself) arrives, and [needKey] is set.
 */
class PictureJoiner(private val isWhole: (ByteArray) -> Boolean) {
    private var number = -1L
    private var parts = arrayOfNulls<ByteArray>(0)
    private var last = -1L
    var needKey = true; private set

    /** The decoder lost its state, for example because the screen was closed. */
    fun restart() { needKey = true }

    fun add(payload: ByteArray): ByteArray? {
        if (payload.size < 7) return null
        val n = Bytes.readU32(payload, 0); val i = payload[4].toInt() and 0xff; val count = payload[5].toInt() and 0xff
        if (i >= count || n < number || n <= last) return null
        if (n > number) { number = n; parts = arrayOfNulls(count) }
        if (parts.size != count) return null
        parts[i] = payload.copyOfRange(6, payload.size)
        if (parts.any { it == null }) return null
        val picture = parts.fold(ByteArray(0)) { a, p -> a + p!! }
        if (n != last + 1) needKey = true
        last = n
        if (needKey) { if (!isWhole(picture)) return null; needKey = false }
        return picture
    }

    companion object {
        /** H.264 in Annex B form: does it hold an IDR slice (type 5)? */
        fun hasIdr(b: ByteArray): Boolean {
            for (i in 0 until b.size - 3) if (b[i].toInt() == 0 && b[i + 1].toInt() == 0 && b[i + 2].toInt() == 1 && (b[i + 3].toInt() and 0x1f) == 5) return true
            return false
        }
    }
}

/** Loss and lateness of what arrives, over the last [span] ms. */
class ArrivalStats {
    private class A(val at: Long, val kind: Int, val seq: Long, val transit: Long, val bytes: Int)
    private val all = ArrayDeque<A>()

    fun arrived(f: MediaFrame, bytes: Int, now: Long) {
        // The wire time wraps at 32 bits, after 49 days
        all.addLast(A(now, f.kind, f.seq, now - f.timeMs, bytes))
        while (all.first().at < now - 30_000) all.removeFirst()
    }

    class Result(val loss: Double, val lateMs: Long, val kbps: Int, val frames: Int)

    /** Counts one kind for loss: audio while it flows, otherwise the reports that probe the path. */
    fun over(span: Long, kind: Int, now: Long): Result {
        val timed = all.filter { it.kind != FrameOpener.VIDEO }
        val recent = all.filter { it.at > now - span }
        val mine = recent.filter { it.kind == kind }
        val expected = if (mine.isEmpty()) 0 else mine.maxOf { it.seq } - mine.minOf { it.seq } + 1
        val loss = if (expected <= 0) 0.0 else 1 - mine.size.toDouble() / expected
        val best = timed.minOfOrNull { it.transit } ?: 0
        val lately = recent.filter { it.kind != FrameOpener.VIDEO }
        val late = if (lately.isEmpty()) 0 else lately.sumOf { it.transit - best } / lately.size
        return Result(loss, late, (recent.sumOf { it.bytes } * 8 / span).toInt(), mine.size)
    }
}

/** Picks the level from what is measured: down at once, up one step after ten steady seconds. */
class LevelPicker(start: Level) {
    var level = start; private set
    private var goodSince = -1L
    private var wait = UP_MS
    private var climbedAt = Long.MIN_VALUE / 2
    /** Voice stopped only because the link broke, not because it was weak, so it returns with the link. */
    private var broken = false

    fun update(loss: Double, lateMs: Long, silentMs: Long, now: Long): Level {
        val fits = when {
            silentMs > SILENT_MS -> Level.CHAT
            loss < .05 && lateMs < 250 -> Level.VIDEO
            loss < .20 && lateMs < 800 -> Level.VOICE
            else -> Level.CHAT
        }
        if (silentMs > SILENT_MS) { if (level >= Level.VOICE) broken = true }
        else if (broken) { broken = false; if (fits >= Level.VOICE && level < Level.VOICE) { level = Level.VOICE; goodSince = -1; return level } }
        if (fits < level) {
            // A climb that failed quickly makes the next one wait longer, so the call does not flap
            wait = if (now - climbedAt < 20_000) minOf(wait * 2, 160_000) else UP_MS
            level = fits; goodSince = -1
        } else if (fits > level) {
            if (goodSince < 0) goodSince = now
            if (now - goodSince >= wait) { level = Level.entries[level.ordinal + 1]; climbedAt = now; goodSince = -1 }
        } else goodSince = -1
        return level
    }

    companion object { const val UP_MS = 10_000L; const val SILENT_MS = 5000L }
}
