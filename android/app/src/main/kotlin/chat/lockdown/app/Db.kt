package chat.lockdown.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import androidx.sqlite.db.SupportSQLiteDatabase
import androidx.sqlite.db.SupportSQLiteOpenHelper
import chat.lockdown.core.*

data class ChatRow(val id: String, val name: String?, val lastText: String, val lastMine: Boolean, val timeMs: Long, val unread: Int)

/** A person I refused or blocked. */
class ShutOut(val id: String, val name: String?, val blocked: Boolean)

/** Someone who asked for help or offered it. */
class HelpPerson(val name: String?, val knows: Knows, val blocked: Boolean)

/** One line of the call log, which stays on this phone. [seconds] is 0 for a call that nobody answered. */
class PastCall(val id: String, val peer: String, val name: String?, val outgoing: Boolean, val video: Boolean, val timeMs: Long, val seconds: Int)

/** @param open gives the encrypted database, see [Vault]. It is called once, on first use, and may take a while after an update. */
class Db(private val open: (SupportSQLiteOpenHelper.Callback) -> SupportSQLiteOpenHelper) : Store, ServerCursors {
    private val helper by lazy {
        open(object : SupportSQLiteOpenHelper.Callback(5) {
            override fun onCreate(db: SupportSQLiteDatabase) = this@Db.onCreate(db)
            override fun onUpgrade(db: SupportSQLiteDatabase, oldVersion: Int, newVersion: Int) = this@Db.onUpgrade(db, oldVersion)
        }).also { it.setWriteAheadLoggingEnabled(true) }
    }

    private fun onCreate(db: SupportSQLiteDatabase) {
        db.execSQL("CREATE TABLE cards(id TEXT PRIMARY KEY, signKey TEXT, boxKey TEXT, name TEXT, ts INTEGER, sig TEXT)")
        db.execSQL("CREATE TABLE blocked(id TEXT PRIMARY KEY)")
        db.execSQL("CREATE TABLE seen(k TEXT PRIMARY KEY, tag TEXT, until INTEGER)")
        db.execSQL("CREATE INDEX seen_tag ON seen(tag)")
        db.execSQL("CREATE TABLE carried(k TEXT PRIMARY KEY, env BLOB, hops INTEGER, mine INTEGER, expires INTEGER, added INTEGER)")
        db.execSQL("CREATE TABLE messages(k TEXT PRIMARY KEY, chat TEXT, sender TEXT, mine INTEGER, text TEXT, time INTEGER, status TEXT, via TEXT, unread INTEGER)")
        db.execSQL("CREATE INDEX messages_chat ON messages(chat, time)")
        db.execSQL("CREATE TABLE cursors(server TEXT, kind TEXT, seq INTEGER, PRIMARY KEY(server, kind))")
        db.execSQL("CREATE TABLE servers(id TEXT PRIMARY KEY, name TEXT, host TEXT, port INTEGER, fp TEXT, code TEXT, ssid TEXT, used INTEGER)")
        db.execSQL("CREATE TABLE acks(k TEXT PRIMARY KEY, sig TEXT, until INTEGER)")
        db.execSQL("CREATE TABLE kv(k TEXT PRIMARY KEY, v TEXT)")
        onUpgrade(db, 1)
    }

