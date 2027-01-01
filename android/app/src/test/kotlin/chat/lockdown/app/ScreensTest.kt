package chat.lockdown.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import chat.lockdown.core.*
import chat.lockdown.links.radio.CarrierState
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
    /** The same database without encryption, for which this computer has no library. [Vault] is tested on a device. */
    private fun plainDb(name: String?) = Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(rule.activity).name(name).callback(cb).build()) }
    private val db by lazy { plainDb(null).apply {
        listOf(me to say("Salem"), maryam to say("Maryam"), yousef to "Yousef").forEach { (i, n) -> putCard(i.card(n, 1)) }
        fun m(k: String, chat: String, from: Identity, t: String, st: Status, via: String, ago: Long) = addMessage(ChatMessage(k, chat, from.id, from === me, t, now - ago * 60_000, st, via))
        m("1", maryam.id, maryam, say("Hello, do you have water?"), Status.DELIVERED, "ble", 30); m("2", maryam.id, me, say("Yes, come any time"), Status.DELIVERED, "ble", 28)
        m("3", maryam.id, me, say("Is your power back?"), Status.ON_WAY, "server", 5); m("4", maryam.id, me, say("Where are you?"), Status.SAVED, "", 1)
        m("5", maryam.id, maryam, "", Status.UNREADABLE, "server", 0)
        m("6", ROOM_CHAT, yousef, say("Water at the mosque until nine"), Status.DELIVERED, "server", 9); m("7", ROOM_CHAT, me, say("Thank you"), Status.ON_WAY, "server", 3)
    } }
    private val srv by lazy { ServerInfo("192.168.1.10", 7443, "ab".repeat(32), "cd".repeat(32), say("House 14")) }
    private fun state() = NodeState(true, me.id, say("Salem"), phase = ServerPhase.ONLINE, serverName = srv.name, serverId = srv.serverId, servers = listOf(srv), online = setOf(yousef.id), nearby = setOf(maryam.id),
        canRecord = true, bluetoothOn = true, bluetoothAllowed = true, wifiListAllowed = true, locationOn = true, wifiOn = true, blips = listOf(
            Blip("s", Kind.SERVER, srv.name, -58, r(R.string.d_srv_on)), Blip("p", Kind.PERSON, say("Maryam"), -61, r(R.string.d_ble), maryam.id),
            Blip("w1", Kind.WIFI, "HUAWEI-5G-22", -70, Lang.wrap(rule.activity, language).getString(R.string.d_locked, "5")), Blip("w2", Kind.WIFI, "stc_wifi_9921", -84, Lang.wrap(rule.activity, language).getString(R.string.d_locked, "5")), Blip("b1", Kind.BLUETOOTH, null, -77, r(R.string.d_dev)), Blip("b2", Kind.BLUETOOTH, "Galaxy Buds", -52, r(R.string.d_dev))))
    private val flow = MutableStateFlow(NodeState(true)); private val lang = MutableStateFlow(language); private val open = MutableStateFlow<String?>(null); private val dark = MutableStateFlow(false)
    private val sent = ArrayList<String>()
    private val actions = object : Actions { override fun acceptPerson(id: String) { done += "accept person"; db.accept(id); again() }; override fun refuse(id: String) { done += "refuse"; db.refuse(id); again() }; override fun block(id: String, on: Boolean) { db.setBlocked(id, on); again() }
        override fun undoRefusal(id: String) { db.undoRefusal(id); again() }; override fun requestsSeen() { db.lost = 0 }; override fun forgetCalls(id: String?) { db.forgetCalls(id); again() }; override fun openTo(v: OpenTo) { done += "$v" }; override fun hidden(on: Boolean) { done += "hidden $on" }; override fun answerServer(yes: Boolean) { done += "server $yes" }
 override fun send(chat: String, text: String) { sent += "$chat:$text" }; override fun language(l: String) { lang.value = l }
        override fun connect(s: ServerInfo) = onConnect(s)
        override fun covered() = covered
        override fun read(chat: String) { seen += chat; db.markRead(chat) }
        override fun link(needs: List<String>, go: (Links) -> Unit) { done += "link ${needs.size}" }
        override fun touchPhones(on: Boolean) { done += "touch $on" }
        override fun sendWifi(chat: String, w: WifiShare) = onWifi(chat, w)
        override fun takeUpdate() { done += "update" }
        override fun fetchFile(key: String) { done += "fetch $key" }
        override fun pause(on: Boolean) { done += "pause $on"; flow.value = flow.value.copy(paused = on, phase = if (on) ServerPhase.OFF else ServerPhase.SEARCHING) }
        override fun serverWay(on: Boolean) { done += "server $on" }; override fun onlyWay(via: String?) { done += "only $via" }
        override fun call(id: String, video: Boolean) { done += "call $id $video" }
        override fun accept(voiceOnly: Boolean) { done += "accept $voiceOnly" }; override fun hangUp() { done += "end" }
        override fun playVoice(key: String) { done += "play $key" }; override fun endVoice(send: Boolean) { done += "voice $send" } }
    private fun again() { flow.value = flow.value.copy(revision = flow.value.revision + 1) }
    private var onConnect: (ServerInfo) -> Unit = {}
    private var onWifi: (String, WifiShare) -> Unit = { _, _ -> }
    private val done = ArrayList<String>(); private val seen = ArrayList<String>(); private var covered = false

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

    /** With the phone's Wi-Fi off the radar says so. With every way over Wi-Fi turned off in the app it has nothing to say about it. */
    @Test fun radarWithoutWifi() {
        start(state().copy(wifiOn = false)); rule.onNodeWithText(r(R.string.cs_wifi)).assertExists(); shot("14-radar-wifi-off")
        flow.value = state().copy(wifiOn = false, serverOn = false); settle(); rule.onNodeWithText(r(R.string.cs_wifi)).assertDoesNotExist()
    }
    @Test fun servers() {
        val id = "12".repeat(32); val fp = "34".repeat(32); val name = say("House 14"); val joined = ArrayList<ServerInfo>(); onConnect = { joined += it }
        val new = NearServer(id.take(8), id, name, listOf("192.168.8.125", "192.168.137.1"), 7443, fp, "code", Trust.SIGNED, -58, twin = true)
        fun blip(s: NearServer) = Blip(s.key, Kind.SERVER, s.name, s.rssi, serverLine(s, r(serverWord(s, false))), server = s)
        val s = state().copy(phase = ServerPhase.NONE, servers = emptyList(), serverId = null, nearbyServers = listOf(new), blips = listOf(blip(new)))
        start(s); shot("80-server-radar"); rule.onAllNodesWithText(name).onLast().performClick(); settle(); settle(); rule.onNodeWithText(r(R.string.srv_twin)).assertExists()
        rule.onNodeWithText(new.check!!, substring = true).assertExists()
        rule.onNodeWithText(r(R.string.join)).assertIsNotEnabled(); rule.onNode(hasSetTextAction()).performTextInput("abcd-efgh-jklm"); settle(); rule.onNodeWithText(r(R.string.join)).performClick(); settle()
        assertEquals(listOf(ServerInfo("192.168.8.125", 7443, id, fp, name, "ABCDEFGHJKLM")), joined)
        val moved = new.copy(changed = true, twin = false); flow.value = s.copy(nearbyServers = listOf(moved)); shot("82-server-hood"); tap(r(R.string.connect)); settle(); 
        rule.onNodeWithText(r(R.string.srv_changed)).assertExists(); rule.onAllNodesWithText(r(R.string.join)).assertCountEquals(0)
        val far = NearServer("12121212", null, name, listOf("192.168.137.1"), 7443, null, "open", Trust.HINT, -70); flow.value = s.copy(nearbyServers = listOf(far)); shot("84-server-far")
        rule.onNodeWithText(r(R.string.srv_ble_only), substring = true).assertExists(); tap(r(R.string.connect)); settle(); rule.onNodeWithText(r(R.string.srv_far)).assertExists()
    }
    /** A sheet is a window of its own and is not in the pictures, so its content is drawn here by itself. */
    @Test fun serverDetails() {
        val id = "12".repeat(32); val x = NearServer("12121212", id, say("House 14"), listOf("192.168.8.125", "192.168.137.1"), 7443, "34".repeat(32), "code", Trust.SIGNED, -58, twin = true)
        rule.mainClock.autoAdvance = false
        rule.setContent { Localized(language) { LockdownTheme(false) { androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(20.dp), androidx.compose.foundation.layout.Arrangement.spacedBy(12.dp)) {
            ServerDetails(x, state().copy(servers = emptyList(), phase = ServerPhase.NONE), actions, {}, {}); androidx.compose.material3.HorizontalDivider()
            ServerDetails(x.copy(id = null, trust = Trust.HINT, twin = false, hosts = listOf("192.168.137.1")), state(), actions, {}, {}); androidx.compose.material3.HorizontalDivider()
            ServerDetails(x.copy(changed = true, twin = false), state(), actions, {}, {}) } } } }
        shot("85-server-details")
    }
    @Test fun chat() { start(state()); open.value = maryam.id; shot("20-chat"); rule.onNode(hasSetTextAction()).performTextInput(say("Hi")); settle(); rule.onNodeWithContentDescription(r(R.string.send)).performClick(); settle()
        assertEquals(listOf("${maryam.id}:${say("Hi")}"), sent); tap(r(R.string.st_server)); shot("21-where") }
    /** A chat left open behind another app is not being read, so what comes then stays unread and keeps its notice. */
    @Test fun readOnlyOnScreen() {
        fun come(k: String, chat: String) { db.addMessage(ChatMessage(k, chat, maryam.id, false, say("Hi"), now, Status.DELIVERED, "server")); again(); settle() }
        for (chat in listOf(maryam.id, ROOM_CHAT)) {
            if (chat == maryam.id) { start(state()); open.value = chat; settle() } else { rule.onNodeWithContentDescription(r(R.string.back)).performClick(); settle(); tap(r(R.string.tab_chats)); tap(r(R.string.room_title)) }
            assertEquals(0, db.unread(chat))
            rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED); seen.clear()
            come("away-$chat", chat); assertEquals(1, db.unread(chat)); assertEquals(emptyList<String>(), seen)
            rule.activityRule.scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED); settle(); assertEquals(0, db.unread(chat))
            come("here-$chat", chat); assertEquals(0, db.unread(chat))
            covered = true; come("locked-$chat", chat); assertEquals(1, db.unread(chat)); covered = false; settle(); assertEquals(0, db.unread(chat))
        }
    }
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
    @Test fun update() {
        val u = UpdateView("0.3.0", say("Push to talk, and faster file sending."), 16_300_000, UpdatePhase.FOUND)
        start(state().copy(update = u)); shot("70-update-radar"); tap(r(R.string.tab_settings)); shot("71-update")
        rule.onNodeWithText(r(R.string.up_get).substringBefore("%").trim(), substring = true).performClick(); assertEquals(listOf("update"), done)
        flow.value = state().copy(update = u.copy(phase = UpdatePhase.MOVING, done = 6_000_000)); shot("72-update-moving")
        flow.value = state().copy(update = u.copy(phase = UpdatePhase.READY, problem = R.string.up_allow)); shot("73-update-allow")
        rule.onNodeWithText(r(R.string.up_open_settings)).assertExists()
    }
    @Test fun safety() { start(state()); open.value = maryam.id; settle(); rule.onNodeWithContentDescription(r(R.string.safety)).performClick(); shot("50-safety") }

    /** Two phones with Bluetooth between them and no server: no call is offered that cannot begin, and push to talk is. */
    @Test fun callWithoutServer() {
        val alone = state().copy(canCall = true, phase = ServerPhase.SEARCHING, online = emptySet())
        fun lightTop() = androidx.core.view.WindowCompat.getInsetsController(rule.activity.window, rule.activity.window.decorView).isAppearanceLightStatusBars
        start(alone); open.value = maryam.id; settle(); assertTrue("dark signs on a light page", lightTop())
        rule.onNodeWithContentDescription(r(R.string.voice_call)).performClick(); shot("68-no-call-direct")
        assertTrue(done.none { it.startsWith("call") })
        rule.onNodeWithText(r(R.string.nocall)).assertExists(); rule.onNodeWithText(r(R.string.nocall_try)).assertDoesNotExist()
        rule.onNodeWithText(r(R.string.ptt_title)).performClick(); settle(); rule.onNodeWithText(r(R.string.nocall)).assertDoesNotExist(); rule.onNodeWithContentDescription(r(R.string.ptt_keyboard)).assertExists(); shot("68-talk-instead")
        // My phone is on a server and theirs is not. The server may be late with the news, so a try stays possible
        flow.value = alone.copy(phase = ServerPhase.ONLINE); settle(); rule.onNodeWithContentDescription(r(R.string.video_call)).performClick(); shot("68-no-call-theirs")
        rule.onNodeWithText(r(R.string.nocall_try)).performClick(); settle(); assertTrue("call ${maryam.id} true" in done)
        // Both are there: the call begins at once
        done.clear(); flow.value = alone.copy(phase = ServerPhase.ONLINE, online = setOf(maryam.id)); settle(); rule.onNodeWithContentDescription(r(R.string.voice_call)).performClick(); settle(); assertEquals(listOf("call ${maryam.id} false"), done.filter { it.startsWith("call") })
        // It failed all the same: the page says which phone is missing, and leads to push to talk
        flow.value = alone.copy(ended = CallView(maryam.id, true, CallPhase.ENDED, false, end = CallEnd.OFFLINE)); shot("68-failed"); assertFalse("light signs on a dark page", lightTop())
        rule.onNodeWithContentDescription(r(R.string.call_again)).assertDoesNotExist()
        rule.onNodeWithContentDescription(r(R.string.ptt_title)).performClick(); flow.value = alone; settle(); rule.onNodeWithContentDescription(r(R.string.ptt_keyboard)).assertExists()
    }

    @Test fun stopAll() {
        start(state().copy(canCall = true)); shot("110-radar")
        rule.onNodeWithText(r(R.string.stop_all)).performClick(); shot("111-stop-question"); assertTrue("asks first", "pause true" !in done)
        rule.onNodeWithText(r(R.string.cancel)).performClick(); settle(); assertFalse(flow.value.paused)
        rule.onNodeWithText(r(R.string.stop_all)).performClick(); settle(); rule.onAllNodesWithText(r(R.string.stop_all)).onLast().performClick(); settle(); assertTrue("pause true" in done)
        flow.value = flow.value.copy(online = emptySet(), nearby = emptySet(), blips = emptyList()); shot("112-stopped"); rule.onNodeWithText(r(R.string.stop_all)).assertDoesNotExist()
        // Reading and writing go on, a call says why it cannot start
        open.value = maryam.id; settle(); rule.onNodeWithText(r(R.string.stopped)).assertExists(); rule.onNodeWithContentDescription(r(R.string.voice_call)).performClick(); shot("113-stopped-chat"); rule.onNodeWithText(r(R.string.nocall_stopped)).assertExists()
        rule.onAllNodesWithText(r(R.string.turn_on)).onFirst().performClick(); settle(); assertTrue("pause false" in done); rule.onNodeWithText(r(R.string.stopped)).assertDoesNotExist()
        // The notice's button leads to the same question, and not to a chat
        open.value = Notices.STOP; settle(); rule.onNodeWithText(r(R.string.stop_q)).assertExists(); assertNull(open.value)
    }
    @Test fun stoppedRequest() {
        start(state().copy(paused = true, phase = ServerPhase.OFF)); tap(r(R.string.help_list)); tap(r(R.string.help_ask)); tap(r(R.string.k_rescue)); rule.onNodeWithText(r(R.string.help_publish)).assertDoesNotExist(); shot("114-stopped-request")
        rule.onNodeWithText(r(R.string.on_publish)).performClick(); settle(); assertTrue("pause false" in done)
    }
    @Test fun chooseWay() {
        val direct = Way(chat.lockdown.links.Via.WIFI_DIRECT, CarrierState.ON, true)
        val ways = LinksView(ways = listOf(Way(chat.lockdown.links.Via.LAN), direct), peers = mapOf(yousef.id to listOf(chat.lockdown.links.Via.WIFI_DIRECT)))
        start(state().copy(links = ways, nearby = setOf(maryam.id, yousef.id), overBle = setOf(maryam.id))); tap(r(R.string.tab_settings)); shot("115-settings"); tap(r(R.string.your_tech)); shot("116-ways")
        rule.onNodeWithText(r(R.string.way_with).replace("%1\$s", "\u2068Yousef\u2069")).assertExists()
        rule.onNodeWithContentDescription(r(R.string.way_only) + ": " + r(R.string.w_direct)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle(); assertTrue("only ${chat.lockdown.links.Via.WIFI_DIRECT}" in done)
        flow.value = state().copy(serverOn = false, visible = false, phase = ServerPhase.OFF, nearby = emptySet(), online = emptySet(), links = LinksView(ways = listOf(Way(chat.lockdown.links.Via.LAN), direct))); shot("117-only-direct")
        rule.onNodeWithContentDescription(r(R.string.way_only) + ": " + r(R.string.w_direct)).assertDoesNotExist(); rule.onNodeWithText(r(R.string.ways_usual)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle(); assertTrue("only null" in done)
        rule.onNodeWithContentDescription(r(R.string.back)).performClick(); flow.value = flow.value.copy(links = LinksView()); settle(); rule.onNodeWithText(r(R.string.no_way_sign)).assertExists()
    }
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
        // The list of chats once crashed when the last message was a recording
        db.addMessage(ChatMessage("v3", yousef.id, yousef.id, false, Engine.VOICE + 4_000, now + 2, Status.DELIVERED, "server"))
        start(state()); tap(r(R.string.tab_chats)); shot("69-voice-in-list"); open.value = maryam.id; settle(); rule.onAllNodesWithContentDescription(r(R.string.play)).onFirst().performClick(); assertEquals(listOf("play v1"), done); shot("70-voice")
        rule.onNodeWithContentDescription(r(R.string.ptt_title)).performClick(); shot("71-talk"); rule.onNodeWithContentDescription(r(R.string.ptt_keyboard)).performClick(); settle(); rule.onNode(hasSetTextAction()).assertExists()
        db.markHeard("v1"); assertTrue(db.unheard(maryam.id).isEmpty()); db.deleteChat(maryam.id); assertNull(db.media("v1"))
    }

    @Test fun ways() {
        val ways = listOf(Way("lan", CarrierState.ON, true), Way("wifi-direct", CarrierState.NO_PERMISSION, true), Way("bt-classic"), Way("bt-long-range", CarrierState.RADIO_OFF, true), Way("wifi-aware", CarrierState.NO_HARDWARE))
        fun with(l: LinksView) = state().copy(links = l.copy(ways = ways))
        start(with(LinksView())); tap(r(R.string.tab_settings)); tap(r(R.string.your_tech)); shot("100-ways")
        tap(r(R.string.cs_none)); assertTrue(done.isEmpty()); tap(r(R.string.w_classic)); assertEquals(1, done.size)
        flow.value = state().copy(links = LinksView(ways.map { if (it.via == "bt-classic") Way(it.via, CarrierState.ON, true) else it }, seen = listOf(Found("00:11", "Galaxy A55", 0), Found("00:12", "Pixel 8", 0, Found.Call.TRYING), Found("00:13", "Redmi 13", 0, Found.Call.REFUSED), Found("00:14", "Moto G", 0, Found.Call.LINKED)))); settle(); tap("Galaxy A55"); assertEquals(2, done.size); listOf(R.string.classic_trying, R.string.classic_refused, R.string.classic_linked).forEach { rule.onNodeWithText(r(it)).assertExists() }; shot("99-classic")
        flow.value = with(LinksView()); tap(r(R.string.more_ways)); shot("101-more")
        fun visit(title: Int, vararg shots: Pair<String, LinksView>) { tap(r(title)); shots.forEach { (n, l) -> flow.value = with(l); shot(n) }; rule.onNodeWithContentDescription(r(R.string.back)).performClick(); settle() }
        val net = LinksView(hotspot = CarrierState.ON, network = WifiShare("AndroidShare_5521", "k7pq2mzx9wtd", WifiShare.WPA), guests = 2)
        visit(R.string.hotspot, "102-hotspot" to LinksView(), "103-hotspot-open" to net, "104-hotspot-failed" to LinksView(hotspot = CarrierState.FAILED))
        visit(R.string.touch, "105-touch" to LinksView(nfc = CarrierState.ON), "106-touching" to LinksView(nfc = CarrierState.ON, touching = true), "107-touched" to LinksView(nfc = CarrierState.ON, touched = true), "108-no-nfc" to LinksView(nfc = CarrierState.NO_HARDWARE))
        assertTrue("touch true" in done); assertEquals("touch false", done.last())
        visit(R.string.hand, "109-hand" to LinksView())
        visit(R.string.sound, "110-sound" to LinksView(), "111-sound-on" to LinksView(sound = true))
        visit(R.string.w_lora, "112-lora" to LinksView(found = listOf(Found("bt:1", "Meshtastic_a1f2", -58), Found("bt:2", "Meshtastic_07c9", -88))), "113-lora-on" to LinksView(lora = Attached("Meshtastic_a1f2", "bt", true)), "114-lora-region" to LinksView(lora = Attached("Meshtastic_a1f2", "bt", noRegion = true)))
        visit(R.string.walkie, "115-walkie" to LinksView(), "116-walkie-on" to LinksView(radio = Attached("HZ1ABC", "cable", true)))
    }
    @Test fun slowChat() {
        start(state().copy(phase = ServerPhase.SEARCHING, nearby = emptySet(), online = emptySet(), canCall = true, links = LinksView(slow = listOf("lora"))))
        db.addMessage(ChatMessage("l1", maryam.id, maryam.id, false, say("Thank you"), now, Status.DELIVERED, "lora"))
        open.value = maryam.id; settle(); shot("120-slow-chat")
        rule.onNodeWithContentDescription(r(R.string.more)).assertDoesNotExist(); rule.onNodeWithContentDescription(r(R.string.voice_call)).assertDoesNotExist()
        rule.onNodeWithText(Lang.wrap(rule.activity, language).getString(R.string.st_slow, r(R.string.w_lora))).assertExists()
        flow.value = flow.value.copy(links = LinksView(peers = mapOf(maryam.id to listOf("wifi-direct"))), nearby = setOf(maryam.id)); settle(); rule.onNodeWithText(r(R.string.reach_near)).assertExists(); rule.onNodeWithContentDescription(r(R.string.more)).assertExists()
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
        assertEquals(srv.fp, db.keptFp(srv.serverId!!)); assertNull(db.keptFp("ab")); assertTrue(db.vouched(yousef.id)); db.fromNearby(yousef.id); assertFalse(db.vouched(yousef.id)); db.putCard(yousef.card("Yousef", 1)); assertTrue(db.vouched(yousef.id)); assertFalse(db.vouched("ab"))
        // Invented people from nearby are forgotten beyond 500, but never someone with messages
        db.fromNearby(maryam.id); val some = db.cards().size
        repeat(520) { i -> val x = "%064x".format(i); db.putCard(Card(Bytes.unhex(x).b64(), "", "x", 1, "")); db.fromNearby(x) }
        db.fromNearby("%064x".format(519)); assertTrue(db.cards().size in 500..some + 500); assertNotNull(db.card(maryam.id))
    }

    private fun asks(p: Identity, name: String, vararg texts: String) { db.putCard(p.card(name, 1)); texts.forEachIndexed { i, t -> db.addMessage(ChatMessage("${p.id}$i", p.id, p.id, false, t, now + i, Status.DELIVERED, "server")); db.ask(p.id, 100); db.owe(p.id, "$i") } }

    @Test fun requests() {
        val x = Identity.generate(); val y = Identity.generate(); val z = Identity.generate(); db.accept(maryam.id)
        val file = FileNote("holiday.jpg", "image/jpeg", 480_000, "%032x".format(1), "A".repeat(43), 0, 4, 3, "aGk=").toText()
        asks(x, say("Maryam"), say("Hello, do you have water?"), "http://example.org/x", file, Engine.VOICE + 7_000); asks(y, "Omar", say("Hi")); asks(z, "Huda", Engine.MISSED); db.countLost()
        assertTrue(db.chats().none { it.id == x.id }); assertTrue(db.firstNotice(x.id)); assertFalse(db.firstNotice(x.id))
        start(state()); tap(r(R.string.tab_chats)); shot("130-chats-requests"); tap(r(R.string.requests)); shot("131-requests")
        rule.onNodeWithText("Omar").performClick(); settle(); rule.onNodeWithText(r(R.string.request_refuse)).performClick(); settle(); assertEquals(Reach.SHUT, db.reach(y.id)); assertTrue(db.messages(y.id).isEmpty() && db.takeOwed(y.id).isEmpty())
        rule.onNodeWithText("Huda").performClick(); settle(); tap(r(R.string.block)); assertTrue(db.isBlocked(z.id) && db.requests().map { it.id } == listOf(x.id))
        rule.onNodeWithText(say("Maryam")).performClick(); settle(); shot("132-request")
        // Someone I accepted has the same name. Nothing in it can be opened, and the name of the file is not shown
        rule.onNodeWithText(Lang.wrap(rule.activity, language).getString(R.string.request_twin, say("Maryam"))).assertExists(); rule.onNodeWithText("holiday.jpg", substring = true).assertDoesNotExist()
        rule.onNodeWithContentDescription(r(R.string.play)).assertDoesNotExist(); rule.onNodeWithText(r(R.string.download).substringBefore("%").trim(), substring = true).assertDoesNotExist()
        tap(r(R.string.request_accept)); settle(); shot("133-accepted"); assertEquals(Reach.OPEN, db.reach(x.id)); assertEquals(4, db.messages(x.id).size); rule.onNode(hasSetTextAction()).assertExists()
        assertEquals("said once", 0, db.lost)
    }

    @Test fun peopleSettings() {
        listOf(maryam, yousef).forEach { db.setBlocked(it.id, true) }; db.setBlocked(yousef.id, false); db.refuse(yousef.id)
        start(state()); tap(r(R.string.tab_settings)); shot("140-settings"); tap(r(R.string.open_nobody)); assertEquals(listOf("NOBODY"), done)
        tap(r(R.string.shut_out)); shot("141-shut-out"); tap(r(R.string.undo)); assertEquals(Reach.ASK, db.reach(yousef.id)); tap(r(R.string.unblock)); assertFalse(db.isBlocked(maryam.id)); rule.onNodeWithText(r(R.string.shut_out_none)).assertExists()
    }

    @Test fun callLog() {
        fun log(i: Int, p: Identity, out: Boolean, video: Boolean, secs: Int) = db.logCall("c$i", p.id, out, video, now - i * 3_600_000L, secs)
        log(1, maryam, true, false, 754); log(2, yousef, false, false, 0); log(3, maryam, false, true, 65); log(4, yousef, true, true, 0); log(5, yousef, false, false, -1); log(2, yousef, false, false, 9)
        assertEquals(listOf(754, 0, 65, 0, -1), db.calls().map { it.seconds })
        start(state()); tap(r(R.string.tab_chats)); rule.onNodeWithContentDescription(r(R.string.call_log)).performClick(); shot("150-calls")
        rule.onAllNodesWithContentDescription(r(R.string.delete))[1].performClick(); settle(); assertEquals(listOf("c1", "c3", "c4", "c5"), db.calls().map { it.id })
        tap(r(R.string.call_log_clear)); assertEquals(4, db.calls().size); tap(r(R.string.delete_sure)); assertTrue(db.calls().isEmpty()); rule.onNodeWithText(r(R.string.call_log_none)).assertExists()
    }

    @Test fun hiddenModeAndRecords() {
        start(state()); tap(r(R.string.tab_settings)); tap(r(R.string.hide_mode)); shot("160-hidden"); tap(r(R.string.hidden_on)); assertEquals(listOf("hidden true"), done)
        flow.value = state().copy(hidden = true, record = Record(1, 30)); shot("161-signs"); tap(r(R.string.record_sign)); shot("162-record"); rule.onNodeWithContentDescription(r(R.string.back)).performClick(); settle()
        open.value = ROOM_CHAT; settle(); rule.onNodeWithText(r(R.string.hidden_room)).assertExists()
        flow.value = state().copy(serverAsk = ServerAsk(srv, srv.name, Record(1, 30))); shot("163-record-ask"); tap(r(R.string.record_leave)); assertEquals("server false", done.last())
        flow.value = state().copy(serverAsk = ServerAsk(srv, srv.name, null)); shot("164-no-hide"); tap(r(R.string.no_hide_go)); assertEquals("server true", done.last())
        flow.value = NodeState(broken = true); shot("165-broken"); rule.onNodeWithText(r(R.string.broken)).assertExists()
    }

    /** The database exactly as version 0.3.0 made it. */
    @Test fun databaseOfTheVersionBefore() {
        val f = rule.activity.getDatabasePath("before.db").apply { parentFile!!.mkdirs(); delete() }
        android.database.sqlite.SQLiteDatabase.openOrCreateDatabase(f, null).use { d ->
            listOf("cards(id TEXT PRIMARY KEY, signKey TEXT, boxKey TEXT, name TEXT, ts INTEGER, sig TEXT, near INTEGER DEFAULT 0)", "blocked(id TEXT PRIMARY KEY)", "seen(k TEXT PRIMARY KEY, tag TEXT, until INTEGER)",
                "carried(k TEXT PRIMARY KEY, env BLOB, hops INTEGER, mine INTEGER, expires INTEGER, added INTEGER)", "messages(k TEXT PRIMARY KEY, chat TEXT, sender TEXT, mine INTEGER, text TEXT, time INTEGER, status TEXT, via TEXT, unread INTEGER)",
                "cursors(server TEXT, kind TEXT, seq INTEGER, PRIMARY KEY(server, kind))", "servers(id TEXT PRIMARY KEY, name TEXT, host TEXT, port INTEGER, fp TEXT, code TEXT, ssid TEXT, used INTEGER)", "acks(k TEXT PRIMARY KEY, sig TEXT, until INTEGER)",
                "kv(k TEXT PRIMARY KEY, v TEXT)", "media(k TEXT PRIMARY KEY, data BLOB, heard INTEGER)", "owed(sender TEXT, id TEXT, PRIMARY KEY(sender, id))").forEach { d.execSQL("CREATE TABLE $it") }
            fun m(k: String, chat: String, from: String) = d.execSQL("INSERT INTO messages VALUES(?,?,?,0,'hello',5,'DELIVERED','server',1)", arrayOf(k, chat, from))
            m("1", maryam.id, maryam.id); m("2", ROOM_CHAT, yousef.id); d.execSQL("INSERT INTO blocked VALUES('b')"); d.version = 2
        }
        val old = plainDb("before.db"); old.putCard(maryam.card("Maryam", 1))
        assertEquals("hello", old.messages(maryam.id).single().text); assertEquals(Reach.OPEN, old.reach(maryam.id)); assertEquals(Reach.ASK, old.reach(yousef.id)); assertEquals(Reach.SHUT, old.reach("b"))
        assertEquals(OpenTo.ASK, old.openTo); assertFalse(old.isFamiliar(maryam.id)); assertEquals(1, old.unread(ROOM_CHAT)); old.setBlocked(yousef.id, true); assertEquals(0, old.unread(ROOM_CHAT)); assertTrue(old.messages(ROOM_CHAT).isEmpty())
        // Thirty days are the most that a request waits
        old.ask(yousef.id, 5); old.cleanup(System.currentTimeMillis() + 29 * Engine.DAY); assertEquals(1, old.requests().size); old.cleanup(System.currentTimeMillis() + 31 * Engine.DAY); assertTrue(old.requests().isEmpty())
    }

    @Test fun qrIsReadFromAnImage() {
        val text = "http://192.168.1.5:7480/#id=${"ab".repeat(32)}&tls=7443&fp=${"cd".repeat(32)}&c=ABCD-EFGH-JKMN&w=%D8%A8%D9%8A%D8%AA&p=12345678"
        val m = com.google.zxing.qrcode.QRCodeWriter().encode(text, com.google.zxing.BarcodeFormat.QR_CODE, 600, 600)
        val luma = ByteArray(640 * 600) { i -> val x = i % 640; val y = i / 640; if (x < 600 && m[x, y]) 0 else -1 }
        assertEquals(text, readQr(luma, 640, 600, 600)); assertEquals("\u0628\u064a\u062a", ServerInfo.fromQr(text)!!.wifiSsid)
        assertNull(readQr(ByteArray(640 * 600), 640, 600, 600))
    }
}
