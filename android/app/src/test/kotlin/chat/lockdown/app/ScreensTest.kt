package chat.lockdown.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import chat.lockdown.core.*
import kotlinx.coroutines.flow.MutableStateFlow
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
        bluetoothOn = true, bluetoothAllowed = true, wifiListAllowed = true, locationOn = true, blips = listOf(
            Blip("s", Kind.SERVER, srv.name, -58, r(R.string.d_srv_on)), Blip("p", Kind.PERSON, say("Maryam"), -61, r(R.string.d_ble), maryam.id),
            Blip("w1", Kind.WIFI, "HUAWEI-5G-22", -70, Lang.wrap(rule.activity, language).getString(R.string.d_locked, "5")), Blip("w2", Kind.WIFI, "stc_wifi_9921", -84, Lang.wrap(rule.activity, language).getString(R.string.d_locked, "5")), Blip("b1", Kind.BLUETOOTH, null, -77, r(R.string.d_dev)), Blip("b2", Kind.BLUETOOTH, "Galaxy Buds", -52, r(R.string.d_dev))))
    private val flow = MutableStateFlow(NodeState(true)); private val lang = MutableStateFlow(language); private val open = MutableStateFlow<String?>(null); private val dark = MutableStateFlow(false)
    private val sent = ArrayList<String>()
    private val actions = object : Actions { override fun send(chat: String, text: String) { sent += "$chat:$text" }; override fun language(l: String) { lang.value = l } }

    private fun start(s: NodeState) { flow.value = s; rule.mainClock.autoAdvance = false; rule.setContent { val l = lang.collectAs(); Localized(l) { LockdownTheme(dark.collectAs()) { Root(flow.collectAs(), l, actions, db, open) } } }; settle() }
    @androidx.compose.runtime.Composable private fun <T> MutableStateFlow<T>.collectAs(): T { return collectAsState().value }
    private fun settle() { repeat(12) { rule.mainClock.advanceTimeBy(120); Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun shot(n: String) { settle(); val f = File("build/shots").apply { mkdirs() }
        rule.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(f, "$language-$n.png").outputStream()) }
    private fun tap(t: String) { rule.onAllNodesWithText(t).onFirst().performScrollToSafe().performClick(); settle() }
    private fun SemanticsNodeInteraction.performScrollToSafe() = apply { try { performScrollTo() } catch (_: AssertionError) {} }

    @Test fun onboarding() { start(NodeState(true)); shot("01-welcome"); tap(r(R.string.start)); shot("03-name")
        rule.onNode(hasSetTextAction()).performTextInput("Salem"); settle(); tap(r(R.string.next)); shot("04-perms") }
    @Test fun radar() { start(state()); shot("10-radar"); dark.value = true; shot("12-radar-dark")
        flow.value = state().copy(blips = emptyList(), phase = ServerPhase.SEARCHING, bluetoothOn = false); dark.value = false; shot("13-radar-lost") }
    @Test fun chat() { start(state()); open.value = maryam.id; shot("20-chat"); rule.onNode(hasSetTextAction()).performTextInput(say("Hi")); settle(); rule.onNodeWithContentDescription(r(R.string.send)).performClick(); settle()
        assertEquals(listOf("${maryam.id}:${say("Hi")}"), sent); tap(r(R.string.st_server)); shot("21-where") }
    @Test fun lists() { start(state()); tap(r(R.string.tab_chats)); shot("30-chats"); tap(r(R.string.room_title)); shot("31-room") }
    @Test fun rest() { start(state()); tap(r(R.string.tab_room)); shot("40-hood"); tap(r(R.string.tab_settings)); shot("41-settings"); tap(r(R.string.your_tech)); shot("42-tech") }
    @Test fun safety() { start(state()); open.value = maryam.id; settle(); rule.onNodeWithContentDescription(r(R.string.safety)).performClick(); shot("50-safety") }

    @Test fun legal() { start(state()); tap(r(R.string.tab_settings)); shot("43-settings"); tap(r(R.string.privacy)); shot("44-privacy") }

    @Test fun database() {
        val e = Envelope.private(maryam, me.card("a", 1), "x".toByteArray(), now, 1000)
        db.putCarried(Carried(e, 5, false, now + 1000)); assertEquals(e.dedupeKey, db.carried().single().env.dedupeKey)
        db.markSeen(e.dedupeKey, now + 5); assertTrue(db.isSeen(e.dedupeKey)); assertTrue(db.isSeenTag(Bytes.hex(PeerSession.tagOf(e.dedupeKey))))
        val a = Ack.of(me, e); assertTrue(db.putAck(a, now + 9)); assertFalse(db.putAck(a, now + 9)); assertEquals(listOf(a), db.acks())
        db.cleanup(now + 2000); assertTrue(db.carried().isEmpty()); assertFalse(db.isSeen(e.dedupeKey)); assertTrue(db.acks().isEmpty())
        val c = db.chats().single(); assertEquals(say("Maryam"), c.name); assertEquals(2, c.unread); db.markRead(c.id); assertEquals(0, db.unread(c.id))
        db.putServer(srv, 1); assertEquals(srv, db.servers().single().copy(wifiPass = null))
    }

    @Test fun qrIsReadFromAnImage() {
        val text = "http://192.168.1.5:7480/#id=${"ab".repeat(32)}&tls=7443&fp=${"cd".repeat(32)}&c=ABCD-EFGH-JKMN&w=%D8%A8%D9%8A%D8%AA&p=12345678"
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 600, 600)
        val luma = ByteArray(640 * 600) { i -> val x = i % 640; val y = i / 640; if (x < 600 && m[x, y]) 0 else -1 }
        assertEquals(text, readQr(luma, 640, 600, 600)); assertEquals("\u0628\u064a\u062a", ServerInfo.fromQr(text)!!.wifiSsid)
        assertNull(readQr(ByteArray(640 * 600), 640, 600, 600))
    }
}
