package chat.lockdown.links

import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Data as sound between two phones in one room, with no radio at all.
 *
 * A rising tone marks the start. Then every 48 ms several tones play together, each one of 16 pitches and so half a byte.
 * Reed-Solomon codes repair what noise and echoes damage.
 *   length(1) + 8 check bytes, then packet + check bytes (a third of its size, at least 16)
 */
class SoundModem(private val profile: Profile = Profile.AUDIBLE) : Modem {
    enum class Profile(internal val firstBin: Int, internal val groups: Int, internal val chirpFrom: Double, internal val chirpTo: Double) {
        /** 1.9 to 6.4 kHz. Works with every speaker and microphone. */
        AUDIBLE(40, 6, 1800.0, 6000.0),
        /** 17.3 to 19.5 kHz. Most adults do not hear it. Many speakers and microphones are weak there. */
        QUIET(368, 3, 17200.0, 19500.0),
    }

    override val sampleRate = RATE
    override val mtu = 120

    private fun symbols(bytes: Int) = (bytes * 2 + profile.groups - 1) / profile.groups
    private fun check(n: Int) = maxOf(16, (n + 2) / 3 + (n + 2) / 3 % 2)
    override fun airMs(bytes: Int) = ((CHIRP + GAP) + (symbols(HEAD) + symbols(bytes + check(bytes))).toLong() * STEP) * 1000 / RATE + 100

    private val chirp = FloatArray(CHIRP) {
        val t = it.toDouble() / RATE; val len = CHIRP.toDouble() / RATE
        val edge = min(1.0, min(it, CHIRP - 1 - it) / 240.0)
        (edge * sin(2 * PI * (profile.chirpFrom * t + (profile.chirpTo - profile.chirpFrom) * t * t / (2 * len)))).toFloat()
    }
    private val chirpPower = chirp.sumOf { (it * it).toDouble() }

    override fun encode(packet: ByteArray): FloatArray {
        require(packet.size in 1..mtu)
        val head = Rs.encode(byteArrayOf(packet.size.toByte()), 8)
        val body = Rs.encode(packet, check(packet.size))
        val blocks = listOf(head, body).map { nibbles(it) }
        val out = FloatArray(CHIRP + GAP + blocks.sumOf { it.size } * STEP + GAP)
        for (i in chirp.indices) out[i] = chirp[i] * 0.8f
        var o = CHIRP + GAP
        for (b in blocks) for (s in b) { tone(s, out, o); o += STEP }
        return out
    }

    /** Bytes to rows of half bytes, mixed with a fixed pattern so that equal bytes do not hold one pitch. */
    private fun nibbles(b: ByteArray): List<IntArray> = List(symbols(b.size)) { s ->
        IntArray(profile.groups) { g ->
            val i = s * profile.groups + g
            val v = if (i / 2 < b.size) (b[i / 2].toInt() shr (if (i % 2 == 0) 4 else 0)) and 15 else 0
            v xor mask(i)
        }
    }
    private fun mask(i: Int) = ((i * 7 + i / 5 * 3 + 5) * 11 shr 2) and 15

    private fun tone(s: IntArray, out: FloatArray, at: Int) {
        for (g in s.indices) {
            val w = 2 * PI * bin(g, s[g]) / WINDOW
            // different starting phases keep the sum of the tones from peaking
            val p = g * g * PI / s.size
            for (i in 0 until STEP) {
                val edge = min(1.0, min(i, STEP - 1 - i) / 96.0)
                out[at + i] += (0.9 / s.size * edge * sin(w * i + p)).toFloat()
            }
        }
    }
    private fun bin(g: Int, v: Int) = 2 * (profile.firstBin + g * 16 + v)

    // ---- listening ----

    private var buffer = FloatArray(RATE * 12)
    private var size = 0
    private var searched = 0

    override fun decode(samples: FloatArray, n: Int, packet: (ByteArray) -> Unit) {
        if (size + n > buffer.size) {
            val drop = min(size, maxOf(size + n - buffer.size, buffer.size / 3))
            System.arraycopy(buffer, drop, buffer, 0, size - drop); size -= drop; searched = maxOf(0, searched - drop)
        }
        System.arraycopy(samples, 0, buffer, size, n); size += n
        while (true) {
            if (size - searched < SEARCH) return
            val at = find(searched)
            if (at < 0) { searched += SEARCH - CHIRP; continue }
            val end = read(at, packet)
            if (end < 0) return // the rest has not been recorded yet
            searched = end
        }
    }

