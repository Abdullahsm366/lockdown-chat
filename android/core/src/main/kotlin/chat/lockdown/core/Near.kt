package chat.lockdown.core

import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.Executor

/** The direct links over IP to phones whose app takes live sound and files, see docs/LINKS.md. People are named by their identity. */
interface Near {
    /** Is such a link open? */
    fun reaches(id: String): Boolean
    /** When something last came over it. */
    fun heard(id: String): Long
    fun live(to: String, priority: Int, data: ByteArray): Boolean
    /** Bytes of video sent and not confirmed yet. */
    fun backlog(id: String): Long
    fun ask(to: String, blob: String, from: Long, n: Int): Boolean
    fun part(to: String, blob: String, from: Long, bytes: ByteArray): Boolean
    fun none(to: String, blob: String, why: Int): Boolean
    companion object { const val NOT_HERE = 1; const val NOT_NOW = 2 }
}

/**
 * Sound and video go one way, the direct link before the server. Call signals and reports go every way that is open:
 * repeats are harmless, and they show which way still works.
 */
class LiveRoute(private val near: Near, private val now: () -> Long, private val online: () -> Boolean, private val server: (String, Int, ByteArray) -> Boolean) {
    private var to = ""
    private var last = 0L
    private var since = 0L

    fun live(id: String, priority: Int, data: ByteArray): Boolean {
        if (data.isEmpty()) return false
        val t = now()
        if (id != to || t - last > QUIET) { to = id; since = t; away = 0 }
        last = t
        if (priority == 0 || data[0].toInt() == FrameOpener.REPORT) { val a = near.live(id, priority, data); return server(id, priority, data) || a }
        return if (direct(id)) near.live(id, priority, data) else server(id, priority, data)
    }
    /** Without a server there is nothing better than a silent link. */
    fun direct(id: String): Boolean {
        if (!near.reaches(id)) return false
        if (!online()) return true
        val t = now()
        if (t < away && id == to) return false
        if (t - near.heard(id) < SILENT || id == to && t - since < SILENT) return true
        // It stays with the server for a while, or the sound would jump between two weak ways
        if (id == to) away = t + STAY
        return false
    }
    private var away = 0L
    companion object { const val SILENT = 3000L; private const val QUIET = 3000L; const val STAY = 10_000L }
}

