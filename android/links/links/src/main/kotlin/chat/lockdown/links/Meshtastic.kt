package chat.lockdown.links

import java.io.ByteArrayOutputStream
import kotlin.math.ceil
import kotlin.math.max
import kotlin.random.Random

/**
 * A LoRa radio that runs the Meshtastic firmware, reached over Bluetooth, USB or the network. The radio does the
 * long-distance part and its own repeating. This class speaks the phone side of its protocol: `ToRadio` and
 * `FromRadio` protobuf messages. Field numbers were checked against the official definitions, version 2.7.
 */
class Meshtastic(private val loop: Loop, private val write: (ByteArray) -> Unit, private val changed: () -> Unit = {}, private val random: Random = Random.Default) : PacketRadio {
    enum class State { WAITING, /** Its owner has not chosen a country, so it does not transmit. */ NO_REGION, READY }

    override val via = Via.LORA
    override val mtu = 233
    var state = State.WAITING; private set
    var node = 0L; private set
    var onPacket: (ByteArray) -> Unit = {}
    private var hopLimit = 3
    private var preset = 0
    private var custom: Triple<Int, Int, Int>? = null
    private var region = 0
    private var configId = 0L
    private var waiting: ((Boolean) -> Unit)? = null
    private var turn = 0
    private var free = 16
    private var up = true

    fun start() {
        configId = random.nextLong(1, 0x7fffffff)
        write(Proto().int(3, configId).done())
        alive()
    }
    fun stop() { up = false; finish(false) }

    /** The radio drops a silent phone after 15 minutes. */
    private fun alive() { loop.later(5 * 60_000) { if (up) { write(Proto().bytes(7, ByteArray(0)).done()); alive() } } }

    /** Time on the air, by the formula in the LoRa chip's data sheet, with Meshtastic's 16-symbol preamble and 16-byte header. */
    override fun airMs(bytes: Int): Long {
        val (bw, sf, cr) = custom ?: PRESETS[preset] ?: PRESETS[0]!!
        val symbol = (1 shl sf).toDouble() / bw // ms, bandwidth in kHz
        val low = if (symbol > 16) 1 else 0
        val payload = 8 + max(ceil((8.0 * (bytes + 24) - 4 * sf + 28 + 16) / (4 * (sf - 2 * low))) * cr, 0.0)
        return ((16 + 4.25 + payload) * symbol).toLong()
    }

    override fun send(packet: ByteArray, done: (Boolean) -> Unit) {
        if (state != State.READY || packet.size > mtu || waiting != null) { loop.later(1000) { done(false) }; return }
        val data = Proto().int(1, PRIVATE_APP).bytes(2, packet).done()
        val id = random.nextLong(1, 0xffffffffL)
        val mesh = Proto().fixed32(2, 0xffffffffL).bytes(4, data).fixed32(6, id).int(9, hopLimit.toLong()).done()
        waiting = done
        write(Proto().bytes(1, mesh).done())
        val t = ++turn
        // each repeater in range sends it once more, so leave room for that
        loop.later(airMs(packet.size) * 2) { if (t == turn) settle(t, 0) }
    }

    private fun settle(t: Int, tries: Int) {
        if (t != turn || waiting == null) return
        if (free > 2 || tries > 20) finish(true) else loop.later(airMs(mtu)) { settle(t, tries + 1) }
    }
    private fun finish(ok: Boolean) { waiting?.let { waiting = null; it(ok) } }

    fun onFromRadio(b: ByteArray) {
        val m = Proto.read(b) ?: return
        m.bytes(3)?.let(Proto::read)?.let { node = it.int(1) ?: 0 }
        m.bytes(5)?.let(Proto::read)?.bytes(6)?.let(Proto::read)?.let(::lora)
        m.int(7)?.let { if (it == configId) { state = if (region == 0) State.NO_REGION else State.READY; changed() } }
        if (m.int(8) == 1L) { state = State.WAITING; changed(); if (up) start() }
        m.bytes(11)?.let(Proto::read)?.let { q -> free = (q.int(2) ?: 0).toInt() }
        m.bytes(2)?.let(Proto::read)?.let { p ->
            val d = p.bytes(4)?.let(Proto::read) ?: return
            if (d.int(1) == PRIVATE_APP && p.int(1) != node) d.bytes(2)?.let(onPacket)
        }
    }

    private fun lora(c: Proto.Fields) {
        region = (c.int(7) ?: 0).toInt()
        hopLimit = (c.int(8) ?: 3).toInt().coerceIn(1, 7)
        preset = (c.int(2) ?: 0).toInt()
        val bw = (c.int(3) ?: 0).toInt(); val sf = (c.int(4) ?: 0).toInt(); val cr = (c.int(5) ?: 0).toInt()
        custom = if (c.int(1) != 1L && sf in 7..12 && cr in 5..8 && bw > 0) Triple(if (bw == 31) 32 else bw, sf, cr) else null
        if (state != State.WAITING) state = if (region == 0) State.NO_REGION else State.READY
    }

