package chat.lockdown.core

import java.io.File
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import kotlin.test.*

class FilesTest {
    private val dir = File.createTempFile("files", "").apply { delete(); mkdirs() }

    @Test fun sealedOnDiskIsTheSameAsInMemory() {
        val key = Crypto.randomBytes(32)
        for (size in listOf(0, 1, 65_536, 200_001)) {
            val a = File(dir, "a").apply { writeBytes(Crypto.randomBytes(size)) }; val b = File(dir, "b"); val c = File(dir, "c")
            Crypto.sealFile(key, a, b); assertContentEquals(Crypto.sealFile(key, a.readBytes()), b.readBytes())
            assertTrue(Crypto.openFile(key, b, c)); assertContentEquals(a.readBytes(), c.readBytes())
            b.writeBytes(b.readBytes().also { it[size / 2] = (it[size / 2] + 1).toByte() }); assertFalse(Crypto.openFile(key, b, c))
        }
    }

    @Test fun openFilesOfEarlierVersionsAreSealed() {
        val shelf = Shelf(File(dir, "shelf")); val a = Crypto.randomBytes(70_000); val out = File(dir, "out")
        fun note(n: Int, size: Int) = FileNote("a.jpg", "image/jpeg", size.toLong(), "%032x".format(n), Crypto.randomBytes(32).b64())
        val n = note(1, a.size); val cut = note(2, 99); val gone = note(3, 5); File(dir, "shelf/${n.blob}").writeBytes(a); File(dir, "shelf/${cut.blob}").writeBytes(ByteArray(50))
        assertTrue(shelf.has(n) && !shelf.has(cut) && !shelf.has(gone)); assertContentEquals(a, shelf.bytes(n)); assertTrue(shelf.open(n, out)); assertContentEquals(a, out.readBytes())
        repeat(2) { shelf.upgrade(listOf(n, cut, gone)) }
        assertEquals(listOf("${n.blob}.enc"), File(dir, "shelf").list()!!.toList()); assertTrue(shelf.has(n)); assertContentEquals(a, shelf.bytes(n)); assertTrue(shelf.open(n, out)); assertContentEquals(a, out.readBytes())
        // A changed file is not shown
        shelf.sealed(n.blob).let { f -> f.writeBytes(f.readBytes().also { it[9] = (it[9] + 1).toByte() }) }; assertNull(shelf.bytes(n)); assertFalse(shelf.open(n, out)); assertFalse(out.exists())
    }

    @Test fun sealingDoesNotTrustForeignNotes() {
        val shelf = Shelf(File(dir, "foreign")); val a = Crypto.randomBytes(100); val blob = "cd".repeat(16)
        fun note(size: Long = 100) = FileNote("a.jpg", "image/jpeg", size, blob, Crypto.randomBytes(32).b64())
        val mine = note(); val same = note(); File(dir, "foreign/$blob").writeBytes(a)
        shelf.upgrade(listOf(note(99), same, mine)); assertContentEquals(a, shelf.bytes(mine)); assertNull(shelf.bytes(note(99)))
        shelf.upgrade(listOf(same, mine), listOf(mine)); assertContentEquals(a, shelf.bytes(mine)); assertNull(shelf.bytes(same)); assertEquals(listOf("$blob.enc"), File(dir, "foreign").list()!!.toList())
    }

    @Test fun namesAreMadeSafe() {
        assertEquals("passwd", FileNote.cleanName("../../etc/passwd")); assertEquals("a.exe", FileNote.cleanName("C:\\x\\a.exe"))
        assertEquals("cod.exe", FileNote.cleanName("cod\u202E.exe")); assertEquals("file", FileNote.cleanName(".. ")); assertEquals(100, FileNote.cleanName("x".repeat(300) + ".pdf").length)
        assertNull(FileNote.fromText(FileNote("a", "text/plain", 1, "../x", Crypto.randomBytes(32).b64()).toText()))
        assertNull(FileNote.fromText(FileNote("a", "text/plain", 1, "ab".repeat(16), "").toText()))
    }

    private val exec = Executors.newSingleThreadScheduledExecutor()
    private var proc: Process? = null
    @AfterTest fun end() { proc?.destroy(); exec.shutdownNow() }
    private fun <T> on(b: () -> T): T = exec.submit(b).get(20, TimeUnit.SECONDS)
    private fun await(what: String, c: () -> Boolean) { repeat(300) { if (on(c)) return; Thread.sleep(50) }; fail("did not happen: $what") }

