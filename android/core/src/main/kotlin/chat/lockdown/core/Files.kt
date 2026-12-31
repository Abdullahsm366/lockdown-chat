package chat.lockdown.core

import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okio.BufferedSink
import org.json.JSONException
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile

/** What a message says about a file. The file itself waits, encrypted, on a server. */
data class FileNote(
    val name: String, val mime: String, val size: Long, /** Its name on the server, or a name of my own until it is uploaded. */ val blob: String, val key: String,
    val ms: Int = 0, val w: Int = 0, val h: Int = 0, /** A small JPEG in Base64. */ val thumb: String = "",
    /** It is on the phone of whoever wrote the message, not on a server. */ val phone: Boolean = false,
    /** Its name there. [blob] is then my own name for it, because two people may choose the same one. */ val src: String = "",
) {
    val isPicture get() = mime.startsWith("image/")
    val isVideo get() = mime.startsWith("video/")

    fun toJson(): JSONObject = JSONObject().put("k", "file").put("name", name).put("mime", mime).put("size", size).put("blob", blob).put("key", key).apply {
        if (ms > 0) put("ms", ms); if (w > 0 && h > 0) put("w", w).put("h", h); if (thumb.isNotEmpty()) put("thumb", thumb); if (phone) put("at", "phone"); if (src.isNotEmpty()) put("src", src)
    }
    fun toText() = Engine.FILE + toJson()

    companion object {
        const val MAX_THUMB = 8192
        /** More than any server takes now, only to refuse nonsense. */
        private const val MAX_SIZE = 1L shl 30
        private val ID = Regex("[0-9a-f]{32}")
        private val MIME = Regex("[a-zA-Z0-9!#$&^_.+-]{1,60}/[a-zA-Z0-9!#$&^_.+-]{1,80}")

        /** No folders and nothing invisible. Marks that turn text around could hide the real ending of a name. */
        fun cleanName(s: String) = s.substringAfterLast('/').substringAfterLast('\\').filterNot { it.isISOControl() || it.category == CharCategory.FORMAT || it in ":*?\"<>|" }.trim(' ', '.')
            .let { if (it.length <= 100) it else it.take(80) + it.takeLast(20) }.ifEmpty { "file" }

        fun fromJson(o: JSONObject): FileNote? {
            val n = FileNote(cleanName(o.optString("name")), o.optString("mime").takeIf(MIME::matches) ?: "application/octet-stream", o.optLong("size", -1), o.optString("blob"), o.optString("key"),
                o.optInt("ms").coerceIn(0, 86_400_000), o.optInt("w").coerceIn(0, 20_000), o.optInt("h").coerceIn(0, 20_000), o.optString("thumb").takeIf { it.length <= MAX_THUMB && it.unb64() != null } ?: "", o.optString("at") == "phone", o.optString("src").takeIf(ID::matches) ?: "")
            return n.takeIf { it.size in 0..MAX_SIZE && ID.matches(it.blob) && it.key.unb64()?.size == 32 }
        }
        /** As it came from someone. Only a message to me alone can name a file on their phone. */
        fun received(o: JSONObject, sender: String, alone: Boolean) = fromJson(o)?.let { n ->
            if (n.phone && alone) n.copy(src = n.blob, blob = Bytes.hex(Crypto.sha256("near-file\n$sender\n${n.blob}".toByteArray()).copyOf(16))) else n.copy(phone = false, src = "")
        }
        fun fromText(text: String) = if (!text.startsWith(Engine.FILE)) null else try { fromJson(Outside.obj(text.removePrefix(Engine.FILE))) } catch (_: JSONException) { null }
    }
}

/** Moves encrypted files to and from the server of one session. Every call blocks, so use a thread of your own. */
class BlobHttp(private val http: OkHttpClient, private val base: HttpUrl, private val folder: String = "v1/blob") {
    private val running = java.util.concurrent.ConcurrentHashMap.newKeySet<Call>()
    @Volatile private var closed = false
    /** Stops every transfer at once. They continue in the next session. */
    fun close() { closed = true; running.forEach(Call::cancel) }
    private fun <T> run(r: Request, use: (Response) -> T): T {
        val c = http.newCall(r); running += c
        try { if (closed) throw IOException("closed"); return c.execute().use(use) } finally { running -= c }
    }

    class Refused(val code: Int) : IOException("answer $code")
    /** How much the server holds. */
    class Have(val bytes: Long, val done: Boolean)

    private fun url(id: String, more: String = "", from: Long = 0) = base.newBuilder().addPathSegments("$folder/$id$more").apply { if (from > 0) addQueryParameter("from", "$from") }.build()