    companion object {
        const val PRIVATE_APP = 256L
        /** bandwidth in kHz, spreading factor, coding rate denominator */
        private val PRESETS = mapOf(
            0 to Triple(250, 11, 5), 1 to Triple(125, 12, 8), 3 to Triple(250, 10, 5), 4 to Triple(250, 9, 5),
            5 to Triple(250, 8, 5), 6 to Triple(250, 7, 5), 7 to Triple(125, 11, 8), 8 to Triple(500, 7, 5), 9 to Triple(500, 11, 8),
        )
        const val SERVICE = "6ba1b218-15a8-461f-9fa8-5dcae273eafd"
        const val TO_RADIO = "f75c76d2-129e-4dad-a1dd-7866124401e7"
        const val FROM_RADIO = "2c55e69e-4993-11ed-b878-0242ac120002"
        const val FROM_NUM = "ed9da18c-a800-4f66-a670-aa7547e34453"
        const val TCP_PORT = 4403
    }
}

/** The framing Meshtastic uses on USB and TCP: 0x94 0xC3, length in 2 bytes, message. Other bytes are debug text. */
class MeshtasticStream(private val message: (ByteArray) -> Unit) {
    private val box = ByteArrayOutputStream()
    private var state = 0
    private var size = 0
    fun input(b: ByteArray, n: Int = b.size) {
        for (i in 0 until n) {
            val v = b[i].toInt() and 0xff
            when (state) {
                0 -> if (v == 0x94) state = 1
                1 -> state = when (v) { 0xC3 -> 2; 0x94 -> 1; else -> 0 }
                2 -> { size = v shl 8; state = 3 }
                3 -> { size = size or v; box.reset(); state = if (size in 1..512) 4 else 0 }
                4 -> { box.write(v); if (box.size() == size) { state = 0; message(box.toByteArray()) } }
            }
        }
    }
    companion object {
        /** Sent first over USB, to wake a sleeping radio. */
        val WAKE = ByteArray(32) { 0xC3.toByte() }
        fun wrap(b: ByteArray) = byteArrayOf(0x94.toByte(), 0xC3.toByte(), (b.size ushr 8).toByte(), b.size.toByte()) + b
    }
}

/** As much of protobuf as this needs. */
internal class Proto {
    private val o = ByteArrayOutputStream()
    private fun varint(v: Long) { var x = v; while (x and 0x7fL.inv() != 0L) { o.write((x and 0x7f or 0x80).toInt()); x = x ushr 7 }; o.write(x.toInt()) }
    fun int(field: Int, v: Long) = apply { varint((field shl 3).toLong()); varint(v) }
    fun bytes(field: Int, b: ByteArray) = apply { varint((field shl 3 or 2).toLong()); varint(b.size.toLong()); o.write(b) }
    fun fixed32(field: Int, v: Long) = apply { varint((field shl 3 or 5).toLong()); for (i in 0..3) o.write((v ushr (8 * i)).toInt() and 0xff) }
    fun done(): ByteArray = o.toByteArray()

    class Fields(private val ints: Map<Int, Long>, private val blobs: Map<Int, ByteArray>) {
        fun int(f: Int) = ints[f]
        fun bytes(f: Int) = blobs[f]
    }

    companion object {
        fun read(b: ByteArray): Fields? {
            val ints = HashMap<Int, Long>(); val blobs = HashMap<Int, ByteArray>()
            var i = 0
            fun varint(): Long? {
                var v = 0L; var s = 0
                while (i < b.size && s < 64) { val x = b[i++].toInt(); v = v or ((x and 0x7f).toLong() shl s); if (x and 0x80 == 0) return v; s += 7 }
                return null
            }
            while (i < b.size) {
                val key = varint() ?: return null
                val f = (key ushr 3).toInt()
                when ((key and 7).toInt()) {
                    0 -> ints[f] = varint() ?: return null
                    1 -> { if (i + 8 > b.size) return null; i += 8 }
                    2 -> { val n = varint() ?: return null; if (n < 0 || n > b.size - i) return null; blobs[f] = b.copyOfRange(i, i + n.toInt()); i += n.toInt() }
                    5 -> { if (i + 4 > b.size) return null; ints[f] = (0..3).fold(0L) { a, k -> a or ((b[i + k].toLong() and 0xff) shl (8 * k)) }; i += 4 }
                    else -> return null
                }
            }
            return Fields(ints, blobs)
        }
    }
}
