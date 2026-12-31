package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.util.concurrent.Executors
import kotlin.test.*

class UpdatesTest {
    private val seed = ByteArray(32) { 7 }
    private val keys = listOf(Bytes.hex(Crypto.signPublic(seed)))
    private val data = Crypto.randomBytes(300_000)
    private fun body(code: Long = 5, product: String = "android", file: ByteArray = data, version: String = "1.2.3") = JSONObject().put("product", product).put("edition", "public").put("version", version).put("code", code).put("at", 1L)
        .put("files", JSONArray().put(JSONObject().put("name", "app.apk").put("size", file.size).put("sha256", Bytes.hex(Crypto.sha256(file))))).toString().toByteArray()
    private fun signed(b: ByteArray, by: ByteArray = seed, context: String = "LDC1-release\n") = JSONObject().put("release", b.b64()).put("sig", Crypto.sign(by, context.toByteArray() + b).b64()).toString()

    @Test fun onlyTheMakersReleasesOpen() {
        val good = AppRelease.open(signed(body()), keys)!!
        assertEquals("1.2.3" to 5L, good.version to good.code)
        val f = File.createTempFile("update", ""); f.writeBytes(data); assertTrue(good.matches(f))
        f.writeBytes(data.clone().also { it[9] = (it[9] + 1).toByte() }); assertFalse(good.matches(f))
        f.writeBytes(data + 1); assertFalse(good.matches(f)); f.delete()
        assertNull(AppRelease.open(signed(body(), Crypto.randomBytes(32)), keys), "another key")
        assertNull(AppRelease.open(signed(body(), context = ""), keys), "a signature made for something else")
        val swapped = JSONObject(signed(body())).put("release", body(code = 9).b64()).toString()
        assertNull(AppRelease.open(swapped, keys), "changed after signing")
        assertNull(AppRelease.open(signed(body()), AppRelease.KEYS), "the test key must not be trusted by the app")
        for (bad in listOf(body(product = "server"), body(version = "../1"), body(code = 0), "{}".toByteArray(), "x".toByteArray())) assertNull(AppRelease.open(signed(bad), keys))
        for (bad in listOf("", "{}", "[]", "{\"release\":1,\"sig\":2}")) assertNull(AppRelease.open(bad, keys))
    }

    /** With a server built to trust [seed]: a phone brings a version, another phone gets it. */
    @Test fun travelsByServer() {
        val bin = System.getenv("LOCKDOWN_SERVER_TESTKEY") ?: return println("skipped: no server")
        val dir = File.createTempFile("ldu", "").apply { delete(); mkdirs() }; val port = 18443
        val proc = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "$port", "-port", "18480", "-port80=false", "-discovery=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        val exec = Executors.newSingleThreadScheduledExecutor()
        try {
            repeat(100) { try { java.net.Socket("127.0.0.1", port).close(); return@repeat } catch (_: IOException) { Thread.sleep(100) } }
            val me = Identity.generate(); val store = MemStore(); val card = me.card("Sara", System.currentTimeMillis()); val ready = java.util.concurrent.CountDownLatch(1)
            val cur = object : ServerCursors { override fun cursor(serverId: String, kind: String) = 0L; override fun setCursor(serverId: String, kind: String, seq: Long) {} }
            val c = ServerClient(Engine(me, store, System::currentTimeMillis), store, cur, ServerInfo("127.0.0.1", port), { card }, System::currentTimeMillis, { exec.execute(it) }, { ms, b -> exec.schedule(b, ms, java.util.concurrent.TimeUnit.MILLISECONDS) }, object : ServerClient.Listener {
                override fun onReady(serverId: String, name: String, fp: String, keepDays: Int) = ready.countDown()
                override fun onPresence(online: Set<String>) {}
                override fun onNotice(code: String) {}
                override fun onClosed(code: String?, retry: Boolean) {}
            }).also { it.connect() }
            assertTrue(ready.await(20, java.util.concurrent.TimeUnit.SECONDS))
            val http = c.releases; val f = File(dir, "mine").apply { writeBytes(data) }
            assertNull(http.latest())
            val a = AppRelease.open(signed(body()), keys)!!
            assertEquals(0, http.offer(a))
            assertFailsWith<IOException> { http.files.put(a.sha256, f, 0) { it < 100_000 } } // the link breaks
            val have = generateSequence { Thread.sleep(200); http.offer(a) }.take(20).first { it > 0 }
            http.files.put(a.sha256, f, have) { true }
            assertNull(http.offer(a), "it has it now")
            val b = AppRelease.open(http.latest()!!, keys)!!; val got = File(dir, "got")
            got.writeBytes(data.copyOf(1000)) // continues what an earlier try left
            http.files.get(b.sha256, got, b.size) { true }
            assertTrue(b.matches(got))
        } finally { proc.destroy(); exec.shutdownNow(); dir.deleteRecursively() }
    }
}