    private inner class P(name: String) {
        val store = MemStore(); val me = Identity.generate(); val card = me.card(name, System.currentTimeMillis()); val engine = Engine(me, store, System::currentTimeMillis)
        val notes = HashMap<String, String>(); val waiting = ArrayList<FileNote>(); var client: ServerClient? = null; var online = false; var call = false; var to = ""
        /** Breaks the link once this much has left. */
        var cutAt = Long.MAX_VALUE; var most = 0L; val starts = ArrayList<Long>()
        val files = Transfers(File(dir, name), object : Transfers.Notes { override fun get(k: String) = notes[k]; override fun set(k: String, v: String) { notes[k] = v } }, System::currentTimeMillis,
            { try { exec.execute(it) } catch (_: java.util.concurrent.RejectedExecutionException) {} }, { ms, b -> exec.schedule(b, ms, TimeUnit.MILLISECONDS) }, Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }, Executors.newSingleThreadExecutor { Thread(it).apply { isDaemon = true } }, object : Transfers.Host {
                override fun server() = client.takeIf { online }
                override fun busy() = call
                override fun waiting() = waiting
                override fun uploaded(local: String, note: FileNote) { waiting.removeAll { it.blob == local }; engine.sendFile(to, note) }
                override fun changed() { watch() }
            })
        init { files.brake = { Thread.sleep(1) } }
        private fun watch() {
            val at = files.snapshot().values.filter { it.state == Transfers.State.MOVING }.maxOfOrNull { it.done } ?: return
            if (at > 0 && at < most) starts += at
            most = at
            if (at >= cutAt) { cutAt = Long.MAX_VALUE; client?.close(); online = false; connect() }
        }
        fun connect() {
            client = ServerClient(engine, store, RealCursors(), ServerInfo("127.0.0.1", 17543), { card }, System::currentTimeMillis, { try { exec.execute(it) } catch (_: java.util.concurrent.RejectedExecutionException) {} }, { ms, b -> try { exec.schedule(b, ms, TimeUnit.MILLISECONDS) } catch (_: java.util.concurrent.RejectedExecutionException) {} }, object : ServerClient.Listener {
                override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) { online = true; files.next() }
                override fun onPresence(online: Set<String>) {}
                override fun onNotice(code: String) {}
                override fun onClosed(code: String?, retry: Boolean) {}
            }).also { it.connect() }
        }
        fun add(bytes: ByteArray, name: String): FileNote = FileNote(name, "video/mp4", bytes.size.toLong(), Bytes.hex(Crypto.randomBytes(16)), Crypto.randomBytes(32).b64()).also { assertTrue(files.shelf.put(it, File(dir, "in").apply { writeBytes(bytes) })); assertFalse(File(dir, "in").exists()); waiting += it; files.next() }
        fun got() = store.msgs.values.filter { !it.mine }.mapNotNull { FileNote.fromText(it.text) }
    }
    private class RealCursors : ServerCursors { val m = HashMap<String, Long>(); override fun cursor(serverId: String, kind: String) = m["$serverId/$kind"] ?: 0; override fun setCursor(serverId: String, kind: String, seq: Long) { m["$serverId/$kind"] = seq } }

    @Test fun filesThroughTheRealServerSurviveBreaks() {
        val bin = System.getenv("LOCKDOWN_SERVER") ?: return println("skipped: no server")
        proc = ProcessBuilder(bin, "-no-browser", "-data", File(dir, "srv").path, "-tls-port", "17543", "-port", "17580", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        for (i in 0..100) try { java.net.Socket("127.0.0.1", 17543).close(); break } catch (_: java.io.IOException) { Thread.sleep(100) }
        val a = P("Sara"); val b = P("Badr"); on { a.connect(); b.connect() }
        await("cards") { a.store.card(b.me.id) != null && b.store.card(a.me.id) != null }
        val small = Crypto.randomBytes(100_000); val big = Crypto.randomBytes(20_000_000)
        on { a.to = b.me.id; a.add(small, "small.mp4") }
        await("first file is announced") { b.got().size == 1 }
        val n = on { b.got()[0] }; assertEquals("small.mp4", n.name); on { b.files.fetch(n) }
        await("first file arrives") { b.files.shelf.has(n) }; assertContentEquals(small, b.files.shelf.bytes(n))

        // The link breaks in the middle of the upload, then in the middle of the download
        on { a.most = 0; a.cutAt = 6_000_000; a.add(big, "big.mp4") }
        await("second file is announced") { b.got().size == 2 }
        val m = on { b.got()[1] }
        on { b.most = 0; b.cutAt = 6_000_000; b.files.fetch(m) }
        await("second file arrives") { b.files.shelf.has(m) }; assertContentEquals(big, b.files.shelf.bytes(m)); assertTrue(File(dir, "Badr").list()!!.all { it.endsWith(".enc") }, "nothing lies open")
        assertEquals(emptyList(), a.starts + b.starts, "a transfer started over"); assertEquals(Long.MAX_VALUE, a.cutAt); assertEquals(Long.MAX_VALUE, b.cutAt)

        // A file waits while a call is on, and one that no server has says so
        on { a.call = true; a.add(small, "later.mp4") }; Thread.sleep(500); assertEquals(2, on { b.got().size })
        on { a.call = false; a.files.next() }; await("after the call") { b.got().size == 3 }
        val none = m.copy(blob = "00".repeat(16)); on { b.files.fetch(none) }; await("missing") { b.files.of(none.blob)?.state == Transfers.State.GONE }
        // Over the limit is refused before anything is sent
        val huge = on { a.add(ByteArray(26_300_000), "huge.mp4") }; await("too big") { a.files.of(huge.blob)?.state == Transfers.State.TOO_BIG }
    }
}
