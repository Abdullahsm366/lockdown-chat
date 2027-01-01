package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.locks.ReentrantLock

/** This version of the app on this system. [model] is the maker's name for the device, never the one its owner gave it. */
data class Maker(val app: String, val ver: String, val build: String, val os: String, val model: String, val arch: String?)

/** A report about errors of the app, version 1. It holds nothing that the program did not choose itself: no text of an exception, no name, no address. */
object ProblemReport {
    const val MAX = 12_288; const val NOTE = 500
    /** Room for a note in the worst case, so that adding one never changes what was shown. */
    private const val SPARE = 6 * NOTE + 20
    private const val EVENTS = 20; private const val FRAMES = 30; private const val FEWER = 15
    private val TOP = setOf("v", "id", "app", "ver", "build", "os", "model", "arch", "note", "events")
    private val EVENT = setOf("day", "kind", "code", "type", "num", "n", "stack")
    val KINDS = setOf("crash", "error", "hang", "killed")
    private val ID = Regex("[0-9a-f]{32}"); private val VER = Regex("[0-9]{1,4}(\\.[0-9]{1,4}){1,3}"); private val BUILD = Regex("[0-9A-Za-z.]{1,20}")
    private val DAY = Regex("20[0-9]{2}-(0[1-9]|1[0-2])-(0[1-9]|[12][0-9]|3[01])"); private val CODE = Regex("[a-z][a-z0-9]*(\\.[a-z0-9]+){0,3}")
    private val TYPE = Regex("[A-Za-z0-9_.$*/-]*"); private val FRAME = Regex("[A-Za-z0-9_.$<>()*:/+,\\[\\] -]+")
    private val NUMBERS = -2_147_483_648L..4_294_967_295L
    /** Addresses and long keys, which no name in a program looks like. */
    private val LEAKS = listOf(Regex("(?<![0-9])[0-9]{1,3}(\\.[0-9]{1,3}){3}(?![0-9])"), Regex("(?<![0-9A-Fa-f])[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}(?![0-9A-Fa-f])"), Regex("(?<!r8-map-id-)(?<![0-9A-Fa-f])[0-9A-Fa-f]{32,}"))
    private fun leaks(x: Any?) = x is String && LEAKS.any { it.containsMatchIn(x) }

    private fun plain(x: Any?, max: Int) = x is String && x.isNotEmpty() && length(x) <= max && x.codePoints().noneMatch(::unseen)
    private fun unseen(c: Int) = Character.getType(c).toByte() in setOf(Character.CONTROL, Character.FORMAT, Character.SURROGATE, Character.LINE_SEPARATOR, Character.PARAGRAPH_SEPARATOR)
    /** What a person may type into a note. */
    private fun mayNote(c: Int) = c == 0x0A || c == 0x200C || c == 0x200D || Character.getType(c).toByte() !in setOf(Character.CONTROL, Character.FORMAT, Character.SURROGATE)
    fun note(s: String): String { val p = s.codePoints().filter(::mayNote).toArray(); return String(p, 0, minOf(p.size, NOTE)) }
    private fun length(s: String) = s.codePointCount(0, s.length)
    private fun Regex.fits(x: Any?, max: Int = Int.MAX_VALUE) = x is String && x.length <= max && matches(x)
    private fun whole(x: Any?, r: LongRange) = (x is Int || x is Long) && (x as Number).toLong() in r

    /** What is wrong with it, or null. Unknown fields are wrong at every level. */
    fun check(o: JSONObject): String? {
        if (o.keys().asSequence().any { it !in TOP }) return "unknown field"
        if (!whole(o.opt("v"), 1L..1L)) return "v"
        if (!ID.fits(o.opt("id"))) return "id"
        if (o.opt("app") !in setOf("android", "ios", "windows", "server")) return "app"
        if (!VER.fits(o.opt("ver"))) return "ver"
        if (o.has("build") && !BUILD.fits(o.opt("build"))) return "build"
        if (!plain(o.opt("os"), 40)) return "os"
        if (o.has("model") && !plain(o.opt("model"), 60)) return "model"
        if (o.has("arch") && o.opt("arch") !in setOf("arm64", "arm", "x64", "x86")) return "arch"
        if (o.has("note") && o.opt("note").let { it !is String || length(it) > NOTE || !it.codePoints().allMatch(::mayNote) }) return "note"
        val l = o.opt("events") as? JSONArray ?: return "events"
        if (l.length() !in 1..EVENTS) return "events"
        for (i in 0 until l.length()) event(l.opt(i) as? JSONObject ?: return "event")?.let { return it }
        return if (o.toString().toByteArray().size > MAX) "size" else null
    }
    fun event(e: JSONObject): String? {
        if (e.keys().asSequence().any { it !in EVENT }) return "unknown field in an event"
        if (!DAY.fits(e.opt("day"))) return "day"
        if (e.opt("kind") !in KINDS) return "kind"
        if (!CODE.fits(e.opt("code"), 40)) return "code"
        if (!TYPE.fits(e.opt("type"), 100) || leaks(e.opt("type"))) return "type"
        if (!whole(e.opt("num"), NUMBERS)) return "num"
        if (!whole(e.opt("n"), 1L..99_999L)) return "n"
        val s = e.opt("stack") as? JSONArray ?: return "stack"
        return if (s.length() > FRAMES || (0 until s.length()).any { !FRAME.fits(s.opt(it), 160) || leaks(s.opt(it)) }) "stack" else null
    }

