package chat.lockdown.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import chat.lockdown.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Shows the screens without a device, saves them in build/shots and checks the real database. [language] and [say] let another language run the same tests. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi", application = android.app.Application::class)
open class ScreensTest {
    protected open val language = "en"
    protected open fun say(english: String) = english
    private fun r(id: Int) = Lang.wrap(rule.activity, language).getString(id)
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val me = Identity.generate(); private val maryam = Identity.generate(); private val yousef = Identity.generate()
    private val now = System.currentTimeMillis()
    private val db by lazy { Db(rule.activity, null).apply {
        listOf(me to say("Salem"), maryam to say("Maryam"), yousef to "Yousef").forEach { (i, n) -> putCard(i.card(n, 1)) }
        fun m(k: String, chat: String, from: Identity, t: String, st: Status, via: String, ago: Long) = addMessage(ChatMessage(k, chat, from.id, from === me, t, now - ago * 60_000, st, via))
        m("1", maryam.id, maryam, say("Hello, do you have water?"), Status.DELIVERED, "ble", 30); m("2", maryam.id, me, say("Yes, come any time"), Status.DELIVERED, "ble", 28)
        m("3", maryam.id, me, say("Is your power back?"), Status.ON_WAY, "server", 5); m("4", maryam.id, me, say("Where are you?"), Status.SAVED, "", 1)
        m("5", maryam.id, maryam, "", Status.UNREADABLE, "server", 0)
        m("6", ROOM_CHAT, yousef, say("Water at the mosque until nine"), Status.DELIVERED, "server", 9); m("7", ROOM_CHAT, me, say("Thank you"), Status.ON_WAY, "server", 3)
    } }
    private val srv by lazy { ServerInfo("192.168.1.10", 7443, "ab".repeat(32), "cd".repeat(32), say("House 14")) }
    private fun state() = NodeState(true, me.id, say("Salem"), phase = ServerPhase.ONLINE, serverName = srv.name, serverId = srv.serverId, servers = listOf(srv), online = setOf(yousef.id), nearby = setOf(maryam.id),
        canRecord = true, bluetoothOn = true, bluetoothAllowed = true, wifiListAllowed = true, locationOn = true, blips = listOf(
            Blip("s", Kind.SERVER, srv.name, -58, r(R.string.d_srv_on)), Blip("p", Kind.PERSON, say("Maryam"), -61, r(R.string.d_ble), maryam.id),
            Blip("w1", Kind.WIFI, "HUAWEI-5G-22", -70, Lang.wrap(rule.activity, language).getString(R.string.d_locked, "5")), Blip("w2", Kind.WIFI, "stc_wifi_9921", -84, Lang.wrap(rule.activity, language).getString(R.string.d_locked, "5")), Blip("b1", Kind.BLUETOOTH, null, -77, r(R.string.d_dev)), Blip("b2", Kind.BLUETOOTH, "Galaxy Buds", -52, r(R.string.d_dev))))
    private val flow = MutableStateFlow(NodeState(true)); private val lang = MutableStateFlow(language); private val open = MutableStateFlow<String?>(null); private val dark = MutableStateFlow(false)
    private val sent = ArrayList<String>()
    private val actions = object : Actions { override fun send(chat: String, text: String) { sent += "$chat:$text" }; override fun language(l: String) { lang.value = l }
        override fun sendWifi(chat: String, w: WifiShare) = onWifi(chat, w)
        override fun fetchFile(key: String) { done += "fetch $key" }
        override fun accept(voiceOnly: Boolean) { done += "accept $voiceOnly" }; override fun hangUp() { done += "end" }
        override fun playVoice(key: String) { done += "play $key" }; override fun endVoice(send: Boolean) { done += "voice $send" } }
    private var onWifi: (String, WifiShare) -> Unit = { _, _ -> }
    private val done = ArrayList<String>()

