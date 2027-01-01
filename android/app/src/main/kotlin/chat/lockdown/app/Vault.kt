package chat.lockdown.app

import android.content.Context
import androidx.sqlite.db.SupportSQLiteOpenHelper
import chat.lockdown.core.Bytes
import chat.lockdown.core.Crypto
import net.zetetic.database.sqlcipher.SQLiteDatabase
import net.zetetic.database.sqlcipher.SupportOpenHelperFactory
import java.io.File
import java.io.FileOutputStream

/**
 * Everything this phone keeps is in one database, encrypted as a whole with SQLCipher. Its key is random, and lies beside
 * it only in a form that a key in the Android Keystore can open. Files are sealed under keys inside the database.
 */
class Vault(private val ctx: Context) {
    /** The key is gone, and what it protects with it. Nothing can bring it back, so only starting again helps. */
    class Lost(e: Throwable? = null) : IllegalStateException("the key of the store is gone", e)

    private val keyFile = File(ctx.noBackupFilesDir, "store.key")
    private val store = ctx.getDatabasePath("store.db")
    /** The database of versions before 0.4.0, which was not encrypted. */
    private val old = ctx.getDatabasePath("lockdown.db")
    /** False only while an update could not encrypt the old database, for example because the phone is full. */
    @Volatile var sealed = true; private set

    fun open(callback: SupportSQLiteOpenHelper.Callback): SupportSQLiteOpenHelper {
        System.loadLibrary("sqlcipher")
        val key = key()
        try { move(key) } catch (e: Exception) { Faults.note("store.move", "the old database stays for now", e); SQLiteDatabase.deleteDatabase(tmp); sealed = false }
        val file = if (sealed) store else old
        return SupportOpenHelperFactory(if (sealed) key else ByteArray(0), null, true).create(SupportSQLiteOpenHelper.Configuration.builder(ctx).name(file.name).callback(callback).build())
    }

    /** As SQLCipher takes a key that needs no stretching. */
    private fun form(k: ByteArray) = "x'${Bytes.hex(k)}'".toByteArray()

    private fun key(): ByteArray {
        if (keyFile.exists()) try { return form(unwrap(keyFile.readBytes())) } catch (e: Lost) { if (store.exists()) throw e }
        else if (store.exists()) throw Lost()
        val k = Crypto.randomBytes(32)
        save(keyFile, Keys.wrap(ALIAS, k))
        return form(k)
    }
    /** The Keystore of some phones fails now and then, so an error counts as a loss only when it cannot be anything else. */
    private fun unwrap(b: ByteArray, again: Boolean = true): ByteArray = try { Keys.unwrap(ALIAS, b) }
        catch (e: javax.crypto.AEADBadTagException) { throw Lost(e) }
        catch (e: java.security.GeneralSecurityException) { if (!Keys.exists(ALIAS)) throw Lost(e); if (!again) throw e; Thread.sleep(500); unwrap(b, false) }

    private fun save(f: File, b: ByteArray) {
        val t = File(f.path + ".tmp")
        FileOutputStream(t).use { it.write(b); it.fd.sync() }
        check(t.renameTo(f))
    }

    private val tmp = File(store.path + ".tmp")

    /** Copies the open database of an earlier version into an encrypted one. The old one goes only after every row was counted in the new one. */
    private fun move(key: ByteArray) {
        if (!store.exists() && old.exists()) {
            SQLiteDatabase.deleteDatabase(tmp)
            val d = SQLiteDatabase.openOrCreateDatabase(tmp, key, null, null)
            try {
                fun <T> one(sql: String, get: (android.database.Cursor) -> T): List<T> = d.rawQuery(sql, null).use { c -> buildList { while (c.moveToNext()) add(get(c)) } }
                d.rawExecSQL("ATTACH DATABASE '${old.path.replace("'", "''")}' AS plain KEY ''")
                one("SELECT sqlcipher_export('main','plain')") {}
                val version = one("PRAGMA plain.user_version") { it.getInt(0) }.single()
                d.rawExecSQL("PRAGMA main.user_version=$version")
                val tables = one("SELECT name FROM plain.sqlite_master WHERE type='table' AND name NOT LIKE 'sqlite_%' AND name<>'android_metadata'") { it.getString(0) }
                check(tables.isNotEmpty())
                for (t in tables) { val n = listOf("main", "plain").map { db -> one("SELECT COUNT(*) FROM $db.\"$t\"") { it.getLong(0) }.single() }; check(n[0] == n[1]) { "$t: $n" } }
                check(one("PRAGMA main.integrity_check") { it.getString(0) } == listOf("ok"))
                d.rawExecSQL("DETACH DATABASE plain")
            } finally { d.close() }
            FileOutputStream(tmp, true).use { it.fd.sync() }
            check(tmp.renameTo(store))
        }
        if (old.exists()) SQLiteDatabase.deleteDatabase(old)
    }

    /** Begins again with nothing, after [Lost]. */
    fun startOver() { SQLiteDatabase.deleteDatabase(store); SQLiteDatabase.deleteDatabase(old); keyFile.delete(); File(ctx.filesDir, "files").deleteRecursively(); Faults.journal?.erase() }

    private companion object { const val ALIAS = "store-wrap" }
}
