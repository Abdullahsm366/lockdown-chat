package chat.lockdown.app

import android.content.ContentValues
import android.content.Context
import android.database.Cursor
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import chat.lockdown.core.*

data class ChatRow(val id: String, val name: String?, val lastText: String, val lastMine: Boolean, val timeMs: Long, val unread: Int)

class Db(ctx: Context, name: String? = "lockdown.db") : SQLiteOpenHelper(ctx, name, null, 2), Store, ServerCursors {
    init { setWriteAheadLoggingEnabled(true) }

    override fun onCreate(db: SQLiteDatabase) {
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
        onUpgrade(db, 1, 2)
    }

    override fun onUpgrade(db: SQLiteDatabase, from: Int, to: Int) {
        if (from < 2) {
            db.execSQL("CREATE TABLE media(k TEXT PRIMARY KEY, data BLOB, heard INTEGER)")
            db.execSQL("ALTER TABLE cards ADD COLUMN near INTEGER DEFAULT 0")
            db.execSQL("CREATE TABLE owed(sender TEXT, id TEXT, PRIMARY KEY(sender, id))")
        }
    }

    private fun <T> q(sql: String, vararg a: Any, map: (Cursor) -> T): List<T> =
        readableDatabase.rawQuery(sql, a.map { it.toString() }.toTypedArray()).use { c -> buildList { while (c.moveToNext()) add(map(c)) } }
    private fun put(table: String, vararg v: Pair<String, Any?>) {
        val cv = ContentValues()
        v.forEach { (k, x) ->
            when (x) {
                null -> cv.putNull(k); is String -> cv.put(k, x); is Long -> cv.put(k, x); is Int -> cv.put(k, x)
                is Boolean -> cv.put(k, if (x) 1 else 0); is ByteArray -> cv.put(k, x); else -> error("type")
            }
        }
        writableDatabase.insertWithOnConflict(table, null, cv, SQLiteDatabase.CONFLICT_REPLACE)
    }
    private fun exec(sql: String, vararg a: Any) = writableDatabase.execSQL(sql, a)

    override fun <T> atomically(block: () -> T): T {
        val db = writableDatabase
        db.beginTransaction()
        try { return block().also { db.setTransactionSuccessful() } } finally { db.endTransaction() }
    }

    override fun isSeen(key: String) = q("SELECT 1 FROM seen WHERE k=?", key) { 1 }.isNotEmpty()
    override fun isSeenTag(tag: String) = q("SELECT 1 FROM seen WHERE tag=? LIMIT 1", tag) { 1 }.isNotEmpty()
    override fun markSeen(key: String, untilMs: Long) = put("seen", "k" to key, "tag" to Bytes.hex(PeerSession.tagOf(key)), "until" to untilMs)

    private fun card(c: Cursor) = Card(c.getString(1), c.getString(2), c.getString(3), c.getLong(4), c.getString(5))
    override fun card(id: String) = q("SELECT * FROM cards WHERE id=?", id, map = ::card).firstOrNull()
    override fun putCard(card: Card) = put("cards", "id" to card.id, "signKey" to card.signKey, "boxKey" to card.boxKey, "name" to card.name, "ts" to card.ts, "sig" to card.sig)
    override fun fromNearby(id: String) {
        exec("UPDATE cards SET near=? WHERE id=?", System.currentTimeMillis(), id)
        // Only people nobody here exchanged a message with are forgotten
        exec("DELETE FROM cards WHERE near>0 AND id IN (SELECT id FROM cards WHERE near>0 ORDER BY near DESC LIMIT -1 OFFSET 500) AND id NOT IN (SELECT sender FROM messages) AND id NOT IN (SELECT chat FROM messages)")
    }
    override fun wroteTo(id: String) = q("SELECT 1 FROM messages WHERE chat=? AND mine=1 LIMIT 1", id) { 1 }.isNotEmpty()
    override fun vouched(id: String) = q("SELECT 1 FROM cards WHERE id=? AND near=0", id) { 1 }.isNotEmpty()
    override fun keptFp(serverId: String) = q("SELECT fp FROM servers WHERE id=?", serverId) { it.getString(0) }.firstOrNull()?.ifEmpty { null }
    fun cards() = q("SELECT * FROM cards ORDER BY name", map = ::card)

    override fun isBlocked(id: String) = q("SELECT 1 FROM blocked WHERE id=?", id) { 1 }.isNotEmpty()
    fun setBlocked(id: String, on: Boolean) = if (on) put("blocked", "id" to id) else exec("DELETE FROM blocked WHERE id=?", id)

