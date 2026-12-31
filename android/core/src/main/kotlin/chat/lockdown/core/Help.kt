package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONObject
import java.nio.ByteBuffer
import java.nio.charset.CharacterCodingException

/** What someone asks for, most urgent first. [lifeMs]: how long one state counts as current. */
enum class HelpKind(hours: Int) {
    RESCUE(24), MEDICAL(24), WATER(48), FOOD(48), HELP(48), GENERAL(72);
    val code = name.lowercase(java.util.Locale.ROOT)
    val lifeMs = hours * 3_600_000L
    val urgent get() = this <= MEDICAL
}

enum class HelpState { OPEN, /** Someone told the owner that they are coming. */ HELPED, DONE, CANCELLED;
    val code = name.lowercase(java.util.Locale.ROOT)
    val ended get() = this >= DONE
}

/** The field "req" of a public message together with the words of its text. */
data class Need(
    val r: String, val v: Int, val kind: HelpKind, val state: HelpState, val place: String = "", val details: String = "",
    /** Minutes until the helper said they would arrive. */ val eta: Int? = null,
    val people: Int? = null, /** Latitude, longitude, accuracy in metres. */ val position: String? = null,
) {
    /** @param heading what old apps show as the first line. Null if it breaks a limit. */
    fun body(heading: String): ByteArray? {
        val text = if (state.ended) heading else listOf(heading, place, details).joinToString("\n").trimEnd('\n')
        val req = JSONObject().put("r", r).put("v", v).put("c", kind.code).put("s", state.code)
        eta?.let { req.put("e", it) }; people?.let { req.put("n", it) }; position?.let { req.put("g", it) }
        return JSONObject().put("k", "text").put("text", text).put("req", req).toString().toByteArray().takeIf { parse(it) == this }
    }

    companion object {
        const val BODY = 500; const val PLACE = 80; const val DETAILS = 240; const val MAX_V = 1000
        const val ETA = 240; const val DEFAULT_ETA = 30; const val PEOPLE = 999
        private val R = Regex("[0-9a-f]{16}"); private val DECIMAL = Regex("-?[0-9]+(\\.[0-9]+)?")

        /** What breaks any rule is an ordinary message. Every server and app must decide this alike, so nothing is read generously. */
        fun parse(body: ByteArray): Need? {
            if (body.size > BODY) return null
            val o = StrictJson.read(body) ?: return null
            if (o["k"] != "text") return null
            val text = o["text"] as? String ?: return null
            val q = o["req"] as? Map<*, *> ?: return null
            val r = q["r"] as? String ?: return null
            val c = q["c"] as? String ?: return null
            val state = HelpState.entries.firstOrNull { it.code == q["s"] } ?: return null
            val v = whole(q["v"], MAX_V) ?: return null
            val e = q["e"]?.let { whole(it, ETA) ?: return null }
            val n = q["n"]?.let { whole(it, PEOPLE) ?: return null }
            val g = ((q["g"] ?: "") as? String ?: return null).ifEmpty { null }
            if (!R.matches(r) || c.isEmpty() || c.toByteArray().size > 20 || e != null && state != HelpState.HELPED || g != null && !isPosition(g)) return null
            val lines = text.split('\n')
            if (lines.size > 3 || state.ended && (lines.size > 1 || g != null)) return null
            val place = lines.getOrElse(1) { "" }; val details = lines.getOrElse(2) { "" }
            if (place.toByteArray().size > PLACE || details.toByteArray().size > DETAILS) return null
            return Need(r, v, HelpKind.entries.firstOrNull { it.code == c } ?: HelpKind.GENERAL, state, plain(place), plain(details), e, n, g)
        }
        private fun whole(x: Any?, most: Int) = (x as? Double)?.takeIf { it in 1.0..most.toDouble() && it % 1 == 0.0 }?.toInt()
        private fun isPosition(g: String): Boolean {
            val p = g.split(',')
            return p.size == 3 && p.all(DECIMAL::matches) && p.map { it.toDouble() }.let { (a, b, m) -> a in -90.0..90.0 && b in -180.0..180.0 && m in 0.0..1e6 }
        }
        /** Without what could make a stranger's words look like something else. */
        fun plain(s: String): String = buildString {
            s.forEach { ch -> val c = ch.code; if (!(c < 0x20 || c in 0x7f..0x9f || c == 0x61c || c == 0x200e || c == 0x200f || c in 0x2028..0x202e || c in 0x2066..0x2069)) append(ch) }
        }.trim()
        fun position(lat: Double, lon: Double, metres: Double) = "%.5f,%.5f,%d".format(java.util.Locale.ROOT, lat, lon, Math.round(metres.coerceIn(0.0, 1e6)))
        fun newId() = Bytes.hex(Crypto.randomBytes(8))
    }
}

