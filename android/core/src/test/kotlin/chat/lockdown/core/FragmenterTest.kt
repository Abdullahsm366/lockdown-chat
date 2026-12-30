package chat.lockdown.core

import kotlin.random.Random
import kotlin.test.*

class FragmenterTest {
    private fun roundTrip(size: Int, chunk: Int) {
        val data = Random(size).nextBytes(size)
        val parts = Fragmenter.split(data, chunk)
        assertTrue(parts.all { it.size <= chunk })
        val r = Reassembler()
        parts.dropLast(1).forEach { assertNull(r.accept(it)) }
        assertContentEquals(data, r.accept(parts.last()))
    }

    @Test fun roundTrips() {
        for (size in listOf(1, 8, 9, 200, 5000, 100_000)) for (chunk in listOf(20, 182, 244, 512)) roundTrip(size, chunk)
    }

    @Test fun lostChunkDropsFrameThenRecovers() {
        val data = Random(1).nextBytes(1000)
        val parts = Fragmenter.split(data, 100)
        val r = Reassembler()
        parts.filterIndexed { i, _ -> i != 3 }.forEach { assertNull(r.accept(it)) }
        assertContentEquals(data, parts.map { r.accept(it) }.last())
    }

    @Test fun corruptionIsDetected() {
        val parts = Fragmenter.split(Random(2).nextBytes(300), 100)
        parts[1][20] = (parts[1][20].toInt() xor 1).toByte()
        val r = Reassembler()
        assertTrue(parts.map { r.accept(it) }.all { it == null })
    }

    @Test fun hostileInputNeverThrows() {
        val r = Reassembler()
        val rnd = Random(3)
        repeat(20_000) { r.accept(rnd.nextBytes(rnd.nextInt(0, 40))) }
        assertNull(r.accept(byteArrayOf(1, 0, 0) + Bytes.u32(0xffffffffL) + ByteArray(8)))
    }
}
