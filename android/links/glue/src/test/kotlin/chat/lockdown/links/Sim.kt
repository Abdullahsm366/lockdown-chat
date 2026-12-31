package chat.lockdown.links

import java.util.PriorityQueue
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.random.Random

/** Virtual time: hours of radio traffic run in a moment. */
class SimLoop : Loop {
    private class T(val at: Long, val n: Long, val f: () -> Unit)
    private val q = PriorityQueue<T>(compareBy<T> { it.at }.thenBy { it.n })
    private var t = 0L; private var n = 0L
    override fun now() = t
    override fun post(block: () -> Unit) = later(0, block)
    override fun later(ms: Long, block: () -> Unit) { q += T(t + ms, n++, block) }
    fun run(ms: Long, until: () -> Boolean = { false }): Boolean {
        val end = t + ms
        while (!until()) { val x = q.peek(); if (x == null || x.at > end) { t = end; return until() }; q.poll(); t = x.at; x.f() }
        return true
    }
}

class RealLoop : Loop {
    private val ex = Executors.newSingleThreadScheduledExecutor { Thread(it).apply { isDaemon = true } }
    override fun now() = System.nanoTime() / 1_000_000
    override fun post(block: () -> Unit) { ex.execute { try { block() } catch (t: Throwable) { t.printStackTrace() } } }
    override fun later(ms: Long, block: () -> Unit) { ex.schedule({ try { block() } catch (t: Throwable) { t.printStackTrace() } }, ms, TimeUnit.MILLISECONDS) }
}

/** One shared channel. Two overlapping packets destroy each other, and [loss] of the rest vanish at each receiver. */
class Air(private val loop: SimLoop, private val mtu: Int, private val loss: Double, private val rnd: Random, private val ms: (Int) -> Long) {
    private class On(val from: Radio, val start: Long, val end: Long, var hit: Boolean = false)
    private val on = ArrayList<On>()
    val radios = ArrayList<Radio>()
    var collisions = 0
    var packets = 0
    inner class Radio : PacketRadio {
        var receive: (ByteArray) -> Unit = {}
        var off = false
        override val via = Via.LORA
        override val mtu = this@Air.mtu
        override fun airMs(bytes: Int) = ms(bytes)
        override fun send(packet: ByteArray, done: (Boolean) -> Unit) {
            // listen before talking, like real radios do; the first 5 ms cannot be heard yet
            if (on.any { it.end > loop.now() && it.start < loop.now() - 5 }) { loop.later(rnd.nextLong(ms(20), ms(60) + 2)) { send(packet, done) }; return }
            val x = On(this, loop.now(), loop.now() + ms(packet.size))
            on.removeAll { it.end < loop.now() - 60_000 }
            on.filter { it.end > x.start }.forEach { it.hit = true; x.hit = true }
            on += x; packets++
            loop.later(x.end - x.start) {
                if (x.hit) collisions++ else radios.filter { it !== this && !it.off }.forEach { if (rnd.nextDouble() >= loss) it.receive(packet) }
                done(true)
            }
        }
    }
    fun radio() = Radio().also { radios += it }
}