/** A private offer to the owner of a request. */
class Offering(val r: String, val on: Boolean, val eta: Int?, val text: String) {
    fun toJson(): JSONObject = JSONObject().put("k", "offer").put("r", r).put("s", if (on) "on" else "off").apply { if (on) { eta?.let { put("eta", it) }; if (text.isNotEmpty()) put("text", text) } }
    companion object {
        const val TEXT = 200
        fun from(o: JSONObject?): Offering? {
            if (o == null || o.opt("k") != "offer") return null
            val r = o.opt("r") as? String ?: return null
            val on = when (o.opt("s")) { "on" -> true; "off" -> false; else -> return null }
            return Offering(r, on, (o.opt("eta") as? Int)?.takeIf { it in 1..Need.ETA }, clip(Need.plain(o.opt("text") as? String ?: "")))
        }
        fun clip(s: String) = if (s.codePointCount(0, s.length) <= TEXT) s else s.substring(0, s.offsetByCodePoints(0, TEXT))
    }
}

/** How well this phone knows someone. */
enum class Knows { ACCEPTED, /** For more than a day. */ KNOWN, NEW }
enum class Alarm { NONE, SILENT, RING }

/** Someone who offered to help with my request. [on] is false once they withdrew. */
data class Helper(val id: String, val eta: Int?, val text: String, val atMs: Long, val on: Boolean, val rang: Boolean)

/** The newest state of one request, and what only this phone knows about it. */
data class HelpRequest(
    val from: String, val need: Need, /** Id of the envelope. */ val env: String, val createdMs: Long, /** When its first state came here. */ val firstMs: Long, /** When this state came here. */ val heardMs: Long,
    val alarmed: Boolean = false, val hidden: Boolean = false, /** Carried for others even when space runs out. */ val kept: Boolean = false,
    /** Mine: it left this phone. */ val sent: Boolean = false, /** Computers that have it. */ val servers: Int = 0, val refused: Boolean = false,
    /** What I was already asked about this state: 1 whether help came, 2 whether I still need it. */ val asked: Int = 0,
    val helpers: List<Helper> = emptyList(), /** What I offered. */ val offered: Offering? = null,
    /** People I accepted only because of this request, until it is over: those whom I answered, or its owner if I offered to help. */ val guests: Set<String> = emptySet(),
) {
    val key get() = "$from|${need.r}"
    /** A date ahead of the clock wins neither time nor a better place. */
    val sinceMs get() = minOf(createdMs, heardMs)
    val envKey get() = "$from:$env"
    val ended get() = need.state.ended
    val urgent get() = need.kind.urgent
    fun stale(now: Long) = !ended && now > sinceMs + need.kind.lifeMs
    /** Someone said they were coming, and the time they gave has passed. */
    fun overdue(now: Long) = need.state == HelpState.HELPED && now > sinceMs + (need.eta ?: Need.DEFAULT_ETA) * 60_000L
    /** Three quarters of its time are over, so its owner is asked if they still need it. */
    fun wearing(now: Long) = !ended && now > sinceMs + need.kind.lifeMs / 4 * 3
    fun helperOn(now: Long) = need.state == HelpState.HELPED && !overdue(now)
    /** An urgent one never leaves in silence, because its owner may be unable to answer. */
    fun endsMs() = sinceMs + if (ended) 8 * Engine.DAY else if (urgent) 7 * Engine.DAY else need.kind.lifeMs

    fun toJson(): JSONObject = JSONObject().put("from", from).put("r", need.r).put("v", need.v).put("c", need.kind.name).put("s", need.state.name).put("place", need.place).put("details", need.details)
        .put("e", need.eta).put("n", need.people).put("g", need.position).put("env", env).put("created", createdMs).put("first", firstMs).put("heard", heardMs)
        .put("flags", listOf(alarmed, hidden, kept, sent, refused).joinToString("") { if (it) "1" else "0" }).put("servers", servers).put("asked", asked).put("offered", offered?.toJson())
        .put("helpers", JSONArray(helpers.map { JSONObject().put("id", it.id).put("eta", it.eta).put("text", it.text).put("at", it.atMs).put("on", it.on).put("rang", it.rang) })).put("guests", JSONArray(guests.toList()))

    companion object {
        fun from(o: JSONObject): HelpRequest {
            fun int(j: JSONObject, k: String) = if (j.has(k)) j.getInt(k) else null
            val f = o.getString("flags").map { it == '1' }; val h = o.getJSONArray("helpers")
            return HelpRequest(o.getString("from"), Need(o.getString("r"), o.getInt("v"), HelpKind.valueOf(o.getString("c")), HelpState.valueOf(o.getString("s")), o.getString("place"), o.getString("details"),
                int(o, "e"), int(o, "n"), o.optString("g").ifEmpty { null }), o.getString("env"), o.getLong("created"), o.getLong("first"), o.getLong("heard"), f[0], f[1], f[2], f[3], o.getInt("servers"), f[4], o.getInt("asked"),
                List(h.length()) { h.getJSONObject(it).run { Helper(getString("id"), int(this, "eta"), getString("text"), getLong("at"), getBoolean("on"), getBoolean("rang")) } }, Offering.from(o.optJSONObject("offered")), o.getJSONArray("guests").let { g -> List(g.length(), g::getString).toSet() })
        }
    }
}