    /** Null means the server forgot the ticket, or is too old to say. */
    fun have(id: String): Have? = run(Request.Builder().url(url(id, "/have")).build()) { r ->
        if (r.code == 404) null else if (!r.isSuccessful) throw Refused(r.code) else try { Outside.obj(r.body.string()).run { Have(getLong("have"), optBoolean("done")) } } catch (e: JSONException) { throw IOException(e) }
    }

    /** @param go called as bytes leave. Returning false stops the transfer. */
    fun put(id: String, file: File, from: Long, go: (Long) -> Boolean) {
        val body = object : RequestBody() {
            override fun contentType() = "application/octet-stream".toMediaType()
            override fun contentLength() = file.length() - from
            override fun isOneShot() = true
            override fun writeTo(sink: BufferedSink) = RandomAccessFile(file, "r").use { f ->
                f.seek(from); val b = ByteArray(PART); var at = from
                while (true) { val n = f.read(b); if (n < 0) break; sink.write(b, 0, n); sink.flush(); at += n; if (!go(at)) throw Stopped() }
            }
        }
        run(Request.Builder().url(url(id, from = from)).put(body).build()) { if (!it.isSuccessful) throw Refused(it.code) }
    }

    /** Adds to [part] until it holds [size] bytes. */
    fun get(id: String, part: File, size: Long, go: (Long) -> Boolean) {
        var at = part.length()
        if (at > size) { part.delete(); at = 0 }
        if (at == size) return
        run(Request.Builder().url(url(id)).apply { if (at > 0) header("Range", "bytes=$at-") }.build()) { r ->
            if (!r.isSuccessful) throw Refused(r.code)
            if (r.code != 206) at = 0
            RandomAccessFile(part, "rw").use { f ->
                f.setLength(at); f.seek(at); val b = ByteArray(PART); val s = r.body.byteStream()
                while (true) { val n = s.read(b); if (n < 0) break; if (at + n > size) throw IOException("longer than announced"); f.write(b, 0, n); at += n; if (!go(at)) throw Stopped() }
            }
        }
        if (at != size) throw IOException("ended early")
    }

    class Stopped : IOException("stopped")
    companion object { const val PART = 32 * 1024; const val TAG = 16 }
}

/**
 * Files as they lie on this phone: sealed, each under the key in its message, exactly as they travel. The keys are in the
 * encrypted database, so a file whose message was deleted cannot be opened any more.
 */
class Shelf(private val dir: File) {
    init { dir.mkdirs() }
    fun sealed(blob: String) = File(dir, "$blob.enc")
    /** Versions before 0.4.0 kept it open. */
    private fun plain(blob: String) = File(dir, blob)
    private fun key(n: FileNote) = n.key.unb64()!!

    /** Is all of it here? */
    fun has(n: FileNote) = sealed(n.blob).length() == n.size + BlobHttp.TAG || plain(n.blob).let { it.isFile && it.length() == n.size }
    /** Takes [from], which is deleted. @return false if it could not be written; then nothing is left behind. */
    fun put(n: FileNote, from: File): Boolean {
        val tmp = File(dir, "${n.blob}.tmp")
        return try { Crypto.sealFile(key(n), from, tmp); (tmp.length() == from.length() + BlobHttp.TAG && tmp.renameTo(sealed(n.blob))).also { if (it) from.delete() } }
            catch (_: IOException) { false } finally { tmp.delete() }
    }
    /** Writes it open to [to]. Keep that no longer than needed. */
    fun open(n: FileNote, to: File): Boolean = try {
        if (sealed(n.blob).exists()) Crypto.openFile(key(n), sealed(n.blob), to).also { if (!it) to.delete() } else if (plain(n.blob).length() != n.size) false else { plain(n.blob).copyTo(to, true); true }
    } catch (_: IOException) { to.delete(); false }
    /** The same in memory, for pictures. */
    fun bytes(n: FileNote): ByteArray? = try { if (sealed(n.blob).exists()) Crypto.openFile(key(n), sealed(n.blob).readBytes()) else plain(n.blob).takeIf { it.isFile && it.length() == n.size }?.readBytes() } catch (_: IOException) { null }
    /**
     * Seals what an earlier version left open. The open file goes only once the sealed one is complete. Anyone can write a message that
     * names a file of someone else, so [mine] count first. If two others disagree about the key, the file stays open.
     */
    fun upgrade(notes: List<FileNote>, mine: List<FileNote> = emptyList()) = notes.groupBy { it.blob }.forEach { (blob, all) ->
        val p = plain(blob)
        if (!p.isFile) return@forEach
        // Half a file, which no message can open
        if (all.none { it.size == p.length() }) { p.delete(); return@forEach }
        val n = mine.firstOrNull { it.blob == blob && it.size == p.length() } ?: all.filter { it.size == p.length() }.distinctBy { it.key }.singleOrNull() ?: return@forEach
        val tmp = File(dir, "$blob.tmp")
        try { Crypto.sealFile(key(n), p, tmp); if (tmp.length() == n.size + BlobHttp.TAG && Crypto.checkFile(key(n), tmp) && tmp.renameTo(sealed(blob))) p.delete() } catch (_: IOException) {} finally { tmp.delete() }
    }
}

