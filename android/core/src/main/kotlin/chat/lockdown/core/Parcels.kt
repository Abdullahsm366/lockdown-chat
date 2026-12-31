package chat.lockdown.core

import java.io.File
import java.io.IOException
import java.util.concurrent.Executor

/** Bytes for my further devices or those of someone else that are too many for a message: a sealed file on the server, whose key goes in a message. */
class Parcels(private val dir: File, private val post: (() -> Unit) -> Unit, private val io: Executor) {
    private fun file() = dir.apply { mkdirs() }.let { File(it, Bytes.hex(Crypto.randomBytes(8)) + ".box") }

    /** @param done gets null if the server did not take it. */
    fun put(s: ServerClient, bytes: ByteArray, done: (Family.Blob?) -> Unit) {
        val size = bytes.size.toLong() + BlobHttp.TAG
        if (size > s.maxBlob) return done(null)
        s.ticket(size) { id, _ ->
            if (id == null) return@ticket done(null)
            io.execute {
                val f = file()
                val b = try {
                    val key = Crypto.randomBytes(32); f.writeBytes(Crypto.sealFile(key, bytes)); s.blobs.put(id, f, 0) { true }
                    Family.Blob(id, key.b64(), bytes.size.toLong(), "")
                } catch (_: IOException) { null } finally { f.delete() }
                post { done(b) }
            }
        }
    }
    /** @param done gets null if it did not come. */
    fun get(s: ServerClient, b: Family.Blob, done: (ByteArray?) -> Unit) = io.execute {
        val f = file()
        val raw = try { s.blobs.get(b.blob, f, b.size + BlobHttp.TAG) { true }; Crypto.openFile(b.key.unb64()!!, f.readBytes()) } catch (_: IOException) { null } finally { f.delete() }
        post { done(raw) }
    }
}