interface HelpStore {
    fun helps(): List<HelpRequest> = emptyList()
    fun putHelp(h: HelpRequest) {}
    fun dropHelp(key: String) {}
}

/** Every request this phone knows, one entry for each in its newest state. Call from the engine thread. */
class HelpBook(private val me: String, private val store: HelpStore, private val level: (String) -> Knows, private val blocked: (String) -> Boolean, private val now: () -> Long) {
    private val all = LinkedHashMap<String, HelpRequest>().apply { store.helps().forEach { put(it.key, it) } }
    private val byEnv = HashMap<String, String>().apply { all.values.forEach { put(it.envKey, it.key) } }
    /** What makes a sound for each kind. Nothing here turns a request off. */
    var sound: (HelpKind) -> Boolean = { it.urgent }

    operator fun get(key: String) = all[key]
    fun list() = all.values.toList()
    fun ofEnvelope(envKey: String) = byEnv[envKey]?.let(all::get)
    /** Goes ahead of everything else on every link. */
    fun first(envKey: String) = ofEnvelope(envKey)?.let { it.urgent && !it.ended && (it.kept || it.from == me) } == true

    private fun save(h: HelpRequest): HelpRequest { all.put(h.key, h)?.let { byEnv -= it.envKey }; byEnv[h.envKey] = h.key; store.putHelp(h); return h }
    private fun drop(h: HelpRequest) { all -= h.key; byEnv -= h.envKey; store.dropHelp(h.key); if (h.kept) loosened(h.envKey); part(h, emptySet()) }
    /** Told of an envelope that no longer goes ahead of the others, because its request left the list. */
    var loosened: (String) -> Unit = {}
    /** Told of a person who was accepted only because I answered them about a request that is over. */
    var stranger: (String) -> Unit = {}
    private fun part(h: HelpRequest, keep: Set<String>) = h.guests.filter { g -> g !in keep && all.values.none { it.key != h.key && g in it.guests } }.forEach { stranger(it) }
    fun isGuest(id: String) = all.values.any { id in it.guests }
    /** My answer to whom I want to keep in my chats after a request. */
    fun keep(key: String, ids: Set<String>) { val h = all[key] ?: return; part(h, ids); change(key) { it.copy(guests = emptySet()) }; ids.forEach(::settle) }
    /** I took my offer back, so its owner is no longer accepted for it. */
    fun withdrawn(key: String) { val h = all[key] ?: return; part(h, emptySet()); change(key) { it.copy(offered = null, guests = emptySet()) } }
    /** This person stays accepted, whatever becomes of the request. */
    private fun settle(id: String) = all.values.filter { id in it.guests }.forEach { h -> change(h.key) { it.copy(guests = it.guests - id) } }
    fun change(key: String, f: (HelpRequest) -> HelpRequest) = all[key]?.let { h -> f(h).let { if (it == h) h else save(it) } }

