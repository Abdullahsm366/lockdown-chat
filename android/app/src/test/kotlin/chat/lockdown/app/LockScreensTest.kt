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

/** The app's lock: what it covers, what still works through it, and its settings. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi", application = android.app.Application::class)
open class LockScreensTest {
    protected open val language = "en"
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val words by lazy { Lang.wrap(rule.activity, language) }
    private fun r(id: Int, vararg a: Any) = words.getString(id, *a)
    private val me = Identity.generate(); private val maryam = Identity.generate(); private val now = System.currentTimeMillis()
    private val db by lazy { Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(rule.activity).name(null).callback(cb).build()) }.apply {
        putCard(me.card("Salem", 1)); putCard(maryam.card("Maryam", 1)); addMessage(ChatMessage("1", maryam.id, maryam.id, false, "The secret words", now, Status.DELIVERED, "ble")) } }
    private var time = 1_000_000L
    private val lock by lazy { AppLock({ db[it] }, { k, v -> db[k] = v }, { time }, { "1" }) }
    private val flow = MutableStateFlow(NodeState(true)); private val open = MutableStateFlow<String?>(null); private val view = MutableStateFlow(LockView()); private val phone = MutableStateFlow(false)
    private var canTouch = false; private var touch = false; private val done = ArrayList<String>()
    private fun look() { view.value = LockView(lock.on, lock.locked, lock.afterMs, touch, canTouch) }
    private val actions = object : Actions {
        override fun unlock(pin: String, done: (AppLock.Tried) -> Unit) { val x = lock.open(pin); look(); done(x) }
        override fun lockWait() = lock.waitMs(); override fun askTouch() { done += "ask" }
        override fun setLock(pin: String?, done: () -> Unit) { lock.set(pin); look(); done() }
        override fun lockAfter(ms: Long) { lock.after(ms); look() }; override fun lockTouch(on: Boolean) { touch = on; look() }
        override fun pause(on: Boolean) { done += "pause $on" }; override fun opened(chat: String?) { done += "opened $chat" }
        override fun publishHelp(kind: HelpKind, people: Int?, place: String, details: String, position: String?, done: (String?) -> Unit) { this@LockScreensTest.done += "publish $kind $people$place$details$position"; done("k") }
        override fun accept(voiceOnly: Boolean) { done += "accept" }; override fun closeEnded() { done += "closed" }
        override fun lockUsed(u: Used?) { done += "used $u" }; override fun hidden(on: Boolean) { done += "hidden $on" }; override fun answerLan(yes: Boolean) { done += "lan $yes" }
        override fun phoneLocked() = phone.value; override fun pastPhoneLock(go: () -> Unit) { if (phone.value) done += "past" else go() }
    }
    private fun state() = NodeState(true, me.id, "Salem", phase = ServerPhase.ONLINE, online = setOf(maryam.id), nearby = setOf(maryam.id), canCall = true)
    private fun start(s: NodeState = state()) { look(); flow.value = s; rule.mainClock.autoAdvance = false; rule.setContent { Localized(language) { LockdownTheme(false) { Root(flow.collectAsState().value, language, actions, db, open, null, view.collectAsState().value, phone.collectAsState().value) } } }; settle() }
    private fun settle() { repeat(12) { rule.mainClock.advanceTimeBy(120); Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun shot(n: String) { settle(); val f = File("build/shots").apply { mkdirs() }
        rule.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(f, "$language-$n.png").outputStream()) }
    private fun tap(id: Int) { rule.onAllNodesWithText(r(id)).onFirst().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle() }
    private fun type(pin: String) { pin.forEach { rule.onNodeWithContentDescription("$it").performClick() }; settle(); rule.onNodeWithContentDescription(r(R.string.lock_ok)).performClick(); settle() }
    private fun see(id: Int, vararg a: Any) = rule.onAllNodesWithText(r(id, *a)).onFirst().assertExists()
    private fun gone(t: String) = rule.onAllNodesWithText(t, substring = true).assertCountEquals(0)

    @Test fun covers() {
        start(); open.value = maryam.id; settle(); rule.onNodeWithText("The secret words").assertExists()
        lock.set("246810"); lock.away(); look(); shot("120-locked"); gone("The secret words"); gone("Maryam"); assertEquals("opened null", done.last { it.startsWith("opened") })
        // A notice may be tapped meanwhile, also the one that stops everything
        open.value = Notices.STOP; settle(); rule.onNodeWithText(r(R.string.stop_q)).assertDoesNotExist()
        repeat(4) { type("111111") }; see(R.string.lock_wrong); type("111111"); shot("121-wait"); see(R.string.lock_wait, "0:30"); rule.onNodeWithContentDescription("2").assertIsNotEnabled()
        time += 30_000; Thread.sleep(600); settle(); open.value = null; type("246810"); shot("122-unlocked")
        rule.onNodeWithText("The secret words").assertExists()
    }
    @Test fun calls() {
        lock.set("246810"); lock.away(); val v = CallView(maryam.id, false, CallPhase.INCOMING, false, Level.VOICE, Level.VOICE, id = "c")
        start(state().copy(call = v)); shot("123-locked-call"); gone("Maryam"); rule.onNodeWithContentDescription(r(R.string.accept)).performClick(); settle(); assertTrue("accept" in done)
        flow.value = flow.value.copy(call = v.copy(phase = CallPhase.ACTIVE)); shot("124-locked-active"); gone("Maryam"); rule.onNodeWithContentDescription(r(R.string.write)).assertDoesNotExist(); rule.onNodeWithContentDescription(r(R.string.back)).assertDoesNotExist()
        flow.value = flow.value.copy(call = v.copy(phase = CallPhase.ACTIVE, level = Level.CHAT)); settle(); gone("The secret words"); gone("Maryam")
        flow.value = flow.value.copy(call = null, ended = v.copy(phase = CallPhase.ENDED, outgoing = true)); settle(); gone("Maryam"); rule.onNodeWithContentDescription(r(R.string.write_msg)).assertDoesNotExist()
        flow.value = flow.value.copy(ended = null); settle(); see(R.string.lock_enter)
    }
    @Test fun rescue() {
        lock.set("246810"); lock.away(); start(state().copy(paused = true, phase = ServerPhase.OFF)); tap(R.string.lock_help); shot("125-lock-help"); gone(r(R.string.k_water)); gone(r(R.string.k_general))
        tap(R.string.k_medical); shot("126-lock-sure"); see(R.string.lock_sure); see(R.string.lock_sure_stopped); assertTrue(done.none { it.startsWith("publish") || it.startsWith("pause") })
        tap(R.string.on_send); shot("127-lock-sent"); assertEquals(listOf("pause false", "publish MEDICAL nullnull"), done.filter { it.startsWith("pause") || it.startsWith("publish") }); see(R.string.lock_sent)
        tap(R.string.lock_back); see(R.string.lock_enter)
        assertEquals(listOf("used TURNED_ON", "used SENT"), done.filter { it.startsWith("used") })
        // Rescue matters more than hiding, but the page says so first
        flow.value = state().copy(hidden = true); settle(); tap(R.string.lock_help); tap(R.string.k_rescue); see(R.string.lock_sure_hidden); assertTrue("hidden false" !in done); rule.onNodeWithText(r(R.string.lock_send)).assertDoesNotExist()
        tap(R.string.lock_show_send); assertTrue("hidden false" in done); assertTrue("used SHOWN" in done); tap(R.string.lock_back)
        // The owner is told, and only after opening
        rule.onNodeWithText(r(R.string.lock_used)).assertDoesNotExist(); view.value = view.value.copy(used = setOf(Used.SHOWN, Used.SENT)); settle(); rule.onNodeWithText(r(R.string.lock_used)).assertDoesNotExist()
        lock.open("246810"); view.value = view.value.copy(locked = false); shot("131-used"); rule.onNodeWithText(r(R.string.lock_used_sent), substring = true).assertTextContains(r(R.string.lock_used_shown), substring = true); tap(R.string.lock_ok); assertEquals("used null", done.last { it.startsWith("used") })
    }
    @Test fun phoneLock() {
        val v = CallView(maryam.id, false, CallPhase.ACTIVE, false, Level.VOICE, Level.VOICE, id = "c")
        start(state().copy(call = v)); rule.onNodeWithContentDescription(r(R.string.back)).performClick(); settle(); open.value = maryam.id; settle(); rule.onNodeWithText("The secret words").assertExists()
        // A folded call comes back when the phone locks, and the pages do not
        phone.value = true; settle(); gone("The secret words"); rule.onNodeWithContentDescription(r(R.string.end_call)).assertExists()
        rule.onNodeWithContentDescription(r(R.string.back)).performClick(); settle(); gone("The secret words"); assertTrue("past" in done)
        rule.onNodeWithContentDescription(r(R.string.write)).performClick(); settle(); gone("The secret words")
        flow.value = flow.value.copy(call = null); open.value = maryam.id; settle(); gone("The secret words"); gone("Maryam")
        phone.value = false; settle(); rule.onNodeWithText("The secret words").assertExists()
    }
    @Test fun router() {
        start(state().copy(askLan = true)); shot("132-ask-router"); see(R.string.lan_ask); tap(R.string.lan_no); assertTrue("lan false" in done); tap(R.string.turn_on); assertTrue("lan true" in done)
    }
    @Test fun settings() {
        canTouch = true; start(); tap(R.string.tab_settings); tap(R.string.lock); shot("128-lock-page"); see(R.string.lock_forget); see(R.string.lock_rescue); tap(R.string.lock_on); shot("129-lock-new")
        "12345".forEach { rule.onNodeWithContentDescription("$it").performClick() }; settle(); rule.onNodeWithContentDescription(r(R.string.lock_ok)).assertIsNotEnabled(); rule.onNodeWithContentDescription("9").performClick(); settle(); rule.onNodeWithContentDescription(r(R.string.lock_ok)).performClick(); settle()
        see(R.string.lock_same); type("123457"); see(R.string.lock_differ); assertFalse(lock.on)
        type("123456"); see(R.string.lock_easy); type("246810"); type("246810"); shot("130-lock-on"); assertTrue(lock.on); see(R.string.lock_touch); assertFalse("never by itself", touch)
        rule.onNodeWithText(words.resources.getQuantityString(R.plurals.lock_minutes, 5, 5)).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle(); assertEquals(300_000L, lock.afterMs)
        // Coming to this page again asks for the number first
        rule.onNodeWithContentDescription(r(R.string.back)).performClick(); settle(); tap(R.string.lock_is_on); see(R.string.lock_enter); rule.onNodeWithText(r(R.string.lock_off)).assertDoesNotExist(); type("246810")
        tap(R.string.lock_off); assertTrue(lock.on); tap(R.string.lock_off_sure); assertFalse(lock.on)
    }
}
