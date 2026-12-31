package chat.lockdown.links

import java.io.ByteArrayOutputStream
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin

/**
 * AX.25 "UI" frames, the packet format used on two-way radio and by APRS.
 * [call] is the owner's call sign, which packet radio puts in every frame.
 */
class Ax25(call: String) {
    private val from = address(call, last = true)
    private val to = address("LDCHAT", last = false)

    fun wrap(data: ByteArray) = to + from + byteArrayOf(0x03, 0xF0.toByte()) + data

    /** @return the data if the frame is one of ours, or null. A digipeated copy is accepted too. */
    fun unwrap(f: ByteArray): ByteArray? {
        if (f.size < 17 || !sameAddress(f, 0, to)) return null
        var end = 7
        while (end + 7 <= f.size && f[end - 1].toInt() and 1 == 0) end += 7
        if (f[end - 1].toInt() and 1 == 0 || end + 2 >= f.size || f[end] != 0x03.toByte() || f[end + 1] != 0xF0.toByte()) return null
        return f.copyOfRange(end + 2, f.size)
    }

    private fun sameAddress(f: ByteArray, o: Int, a: ByteArray) = (0..5).all { f[o + it] == a[it] }

    companion object {
        const val MTU = 256
        fun validCall(s: String) = Regex("[A-Z0-9]{3,6}(-([0-9]|1[0-5]))?").matches(s)
        private fun address(s: String, last: Boolean): ByteArray {
            require(validCall(s)) { "call sign" }
            val name = s.substringBefore('-').padEnd(6); val ssid = s.substringAfter('-', "0").toInt()
            return ByteArray(7) { if (it < 6) (name[it].code shl 1).toByte() else (0x60 or (ssid shl 1) or (if (last) 1 else 0)).toByte() }
        }
        fun fcs(b: ByteArray, n: Int = b.size): Int {
            var c = 0xffff
            for (i in 0 until n) { c = c xor (b[i].toInt() and 0xff); repeat(8) { c = if (c and 1 != 0) (c ushr 1) xor 0x8408 else c ushr 1 } }
            return c.inv() and 0xffff
        }
    }
}

/** KISS: how a computer or phone talks to a radio modem, over a Bluetooth serial link, USB or TCP. */
class Kiss(private val frame: (ByteArray) -> Unit) {
    private val box = ByteArrayOutputStream()
    private var escaped = false
    private var inside = false
    fun input(b: ByteArray, n: Int = b.size) {
        for (i in 0 until n) {
            val v = b[i].toInt() and 0xff
            when {
                v == FEND -> { val f = box.toByteArray(); box.reset(); escaped = false; inside = true; if (f.size > 1 && f[0].toInt() and 0x0f == 0) frame(f.copyOfRange(1, f.size)) }
                !inside -> {}
                escaped -> { escaped = false; if (box.size() < 2000) box.write(when (v) { 0xDC -> FEND; 0xDD -> FESC; else -> v }) }
                v == FESC -> escaped = true
                box.size() < 2000 -> box.write(v)
            }
        }
    }
    companion object {
        private const val FEND = 0xC0; private const val FESC = 0xDB
        fun wrap(frame: ByteArray): ByteArray {
            val o = ByteArrayOutputStream()
            o.write(FEND); o.write(0)
            for (x in frame) when (val v = x.toInt() and 0xff) { FEND -> { o.write(FESC); o.write(0xDC) }; FESC -> { o.write(FESC); o.write(0xDD) }; else -> o.write(v) }
            o.write(FEND)
            return o.toByteArray()
        }
    }
}

/** Packet radio through any modem that speaks KISS. The modem listens before it transmits. */
class KissRadio(private val loop: Loop, private val ax: Ax25, private val write: (ByteArray) -> Unit, private val onPacket: (ByteArray) -> Unit) : PacketRadio {
    private val kiss = Kiss { ax.unwrap(it)?.let(onPacket) }
    override val via = Via.RADIO
    override val mtu = Ax25.MTU
    override fun airMs(bytes: Int) = Afsk.airMs(bytes)
    override fun send(packet: ByteArray, done: (Boolean) -> Unit) { write(Kiss.wrap(ax.wrap(packet))); loop.later(airMs(packet.size)) { done(true) } }
    fun input(b: ByteArray, n: Int = b.size) = kiss.input(b, n)
}

/** Sound in and out: a speaker and microphone, or a cable to a two-way radio. */
interface Modem {
    val sampleRate: Int
    val mtu: Int
    fun airMs(bytes: Int): Long
    fun encode(packet: ByteArray): FloatArray
    /** Feed recorded sound in pieces of any size. */
    fun decode(samples: FloatArray, n: Int, packet: (ByteArray) -> Unit)
}

/**
 * Bell 202 at 1200 bit/s, the standard sound of packet radio and APRS. The phone plays it into a two-way radio
 * through a cable, or the radio is held to the phone. It needs an analogue FM radio: digital radios (DMR, dPMR, D-STAR)
 * squeeze speech in a way that destroys it.
 */