    internal fun isMaker(ver: String, build: String, os: String) = VER.fits(ver) && BUILD.fits(build) && plain(os, 40)
    /** Words of the phone's maker as a report takes them. */
    fun clean(s: String, max: Int): String { val p = s.codePoints().filter { !unseen(it) }.toArray(); return String(p, 0, minOf(p.size, max)).trim() }

    internal fun make(m: Maker, events: List<JSONObject>): JSONObject {
        fun of(l: List<JSONObject>) = JSONObject().put("v", 1).put("id", Bytes.hex(Crypto.randomBytes(16))).put("app", m.app).put("ver", m.ver).put("build", m.build).put("os", m.os)
            .apply { if (m.model.isNotEmpty()) put("model", m.model); m.arch?.let { put("arch", it) } }.put("events", JSONArray(l))
        // Some writers of JSON turn these signs into six bytes
        fun big(o: JSONObject) = o.toString().let { t -> t.toByteArray().size + 5 * t.count { it in "<>&" } } > MAX - SPARE
        var l = events.take(EVENTS)
        if (big(of(l))) l = l.map { e -> JSONObject(e.toString()).put("stack", JSONArray(e.getJSONArray("stack").let { s -> List(minOf(s.length(), FEWER)) { s[it] } })) }
        while (l.size > 1 && big(of(l))) l = l.dropLast(1)
        return of(l)
    }

    internal fun type(e: Throwable?) = e?.javaClass?.name.orEmpty().map { if (TYPE.matches("$it")) it else '_' }.joinToString("").take(100).let { if (leaks(it)) "" else it }
    internal fun number(n: Long) = if (n in NUMBERS) n else 0
    /** Where it happened: names in the program, without any folder. */
    internal fun stack(e: Throwable?) = e?.stackTrace.orEmpty().take(FRAMES).map { f ->
        val file = f.fileName?.substringAfterLast('/')?.substringAfterLast('\\')
        "${f.className}.${f.methodName}(${file ?: if (f.isNativeMethod) "Native" else "Unknown"}${if (f.lineNumber >= 0) ":${f.lineNumber}" else ""})".map { if (FRAME.matches("$it")) it else '_' }.joinToString("").take(160)
    }.filterNot(::leaks)
}

private val FIRST: LocalDate = LocalDate.of(2026, 12, 1); private val LAST: LocalDate = LocalDate.of(2099, 12, 31)
/** A phone with a wrong clock still writes a day that a report can hold. */
private fun day(ms: Long) = Instant.ofEpochMilli(ms).atZone(ZoneOffset.UTC).toLocalDate().coerceIn(FIRST, LAST)

/**
 * Errors of the app, kept on the phone until its owner decides about them. Never throws and never waits for long, because it is used while something
 * else is failing. The texts of exceptions are left out here already: they can name people, addresses and files.
 */
class Journal(private val file: File, private val maker: Maker, private val clock: () -> Long) {
    private val lock = ReentrantLock()
    private val writer = Executors.newSingleThreadScheduledExecutor { r -> Thread(r, "journal").apply { isDaemon = true } }
    private val list = ArrayList<Entry>()
    private var due = false; @Volatile private var gone = false; private var ask = false
    /** Written by an app that is ending, when nothing else can be trusted any more. */
    private val last = File(file.path + ".crash"); private val dying = AtomicBoolean()
    /** The app closed by itself, and its owner was not asked about it yet. */
    @Volatile var fresh = false; private set
    /** When the last end of the app happened that the system told of. */
    var lastExit = 0L; private set
    /** Something was added or taken away. */
    @Volatile var onChange: () -> Unit = {}

