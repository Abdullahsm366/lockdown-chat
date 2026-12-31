package chat.lockdown.app

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import chat.lockdown.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File

/** What this phone keeps lies encrypted, also after an update from a version that kept it open. */
@RunWith(AndroidJUnit4::class)
class StoreTest {
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val node by lazy { Node.of(c) }
    private fun loaded() { val end = System.currentTimeMillis() + 90_000; while (!node.state.value.loaded && System.currentTimeMillis() < end) Thread.sleep(100); assertTrue(node.state.value.loaded) }
    /** Looks for [words] in every file of the app, the parts that SQLite writes first included. */
    private fun find(words: List<String>) = c.dataDir.walk().filter { it.isFile && !it.path.contains("/code_cache/") && !it.path.contains("/lib/") }.flatMap { f -> val t = String(f.readBytes(), Charsets.ISO_8859_1); words.filter { w -> String(w.toByteArray(), Charsets.ISO_8859_1) in t }.map { "${f.name}: $it" } }.toList()

    @Test fun nothingLiesOpen() {
        loaded(); val word = "a very secret sentence ${System.nanoTime()}"; val id = "ab".repeat(32)
        node.db.addMessage(ChatMessage("secret", id, id, false, word, 1, Status.DELIVERED, "server")); node.db.logCall("secret", id, true, false, 1, 1)
        assertEquals(word, node.db.message("secret")!!.text); assertTrue(node.state.value.sealed)
        assertEquals(emptyList<String>(), find(listOf(word, "SQLite format 3", "CREATE TABLE", id)))
        node.db.deleteChat(id); node.db.forgetCalls("secret")
        assertFalse(c.getDatabasePath("lockdown.db").exists()); assertTrue(c.getDatabasePath("store.db").length() > 0)
    }

    /** Runs after an update, with -e messages N: how many the earlier version held, and -e me ID. */
    @Test fun everythingCameAlong() {
        val a = InstrumentationRegistry.getArguments(); assumeTrue(a.getString("messages") != null); val t = System.currentTimeMillis(); loaded()
        println("STORE loaded after ${System.currentTimeMillis() - t} ms, version ${BuildConfig.VERSION_NAME}")
        val all = node.db.chats().flatMap { node.db.messages(it.id) }
        assertEquals(a.getString("messages")!!.toInt(), all.size); assertEquals(a.getString("me"), node.state.value.myId); assertTrue(node.state.value.sealed)
        val end = System.currentTimeMillis() + 20_000; val dir = File(c.filesDir, "files"); while (dir.list()!!.any { !it.endsWith(".enc") } && System.currentTimeMillis() < end) Thread.sleep(100)
        assertTrue(dir.list()!!.joinToString(), dir.list()!!.all { it.endsWith(".enc") })
        val notes = all.mapNotNull { FileNote.fromText(it.text) }; assertTrue(notes.isNotEmpty()); notes.forEach { assertNotNull(Media.read(node.shelf.bytes(it)!!, 400)) }
        val sounds = all.filter { Engine.voiceMs(it.text) != null }; assertTrue(sounds.isNotEmpty()); sounds.forEach { assertNotNull(VoiceClip.unpack(node.db.media(it.key)!!)) }
        assertTrue(node.db.servers().isNotEmpty()); node.db.chats().forEach { assertEquals(Reach.OPEN, node.db.reach(it.id)) }
        assertFalse(c.getDatabasePath("lockdown.db").exists()); assertEquals(emptyList<String>(), find(listOf("SQLite format 3", all.first { it.text.startsWith("\u0001").not() }.text)))
        println("STORE ${all.size} messages, ${notes.size} files, ${sounds.size} recordings")
    }
}