    override fun carried() = q("SELECT env,hops,mine,expires FROM carried ORDER BY added") { c ->
        Envelope.stored(c.getBlob(0))?.let { Carried(it, c.getInt(1), c.getInt(2) == 1, c.getLong(3)) }
    }.filterNotNull()
    override fun putCarried(c: Carried) {
        put("carried", "k" to c.env.dedupeKey, "env" to c.env.bytes, "hops" to c.hops, "mine" to c.mine, "expires" to c.expiresMs, "added" to System.currentTimeMillis())
        // A cap on what we carry for others. My own messages are never dropped
        exec("DELETE FROM carried WHERE mine=0 AND k IN (SELECT k FROM carried WHERE mine=0 ORDER BY added DESC LIMIT -1 OFFSET 2000)")
        if (q("SELECT SUM(LENGTH(env)) FROM carried WHERE mine=0") { it.getLong(0) }.first() > 16L * 1024 * 1024)
            exec("DELETE FROM carried WHERE mine=0 AND k IN (SELECT k FROM carried WHERE mine=0 ORDER BY added LIMIT 100)")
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

    override fun addMessage(m: ChatMessage) = put("messages", "k" to m.key, "chat" to m.chatId, "sender" to m.senderId, "mine" to m.mine, "text" to m.text,
        "time" to m.timeMs, "status" to m.status.name, "via" to m.via, "unread" to !m.mine)
    private fun msg(c: Cursor) = ChatMessage(c.getString(0), c.getString(1), c.getString(2), c.getInt(3) == 1, c.getString(4), c.getLong(5), Status.valueOf(c.getString(6)), c.getString(7))
    override fun message(key: String) = q("SELECT * FROM messages WHERE k=?", key, map = ::msg).firstOrNull()
    override fun setStatus(key: String, status: Status, via: String) = exec("UPDATE messages SET status=?, via=? WHERE k=?", status.name, via, key)
    fun messages(chat: String) = q("SELECT * FROM (SELECT * FROM messages WHERE chat=? ORDER BY time DESC LIMIT 500) ORDER BY time", chat, map = ::msg)
    /** Files that are not on a server yet, oldest first. */
    fun outgoing() = q("SELECT * FROM messages WHERE k LIKE 'out:%' ORDER BY time", map = ::msg)
    fun files(chat: String? = null) = q("SELECT text FROM messages WHERE text LIKE ? AND (?='' OR chat=?)", Engine.FILE + "%", chat.orEmpty(), chat.orEmpty()) { FileNote.fromText(it.getString(0)) }.filterNotNull()
    fun setText(key: String, text: String) = exec("UPDATE messages SET text=? WHERE k=?", text, key)
    fun markRead(chat: String) = exec("UPDATE messages SET unread=0 WHERE chat=? AND unread=1", chat)
    fun deleteMessage(key: String) { exec("DELETE FROM messages WHERE k=?", key); exec("DELETE FROM media WHERE k=?", key) }
    fun deleteChat(chat: String) = atomically { exec("DELETE FROM media WHERE k IN (SELECT k FROM messages WHERE chat=?)", chat); exec("DELETE FROM messages WHERE chat=?", chat) }
    override fun putMedia(key: String, data: ByteArray) = put("media", "k" to key, "data" to data, "heard" to false)
    override fun owe(senderId: String, envelopeId: String) = put("owed", "sender" to senderId, "id" to envelopeId)
    override fun takeOwed(senderId: String) = q("SELECT id FROM owed WHERE sender=?", senderId) { it.getString(0) }.also { if (it.isNotEmpty()) exec("DELETE FROM owed WHERE sender=?", senderId) }
    fun media(key: String) = q("SELECT data FROM media WHERE k=?", key) { it.getBlob(0) }.firstOrNull()
    fun markHeard(key: String) = exec("UPDATE media SET heard=1 WHERE k=?", key)
    /** Voice messages from this person that were not played yet, oldest first. */
    fun unheard(chat: String) = q("SELECT m.k FROM messages m JOIN media d ON d.k=m.k WHERE m.chat=? AND m.mine=0 AND d.heard=0 ORDER BY m.time", chat) { it.getString(0) }
    fun unread(chat: String) = q("SELECT COUNT(*) FROM messages WHERE chat=? AND unread=1", chat) { it.getInt(0) }.first()
    fun chats() = q(
        "SELECT m.chat, c.name, m.text, m.mine, MAX(m.time), (SELECT COUNT(*) FROM messages u WHERE u.chat=m.chat AND u.unread=1) " +
            "FROM messages m LEFT JOIN cards c ON c.id=m.chat WHERE m.chat<>? GROUP BY m.chat ORDER BY MAX(m.time) DESC", ROOM_CHAT,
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
        exec("DELETE FROM carried WHERE expires<?", now)
        exec("UPDATE messages SET status='EXPIRED' WHERE mine=1 AND time<? AND (status='SAVED' OR (status='ON_WAY' AND chat<>?))", now - Engine.TTL * 1000, ROOM_CHAT)
        exec("DELETE FROM acks WHERE until<?", now)
        exec("DELETE FROM seen WHERE until<?", now)
        exec("DELETE FROM cursors WHERE kind LIKE 'up:%' AND seq<?", now - 10 * Engine.DAY)
    }
}