    /** Position of a start tone whose first sample lies in this stretch, or -1. */
    private fun find(from: Int): Int {
        val re = DoubleArray(SEARCH); val im = DoubleArray(SEARCH)
        for (i in 0 until SEARCH) re[i] = buffer[from + i].toDouble()
        for (i in chirp.indices) im[i] = chirp[i].toDouble()
        // both real signals in one transform
        Fft.run(re, im, false)
        val pr = DoubleArray(SEARCH); val pi = DoubleArray(SEARCH)
        for (k in 0 until SEARCH) {
            val m = (SEARCH - k) % SEARCH
            val xr = (re[k] + re[m]) / 2; val xi = (im[k] - im[m]) / 2
            val cr = (im[k] + im[m]) / 2; val ci = (re[m] - re[k]) / 2
            pr[k] = xr * cr + xi * ci; pi[k] = xi * cr - xr * ci
        }
        Fft.run(pr, pi, true)
        var power = 0.0
        for (i in 0 until CHIRP) power += buffer[from + i].toDouble() * buffer[from + i]
        var best = 0.0; var at = -1
        for (i in 0 until SEARCH - CHIRP) {
            val score = pr[i] * pr[i] / (chirpPower * (power + 1e-6))
            if (score > best) { best = score; at = i }
            power += buffer[from + i + CHIRP].toDouble() * buffer[from + i + CHIRP] - buffer[from + i].toDouble() * buffer[from + i]
        }
        if (best < THRESHOLD) return -1
        // with echoes the direct sound is the first strong peak, not always the strongest
        return from + at
    }

    private fun read(start: Int, packet: (ByteArray) -> Unit): Int {
        val head = start + CHIRP + GAP
        val body = head + symbols(HEAD) * STEP
        if (size < body) return -1
        val after = start + CHIRP
        val n = (Rs.decode(symbolsAt(head, HEAD), 8) ?: return after)[0].toInt() and 0xff
        if (n !in 1..mtu) return after
        val total = n + check(n); val end = body + symbols(total) * STEP
        if (size < end) return -1
        val p = Rs.decode(symbolsAt(body, total), check(n)) ?: return after
        packet(p)
        return end
    }

    private fun symbolsAt(at: Int, bytes: Int): ByteArray {
        val b = ByteArray(bytes)
        val re = DoubleArray(WINDOW); val im = DoubleArray(WINDOW)
        for (s in 0 until symbols(bytes)) {
            // the first part of each step still holds the echo of the one before
            for (i in 0 until WINDOW) { re[i] = buffer[at + s * STEP + STEP - WINDOW - 32 + i].toDouble(); im[i] = 0.0 }
            Fft.run(re, im, false)
            for (g in 0 until profile.groups) {
                val i = s * profile.groups + g
                if (i / 2 >= bytes) continue
                val v = (0..15).maxBy { val k = bin(g, it); re[k] * re[k] + im[k] * im[k] } xor mask(i)
                b[i / 2] = (b[i / 2].toInt() or (v shl (if (i % 2 == 0) 4 else 0))).toByte()
            }
        }
        return b
    }

    companion object {
        const val RATE = 48000
        private const val WINDOW = 2048
        private const val STEP = 2304
        private const val CHIRP = 4800
        private const val GAP = 1200
        private const val HEAD = 9
        private const val SEARCH = 32768
        private const val THRESHOLD = 0.06
    }
}

internal object Fft {
    private val tables = HashMap<Int, DoubleArray>()
    @Synchronized private fun table(n: Int) = tables.getOrPut(n) { DoubleArray(n) { if (it < n / 2) cos(2 * PI * it / n) else sin(2 * PI * (it - n / 2) / n) } }