    /** An event together with the version it happened in, which an update must not change. */
    private class Entry(val ver: String, val build: String, val os: String, val e: JSONObject) {
        val origin get() = "$ver $build $os"
        val key = "$origin ${key(e)}"
        fun toJson(): JSONObject = JSONObject().put("ver", ver).put("build", build).put("os", os).put("e", e)
    }

    init { locked { load() } }
    private fun <T> locked(wait: Long = 2000, work: () -> T): T? = try { if (lock.tryLock(wait, TimeUnit.MILLISECONDS)) try { work() } finally { lock.unlock() } else null } catch (_: Exception) { null }

    private fun load() { try {
        if (file.length() in 1..LARGEST) {
            val o = Outside.obj(file.readText()); val l = o.getJSONArray("list")
            for (i in 0 until minOf(l.length(), MOST)) l.getJSONObject(i).let(::entry)?.let(list::add)
            ask = o.optBoolean("fresh"); lastExit = o.optLong("exit")
        }
    } catch (_: Exception) { list.clear(); file.delete() }
        try { if (last.length() in 1..100_000) entry(Outside.obj(last.readText()))?.let { add(it); ask = true; save() } } catch (_: Exception) {}
        last.delete(); prune(); fresh = ask
    }
    private fun entry(o: JSONObject) = Entry(o.getString("ver"), o.getString("build"), o.getString("os"), o.getJSONObject("e")).takeIf { ProblemReport.isMaker(it.ver, it.build, it.os) && ProblemReport.event(it.e) == null }
    private fun add(x: Entry) {
        val same = list.indexOfFirst { it.key == x.key }
        if (same >= 0) x.e.put("n", minOf(99_999, list.removeAt(same).e.getInt("n") + x.e.getInt("n")))
        list.add(0, x); prune()
    }

    private fun prune() { val old = day(clock()).minusDays(DAYS).toString(); list.removeAll { it.e.getString("day") < old }; while (list.size > MOST) list.removeAt(list.indexOfLast { it.e["kind"] == "error" }.let { if (it > 0) it else list.size - 1 }) }

    private fun made(kind: String, code: String, error: Throwable?, num: Long, at: Long): Entry? {
        var e = error; repeat(10) { e = e?.cause ?: e }
        val j = JSONObject().put("day", day(at).toString()).put("kind", kind).put("code", code).put("type", ProblemReport.type(e)).put("num", ProblemReport.number(num)).put("n", 1).put("stack", JSONArray(ProblemReport.stack(e)))
        return Entry(maker.ver, maker.build, maker.os, j).takeIf { ProblemReport.event(j) == null }
    }

    /** [code] is a word fixed in the source. */
    fun note(kind: String, code: String, error: Throwable? = null, num: Long = 0, at: Long = clock()) {
        try {
            val x = made(kind, code, error, num, at) ?: return
            locked(200) { if (!gone) { add(x); if (kind == "crash" || kind == "hang") { ask = true; fresh = true }; soon() } }
            onChange()
        } catch (_: Throwable) {}
    }

    /** The app is about to end because of [error]. Written at once, to a file of its own and without waiting for anyone. Read at the next start. */
    fun crash(error: Throwable, num: Long = 0) {
        if (gone || !dying.compareAndSet(false, true)) return
        try { made("crash", "app", error, num, clock())?.let { last.writeText(it.toJson().toString()) } } catch (_: Throwable) {}
    }

    /** Several errors in a row are one write. */
    private fun soon() { if (!due) { due = true; writer.schedule({ locked { due = false; save() } }, 1, TimeUnit.SECONDS) } }
    private fun save() { if (!gone) write() }
    private fun write() { try {
        val t = File(file.path + ".tmp")
        t.writeText(JSONObject().put("v", 1).put("fresh", ask).put("exit", lastExit).put("list", JSONArray(list.map { it.toJson() })).toString())
        if (!t.renameTo(file)) t.delete()
    } catch (_: Exception) {} }

    fun exitsSeen(ms: Long) { locked { if (ms > lastExit) { lastExit = ms; soon() } } }
    /** The question is on the screen, and does not come back after the next start. */
    fun shown() { locked { if (ask) { ask = false; soon() } } }
    fun asked() { shown(); if (fresh) { fresh = false; onChange() } }
    /** An app that runs for weeks without a new error lets go of the old ones too. */
    fun clean() { locked { val n = list.size; prune(); if (list.size < n) save() } }
    /** Writes what still waits to be written. */
    internal fun flush() { locked { save() } }
    val isEmpty get() = locked { list.isEmpty() } ?: true