    /** @property replaced the envelope that no longer counts, @property first nothing was known of this request before, @property pushed an envelope that lost its place among those kept for others. */
    class Taken(val request: HelpRequest?, val replaced: String? = null, val first: Boolean = false, val alarm: Alarm = Alarm.NONE, val current: Boolean = true, val pushed: String? = null, /** It is open, but the list has no place for it. */ val full: Boolean = false)

    /** Takes one state, in whatever order they arrive. */
    fun take(from: String, n: Need, env: String, created: Long): Taken {
        val t = now(); val old = all["$from|${n.r}"]
        if (old != null && !beats(n, env, created, old)) return Taken(old, current = false)
        var h = HelpRequest(from, if (n.state.ended) n.copy(place = "", details = "", position = null) else n, env, created, old?.firstMs ?: t, t, old?.alarmed ?: false, old?.hidden ?: false,
            helpers = old?.helpers ?: emptyList(), offered = old?.offered, guests = old?.guests ?: emptySet())
        if (h.endsMs() <= t) { old?.let(::drop); return Taken(null, old?.envKey) }
        if ((old == null || old.ended != h.ended) && !makeRoom(h)) {
            // An end counts even if there is no place to remember it
            if (old != null && h.ended) { drop(old); return Taken(null, old.envKey) }
            return Taken(null, full = !h.ended)
        }
        var alarm = Alarm.NONE
        if (from != me && !h.ended && !h.stale(t) && !h.hidden && !blocked(from)) {
            val urgentNow = h.urgent && !h.alarmed
            if (urgentNow || old == null) alarm = when {
                sound(h.need.kind) -> if (allowed(from, t)) Alarm.RING else Alarm.SILENT
                h.need.kind == HelpKind.GENERAL -> Alarm.NONE
                else -> Alarm.SILENT
            }
            if (urgentNow) h = h.copy(alarmed = true)
        }
        var pushed: String? = null
        if (from != me && h.urgent && !h.ended) {
            h = h.copy(kept = true)
            val kept = all.values.filter { it.kept && it.key != h.key }
            if (kept.size >= KEPT) {
                // The newest of the newcomers gives way, which may be this one
                val out = (kept + h).filter { level(it.from) == Knows.NEW }.maxByOrNull { it.firstMs } ?: h
                if (out === h) h = h.copy(kept = false) else { save(out.copy(kept = false)); pushed = out.envKey }
            }
        }
        save(h)
        return Taken(h, old?.envKey, old == null, alarm, pushed = pushed)
    }

    private fun beats(n: Need, env: String, created: Long, old: HelpRequest): Boolean {
        if (n.state.ended != old.ended) return n.state.ended
        // A copy sealed for a server whose clock runs ahead must not beat the original
        val far = now() + Engine.DAY
        if (!old.ended && (created > far) != (old.createdMs > far)) return created <= far && n.v >= old.need.v
        return compareValuesBy(Triple(n.v, created, old.env), Triple(old.need.v, old.createdMs, env), { it.first }, { it.second }, { it.third }) > 0
    }

    /** A question about my request that is due and was not asked yet: 1 whether help came, 2 whether I still need it. */
    fun question(h: HelpRequest): Int = if (h.from != me || h.ended) 0 else if (h.wearing(now())) 2 else if (h.overdue(now())) 1 else 0
    /** The order of offers: those I accepted, those known for longer, newcomers. */
    fun ranked(h: HelpRequest) = h.helpers.filter { it.on }.map { it to level(it.id) }.sortedWith(compareBy({ it.second }, { it.first.atMs })).map { it.first }

