package chat.lockdown.app

import android.graphics.Bitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import chat.lockdown.core.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith

/**
 * The whole app on a phone against a real server, with a partner that answers calls and sends everything back.
 * Runs only with: -e server HOST:PORT -e partner NAME
 */
@RunWith(AndroidJUnit4::class)
class DeviceTest {
    private val args = InstrumentationRegistry.getArguments()
    private val c = InstrumentationRegistry.getInstrumentation().targetContext
    private val node by lazy { Node.of(c) }
    private fun await(what: String, seconds: Int = 60, ok: () -> Boolean) { val end = System.currentTimeMillis() + seconds * 1000; while (System.currentTimeMillis() < end) { if (ok()) return; Thread.sleep(200) }; fail("did not happen: $what (${node.state.value.phase} ${node.state.value.problem?.let(c::getString)})") }
    private fun partner(): String {
        assumeTrue(args.getString("server") != null)
        val (host, port) = args.getString("server")!!.split(':')
        await("started") { node.state.value.loaded }
        if (node.state.value.myName == null) node.setName("Salem")
        await("named") { node.state.value.myName != null }
        node.start(); if (node.state.value.phase != ServerPhase.ONLINE) node.connect(ServerInfo(host, port.toInt()))
        val t0 = System.currentTimeMillis(); var last = ""
        await("online") { node.state.value.run { "$phase ${problem?.let(c::getString)}" }.let { if (it != last) { last = it; println("DEVICE ${System.currentTimeMillis() - t0} ms $it") } }; node.state.value.phase == ServerPhase.ONLINE }
        await("partner is there") { node.db.cards().any { it.name == args.getString("partner") && it.id in node.state.value.online } }
        return node.db.cards().last { it.name == args.getString("partner") && it.id in node.state.value.online }.id
    }

    @Test fun pictureGoesAndComesBack() {
        val id = partner(); val before = node.db.messages(id).size
        val f = java.io.File(java.io.File(c.cacheDir, "new").apply { mkdirs() }, "g.jpg")
        Bitmap.createBitmap(2000, 1500, Bitmap.Config.ARGB_8888).run { eraseColor(-0x7f3301); f.outputStream().use { compress(Bitmap.CompressFormat.JPEG, 90, it) } }
        node.sendFile(id, Media.take(c, androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".files", f), false, node.maxFile))
        await("sent and received") { node.db.messages(id).drop(before).any { it.mine && it.text.startsWith(Engine.FILE) && it.status == Status.DELIVERED } }
        await("comes back") { node.db.messages(id).drop(before).any { !it.mine && it.text.startsWith(Engine.FILE) } }
        val n = FileNote.fromText(node.db.messages(id).last { !it.mine && it.text.startsWith(Engine.FILE) }.text)!!
        await("downloads by itself") { node.shelf.has(n) }
        assertNotNull(Media.read(node.shelf.bytes(n)!!, 400)); assertTrue("nothing lies open", java.io.File(c.filesDir, "files").list()!!.all { it.endsWith(".enc") }); println("DEVICE picture ${n.name} ${n.size} bytes")
    }

    @Test fun voiceMessageFromTheMicrophone() {
        val id = partner(); val before = node.db.messages(id).size
        await("may record") { node.state.value.canRecord }
        node.recordVoice(id); await("records") { node.state.value.recordingSince > 0 }; Thread.sleep(3000); node.endVoice(true)
        await("sent and received") { node.db.messages(id).drop(before).any { it.mine && Engine.voiceMs(it.text) != null && it.status == Status.DELIVERED } }
        await("comes back") { node.db.messages(id).drop(before).any { !it.mine && Engine.voiceMs(it.text) != null } }
        val m = node.db.messages(id).last { !it.mine && Engine.voiceMs(it.text) != null }
        node.playVoice(m.key); await("plays") { (node.player.now.value?.ms ?: 0) > 500 }; await("ends") { node.player.now.value == null }
        println("DEVICE voice ${Engine.voiceMs(m.text)} ms, ${node.db.media(m.key)!!.size} bytes")
    }

    @Test fun callStartsAndEnds() {
        val id = partner(); await("may call") { node.state.value.canCall }
        node.call(id, false); await("answered") { node.state.value.call?.phase == CallPhase.ACTIVE }
        val levels = ArrayList<Level>(); repeat(100) { node.state.value.call?.level?.let { l -> if (levels.lastOrNull() != l) levels += l }; Thread.sleep(200) }
        println("DEVICE call levels $levels"); assertTrue("had sound", Level.VOICE in levels)
        node.hangUp(); await("over") { node.state.value.call == null }
    }
}