    /** The newest events that happened in one version, and that version. */
    internal fun newest(): Pair<Maker, List<JSONObject>>? = locked { list.firstOrNull()?.let { f -> maker.copy(ver = f.ver, build = f.build, os = f.os) to list.filter { it.origin == f.origin }.map { JSONObject(it.e.toString()) } } }
    /** They are in [report] now, or nobody wants them. What happened again in the meantime stays. */
    internal fun take(report: JSONObject) { locked {
        val at = "${report.getString("ver")} ${report.getString("build")} ${report.getString("os")}"
        val l = report.getJSONArray("events")
        for (i in 0 until l.length()) { val e = l.getJSONObject(i); val x = list.firstOrNull { it.key == "$at ${key(e)}" } ?: continue
            val more = x.e.getInt("n") - e.getInt("n"); if (more > 0) x.e.put("n", more) else list.remove(x) }
        soon()
    }; onChange() }
    /** The account goes, and this with it. Only the time stays, so that what the system remembers from before is not taken for the next account's. */
    fun erase() {
        locked { gone = true; list.clear(); fresh = false; ask = false; lastExit = maxOf(lastExit, clock()) }
        last.delete(); file.delete(); File(file.path + ".tmp").delete()
        locked { write() }
    }

    private companion object {
        const val MOST = 50; const val DAYS = 30L; const val LARGEST = 2_000_000L
        fun key(e: JSONObject) = e.getJSONArray("stack").let { s -> listOf(e["kind"], e["code"], e["type"], e.getLong("num")) + List(minOf(3, s.length())) { s[it] } }.joinToString("\n")
    }
}

enum class Reporting { ASK, AUTO, NEVER }

/** The server that a report was approved for. Another one has another owner. */
data class Recipient(val id: String, val name: String)
/** A report on this phone. Without [to] its owner has not approved it yet. */
class KeptReport(val report: JSONObject, val site: Boolean, val to: Recipient?, internal val at: Long, internal val next: Long = 0, internal val wait: Long = 0, /** Its owner saw that it can go now. */ val asked: Boolean = false) {
    val id: String = report.getString("id")
    /** The server takes only a few a day, and this one was too many. */
    val later get() = wait > 0
    internal fun with(to: Recipient? = this.to, next: Long = this.next, wait: Long = this.wait, asked: Boolean = this.asked) = KeptReport(report, site, to, at, next, wait, asked)
}
/** What its owner needs to ask for its removal later. */
data class SentReport(val id: String, val day: String, val to: String, /** The server did not take it, and it is gone. */ val refused: Boolean = false)

/** What becomes of the journal: reports that their owner approved, each for one server. Used on one thread. */
class Reports(private val journal: Journal, private val maker: Maker, private val get: (String) -> String?, private val set: (String, String) -> Unit, private val now: () -> Long) {
    val mode get() = Reporting.entries.firstOrNull { it.name == get(MODE) } ?: Reporting.ASK
    /** The only server that gets reports without a question. */
    val auto: Recipient? get() = if (mode == Reporting.AUTO) recipient(get(AUTO)?.takeIf { it.isNotEmpty() }?.let { try { Outside.obj(it) } catch (_: JSONException) { null } }) else null
    /** Automatic sending needs the server it is turned on for. */
    fun setMode(m: Reporting, to: Recipient?) {
        if (m == Reporting.AUTO && to == null) return
        set(AUTO, if (m == Reporting.AUTO) to!!.toJson().toString() else ""); set(MODE, m.name)
        if (m == Reporting.NEVER) save(emptyList()); if (m != Reporting.ASK) journal.asked()
    }
    /** May a report go on from the server to the project's website? */
    var site: Boolean get() = get(SITE) != "0"; set(v) = set(SITE, if (v) "1" else "0")