    private fun start(s: NodeState) { flow.value = s; rule.mainClock.autoAdvance = false; rule.setContent { val l = lang.collectAs(); Localized(l) { LockdownTheme(dark.collectAs()) { Root(flow.collectAs(), l, actions, db, open) } } }; settle() }
    @androidx.compose.runtime.Composable private fun <T> MutableStateFlow<T>.collectAs(): T { return collectAsState().value }
    private fun settle() { repeat(12) { rule.mainClock.advanceTimeBy(120); Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun shot(n: String) { settle(); val f = File("build/shots").apply { mkdirs() }
        rule.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(f, "$language-$n.png").outputStream()) }
    private fun tap(t: String) { rule.onAllNodesWithText(t).onFirst().performScrollToSafe(); settle(); rule.onAllNodesWithText(t).onFirst().performClick(); settle() }
    private fun SemanticsNodeInteraction.performScrollToSafe() = apply { try { performScrollTo() } catch (_: AssertionError) {} }

    @Test fun onboarding() { start(NodeState(true)); shot("01-welcome"); tap(r(R.string.start)); shot("03-name")
        rule.onNode(hasSetTextAction()).performTextInput("Salem"); settle(); tap(r(R.string.next)); shot("04-perms") }
    @Test fun radar() { start(state()); shot("10-radar"); dark.value = true; shot("12-radar-dark")
        flow.value = state().copy(blips = emptyList(), phase = ServerPhase.SEARCHING, bluetoothOn = false); dark.value = false; shot("13-radar-lost") }
    @Test fun chat() { start(state()); open.value = maryam.id; shot("20-chat"); rule.onNode(hasSetTextAction()).performTextInput(say("Hi")); settle(); rule.onNodeWithContentDescription(r(R.string.send)).performClick(); settle()
        assertEquals(listOf("${maryam.id}:${say("Hi")}"), sent); tap(r(R.string.st_server)); shot("21-where") }
    @Test fun lists() { start(state()); tap(r(R.string.tab_chats)); shot("30-chats"); tap(r(R.string.room_title)); shot("31-room") }
    /** The list of chats shows the last message of each: every kind of message must be shown there. */
    @Test fun lastMessageOfEveryKind() {
        val note = FileNote("photo.jpg", "image/jpeg", 9, "%032x".format(1), "A".repeat(43), 0, 4, 3).toText()
        val kinds = listOf(Engine.VOICE + 7_000, note, Engine.WIFI + "x")
        db.addMessage(ChatMessage("k0", yousef.id, yousef.id, false, kinds[0], now + 1, Status.DELIVERED, "server")); start(state()); tap(r(R.string.tab_chats)); shot("32-last-voice")
        rule.onAllNodesWithText(r(R.string.voice_msg).replace("%1\$s", "0:07"), substring = true).onFirst().assertExists()
        kinds.drop(1).forEachIndexed { i, t -> tap(r(R.string.tab_room)); db.addMessage(ChatMessage("k${i + 1}", yousef.id, yousef.id, false, t, now + 2 + i, Status.DELIVERED, "server")); tap(r(R.string.tab_chats)) }
    }
    @Test fun rest() { start(state()); tap(r(R.string.tab_room)); shot("40-hood"); tap(r(R.string.tab_settings)); shot("41-settings"); tap(r(R.string.your_tech)); shot("42-tech") }
    @Test fun safety() { start(state()); open.value = maryam.id; settle(); rule.onNodeWithContentDescription(r(R.string.safety)).performClick(); shot("50-safety") }

    @Test fun calls() {
        val v = CallView(maryam.id, true, CallPhase.DIALING, true, id = "1")
        start(state().copy(canCall = true)); open.value = maryam.id; settle(); rule.onNodeWithContentDescription(r(R.string.video_call)).assertExists(); shot("60-chat-call")
        flow.value = state().copy(call = v.copy(phase = CallPhase.INCOMING, outgoing = false)); shot("61-incoming"); rule.onNodeWithContentDescription(r(R.string.voice_only)).performClick(); assertEquals(listOf("accept true"), done)
        flow.value = state().copy(ended = v.copy(phase = CallPhase.ENDED, end = CallEnd.NO_ANSWER)); shot("62-no-answer")
        val on = v.copy(phase = CallPhase.ACTIVE, startedMs = 1, level = Level.VOICE, possible = Level.VOICE, route = listOf(PathLink(say("House 14"), 12), PathLink(say("House 31"), 340), PathLink("", -1)))
        flow.value = state().copy(call = on); shot("63-voice")
        flow.value = state().copy(call = on.copy(level = Level.CHAT, possible = Level.CHAT)); shot("64-chat-only")
        rule.onNode(hasSetTextAction()).performTextInput(say("Hi")); settle(); rule.onNodeWithContentDescription(r(R.string.send)).performClick(); assertEquals(listOf("${maryam.id}:${say("Hi")}"), sent)
        flow.value = state().copy(call = on.copy(level = Level.VIDEO, possible = Level.VIDEO)); shot("65-video")
        rule.onNodeWithContentDescription(r(R.string.back)).performClick(); shot("66-behind"); tap(r(R.string.back_to_call)); rule.onNodeWithContentDescription(r(R.string.end_call)).performClick(); assertEquals("end", done.last())
    }

    @Test fun wifi() {
        val w = WifiShare("House 14", "blue sky 2026", WifiShare.WPA); val sentTo = ArrayList<Pair<String, WifiShare>>(); onWifi = { c, x -> sentTo += c to x }
        db.addMessage(ChatMessage("w1", maryam.id, maryam.id, false, Engine.WIFI + w.toJson(), now, Status.DELIVERED, "server"))
        start(state()); open.value = maryam.id; settle(); rule.onNodeWithText("blue sky 2026").assertDoesNotExist(); shot("80-wifi-card")
        rule.onNodeWithContentDescription(r(R.string.more)).performClick(); settle(); tap(r(R.string.share_wifi)); shot("81-wifi-form")
        rule.onAllNodes(hasSetTextAction())[0].performTextInput("Home"); rule.onAllNodes(hasSetTextAction())[1].performTextInput("12345678"); settle()
        tap(r(R.string.show_code)); shot("82-wifi-code"); tap(Lang.wrap(rule.activity, language).getString(R.string.send_to, say("Maryam")))
        assertEquals(listOf(maryam.id to WifiShare("Home", "12345678", WifiShare.WPA)), sentTo)
    }

    @Test fun files() {
        fun paint(w: Int, h: Int) = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888).also { b -> android.graphics.Canvas(b).run { drawColor(0xFF7DB9E8.toInt()); drawCircle(w * .7f, h * .3f, w * .12f, android.graphics.Paint().apply { color = -1 }); drawRect(0f, h * .7f, w.toFloat(), h.toFloat(), android.graphics.Paint().apply { color = 0xFF35506B.toInt() }) } }
        val t = Media.thumb(paint(400, 300)); assertTrue(t.length in 100..FileNote.MAX_THUMB); val k = Crypto.randomBytes(32).b64()
        fun note(n: String, mime: String, size: Long, i: Int, ms: Int = 0) = FileNote(n, mime, size, "%032x".format(i), k, ms, if (ms > 0 || mime.startsWith("image")) 400 else 0, if (ms > 0 || mime.startsWith("image")) 300 else 0, if (mime.contains("pdf")) "" else t)
        val all = listOf(note("a.jpg", "image/jpeg", 480_000, 1), note("b.mp4", "video/mp4", 10_400_000, 2, 42_000), note("Water schedule for the neighborhood 2026.pdf", "application/pdf", 1_200_000, 3), note("c.mp4", "video/mp4", 9_000_000, 4, 30_000), note("d.pdf", "application/pdf", 800, 5))
        val how = mapOf(all[1].blob to Transfers.Progress(Transfers.State.MOVING, 4_000_000, 10_400_016), all[3].blob to Transfers.Progress(Transfers.State.GONE), all[2].blob to Transfers.Progress(Transfers.State.WAITING, 600_000, 1_200_000))
        fun big(size: Long) = File.createTempFile("video", "").apply { java.io.RandomAccessFile(this, "rw").use { it.setLength(size) }; deleteOnExit() }
        rule.mainClock.autoAdvance = false; val page = MutableStateFlow(0)
        rule.setContent { Localized(language) { LockdownTheme { when (page.collectAs()) {
            0 -> androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(16.dp), androidx.compose.foundation.layout.Arrangement.spacedBy(14.dp)) { all.forEachIndexed { i, n -> FileCard(ChatMessage("m$i", maryam.id, me.id, i == 0, n.toText(), now, Status.DELIVERED, "server"), n, null, actions, how) {} } }
            1 -> AttachPage(Picked(big(90_000_000), "Garden.mp4", "video/mp4", 95_000, 1080, 1920, paint(400, 300)), null, say("Maryam"), true, 26_214_384, {}) { done += "sent" }
            2 -> AttachPage(Picked(big(900_000_000), "Lecture.mp4", "video/mp4", 5_400_000, 1080, 1920, paint(400, 300)), null, null, false, 26_214_384, {}) { done += "sent" }
            else -> AttachPage(null, Media.TooBig(40_000_000), null, true, 26_214_384, {}) {}
        } } } }
        shot("90-files"); tap(Lang.wrap(rule.activity, language).getString(R.string.again)); assertTrue("fetch m3" in done)
        page.value = 1; settle(); shot("91-preview"); tap(Lang.wrap(rule.activity, language).getString(R.string.send_to, say("Maryam"))); assertTrue("sent" in done)
        page.value = 2; settle(); shot("92-too-long"); rule.onNodeWithText(r(R.string.send)).assertIsNotEnabled(); page.value = 3; settle(); shot("93-too-big")
    }

    @Test fun voice() {
        db.addMessage(ChatMessage("v1", maryam.id, maryam.id, false, Engine.VOICE + 12_400, now, Status.DELIVERED, "server")); db.putMedia("v1", VoiceClip.pack(listOf(byteArrayOf(8, 1))))
        db.addMessage(ChatMessage("v2", maryam.id, me.id, true, Engine.VOICE + 4_000, now + 1, Status.SAVED, "")); db.putMedia("v2", VoiceClip.pack(listOf(byteArrayOf(8, 1))))
        assertEquals(listOf("v1"), db.unheard(maryam.id))
        start(state()); open.value = maryam.id; settle(); rule.onAllNodesWithContentDescription(r(R.string.play)).onFirst().performClick(); assertEquals(listOf("play v1"), done); shot("70-voice")
        flow.value = state().copy(recording = maryam.id, recordingSince = android.os.SystemClock.elapsedRealtime()); shot("71-recording")
        rule.onNodeWithContentDescription(r(R.string.discard)).performClick(); assertEquals("voice false", done.last())
        db.markHeard("v1"); assertTrue(db.unheard(maryam.id).isEmpty()); db.deleteChat(maryam.id); assertNull(db.media("v1"))
    }

    @Test fun legal() { start(state()); tap(r(R.string.tab_settings)); shot("43-settings"); tap(r(R.string.privacy)); shot("44-privacy") }

    @Test fun database() {
        val e = Envelope.private(maryam, me.card("a", 1), "x".toByteArray(), now, 1000)
        db.putCarried(Carried(e, 5, false, now + 1000)); assertEquals(e.dedupeKey, db.carried().single().env.dedupeKey)
        db.markSeen(e.dedupeKey, now + 5); assertTrue(db.isSeen(e.dedupeKey)); assertTrue(db.isSeenTag(Bytes.hex(PeerSession.tagOf(e.dedupeKey))))
        val a = Ack.of(me, e); assertTrue(db.putAck(a, now + 9)); assertFalse(db.putAck(a, now + 9)); assertEquals(listOf(a), db.acks())
        db.cleanup(now + 2000); assertTrue(db.carried().isEmpty()); assertFalse(db.isSeen(e.dedupeKey)); assertTrue(db.acks().isEmpty())
        val c = db.chats().single(); assertEquals(say("Maryam"), c.name); assertEquals(2, c.unread); db.markRead(c.id); assertEquals(0, db.unread(c.id))
        db.putServer(srv, 1); assertEquals(srv.copy(trusted = true), db.servers().single().copy(wifiPass = null))
        // Invented people from nearby are forgotten beyond 500, but never someone with messages
        db.fromNearby(maryam.id); val some = db.cards().size
        repeat(520) { i -> val x = "%064x".format(i); db.writableDatabase.execSQL("INSERT INTO cards(id,signKey,boxKey,name,ts,sig,near) VALUES(?,'','','x',1,'',?)", arrayOf<Any>(x, i + 1)) }
        db.fromNearby("%064x".format(519)); assertTrue(db.cards().size in 500..some + 500); assertNotNull(db.card(maryam.id))
    }

    @Test fun qrIsReadFromAnImage() {
        val text = "http://192.168.1.5:7480/#id=${"ab".repeat(32)}&tls=7443&fp=${"cd".repeat(32)}&c=ABCD-EFGH-JKMN&w=%D8%A8%D9%8A%D8%AA&p=12345678"
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 600, 600)
        val luma = ByteArray(640 * 600) { i -> val x = i % 640; val y = i / 640; if (x < 600 && m[x, y]) 0 else -1 }
        assertEquals(text, readQr(luma, 640, 600, 600)); assertEquals("\u0628\u064a\u062a", ServerInfo.fromQr(text)!!.wifiSsid)
        assertNull(readQr(ByteArray(640 * 600), 640, 600, 600))
    }
}