    fun run(re: DoubleArray, im: DoubleArray, inverse: Boolean) {
        val n = re.size
        require(n and (n - 1) == 0)
        var j = 0
        for (i in 1 until n) {
            var bit = n shr 1
            while (j and bit != 0) { j = j xor bit; bit = bit shr 1 }
            j = j or bit
            if (i < j) { val a = re[i]; re[i] = re[j]; re[j] = a; val b = im[i]; im[i] = im[j]; im[j] = b }
        }
        val t = table(n); val sign = if (inverse) 1.0 else -1.0
        var len = 2
        while (len <= n) {
            val half = len / 2; val step = n / len
            for (s in 0 until n step len) for (k in 0 until half) {
                val wr = t[k * step]; val wi = sign * t[n / 2 + k * step]
                val a = s + k; val b = a + half
                val xr = re[b] * wr - im[b] * wi; val xi = re[b] * wi + im[b] * wr
                re[b] = re[a] - xr; im[b] = im[a] - xi; re[a] += xr; im[a] += xi
            }
            len = len shl 1
        }
        if (inverse) for (i in 0 until n) { re[i] /= n.toDouble(); im[i] /= n.toDouble() }
    }
}

/** Reed-Solomon over GF(256): [encode] adds check bytes, [decode] repairs up to half as many wrong bytes. */
internal object Rs {
    private val exp = IntArray(512); private val log = IntArray(256)
    init { var x = 1; for (i in 0..254) { exp[i] = x; log[x] = i; x = x shl 1; if (x and 0x100 != 0) x = x xor 0x11d }; for (i in 255..511) exp[i] = exp[i - 255] }
    private fun mul(a: Int, b: Int) = if (a == 0 || b == 0) 0 else exp[log[a] + log[b]]
    private fun inv(a: Int) = exp[255 - log[a]]

    private fun generator(n: Int): IntArray {
        var g = intArrayOf(1)
        for (i in 0 until n) { val h = IntArray(g.size + 1); for (j in g.indices) { h[j] = h[j] xor g[j]; h[j + 1] = h[j + 1] xor mul(g[j], exp[i]) }; g = h }
        return g
    }

    fun encode(data: ByteArray, check: Int): ByteArray {
        require(data.size + check <= 255)
        val g = generator(check); val r = IntArray(check)
        for (d in data) {
            val f = (d.toInt() and 0xff) xor r[0]
            for (j in 0 until check - 1) r[j] = r[j + 1] xor mul(f, g[j + 1])
            r[check - 1] = mul(f, g[check])
        }
        return data + ByteArray(check) { r[it].toByte() }
    }

    fun decode(block: ByteArray, check: Int): ByteArray? {
        val n = block.size
        val m = IntArray(n) { block[it].toInt() and 0xff }
        fun syndromes() = IntArray(check) { i -> m.fold(0) { a, v -> mul(a, exp[i]) xor v } }
        val s = syndromes()
        if (s.any { it != 0 }) {
            // Berlekamp-Massey, lowest power first
            var c = intArrayOf(1); var b = intArrayOf(1); var l = 0; var gap = 1; var bb = 1
            for (i in 0 until check) {
                var d = s[i]
                for (j in 1..l) if (j < c.size) d = d xor mul(c[j], s[i - j])
                if (d == 0) { gap++; continue }
                val f = mul(d, inv(bb))
                val t = IntArray(maxOf(c.size, b.size + gap)) { (if (it < c.size) c[it] else 0) xor (if (it - gap in b.indices) mul(f, b[it - gap]) else 0) }
                if (2 * l <= i) { b = c; l = i + 1 - l; bb = d; gap = 1 } else gap++
                c = t
            }
            if (l > check / 2) return null
            val omega = IntArray(check) { i -> (0..i).fold(0) { a, j -> a xor (if (j < c.size) mul(c[j], s[i - j]) else 0) } }
            fun at(p: IntArray, x: Int) = p.foldRight(0) { v, a -> mul(a, x) xor v }
            var found = 0
            for (i in 0 until n) {
                val power = n - 1 - i
                val xInv = exp[(255 - power) % 255]
                if (at(c, xInv) != 0) continue
                var slope = 0
                for (j in 1 until c.size step 2) slope = slope xor mul(c[j], (1 until j).fold(1) { a, _ -> mul(a, xInv) })
                if (slope == 0) return null
                m[i] = m[i] xor mul(mul(at(omega, xInv), inv(slope)), exp[power % 255])
                found++
            }
            if (found != l || syndromes().any { it != 0 }) return null
        }
        return ByteArray(n - check) { m[it].toByte() }
    }
}