    private fun onUpgrade(db: SupportSQLiteDatabase, from: Int) {
        if (from < 2) {
            db.execSQL("CREATE TABLE media(k TEXT PRIMARY KEY, data BLOB, heard INTEGER)")
            db.execSQL("ALTER TABLE cards ADD COLUMN near INTEGER DEFAULT 0")
            db.execSQL("CREATE TABLE owed(sender TEXT, id TEXT, PRIMARY KEY(sender, id))")
        }
        if (from < 3) {
            // When this phone first saw the card. 0 for those from before, who count as known
            db.execSQL("ALTER TABLE cards ADD COLUMN known INTEGER DEFAULT 0")
            db.execSQL("CREATE TABLE accepted(id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE refused(id TEXT PRIMARY KEY)")
            db.execSQL("CREATE TABLE requests(id TEXT PRIMARY KEY, since INTEGER, count INTEGER, bytes INTEGER, familiar INTEGER, told INTEGER, first INTEGER)")
            db.execSQL("CREATE TABLE calls(id TEXT PRIMARY KEY, peer TEXT, mine INTEGER, video INTEGER, time INTEGER, secs INTEGER)")
            // Conversations from before the rule go on as they were
            db.execSQL("INSERT INTO accepted SELECT DISTINCT chat FROM messages WHERE chat<>?", arrayOf(ROOM_CHAT))
        }
        if (from < 4) {
            // Requests for help, and everyone who has a part in one
            db.execSQL("CREATE TABLE help(k TEXT PRIMARY KEY, data TEXT)")
            db.execSQL("CREATE TABLE help_people(k TEXT, id TEXT, PRIMARY KEY(k, id))")
            db.execSQL("ALTER TABLE carried ADD COLUMN first INTEGER DEFAULT 0")
        }
        if (from < 5) db.execSQL("CREATE TABLE family(kind TEXT, k TEXT, v TEXT, PRIMARY KEY(kind, k))")
    }

    private fun <T> q(sql: String, vararg a: Any, map: (Cursor) -> T): List<T> =
        helper.readableDatabase.query(sql, a.map { it.toString() }.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }
    private fun put(table: String, vararg v: Pair<String, Any?>) {
        val cv = ContentValues()
        v.forEach { (k, x) ->
            when (x) {
                null -> cv.putNull(k); is String -> cv.put(k, x); is Long -> cv.put(k, x); is Int -> cv.put(k, x)
                is Boolean -> cv.put(k, if (x) 1 else 0); is ByteArray -> cv.put(k, x); else -> error("type")
            }
        }
        helper.writableDatabase.insert(table, SQLiteDatabase.CONFLICT_REPLACE, cv)
    }
    private fun exec(sql: String, vararg a: Any) = helper.writableDatabase.execSQL(sql, a)