    /** Three open requests of one person and [OPEN] in all. Urgent ones never give way to others, and newcomers give way first. */
    private fun makeRoom(h: HelpRequest): Boolean {
        val same = all.values.filter { it.ended == h.ended && it.key != h.key }
        val theirs = same.filter { it.from == h.from }
        if (h.ended) {
            if (theirs.size >= DONE) { val oldest = theirs.minBy { it.sinceMs }; if (h.sinceMs < oldest.sinceMs) return false; drop(oldest) }
            else if (same.size >= ALL_DONE) {
                val out = same.filter { level(it.from) == Knows.NEW }.minByOrNull { it.sinceMs }
                if (out == null && level(h.from) == Knows.NEW) return false
                drop(out ?: same.minBy { it.sinceMs })
            }
            return true
        }
        if (theirs.size >= EACH) {
            val out = theirs.filter { !it.urgent }.ifEmpty { if (h.urgent) theirs else return false }.minBy { it.sinceMs }
            if (out.urgent == h.urgent && h.sinceMs < out.sinceMs) return false
            drop(out); return true
        }
        if (h.from == me || same.size < OPEN) return true
        val calm = level(h.from) != Knows.NEW
        val young = same.filter { it.from != me && level(it.from) == Knows.NEW }
        val out = young.filter { !it.urgent }.maxByOrNull { it.firstMs }.takeIf { h.urgent || calm }
            ?: young.maxByOrNull { it.firstMs }.takeIf { h.urgent && calm }
            ?: same.filter { !it.urgent && it.from != me && level(it.from) == Knows.KNOWN }.maxByOrNull { it.firstMs }.takeIf { h.urgent && calm }
            ?: return false
        drop(out); return true
    }

    // Three allowances, so that false calls do not silence real ones
    private val rings = HashMap<String, ArrayDeque<Long>>()
    private fun room(name: String, most: Int, span: Long, t: Long) = rings.getOrPut(name) { ArrayDeque() }.let { q -> while (q.isNotEmpty() && (q.first() <= t - span || q.first() > t)) q.removeFirst(); q.size < most }
    private fun allowed(id: String, t: Long): Boolean {
        val l = level(id)
        if (l == Knows.ACCEPTED) return true
        if (!room(l.name, 5, 600_000, t) || !room(id, if (l == Knows.KNOWN) 3 else 1, 3_600_000, t)) return false
        rings.getValue(l.name).addLast(t); rings.getValue(id).addLast(t)
        if (rings.size > 5000) rings.keys.retainAll { rings.getValue(it).isNotEmpty() }
        return true
    }

    /** May this offer reach me without a question? Only if it is about a request of mine that is open or ended just now. */
    fun expects(o: Offering): Boolean = all["$me|${o.r}"]?.let { !it.ended || now() < it.sinceMs + LATE } == true

    /** @return how to tell me, or null if nothing changed. */
    fun offer(from: String, o: Offering): Alarm? {
        val h = all["$me|${o.r}"]?.takeIf { expects(o) } ?: return null
        val t = now(); val l = level(from); val old = h.helpers.firstOrNull { it.id == from }
        var rest = h.helpers.filter { it.id != from }
        if (!o.on) { if (old == null || !old.on) return null; change(h.key) { it.copy(helpers = rest + old.copy(on = false, text = "", eta = null, atMs = t)) }; return Alarm.SILENT }
        if (old == null && rest.size >= HELPERS) {
            val out = rest.filter { !it.on }.minByOrNull { it.atMs } ?: rest.filter { level(it.id) == Knows.NEW }.maxByOrNull { it.atMs }.takeIf { l != Knows.NEW } ?: return null
            rest = rest - out
        }
        val ring = h.urgent && !h.ended && old?.rang != true && (l != Knows.NEW || h.helpers.count { it.rang && level(it.id) == Knows.NEW } < 3)
        val text = if (l != Knows.NEW || rest.count { it.text.isNotEmpty() } < TEXTS) o.text else ""
        change(h.key) { it.copy(helpers = rest + Helper(from, o.eta, text, old?.atMs ?: t, true, old?.rang == true || ring)) }
        return if (ring) Alarm.RING else if (old?.on == true) Alarm.NONE else Alarm.SILENT
    }

    /** I write to this person or call them. If they were a stranger until now and offered to help, that holds until the request is over. If I still write to them after it, they stay.
     * @param known whether they were accepted before. */
    fun answered(id: String, known: Boolean) {
        if (known && !isGuest(id)) return
        val open = all.values.filter { h -> !h.ended && (if (h.from == me) h.helpers.any { it.id == id } else h.from == id && h.offered != null) }
        if (open.isNotEmpty()) open.forEach { h -> change(h.key) { it.copy(guests = it.guests + id) } } else settle(id)
    }

