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

/** One account on several devices: the list, linking, joining two accounts and the recovery code. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h1400dp-xhdpi", application = android.app.Application::class)
open class DevicesScreensTest {
    protected open val language = "en"
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val words by lazy { Lang.wrap(rule.activity, language) }
    private fun r(id: Int, vararg a: Any) = words.getString(id, *a)
    private val me = Identity.generate(); private val laptop = Identity.generate(); private val other = Identity.generate(); private val now = System.currentTimeMillis()
    private val db by lazy { Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(rule.activity).name(null).callback(cb).build()) } }
    private val flow = MutableStateFlow(NodeState(true)); private val open = MutableStateFlow<String?>(null); private val view = MutableStateFlow(LockView()); private val done = ArrayList<String>()
    private var owner = OwnerAnswer.YES; private val seed = ByteArray(32) { it.toByte() }
    private val actions = object : Actions {
        override fun devices(what: DeviceDesk.() -> Unit) { done += "devices" }
        override fun removeDevice(id: String) { done += "remove $id" }; override fun closeNews() { done += "news" }; override fun stopJoining(from: String) { done += "stop $from" }; override fun startOver() { done += "over" }
        override fun askOwner(done: (OwnerAnswer) -> Unit) { this@DevicesScreensTest.done += "owner"; done(owner) }
        override fun recoveryCode(done: (String?) -> Unit) = done(Recovery.code(seed))
        override fun recover(text: String, done: (Boolean) -> Unit) = done(Recovery.read(text) != null)
        override fun secret(on: Boolean) { done += "secret $on" }
        override fun unlock(pin: String, done: (AppLock.Tried) -> Unit) = done(if (pin == "246810") AppLock.Tried.OPEN else AppLock.Tried.WRONG)
    }
    private val phone = MyDevice(me.id, "Pixel 9", true, true, 0); private val computer = MyDevice(laptop.id, "Laptop", false, false, now)
    private fun state(d: DevicesView = DevicesView(list = listOf(phone, computer))) = NodeState(true, me.id, "Salem", phase = ServerPhase.ONLINE, devices = d)
    private fun start(s: NodeState = state()) { db.putCard(me.card("Salem", 1)); flow.value = s; rule.mainClock.autoAdvance = false; rule.setContent { Localized(language) { LockdownTheme(false) { Root(flow.collectAsState().value, language, actions, db, open, null, view.collectAsState().value) } } }; settle() }
    private fun devices(d: DevicesView = DevicesView(list = listOf(phone, computer))) { start(state(d)); open.value = Notices.DEVICES; settle() }
    private fun settle() { repeat(12) { rule.mainClock.advanceTimeBy(120); Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun shot(n: String) { settle(); val f = File("build/shots").apply { mkdirs() }
        rule.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(f, "$language-$n.png").outputStream()) }
    private fun tap(id: Int, vararg a: Any) { rule.onAllNodesWithText(r(id, *a)).filterToOne(hasClickAction()).performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); settle() }
    private fun see(id: Int, vararg a: Any) = rule.onAllNodesWithText(r(id, *a), substring = true).onFirst().assertExists()
    private fun hidden(id: Int, vararg a: Any) = rule.onAllNodesWithText(r(id, *a), substring = true).assertCountEquals(0)
    private fun step(s: LinkFlow.Step, isNew: Boolean = false, use: String = Linking.LINK, f: (LinkFlow.View) -> LinkFlow.View = { it }) =
        flow.value.copy(devices = flow.value.devices.copy(flow = f(LinkFlow.View(use, isNew, s, "", "", "", false, "", false, 0, "", "", 0, 0, 0)))).let { flow.value = it; settle() }

    @Test fun theMainDeviceRemovesOthers() {
        devices(DevicesView(list = listOf(phone, computer), news = listOf(computer to false), untold = true)); shot("130-devices")
        rule.onNodeWithText("\u2068Laptop\u2069").assertExists(); see(R.string.dev_main); see(R.string.dev_untold); see(R.string.dev_new, "\u2068Laptop\u2069"); hidden(R.string.dev_new_ok)
        tap(R.string.dev_remove); assertTrue(done.none { it.startsWith("remove") }); tap(R.string.dev_remove_sure); assertEquals("remove ${laptop.id}", done.last { it.startsWith("remove") })
        flow.value = state(DevicesView(list = listOf(phone, computer), news = listOf(computer to true))); settle(); tap(R.string.dev_new_ok); assertTrue("news" in done)
    }

    @Test fun aLinkedPhoneOnlyLooks() {
        devices(DevicesView(linked = true, list = listOf(phone.copy(here = false), computer.copy(here = true)))); shot("131-linked"); see(R.string.dev_only_main); see(R.string.rec_linked)
        rule.onAllNodesWithText(r(R.string.dev_remove)).assertCountEquals(0); hidden(R.string.dev_add); hidden(R.string.rec_show); hidden(R.string.join_title)
    }

    @Test fun aRemovedPhoneSaysSo() {
        start(state(DevicesView(gone = true))); shot("132-gone"); see(R.string.dev_gone); open.value = Notices.DEVICES; settle(); see(R.string.dev_gone_b)
        tap(R.string.dev_gone_go); assertFalse("over" in done); tap(R.string.delete_sure); assertTrue("over" in done)
    }

    @Test fun linksAnotherDevice() {
        devices(DevicesView(list = listOf(phone))); tap(R.string.dev_add); assertTrue("owner" in done); shot("133-link"); see(R.string.link_how)
        step(LinkFlow.Step.OPEN) { it.copy(code = "ABCD-2345", qr = "ldc-link:1?r=ABCD2345", waiting = true) }; shot("134-code"); rule.onNodeWithText("ABCD-2345").assertExists()
        step(LinkFlow.Step.DIGITS) { it.copy(type = true) }; see(R.string.link_digits_type); rule.onNode(hasSetTextAction()).performTextInput("12a3456"); settle(); rule.onNodeWithText("123456").assertExists(); val before = done.size; tap(R.string.link_go_on); assertTrue(done.size > before)
        step(LinkFlow.Step.DIGITS) { it.copy(type = true, wrong = 1) }; shot("135-wrong"); see(R.string.link_digits_wrong); rule.onNodeWithText("123456").assertDoesNotExist()
        step(LinkFlow.Step.REPLY) { it.copy(digits = "654321") }; shot("136-reply"); rule.onNodeWithText("654 321").assertExists()
        flow.value = flow.value.copy(devices = DevicesView(list = listOf(phone, computer), mayGive = setOf(laptop.id))); step(LinkFlow.Step.DONE) { it.copy(label = "Laptop") }; shot("137-linked"); see(R.string.rec_advice); see(R.string.dev_give_30)
        step(LinkFlow.Step.FAILED) { it.copy(why = "digits") }; shot("138-failed"); see(R.string.le_digits); see(R.string.link_again)
    }

    @Test fun aNewPhoneJoinsAnAccount() {
        start(NodeState(true, me.id)); shot("139-welcome"); see(R.string.rec_have); tap(R.string.link_mine); see(R.string.link_searching)
        flow.value = flow.value.copy(nearbyServers = listOf(NearServer("ab", "ab".repeat(32), "Home", listOf("192.168.1.2"), 7443, null, "", Trust.entries.first()))); settle(); shot("140-server"); rule.onNodeWithText("\u2068Home\u2069").assertExists()
        step(LinkFlow.Step.DIGITS, true) { it.copy(digits = "123456", type = true) }; shot("141-digits"); see(R.string.link_digits_show); see(R.string.link_digits_then)
        step(LinkFlow.Step.CONFIRM, true) { it.copy(name = "Salem", label = "Laptop", chats = 4) }; shot("142-confirm"); see(R.string.link_confirm, "\u2068Salem\u2069"); see(R.string.link_yes)
        // The name comes with the account, and the page that says so stays
        flow.value = flow.value.copy(myName = "Salem"); step(LinkFlow.Step.DONE, true); shot("143-done"); see(R.string.link_done_here); tap(R.string.link_go_on); flow.value = state(); settle(); see(R.string.perm_title)
    }

    /** After the recovery code only the name is missing, and the welcome page would look like a failure. */
    @Test fun aRecoveredAccountAsksForTheName() {
        start(NodeState(true, me.id, back = true)); shot("151-back"); see(R.string.rec_back); see(R.string.name_label); hidden(R.string.rec_have)
    }

    @Test fun joinsTwoAccounts() {
        devices(DevicesView(list = listOf(phone))); tap(R.string.join_title); shot("144-join"); see(R.string.join_72); see(R.string.join_seen); tap(R.string.join_go)
        step(LinkFlow.Step.CONFIRM, true, Linking.MERGE) { it.copy(name = "Office", label = "Laptop", chats = 4, myChats = 7) }; shot("145-join-confirm"); see(R.string.join_confirm, "\u2068Office\u2069"); see(R.string.join_confirm_b, "4", "7")
        flow.value = state(DevicesView(list = listOf(phone), joining = listOf(Joining(me.id, other.id, true, "Salem", "Office", now + 72 * 3_600_000, false)))); open.value = Notices.DEVICES; settle(); shot("146-joining"); see(R.string.join_line, "\u2068Salem\u2069", "\u2068Office\u2069")
        tap(R.string.join_stop); assertTrue("stop ${me.id}" in done)
    }

    /** The code is the whole account, so a phone without any lock does not show it, and no picture can be taken of it. */
    @Test fun theRecoveryCodeNeedsALock() {
        owner = OwnerAnswer.NO_LOCK; devices(DevicesView(list = listOf(phone))); tap(R.string.rec_show); shot("147-no-lock"); see(R.string.rec_no_lock); hidden(R.string.rec_danger)
        owner = OwnerAnswer.NO; open.value = Notices.DEVICES; settle(); tap(R.string.rec_show); see(R.string.own_ask); hidden(R.string.rec_danger)
        owner = OwnerAnswer.YES; tap(R.string.own_go); see(R.string.rec_danger); assertFalse("secret true" in done); tap(R.string.rec_show); shot("148-code"); assertTrue("secret true" in done)
        val first = Recovery.code(seed).split('-').take(2).joinToString("  "); rule.onAllNodesWithText(first, substring = true).assertCountEquals(1)
        tap(R.string.rec_done); assertEquals("secret false", done.last { it.startsWith("secret") }); rule.onAllNodesWithText(first, substring = true).assertCountEquals(0)
    }
    @Test fun theAppsOwnLockAsksForItsNumber() {
        view.value = LockView(on = true); devices(DevicesView(list = listOf(phone))); tap(R.string.rec_show); see(R.string.lock_enter); assertFalse("owner" in done)
        "246810".forEach { rule.onNodeWithContentDescription("$it").performClick() }; settle(); rule.onNodeWithContentDescription(r(R.string.lock_ok)).performClick(); settle(); see(R.string.rec_danger)
    }

    @Test fun bringsAnAccountBack() {
        start(NodeState(true, me.id)); tap(R.string.rec_have); rule.onNode(hasSetTextAction()).performTextInput("ABCD-EFGH"); settle(); tap(R.string.rec_go); shot("149-recover"); see(R.string.rec_wrong)
        rule.onNode(hasSetTextAction()).performTextReplacement(Recovery.code(seed).lowercase().replace('-', ' ')); settle(); hidden(R.string.rec_wrong); tap(R.string.rec_go); shot("150-back"); see(R.string.rec_back)
    }
}
