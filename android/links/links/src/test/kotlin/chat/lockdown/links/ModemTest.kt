package chat.lockdown.links

import java.io.File
import kotlin.math.PI
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt
import kotlin.random.Random
import kotlin.random.asJavaRandom
import kotlin.test.*

class ModemTest {
    private fun rms(x: FloatArray) = sqrt(x.sumOf { (it * it).toDouble() } / x.size)

    /** Speaker, room and microphone: echoes, noise, a slightly different clock, and a quiet lead-in. */
    private fun room(x: FloatArray, snrDb: Double, rt60: Double, ppm: Double, rnd: Random): FloatArray {
        val lead = rnd.nextInt(3000, 40_000); val dry = FloatArray(lead + x.size + 30_000); x.copyInto(dry, lead)
        val wet = dry.copyOf()
        if (rt60 > 0) repeat(60) {
            val d = rnd.nextInt(40, (rt60 * 48000).toInt()); val g = 0.35 * 10.0.pow(-3.0 * d / 48000 / rt60) * (if (rnd.nextBoolean()) 1 else -1)
            for (i in d until wet.size) wet[i] += (dry[i - d] * g).toFloat()
        }
        val moved = FloatArray((wet.size / (1 + ppm / 1e6)).toInt() - 2) { val p = it * (1 + ppm / 1e6); val k = p.toInt(); val f = (p - k).toFloat(); wet[k] * (1 - f) + wet[k + 1] * f }
        val noise = rms(x) / 10.0.pow(snrDb / 20); val j = rnd.asJavaRandom()
        return FloatArray(moved.size) { ((moved[it] + j.nextGaussian() * noise) * 0.05).toFloat() }
    }
    private fun hear(m: Modem, s: FloatArray): List<ByteArray> { val l = ArrayList<ByteArray>(); s.toList().chunked(1920).forEach { c -> m.decode(c.toFloatArray(), c.size) { l += it } }; return l }

    @Test fun `Reed-Solomon repairs what it promises`() {
        val r = Random(1)
        repeat(2000) {
            val c = r.nextInt(1, 21) * 2; val d = r.nextBytes(r.nextInt(1, 255 - c)); val b = Rs.encode(d, c)
            assertContentEquals(d, Rs.decode(b, c))
            b.indices.shuffled(r).take(c / 2).forEach { b[it] = (b[it].toInt() xor r.nextInt(1, 256)).toByte() }
            assertContentEquals(d, Rs.decode(b, c))
        }
    }

    @Test fun `sound through a simulated room`() {
        for (p in SoundModem.Profile.entries) for ((snr, rt) in listOf(20.0 to 0.0, 10.0 to 0.3, 3.0 to 0.3, 0.0 to 0.5, -6.0 to 0.5)) {
            val rnd = Random(7); var ok = 0; val n = 12
            repeat(n) {
                val d = rnd.nextBytes(rnd.nextInt(1, 121)); val m = SoundModem(p)
                val got = hear(m, room(m.encode(d), snr, rt, rnd.nextDouble(-80.0, 80.0), rnd))
                assertTrue(got.all { it.contentEquals(d) }, "never a wrong packet")
                if (got.isNotEmpty()) ok++
            }
            println("sound $p noise ${snr} dB below, echo ${rt}s: $ok of $n")
            if (snr >= 3) assertTrue(ok >= n - 1, "$p $snr $rt: $ok")
        }
        for (p in SoundModem.Profile.entries) println("sound $p: 120 bytes take ${SoundModem(p).airMs(120)} ms")
    }

    @Test fun `several sound packets in a row, and silence gives nothing`() {
        val m = SoundModem(); val rnd = Random(9); val d = List(5) { rnd.nextBytes(60) }
        val s = d.fold(FloatArray(9000)) { a, b -> a + m.encode(b) + FloatArray(rnd.nextInt(100, 20_000)) } + FloatArray(60_000)
        assertEquals(d.map(::hex), hear(SoundModem(), s).map(::hex))
        val j = Random(2).asJavaRandom(); assertEquals(0, hear(SoundModem(), FloatArray(48000 * 60) { (j.nextGaussian() * 0.1).toFloat() }).size)
        assertEquals(0, hear(SoundModem(), FloatArray(48000 * 10)).size)
        assertEquals(0, hear(SoundModem(), FloatArray(48000 * 10) { sin(2 * PI * (300 + it / 200.0) * it / 48000).toFloat() }).size)
    }

    @Test fun `AFSK to itself, with noise`() {
        val rnd = Random(3); var ok = 0
        repeat(20) { val m = Afsk(Ax25("N0CALL-5")); val d = rnd.nextBytes(rnd.nextInt(1, 257)); val got = hear(m, room(m.encode(d), 12.0, 0.0, 60.0, rnd)); assertTrue(got.size <= 1); if (got.size == 1 && got[0].contentEquals(d)) ok++ }
        println("AFSK 12 dB: $ok of 20"); assertTrue(ok >= 19)
    }

    /** Writes sound for Dire Wolf and reads the sound that Dire Wolf made. See tools/direwolf.sh */
    @Test fun `AFSK against Dire Wolf`() {
        val dir = System.getenv("DIREWOLF_DIR")?.let(::File) ?: return println("Dire Wolf check skipped")
        val m = Afsk(Ax25("N0CALL-5")); val rnd = Random(11)
        val s = (1..50).fold(FloatArray(4800)) { a, i -> a + m.encode(rnd.nextBytes(i * 5)) + FloatArray(4800) }
        Wav.write(File(dir, "ours.wav"), s)
        val f = File(dir, "theirs.wav")
        if (f.exists()) { val x = Wav.read(f); var n = 0; m.decodeFrames(x, x.size) { n++ }; println("Dire Wolf's sound: $n frames decoded"); File(dir, "decoded.txt").writeText("$n\n") }
    }

    @Test fun `KISS and AX25`() {
        val rnd = Random(5); val got = ArrayList<ByteArray>(); val k = Kiss { got += it }; val ax = Ax25("N0CALL")
        val f = List(50) { ax.wrap(ByteArray(rnd.nextInt(1, 256)) { if (rnd.nextInt(4) == 0) listOf(0xC0, 0xDB, 0xDC, 0xDD).random(rnd).toByte() else rnd.nextInt().toByte() }) }
        f.fold(ByteArray(0)) { a, b -> a + Kiss.wrap(b) }.toList().chunked(7).forEach { k.input(it.toByteArray()) }
        assertEquals(f.map(::hex), got.map(::hex)); assertNotNull(ax.unwrap(f[0])); assertNull(Ax25("N0CALL").unwrap(ByteArray(40)))
    }
}

object Wav {
    fun write(f: File, s: FloatArray) = javax.sound.sampled.AudioSystem.write(javax.sound.sampled.AudioInputStream(
        ByteArray(s.size * 2) { val v = (s[it / 2].coerceIn(-1f, 1f) * 32767).toInt(); (if (it % 2 == 0) v else v shr 8).toByte() }.inputStream(),
        javax.sound.sampled.AudioFormat(48000f, 16, 1, true, false), s.size.toLong()), javax.sound.sampled.AudioFileFormat.Type.WAVE, f)
    fun read(f: File): FloatArray { val b = javax.sound.sampled.AudioSystem.getAudioInputStream(f).readAllBytes(); return FloatArray(b.size / 2) { ((b[it * 2].toInt() and 0xff) or (b[it * 2 + 1].toInt() shl 8)) / 32768f } }
}