/** Sealed files straight from the phone that has them. Call from the engine thread; reading and writing happens on [io]. */
class NearFiles(
    private val near: Near, private val shelf: Shelf, private val now: () -> Long, private val post: (() -> Unit) -> Unit, private val later: (Long, () -> Unit) -> Unit,
    private val io: Executor, private val host: Host,
) {
    interface Host {
        /** The file, if a message of mine to this person names it. */
        fun named(to: String, blob: String): FileNote?
        /** The devices of this person, any of which may have the file. */
        fun devices(who: String): List<String> = listOf(who)
        /** Sound needs the network now. */
        fun busy(): Boolean
    }
    enum class End { DONE, /** The other phone does not have it any more. */ GONE, LATER, FAILED }

    // ---- Giving ----

    private val open = HashMap<String, Int>()
    private var day = 0L
    private val given = HashMap<String, Long>()

    fun onAsk(who: String, blob: String, from: Long, n: Int) {
        // Whoever has no right to it learns nothing, also not that a call is on
        val f = host.named(who, blob)?.let { note -> shelf.sealed(blob).takeIf { it.length() == note.size + BlobHttp.TAG } }
        if (f == null || n !in 1..ASK || from !in 0 until f.length()) { near.none(who, blob, Near.NOT_HERE); return }
        if (host.busy()) { near.none(who, blob, Near.NOT_NOW); return }
        val today = now() / Engine.DAY; if (today != day) { day = today; given.clear() }
        if ((given["$who $blob"] ?: 0) > 3 * f.length()) { near.none(who, blob, Near.NOT_HERE); return }
        // Twice as many as anyone asks for at once: those of a transfer that was stopped may still be under way
        if ((open[who] ?: 0) >= 2 * ASKS) { near.none(who, blob, Near.NOT_NOW); return }
        open.merge(who, 1, Int::plus); given.merge("$who $blob", n.toLong(), Long::plus)
        io.execute {
            val b = try { RandomAccessFile(f, "r").use { r -> r.seek(from); ByteArray(minOf(n.toLong(), f.length() - from).toInt()).also(r::readFully) } } catch (_: IOException) { null }
            post {
                open.merge(who, -1) { a, c -> (a + c).takeIf { it > 0 } }
                if (b == null || host.busy()) near.none(who, blob, if (b == null) Near.NOT_HERE else Near.NOT_NOW)
                else for (at in b.indices step PART) if (!near.part(who, blob, from + at, b.copyOfRange(at, minOf(at + PART, b.size)))) break
            }
        }
    }

    // ---- Taking ----

    private inner class Get(var who: String, val blob: String, val total: Long, val part: File, val go: (Long) -> Boolean, val end: (End) -> Unit) {
        var written = part.length(); var next = written; var asked = written
        var heard = now()
        /** Other devices of the same person that may have it. */ var others = emptyList<String>()
        val id get() = "$who $blob"
        fun more() {
            while (asked < total && asked - written < ASKS * ASK) {
                val n = minOf(ASK.toLong(), total - asked).toInt()
                if (!near.ask(who, blob, asked, n)) return stop(this, End.LATER)
                asked += n
            }
        }
    }
    private val gets = HashMap<String, Get>()

    /** Adds to [part] until the whole sealed file is there. [go] is called as it grows, and false stops it. */
    fun get(who: String, n: FileNote, part: File, go: (Long) -> Boolean, end: (End) -> Unit) {
        val total = n.size + BlobHttp.TAG
        if (part.length() > total) part.delete()
        val here = host.devices(who).filter(near::reaches)
        val g = Get(here.firstOrNull() ?: who, n.src.ifEmpty { n.blob }, total, part, go, end).also { it.others = here.drop(1) }
        gets.put(g.id, g)?.end?.invoke(End.LATER)
        if (g.written == total) return stop(g, End.DONE)
        g.more(); watch(g)
    }
    private fun watch(g: Get) { later(5000) { if (gets[g.id] === g) { if (now() - g.heard > SILENCE || !near.reaches(g.who) || !g.go(g.written)) stop(g, End.LATER) else watch(g) } } }
    private fun stop(g: Get, e: End) { if (gets[g.id] === g) { gets -= g.id; g.end(e) } }

    fun onPart(who: String, blob: String, from: Long, bytes: ByteArray) {
        // Only what was asked for, from whom it was asked, and in order
        val g = gets["$who $blob"]?.takeIf { from == it.next && bytes.isNotEmpty() && from + bytes.size <= it.asked } ?: return
        g.next += bytes.size; g.heard = now()
        io.execute {
            val ok = try { RandomAccessFile(g.part, "rw").use { it.seek(from); it.write(bytes) }; true } catch (_: IOException) { false }
            post {
                if (gets[g.id] !== g) return@post
                if (!ok) return@post stop(g, End.FAILED)
                g.written = from + bytes.size
                if (!g.go(g.written)) stop(g, End.LATER) else if (g.written == g.total) stop(g, End.DONE) else g.more()
            }
        }
    }
    fun onNone(who: String, blob: String, why: Int) { gets["$who $blob"]?.let {
        val next = it.others.firstOrNull()
        if (why != Near.NOT_NOW && next != null) {
            gets -= it.id; it.who = next; it.others = it.others.drop(1); it.asked = it.written; it.next = it.written; it.heard = now()
            gets.put(it.id, it)?.end?.invoke(End.LATER); return it.more()
        }
        stop(it, if (why == Near.NOT_NOW) End.LATER else End.GONE)
    } }

    companion object { const val ASK = 64 * 1024; const val ASKS = 4; const val PART = 16 * 1024; const val SILENCE = 20_000L }
}