class Afsk(private val ax: Ax25, override val sampleRate: Int = 48000) : Modem {
    override val mtu = Ax25.MTU
    override fun airMs(bytes: Int) = Companion.airMs(bytes)

    override fun encode(packet: ByteArray): FloatArray = encodeFrame(ax.wrap(packet))

    fun encodeFrame(f: ByteArray): FloatArray {
        val c = Ax25.fcs(f)
        val body = f + byteArrayOf(c.toByte(), (c ushr 8).toByte())
        val bits = ArrayList<Boolean>()
        fun flag() { for (i in 0..7) bits += (0x7E shr i) and 1 == 1 }
        repeat(LEAD_FLAGS) { flag() }
        var ones = 0
        for (x in body) for (i in 0..7) {
            val b = (x.toInt() shr i) and 1 == 1
            bits += b
            if (b) { if (++ones == 5) { bits += false; ones = 0 } } else ones = 0
        }
        repeat(TAIL_FLAGS) { flag() }
        val out = FloatArray((bits.size.toDouble() * sampleRate / BAUD).roundToInt())
        var phase = 0.0; var mark = true; var bit = -1
        for (i in out.indices) {
            val b = (i.toDouble() * BAUD / sampleRate).toInt().coerceAtMost(bits.lastIndex)
            if (b != bit) { bit = b; if (!bits[b]) mark = !mark } // a zero changes the tone
            phase += 2 * PI * (if (mark) MARK else SPACE) / sampleRate
            out[i] = (0.6 * sin(phase)).toFloat()
        }
        return out
    }

    // two receivers: one boosts the high tone, because many radios weaken it
    private val receivers = listOf(1f, 2.2f).map { Receiver(it) }
    private val recent = ArrayDeque<Pair<Long, Int>>()
    private var clock = 0L

    override fun decode(samples: FloatArray, n: Int, packet: (ByteArray) -> Unit) = decodeFrames(samples, n) { ax.unwrap(it)?.let(packet) }

    fun decodeFrames(samples: FloatArray, n: Int, frame: (ByteArray) -> Unit) {
        for (i in 0 until n) {
            clock++
            for (r in receivers) r.sample(samples[i])?.let { f ->
                val h = f.contentHashCode()
                while (recent.isNotEmpty() && recent.first().first < clock - sampleRate / 2) recent.removeFirst()
                if (recent.none { it.second == h }) { recent += clock to h; frame(f) }
            }
        }
    }

    private inner class Receiver(private val boost: Float) {
        private val w = sampleRate / BAUD
        private val ring = FloatArray(w)
        private var at = 0
        private val tone = arrayOf(MARK, SPACE).map { f -> Array(w) { floatArrayOf(cos(2 * PI * f * it / sampleRate).toFloat(), sin(2 * PI * f * it / sampleRate).toFloat()) } }
        private var pll = 0.0
        private var lastTone = false
        private var lastBit = false
        private var shift = 0
        private var ones = 0
        private var value = 0; private var count = 0
        private var open = false
        private val box = ByteArrayOutputStream()

        fun sample(x: Float): ByteArray? {
            ring[at] = x; at = (at + 1) % w
            fun power(t: Array<FloatArray>): Float {
                var re = 0f; var im = 0f
                for (k in 0 until w) { val v = ring[(at + k) % w]; re += v * t[k][0]; im += v * t[k][1] }
                return re * re + im * im
            }
            val mark = power(tone[0]) > power(tone[1]) * boost * boost
            // the tone changes at bit edges, which keeps the bit clock in step
            if (mark != lastTone) { lastTone = mark; pll *= 0.75 }
            pll += BAUD.toDouble() / sampleRate
            if (pll < 0.5) return null
            pll -= 1.0
            val bit = mark == lastBit
            lastBit = mark
            return bit(bit)
        }

        private fun bit(b: Boolean): ByteArray? {
            shift = (shift ushr 1) or (if (b) 0x80 else 0)
            if (shift == 0x7E) {
                val f = box.toByteArray(); val whole = open && count == 7
                box.reset(); value = 0; count = 0; ones = 0; open = true
                if (!whole || f.size < 18) return null
                val n = f.size - 2
                val fcs = (f[n].toInt() and 0xff) or ((f[n + 1].toInt() and 0xff) shl 8)
                return if (Ax25.fcs(f, n) == fcs) f.copyOf(n) else null
            }
            if (!open) return null
            if (b) { if (++ones > 6) { open = false; return null } }
            else { if (ones == 5) { ones = 0; return null }; ones = 0 }
            value = (value ushr 1) or (if (b) 0x80 else 0)
            if (++count == 8) { box.write(value); count = 0; value = 0; if (box.size() > 1000) open = false }
            return null
        }
    }

    companion object {
        private const val BAUD = 1200
        private const val MARK = 1200.0
        private const val SPACE = 2200.0
        /** Half a second, so that the radio has time to start transmitting. */
        private const val LEAD_FLAGS = 75
        private const val TAIL_FLAGS = 6
        fun airMs(bytes: Int) = ((bytes + 18) * 8 * 1.02 + (LEAD_FLAGS + TAIL_FLAGS) * 8).toLong() * 1000 / BAUD
    }
}
