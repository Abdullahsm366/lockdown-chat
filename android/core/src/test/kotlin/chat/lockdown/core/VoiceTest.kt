package chat.lockdown.core

import kotlin.test.*

class VoiceTest {
    private fun p(vararg b: Int) = ByteArray(b.size) { b[it].toByte() }
    @Test fun pairsPackets() {
        assertContentEquals(p(0x79, 1, 2, 3, 4), OpusPack.pair(p(0x78, 1, 2), p(0x78, 3, 4)))
        assertContentEquals(p(0x7a, 1, 9, 3, 4), OpusPack.pair(p(0x78, 9), p(0x78, 3, 4)))
        // A first frame of 300 bytes needs a length of two bytes: 252 + 4 * 12 = 300
        val long = OpusPack.pair(p(0x78) + ByteArray(300), p(0x78, 5))!!
        assertEquals(252, long[1].toInt() and 0xff); assertEquals(12, long[2].toInt()); assertEquals(1 + 2 + 300 + 1, long.size)
        for (n in 252..1275) { val l = OpusPack.pair(p(0) + ByteArray(n), p(0))!!; assertEquals(n, (l[1].toInt() and 0xff) + 4 * (l[2].toInt() and 0xff)) }
        assertNull(OpusPack.pair(p(0x78, 1), p(0x70, 1))); assertNull(OpusPack.pair(p(0x79, 1), p(0x79, 1))); assertNull(OpusPack.pair(p(), p(1)))
    }

    private fun JitterBuffer.take() = next().let { when (it.kind) { JitterBuffer.Kind.PLAY -> "${it.packet!![0]}"; JitterBuffer.Kind.LOST -> "lost"; else -> "wait" } }
    @Test fun ordersAndHidesGaps() {
        val j = JitterBuffer()
        j.put(0, p(0)); assertEquals("wait", j.take()); j.put(2, p(2)); j.put(1, p(1)); j.put(4, p(4))
        assertEquals(listOf("0", "1", "2", "lost", "4", "wait"), List(6) { j.take() })
        // Ran dry: now it waits for one more than before
        j.put(5, p(5)); j.put(6, p(6)); j.put(7, p(7)); assertEquals("wait", j.take()); j.put(8, p(8)); assertEquals("5", j.take())
        j.put(3, p(3)); assertEquals("6", j.take())
    }
    @Test fun dropsWhatIsTooOldAndRecoversLater() {
        val j = JitterBuffer(); for (i in 0..30) j.put(i.toLong(), p(i))
        assertEquals("25", j.take()); assertEquals("26", j.take())
        var n = 31L; repeat(800) { j.put(n, p(1)); n++; assertNotEquals("wait", j.take()) }
        assertEquals(JitterBuffer.MIN, j.target)
    }

    @Test fun clipsRefuseDamage() {
        val b = VoiceClip.pack(listOf(p(1, 2, 3), ByteArray(300) { 7 }))
        assertEquals(listOf(3, 300), VoiceClip.unpack(b)!!.map { it.size })
        assertNull(VoiceClip.unpack(b.copyOf(b.size - 1))); assertNull(VoiceClip.unpack(b + 0)); assertNull(VoiceClip.unpack(p())); assertNull(VoiceClip.unpack(p(0, 0)))
    }
}