    /** The order of the list. Requests without news and finished ones come after it. */
    fun order(t: Long): Comparator<HelpRequest> { val memo = HashMap<String, Knows>(); return order(t) { memo.getOrPut(it) { level(it) } } }
    fun order(t: Long, level: (String) -> Knows): Comparator<HelpRequest> = compareBy<HelpRequest> { if (it.ended) 2 else if (it.stale(t)) 1 else 0 }.thenBy { it.need.kind }.thenBy { it.helperOn(t) }.thenBy { it.from != me && level(it.from) == Knows.NEW }.thenByDescending { it.sinceMs }

    /** Removes what ran out. @return true if anything went. */
    fun clean(): Boolean { val t = now(); return all.values.filter { it.endsMs() <= t }.onEach(::drop).isNotEmpty() }

    companion object {
        const val EACH = 3; const val OPEN = 500; const val DONE = 20; const val ALL_DONE = 2000; const val KEPT = 200
        const val HELPERS = 200; const val TEXTS = 30; const val LATE = 2 * 3_600_000L
    }
}

/** JSON as every other part of the network reads it: exact names, and the last value of a name written twice. org.json is generous, and its Android and Java versions differ. */
internal object StrictJson {
    private object Bad : Exception() { private fun readResolve(): Any = Bad; override fun fillInStackTrace() = this }
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    fun read(b: ByteArray): Map<String, Any?>? = try {
        val s = Charsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(b)).toString()
        val p = Reader(s); @Suppress("UNCHECKED_CAST") (p.value(0) as? Map<String, Any?>)?.takeIf { p.atEnd() }
    } catch (_: CharacterCodingException) { null } catch (_: Bad) { null }

    private class Reader(val s: String) {
        var i = 0
        fun peek(): Char { while (i < s.length && s[i] in " \t\r\n") i++; return if (i < s.length) s[i] else throw Bad }
        fun atEnd(): Boolean { while (i < s.length && s[i] in " \t\r\n") i++; return i == s.length }
        fun eat(c: Char) { if (peek() != c) throw Bad; i++ }
        fun value(depth: Int): Any? {
            if (depth > 16) throw Bad
            return when (peek()) {
                '{' -> { i++; val m = LinkedHashMap<String, Any?>()
                    if (peek() == '}') i++ else while (true) {
                        peek(); val k = string(); eat(':')
                        m[k] = value(depth + 1)
                        if (peek() == ',') i++ else { eat('}'); break }
                    }; m }
                '[' -> { i++; val l = ArrayList<Any?>()
                    if (peek() == ']') i++ else while (true) { l += value(depth + 1); if (peek() == ',') i++ else { eat(']'); break } }; l }
                '"' -> string()
                't' -> word("true", true); 'f' -> word("false", false); 'n' -> word("null", null)
                else -> NUMBER.matchAt(s, i)?.let { i = it.range.last + 1; it.value.toDouble() } ?: throw Bad
            }
        }
        fun word(w: String, v: Any?): Any? { if (!s.startsWith(w, i)) throw Bad; i += w.length; return v }
        fun string(): String {
            if (s[i] != '"') throw Bad
            i++; val out = StringBuilder()
            while (true) {
                val c = s.getOrNull(i++) ?: throw Bad
                when {
                    c == '"' -> break
                    c < ' ' -> throw Bad
                    c != '\\' -> out.append(c)
                    else -> when (val e = s.getOrNull(i++)) {
                        '"', '\\', '/' -> out.append(e)
                        'b' -> out.append('\b'); 'f' -> out.append('\u000c'); 'n' -> out.append('\n'); 'r' -> out.append('\r'); 't' -> out.append('\t')
                        'u' -> { if (i + 4 > s.length || !(i until i + 4).all { s[it] in '0'..'9' || s[it].lowercaseChar() in 'a'..'f' }) throw Bad; out.append(s.substring(i, i + 4).toInt(16).toChar()); i += 4 }
                        else -> throw Bad
                    }
                }
            }
            // Half of a pair cannot be written as UTF-8
            for (j in out.indices) { val c = out[j]
                if (c.isHighSurrogate() && !(j + 1 < out.length && out[j + 1].isLowSurrogate()) || c.isLowSurrogate() && !(j > 0 && out[j - 1].isHighSurrogate())) out[j] = '\uFFFD' }
            return out.toString()
        }
    }
}