/**
 * Sends waiting files one after another and fetches those the person asks for. A transfer that breaks continues later from
 * where it stopped. Call from the engine thread; the work itself runs on [up] and [down].
 */
class Transfers(
    private val dir: File, private val store: Notes, private val now: () -> Long, private val post: (() -> Unit) -> Unit, private val later: (Long, () -> Unit) -> Unit,
    private val up: java.util.concurrent.Executor, private val down: java.util.concurrent.Executor, private val host: Host,
) {
    /** Remembers which server holds how much, also after a restart. */
    interface Notes { operator fun get(k: String): String?; operator fun set(k: String, v: String) }
    interface Host {
        /** The session now, or null without a server. */
        fun server(): ServerClient?
        /** Files wait while a call needs the network. */
        fun busy(): Boolean
        /** Files still to send, oldest first. [FileNote.blob] is my own name for them. */
        fun waiting(): List<FileNote>
        /** It is on the server, as [note]. Send the message. */
        fun uploaded(local: String, note: FileNote)
        /** Its reader can take it from this phone now, and a server would not help. */
        fun straight(n: FileNote): Boolean = false
        fun near(): NearFiles? = null
        fun changed()
    }
    enum class State { /** A video is being made smaller. */ PACKING, WAITING, MOVING, /** The daily limit, or a full server. */ LIMIT, TOO_BIG, GONE, FAILED }
    data class Progress(val state: State, val done: Long = 0, val size: Long = 0)

    private val all = java.util.concurrent.ConcurrentHashMap<String, Progress>()
    private val stopped = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
    private val halts = HashSet<String>()
    private var sending: String? = null
    private var pause = FIRST_PAUSE
    fun of(name: String) = all[name]
    /** The person stopped it. */
    fun halted(name: String) = name in halts
    fun snapshot(): Map<String, Progress> = HashMap(all)

    val shelf = Shelf(dir)
    private fun sealed(name: String) = shelf.sealed(name)
    private fun part(name: String) = File(dir, "$name.part")

    fun show(name: String, p: Progress?) { if (p == null) all.remove(name) else all[name] = p; host.changed() }
    /** Slows a transfer in tests. */
    @Volatile internal var brake = {}
    private fun moving(name: String, size: Long): (Long) -> Boolean {
        var shown = -1L
        return { at ->
            brake()
            val step = at * 100 / size.coerceAtLeast(1)
            if (step != shown) { shown = step; all[name] = Progress(State.MOVING, at, size); post { host.changed() } }
            name !in stopped && !busy
        }
    }
    @Volatile private var busy = false
    /** Downloads asked for and not finished. */
    private val wanted = LinkedHashMap<String, FileNote>()
    /** Who wrote the message, for files that are on a phone. */
    private val from = HashMap<String, String>()
    private val again = HashSet<String>()

    /** Call when a session starts, a file is added, or a call begins or ends. */
    fun next() {
        busy = host.busy()
        if (busy) return
        wanted.values.filter { all[it.blob]?.state == State.WAITING }.forEach { fetch(it, from[it.blob].orEmpty()) }
        host.waiting().filter { it.blob != sending && it.blob !in stopped && host.straight(it) }.forEach { all.remove(it.blob); host.uploaded(it.blob, it.copy(phone = true)) }
        if (sending != null) return
        val s = host.server() ?: return
        val n = host.waiting().firstOrNull { it.blob !in stopped && all[it.blob]?.state != State.TOO_BIG } ?: return
        val name = n.blob; sending = name; show(name, Progress(State.MOVING, 0, n.size + BlobHttp.TAG))
        fun ended(p: Progress?, wait: Long) { sending = null; show(name, if (name in stopped) null else p); if (wait >= 0) later(wait) { next() } }
        fun failed(e: Exception) = post {
            if (e is BlobHttp.Stopped) return@post ended(Progress(State.WAITING, all[name]?.done ?: 0, n.size), 0)
            // A ticket that no longer works is replaced
            if (e is BlobHttp.Refused) store["ticket:$name"] = ""
            pause = (pause * 2).coerceAtMost(LAST_PAUSE)
            ended(Progress(State.WAITING, all[name]?.done ?: 0, n.size), pause)
        }
        fun send(id: String) = up.execute {
            try {
                val b = s.blobs; val f = sealed(name)
                val total = n.size + BlobHttp.TAG
                if (f.length() != total) throw IOException("not sealed yet")
                var h = b.have(id)
                if (h?.done != true) {
                    if (h != null && h.bytes >= total) h = null
                    b.put(id, f, h?.bytes ?: 0, moving(name, total))
                }
                post {
                    pause = FIRST_PAUSE; store["ticket:$name"] = ""
                    if (name !in stopped) { f.renameTo(sealed(id)); host.uploaded(name, n.copy(blob = id)) }
                    ended(null, 0)
                }
            } catch (e: IOException) { failed(e) }
        }
        val old = store["ticket:$name"]?.split(' ')?.takeIf { it.size == 3 && it[0] == s.id && it[2].toLong() > now() - TICKET_MS }
        if (old != null) return send(old[1])
        if (n.size + BlobHttp.TAG > s.maxBlob) return ended(Progress(State.TOO_BIG, 0, n.size), 0)
        s.ticket(n.size + BlobHttp.TAG) { id, error ->
            if (sending != name) return@ticket
            if (id != null) { store["ticket:$name"] = "${s.id} $id ${now()}"; send(id) }
            else if (error == "too_large") ended(Progress(State.TOO_BIG, 0, n.size), 0)
            else ended(Progress(if (error == null) State.WAITING else State.LIMIT, 0, n.size), if (error == null) RETRY_MS else LIMIT_MS)
        }
    }

    /** Stops an upload for good, or a download until it is asked for again. */
    fun stop(name: String) { stopped += name; halts += name; wanted -= name; if (sending != name && all[name]?.state != State.MOVING) all.remove(name); host.changed() }

    /** [who] wrote the message that names it. */
    fun fetch(n: FileNote, who: String = "") {
        val name = n.blob
        if (all[name]?.state == State.MOVING || shelf.has(n)) return
        stopped -= name; halts -= name; wanted[name] = n; from[name] = who
        if (n.phone) return fetchNear(n, who)
        val s = host.server().takeIf { !busy } ?: return show(name, Progress(State.WAITING, part(name).length(), n.size))
        val total = n.size + BlobHttp.TAG
        show(name, Progress(State.MOVING, part(name).length(), total))
        down.execute {
            val end = try {
                s.blobs.get(name, part(name), total, moving(name, total))
                if (Crypto.checkFile(n.key.unb64()!!, part(name)) && part(name).renameTo(sealed(name))) null
                else { part(name).delete(); Progress(State.FAILED) }
            } catch (_: BlobHttp.Stopped) { if (name in stopped) null else Progress(State.WAITING, part(name).length(), n.size) }
            catch (e: BlobHttp.Refused) { Progress(if (e.code == 404) State.GONE else State.FAILED) }
            catch (_: IOException) { Progress(State.WAITING, part(name).length(), n.size) }
            post {
                stopped -= name; show(name, end)
                if (end?.state != State.WAITING) { wanted -= name; pause = FIRST_PAUSE } else { pause = (pause * 2).coerceAtMost(LAST_PAUSE); later(pause) { next() } }
            }
        }
    }

    private fun fetchNear(n: FileNote, who: String) {
        val name = n.blob; val total = n.size + BlobHttp.TAG
        val near = host.near()?.takeIf { !busy } ?: return show(name, Progress(State.WAITING, part(name).length(), n.size))
        show(name, Progress(State.MOVING, part(name).length(), total))
        near.get(who, n, part(name), moving(name, total)) { e ->
            fun ended(p: Progress?) {
                val halted = name in stopped; stopped -= name
                show(name, if (halted) null else p)
                if (halted || p?.state != State.WAITING) { wanted -= name; from -= name } else later(NEAR_MS) { next() }
            }
            when (e) {
                NearFiles.End.DONE -> down.execute {
                    val ok = try { Crypto.checkFile(n.key.unb64()!!, part(name)) && part(name).renameTo(sealed(name)) } catch (_: IOException) { false }
                    if (!ok) part(name).delete()
                    // Once more by itself, then the person decides
                    post { if (ok) { again -= name; ended(null) } else if (again.add(name)) fetchNear(n, who) else ended(Progress(State.FAILED)) }
                }
                NearFiles.End.GONE -> ended(Progress(State.GONE))
                NearFiles.End.FAILED -> ended(Progress(State.FAILED))
                NearFiles.End.LATER -> ended(Progress(State.WAITING, part(name).length(), n.size))
            }
        }
    }

    fun delete(name: String) { stop(name); listOf(File(dir, name), sealed(name), part(name)).forEach(File::delete) }

    /** Removes what no message mentions any more. */
    fun sweep(keep: Set<String>) { dir.listFiles()?.filter { it.name.substringBefore('.') !in keep && it.lastModified() < now() - 3_600_000 }?.forEach(File::delete) }

    companion object {
        const val TICKET_MS = 7_000_000L
        private const val FIRST_PAUSE = 2000L; private const val LAST_PAUSE = 300_000L; private const val RETRY_MS = 15_000L; private const val LIMIT_MS = 900_000L; private const val NEAR_MS = 15_000L
    }
}