    override fun <T> atomically(block: () -> T): T {
        val db = helper.writableDatabase
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    override fun isSeen(key: String) = q("SELECT 1 FROM seen WHERE k=?", key) { 1 }.isNotEmpty()
    override fun isSeenTag(tag: String) = q("SELECT 1 FROM seen WHERE tag=? LIMIT 1", tag) { 1 }.isNotEmpty()
    override fun markSeen(key: String, untilMs: Long) = put("seen", "k" to key, "tag" to Bytes.hex(PeerSession.tagOf(key)), "until" to untilMs)

    private fun card(c: Cursor) = Card(c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getString(5))
    override fun card(id: String) = q("SELECT * FROM cards WHERE id=?", id, map = ::card).firstOrNull()
    override fun putCard(card: Card) = put("cards", "id" to card.id, "signKey" to card.signKey, "boxKey" to card.boxKey, "name" to card.name, "ts" to card.ts, "sig" to card.sig,
        "known" to (q("SELECT known FROM cards WHERE id=?", card.id) { it.getLong(0) }.firstOrNull() ?: System.currentTimeMillis()))
    override fun fromNearby(id: String) {
        exec("UPDATE cards SET near=? WHERE id=?", System.currentTimeMillis(), id)
        // Only people nobody here exchanged a message with are forgotten
        exec("DELETE FROM cards WHERE near>0 AND id IN (SELECT id FROM cards WHERE near>0 ORDER BY near DESC LIMIT -1 OFFSET 500) AND id NOT IN (SELECT sender FROM messages) AND id NOT IN (SELECT chat FROM messages) " +
            "AND id NOT IN (SELECT id FROM accepted UNION SELECT id FROM refused UNION SELECT id FROM blocked UNION SELECT peer FROM calls UNION SELECT id FROM help_people)")
    }
    override fun wroteTo(id: String) = q("SELECT 1 FROM messages WHERE chat=? AND mine=1 LIMIT 1", id) { 1 }.isNotEmpty()
    override fun vouched(id: String) = q("SELECT 1 FROM cards WHERE id=? AND near=0", id) { 1 }.isNotEmpty()
    override fun keptFp(serverId: String) = q("SELECT fp FROM servers WHERE id=?", serverId) { it.getString(0) }.firstOrNull()?.ifEmpty { null }
    fun cards() = q("SELECT * FROM cards ORDER BY name", map = ::card)

    // ---- Who may write to me ----

    var openTo: OpenTo
        get() = OpenTo.entries.firstOrNull { it.name == this["open_to"] } ?: OpenTo.ASK
        set(v) { this["open_to"] = v.name }
    private fun has(table: String, id: String) = q("SELECT 1 FROM $table WHERE id=?", id) { 1 }.isNotEmpty()
    override fun isAccepted(id: String) = has("accepted", id)
    override fun isRefused(id: String) = has("refused", id)
    override fun unaccept(id: String) = exec("DELETE FROM accepted WHERE id=?", id)
    override fun reach(id: String) = when {
        isBlocked(id) || has("refused", id) -> Reach.SHUT
        isAccepted(id) -> Reach.OPEN
        else -> when (openTo) { OpenTo.EVERYONE -> Reach.OPEN; OpenTo.ASK -> Reach.ASK; OpenTo.NOBODY -> Reach.SHUT }
    }
    override fun accept(id: String) = atomically { put("accepted", "id" to id); exec("DELETE FROM refused WHERE id=?", id); release(id) }
    override fun release(id: String) = exec("DELETE FROM requests WHERE id=?", id)
    override fun isFamiliar(id: String) = q("SELECT 1 FROM cards WHERE id=? AND known<?", id, System.currentTimeMillis() - Engine.DAY) { 1 }.isNotEmpty()
    override fun requests() = q("SELECT id,since,count,bytes,familiar FROM requests ORDER BY since DESC") { Waiting(it.getString(0), it.getLong(1), it.getInt(2), it.getLong(3), it.getInt(4) == 1) }
    fun isRequest(id: String) = has("requests", id)
    override fun ask(id: String, bytes: Int) {
        if (isRequest(id)) exec("UPDATE requests SET count=count+1, bytes=bytes+? WHERE id=?", bytes, id)
        else put("requests", "id" to id, "since" to System.currentTimeMillis(), "count" to 1, "bytes" to bytes, "familiar" to isFamiliar(id), "told" to false,
            // Its first message was just saved. What came before, while everyone could write to me, is a conversation and stays
            "first" to q("SELECT MAX(rowid) FROM messages") { it.getLong(0) }.first())
    }
    /** @return true the first time only, so that one person brings one notice. */
    fun firstNotice(id: String) = q("SELECT told FROM requests WHERE id=?", id) { it.getInt(0) }.firstOrNull() == 0 && true.also { exec("UPDATE requests SET told=1 WHERE id=?", id) }
    override fun dropRequest(id: String) { forget(id); countLost() }
    override fun countLost() { this["lost"] = "${lost + 1}" }
    /** Messages that found no place among the requests since I last looked. */
    var lost: Int
        get() = this["lost"]?.toInt() ?: 0
        set(v) { this["lost"] = "$v" }
    /** Deletes a request and what this person sent in it. */
    private fun forget(id: String) {
        q("SELECT first FROM requests WHERE id=?", id) { it.getLong(0) }.firstOrNull()?.let { first ->
            exec("DELETE FROM media WHERE k IN (SELECT k FROM messages WHERE chat=? AND rowid>=?)", id, first); exec("DELETE FROM messages WHERE chat=? AND rowid>=?", id, first)
        }
        release(id); exec("DELETE FROM owed WHERE sender=?", id)
    }
    fun refuse(id: String) = atomically { forget(id); put("refused", "id" to id) }
    /** After this the person is a stranger again, or accepted if they were before. */
    fun undoRefusal(id: String) = exec("DELETE FROM refused WHERE id=?", id)
    fun shutOut() = q("SELECT s.id, c.name, MAX(s.b) FROM (SELECT id, 1 AS b FROM blocked UNION ALL SELECT id, 0 FROM refused) s LEFT JOIN cards c ON c.id=s.id GROUP BY s.id ORDER BY c.name") { ShutOut(it.getString(0), it.getString(1), it.getInt(2) == 1) }
    /** Someone I accepted who has the same name. */
    fun hasTwin(id: String, name: String) = q("SELECT name FROM cards WHERE id<>? AND id IN (SELECT id FROM accepted)", id) { it.getString(0) }.any { it.trim().equals(name.trim(), true) }

    // ---- Several devices of one person, see Family ----

    override fun family(kind: String) = q("SELECT k,v FROM family WHERE kind=? ORDER BY rowid", kind) { it.getString(0) to it.getString(1) }.toMap()
    override fun putFamily(kind: String, k: String, v: String?) = if (v == null) exec("DELETE FROM family WHERE kind=? AND k=?", kind, k) else put("family", "kind" to kind, "k" to k, "v" to v)
    override fun isPersonal(id: String) = q("SELECT 1 FROM accepted WHERE id=?1 UNION SELECT 1 FROM refused WHERE id=?1 UNION SELECT 1 FROM blocked WHERE id=?1 UNION SELECT 1 FROM messages WHERE chat=?1 LIMIT 1", id) { 1 }.isNotEmpty()
    override fun dropCard(id: String) = exec("DELETE FROM cards WHERE id=?", id)
    override fun decisions() = q("SELECT id FROM accepted UNION SELECT id FROM refused UNION SELECT id FROM blocked") { it.getString(0) }.map(::decision)
    override fun decide(d: Decision) = atomically {
        listOf("accepted", "refused", "blocked").forEach { exec("DELETE FROM $it WHERE id=?", d.id) }
        if (d.accepted) put("accepted", "id" to d.id)
        if (d.bar.isNotEmpty()) { if (isRequest(d.id)) forget(d.id); put(if (d.bar == "blocked") "blocked" else "refused", "id" to d.id) }
    }
    override fun history(sinceMs: Long, chat: String?) = if (chat != null) q("SELECT * FROM messages WHERE chat=? AND time>=CAST(? AS INTEGER) ORDER BY time", chat, sinceMs, map = ::msg)
        else q("SELECT * FROM messages WHERE chat<>? AND time>=CAST(? AS INTEGER) AND chat NOT IN (SELECT id FROM requests) ORDER BY time", ROOM_CHAT, sinceMs, map = ::msg)
    override fun dropChat(id: String) = deleteChat(id)
    override fun rename(from: String, to: String) = atomically {
        // A file that still waits to go out is named after itself
        exec("UPDATE OR REPLACE media SET k=? || substr(k,65) WHERE k LIKE ?", to, "$from:%")
        exec("UPDATE OR REPLACE messages SET k=? || substr(k,65) WHERE k LIKE ?", to, "$from:%")
        exec("UPDATE messages SET sender=? WHERE sender=?", to, from)
    }
    override fun joinPeople(from: String, to: String, mine: Boolean) = atomically {
        if (mine) { deleteChat(from); exec("DELETE FROM calls WHERE peer=?", from); release(from) }
        else {
            if (isBlocked(from)) { put("blocked", "id" to to); exec("DELETE FROM accepted WHERE id=?", to) }
            else if (isAccepted(from) && !isBlocked(to)) { put("accepted", "id" to to); exec("DELETE FROM refused WHERE id=?", to); release(to) }
            else if (isRefused(from) && !isAccepted(to)) put("refused", "id" to to)
            // What waits goes on waiting, unless there is a conversation already
            if (isRequest(from)) { if (isPersonal(to) && !isRequest(to)) release(from) else if (isRequest(to)) {
                exec("UPDATE requests SET since=min(since,(SELECT since FROM requests WHERE id=?1)), count=count+(SELECT count FROM requests WHERE id=?1), bytes=bytes+(SELECT bytes FROM requests WHERE id=?1), first=min(first,(SELECT first FROM requests WHERE id=?1)) WHERE id=?2", from, to); release(from)
            } else exec("UPDATE requests SET id=? WHERE id=?", to, from) }
            exec("UPDATE messages SET chat=? WHERE chat=?", to, from); exec("UPDATE calls SET peer=? WHERE peer=?", to, from)
        }
        rename(from, to)
        if (mine) exec("UPDATE messages SET mine=1, unread=0 WHERE sender=?", to)
        listOf("accepted", "refused", "blocked", "cards").forEach { exec("DELETE FROM $it WHERE id=?", from) }
    }

    // ---- Requests for help ----

    override fun helps() = q("SELECT data FROM help ORDER BY rowid") { try { HelpRequest.from(org.json.JSONObject(it.getString(0))) } catch (_: org.json.JSONException) { null } }.filterNotNull()
    override fun putHelp(h: HelpRequest) {
        put("help", "k" to h.key, "data" to h.toJson().toString())
        (h.helpers.map { it.id } + h.from).forEach { exec("INSERT OR IGNORE INTO help_people VALUES(?,?)", h.key, it) }
    }
    override fun dropHelp(key: String) { exec("DELETE FROM help WHERE k=?", key); exec("DELETE FROM help_people WHERE k=?", key) }
    /** Whom the requests name, read at once because there can be hundreds. */
    fun helpPeople(): Map<String, HelpPerson> {
        val old = System.currentTimeMillis() - Engine.DAY
        return q("SELECT p.id, c.name, c.known, a.id, b.id FROM (SELECT DISTINCT id FROM help_people) p LEFT JOIN cards c ON c.id=p.id LEFT JOIN accepted a ON a.id=p.id LEFT JOIN blocked b ON b.id=p.id") {
            it.getString(0) to HelpPerson(it.getString(1), if (!it.isNull(3)) Knows.ACCEPTED else if (!it.isNull(1) && it.getLong(2) < old) Knows.KNOWN else Knows.NEW, !it.isNull(4))
        }.toMap()
    }

    // ---- Call log ----

    /** The first report of a call counts: a phone that rang also gets the caller's message about it. */
    fun logCall(id: String, peer: String, outgoing: Boolean, video: Boolean, timeMs: Long, seconds: Int) {
        if (has("calls", id)) return
        put("calls", "id" to id, "peer" to peer, "mine" to outgoing, "video" to video, "time" to timeMs, "secs" to seconds)
        exec("DELETE FROM calls WHERE id IN (SELECT id FROM calls ORDER BY time DESC LIMIT -1 OFFSET 1000)")
    }
    fun calls() = q("SELECT l.id,l.peer,c.name,l.mine,l.video,l.time,l.secs FROM calls l LEFT JOIN cards c ON c.id=l.peer ORDER BY l.time DESC") {
        PastCall(it.getString(0), it.getString(1), it.getString(2), it.getInt(3) == 1, it.getInt(4) == 1, it.getLong(5), it.getInt(6))
    }
    /** One line, or all of them. */
    fun forgetCalls(id: String? = null) = if (id == null) exec("DELETE FROM calls") else exec("DELETE FROM calls WHERE id=?", id)

    override fun isBlocked(id: String) = q("SELECT 1 FROM blocked WHERE id=?", id) { 1 }.isNotEmpty()
    /** A request of a blocked person is deleted. A conversation stays until its owner deletes it. */
    fun setBlocked(id: String, on: Boolean) = atomically { if (on) { if (isRequest(id)) forget(id); put("blocked", "id" to id) } else exec("DELETE FROM blocked WHERE id=?", id) }

    override fun carried() = q("SELECT env,hops,mine,expires,first FROM carried ORDER BY added") { c ->
        Envelope.stored(c.getBlob(0))?.let { Carried(it, c.getInt(1), c.getInt(2) == 1, c.getLong(3), c.getInt(4) == 1) }
    }.filterNotNull()
    override fun carried(key: String) = q("SELECT env,hops,mine,expires,first FROM carried WHERE k=?", key) { c ->
        Envelope.stored(c.getBlob(0))?.let { Carried(it, c.getInt(1), c.getInt(2) == 1, c.getLong(3), c.getInt(4) == 1) }
    }.firstOrNull()
    override fun putCarried(c: Carried) {
        put("carried", "k" to c.env.dedupeKey, "env" to c.env.bytes, "hops" to c.hops, "mine" to c.mine, "expires" to c.expiresMs, "first" to c.first, "added" to System.currentTimeMillis())
        // A cap on what we carry for others. My own messages and urgent requests are never dropped for it
        exec("DELETE FROM carried WHERE mine=0 AND first=0 AND k IN (SELECT k FROM carried WHERE mine=0 AND first=0 ORDER BY added DESC LIMIT -1 OFFSET 2000)")
        if (q("SELECT SUM(LENGTH(env)) FROM carried WHERE mine=0 AND first=0") { it.getLong(0) }.first() > 16L * 1024 * 1024)
            exec("DELETE FROM carried WHERE mine=0 AND first=0 AND k IN (SELECT k FROM carried WHERE mine=0 AND first=0 ORDER BY added LIMIT 100)")
    }
    override fun dropCarried(key: String) = exec("DELETE FROM carried WHERE k=?", key)
    fun carriedForOthers() = q("SELECT COUNT(*) FROM carried WHERE mine=0") { it.getInt(0) }.first()

    override fun acks() = q("SELECT k,sig FROM acks ORDER BY until") { Ack(it.getString(0), it.getString(1)) }
    override fun putAck(a: Ack, untilMs: Long): Boolean {
        if (q("SELECT 1 FROM acks WHERE k=?", a.key) { 1 }.isNotEmpty()) return false
        put("acks", "k" to a.key, "sig" to a.sig, "until" to untilMs)
        exec("DELETE FROM acks WHERE rowid <= (SELECT MAX(rowid) FROM acks) - 20000")
        return true
    }

    override fun addMessage(m: ChatMessage) = addMessage(m, false)
    override fun addMessage(m: ChatMessage, old: Boolean) = put("messages", "k" to m.key, "chat" to m.chatId, "sender" to m.senderId, "mine" to m.mine, "text" to m.text,
        "time" to m.timeMs, "status" to m.status.name, "via" to m.via, "unread" to (!m.mine && !old))
    private fun msg(c: Cursor) = ChatMessage(c.getString(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getString(4), c.getLong(5), Status.valueOf(c.getString(6)), c.getString(7))
    override fun message(key: String) = q("SELECT * FROM messages WHERE k=?", key, map = ::msg).firstOrNull()
    override fun setStatus(key: String, status: Status, via: String) = exec("UPDATE messages SET status=?, via=? WHERE k=?", status.name, via, key)
    /** What a blocked person wrote in the room is not shown either. */
    fun messages(chat: String) = q("SELECT * FROM (SELECT * FROM messages WHERE chat=? AND (mine=1 OR chat<>? OR sender NOT IN (SELECT id FROM blocked)) ORDER BY time DESC LIMIT 500) ORDER BY time", chat, ROOM_CHAT, map = ::msg)
    /** Files that are not on a server yet, oldest first. */
    fun outgoing() = q("SELECT * FROM messages WHERE k LIKE 'out:%' ORDER BY time", map = ::msg)
    fun files(chat: String? = null, mine: Boolean = false) = q("SELECT text FROM messages WHERE text LIKE ? AND (?='' OR chat=?) AND (?='0' OR mine=1)", Engine.FILE + "%", chat.orEmpty(), chat.orEmpty(), if (mine) "1" else "0") { FileNote.fromText(it.getString(0)) }.filterNotNull()
    /** The file, if a message of mine to this person, or to anyone, names it. */
    fun fileTo(to: String?, blob: String) = q("SELECT text FROM messages WHERE (?1='' OR chat=?1) AND chat<>'$ROOM_CHAT' AND mine=1 AND k NOT LIKE 'out:%' AND text LIKE ?2", to.orEmpty(), Engine.FILE + "%" + blob + "%") { FileNote.fromText(it.getString(0)) }.firstOrNull { it?.blob == blob && it.phone }
    fun setText(key: String, text: String) = exec("UPDATE messages SET text=? WHERE k=?", text, key)
    override fun markRead(chat: String) = exec("UPDATE messages SET unread=0 WHERE chat=? AND unread=1", chat)
    fun deleteMessage(key: String) { exec("DELETE FROM messages WHERE k=?", key); exec("DELETE FROM media WHERE k=?", key) }
    fun deleteChat(chat: String) = atomically { exec("DELETE FROM media WHERE k IN (SELECT k FROM messages WHERE chat=?)", chat); exec("DELETE FROM messages WHERE chat=?", chat); forgetCalls(chat) }
    override fun putMedia(key: String, data: ByteArray) = put("media", "k" to key, "data" to data, "heard" to false)
    override fun owe(senderId: String, envelopeId: String) = put("owed", "sender" to senderId, "id" to envelopeId)
    override fun takeOwed(senderId: String) = q("SELECT id FROM owed WHERE sender=?", senderId) { it.getString(0) }.also { if (it.isNotEmpty()) exec("DELETE FROM owed WHERE sender=?", senderId) }
    override fun media(key: String) = q("SELECT data FROM media WHERE k=?", key) { it.getBlob(0) }.firstOrNull()
    fun markHeard(key: String) = exec("UPDATE media SET heard=1 WHERE k=?", key)
    /** Voice messages from this person that were not played yet, oldest first. */
    fun unheard(chat: String) = q("SELECT m.k FROM messages m JOIN media d ON d.k=m.k WHERE m.chat=? AND m.mine=0 AND d.heard=0 ORDER BY m.time", chat) { it.getString(0) }
    fun unread(chat: String) = q("SELECT COUNT(*) FROM messages WHERE chat=? AND unread=1 AND (chat<>? OR sender NOT IN (SELECT id FROM blocked))", chat, ROOM_CHAT) { it.getInt(0) }.first()
    fun chats() = q(
        "SELECT m.chat, c.name, m.text, m.mine, MAX(m.time), (SELECT COUNT(*) FROM messages u WHERE u.chat=m.chat AND u.unread=1) " +
            "FROM messages m LEFT JOIN cards c ON c.id=m.chat WHERE m.chat<>? AND m.chat NOT IN (SELECT id FROM requests) GROUP BY m.chat ORDER BY MAX(m.time) DESC", ROOM_CHAT,
    ) { ChatRow(it.getString(0), it.getString(1), it.getString(2), it.getInt(3) == 1, it.getLong(4), it.getInt(5)) }

    override fun cursor(serverId: String, kind: String) = q("SELECT seq FROM cursors WHERE server=? AND kind=?", serverId, kind) { it.getLong(0) }.firstOrNull() ?: 0L
    override fun setCursor(serverId: String, kind: String, seq: Long) = put("cursors", "server" to serverId, "kind" to kind, "seq" to seq)

    fun servers() = q("SELECT id,name,host,port,fp,code,ssid FROM servers ORDER BY used DESC") {
        ServerInfo(it.getString(2), it.getInt(3), it.getString(0), it.getString(4), it.getString(1), it.getString(5), it.getString(6), trusted = true)
    }
    fun putServer(s: ServerInfo, now: Long) = put("servers", "id" to s.serverId!!, "name" to s.name, "host" to s.host, "port" to s.tlsPort, "fp" to s.fp, "code" to s.code, "ssid" to s.wifiSsid, "used" to now)
    fun dropServer(id: String) { exec("DELETE FROM servers WHERE id=?", id); exec("DELETE FROM cursors WHERE server=?", id) }

    operator fun get(k: String) = q("SELECT v FROM kv WHERE k=?", k) { it.getString(0) }.firstOrNull()
    operator fun set(k: String, v: String) = put("kv", "k" to k, "v" to v)

    fun cleanup(now: Long) = atomically {
        q("SELECT id FROM requests WHERE since<?", now - Waiting.DAYS * Engine.DAY) { it.getString(0) }.forEach(::forget)
        exec("DELETE FROM carried WHERE expires<?", now)
        exec("UPDATE messages SET status='EXPIRED' WHERE mine=1 AND time<? AND (status='SAVED' OR (status='ON_WAY' AND chat<>?))", now - Engine.TTL * 1000, ROOM_CHAT)
        exec("DELETE FROM acks WHERE until<?", now)
        exec("DELETE FROM seen WHERE until<?", now)
        exec("DELETE FROM cursors WHERE kind LIKE 'up:%' AND seq<?", now - 10 * Engine.DAY)
    }
}