    private fun Recipient.toJson(): JSONObject = JSONObject().put("id", id).put("name", name)
    private fun recipient(o: JSONObject?) = o?.let { Recipient(it.getString("id"), it.getString("name")) }
    private fun <T> read(key: String, one: (JSONObject) -> T): List<T> = try { get(key)?.takeIf { it.isNotEmpty() }?.let(Outside::list)?.objects()?.map(one).orEmpty() } catch (_: JSONException) { emptyList() }
    /** Reports that wait for their server or for approval, oldest first. */
    var kept: List<KeptReport> = read(LIST) { KeptReport(it.getJSONObject("report"), it.getBoolean("site"), recipient(it.optJSONObject("to")), it.getLong("at"), it.getLong("next"), it.getLong("wait"), it.getBoolean("asked")) }; private set
    var sent: List<SentReport> = read(SENT) { SentReport(it.getString("id"), it.getString("day"), it.getString("to"), it.optBoolean("refused")) }; private set
    private fun save(l: List<KeptReport>) { kept = l; set(LIST, if (l.isEmpty()) "" else JSONArray(l.map { JSONObject().put("report", it.report).put("site", it.site).put("at", it.at).put("next", it.next).put("wait", it.wait).put("asked", it.asked).apply { it.to?.let { t -> put("to", t.toJson()) } } }).toString()) }
    private fun swap(old: KeptReport, new: KeptReport?) = save(kept.mapNotNull { if (it === old) new else it })
    private fun today() = day(now()).toString()
    /** What this connection got already. */
    private val given = HashSet<String>()

    /** What a report made now would hold. Without any error it says only that a person had something to report. */
    fun draft(): JSONObject = journal.newest()?.let { (m, l) -> ProblemReport.make(m, l) } ?: ProblemReport.make(maker, listOf(
        JSONObject().put("day", today()).put("kind", "error").put("code", BY_HAND).put("type", "").put("num", 0).put("n", 1).put("stack", JSONArray())))

    /** Its owner saw [draft], which may be a kept one, and approves it for [to]. Without [to] it stays here as a draft. */
    fun keep(draft: JSONObject, note: String, site: Boolean, to: Recipient?): Boolean {
        val r = with(draft, note); this.site = site
        if (ProblemReport.check(r) != null) return false
        put(r, site, to); return true
    }
    private fun put(r: JSONObject, site: Boolean, to: Recipient?) { val id = r.getString("id"); if (kept.none { it.id == id }) journal.take(r); given -= id; save((kept.filter { it.id != id } + KeptReport(r, site, to, now())).takeLast(MOST)) }
    fun drop(draft: JSONObject) { val id = draft.getString("id"); if (kept.any { it.id == id }) save(kept.filter { it.id != id }) else journal.take(draft) }
    fun asked(id: String) { kept.firstOrNull { it.id == id && !it.asked }?.let { swap(it, it.with(asked = true)) } }

    /** [server] is the connected one, or null. Each connection gets a report once. Called every hour too, so that what is too old goes. */
    fun go(server: ServerClient?) {
        journal.clean()
        val t = now()
        if (kept.any { t - it.at > KEEP }) save(kept.filter { t - it.at <= KEEP })
        val old = day(t - REMEMBER).toString()
        if (sent.any { it.day < old }) remember(sent.filter { it.day >= old })
        if (server?.reports == null) return
        if (auto?.id == server.id && get(LAST) != today() && !journal.isEmpty) { val r = draft(); set(LAST, today()); if (ProblemReport.check(r) == null) put(r, site, auto) else journal.take(r) }
        kept.filter { it.to?.id == server.id && it.id !in given && (t >= it.next || it.next - t > LONGEST) }.forEach { given += it.id; server.report(it.report, it.site) }
    }
    fun closed() = given.clear()

    /** Without a [code] the server has it. */
    fun answered(id: String, code: String?) {
        val w = kept.firstOrNull { it.id == id && it.to != null && id in given } ?: return
        if (code == null || code == "bad_report") { remember((sent + SentReport(id, today(), w.to!!.name, code != null)).takeLast(LISTED)); return swap(w, null) }
        val wait = (w.wait * 2).coerceIn(SHORTEST, LONGEST); given -= id; swap(w, w.with(next = now() + wait, wait = wait))
    }
    private fun remember(l: List<SentReport>) { sent = l; set(SENT, JSONArray(l.map { JSONObject().put("id", it.id).put("day", it.day).put("to", it.to).put("refused", it.refused) }).toString()) }

    companion object {
        const val BY_HAND = "person.report"
        private const val MODE = "rep.mode"; private const val AUTO = "rep.auto"; private const val SITE = "rep.site"; private const val LIST = "rep.list"; private const val SENT = "rep.sent"; private const val LAST = "rep.day"
        private const val MOST = 10; private const val LISTED = 200; private const val KEEP = 30 * Engine.DAY; private const val REMEMBER = 90 * Engine.DAY; private const val SHORTEST = 3_600_000L; private const val LONGEST = 24 * SHORTEST
        fun with(draft: JSONObject, note: String) = JSONObject(draft.toString()).apply { remove("note"); ProblemReport.note(note).trim().let { if (it.isNotEmpty()) put("note", it) } }
    }
}
