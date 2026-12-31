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

/** The screens of requests for help. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi", application = android.app.Application::class)
open class HelpScreensTest {
    protected open val language = "en"
    protected open fun say(english: String) = english
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val words by lazy { Lang.wrap(rule.activity, language) }
    private fun r(id: Int, vararg a: Any) = words.getString(id, *a)
    private fun n(id: Int, n: Int) = words.resources.getQuantityString(id, n, n)
    private val me = "ME"; private val now = System.currentTimeMillis(); private val done = ArrayList<String>()
    private val flow = MutableStateFlow(NodeState(true)); private val open = MutableStateFlow<String?>(null); private val dark = MutableStateFlow(false)
    private var refuse = false; private var stopped = 0; private var listed = {}
    private val db by lazy { Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(rule.activity).name(null).callback(cb).build()) } }
    private val actions = object : Actions {
        override fun publishHelp(kind: HelpKind, people: Int?, place: String, details: String, position: String?, done: (String?) -> Unit) { this@HelpScreensTest.done += "publish $kind $people $place|$details|$position"
            if (refuse) return done(null)
            // The answer comes before the list has it, as on a phone
            val h = req(me, kind, details, place, 0, people = people); done(h.key); listed = { flow.value = flow.value.let { it.copy(help = it.help.copy(list = it.help.list + h)) } } }
        override fun changeHelp(key: String, state: HelpState, eta: Int?) { done += "change $state $eta" }
        override fun offerHelp(key: String, on: Boolean, eta: Int?, text: String) { done += "offer $on $eta $text" }
        override fun hideHelp(key: String) { done += "hide" }
        override fun keepHelpers(key: String, ids: Set<String>) { done += "keep $ids" }
        override fun helpSound(k: HelpKind, on: Boolean) { done += "sound $k $on" }
        override fun setTime(ms: Long) { done += "time" }
        override fun position(done: (String?) -> Unit) { this@HelpScreensTest.done += "position"; done("24.71362,46.67530,12") }
        override fun stopPosition() { stopped++ }
        override fun hidden(on: Boolean) { done += "hidden $on" }
    }
    private fun req(from: String, k: HelpKind, details: String = "", place: String = "", ago: Long = 3, state: HelpState = HelpState.OPEN, people: Int? = null, eta: Int? = null, position: String? = null, v: Int = 1) = (now - ago * 60_000).let { t ->
        HelpRequest(from, Need("%016x".format(from.hashCode().toLong() * 31 + k.ordinal), v, k, state, place, details, eta, people, position), "e", t, t, t, sent = true) }
    private fun person(name: String?, k: Knows = Knows.KNOWN, blocked: Boolean = false) = HelpPerson(name, k, blocked)
    private val maryam by lazy { say("Maryam") }
    private val people by lazy { mapOf("A" to person(maryam), "B" to person("Yousef", Knows.NEW), "C" to person(say("Huda"), Knows.ACCEPTED), "D" to person(say("Fahad"), blocked = true), "N" to person(null, Knows.NEW)) }
    private fun state(vararg l: HelpRequest, more: (HelpView) -> HelpView = { it }) = NodeState(true, me, say("Salem"), phase = ServerPhase.ONLINE, serverName = say("House 14"), help = more(HelpView(l.toList(), people)))
    private fun start(s: NodeState, at: String? = null) { db.messages("x"); flow.value = s; open.value = at; rule.mainClock.autoAdvance = false; rule.setContent { Localized(language) { LockdownTheme(dark.collectAsState().value) { Root(flow.collectAsState().value, language, actions, db, open) } } }; settle() }
    private fun settle() { repeat(12) { rule.mainClock.advanceTimeBy(120); Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun shot(n: String) { settle(); val f = File("build/shots").apply { mkdirs() }
        rule.onAllNodes(isRoot()).let { it[it.fetchSemanticsNodes().size - 1] }.captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(f, "$language-help-$n.png").outputStream()) }
    private fun tap(t: String) { settle(); rule.onAllNodesWithText(t).onLast().let { try { it.performScrollTo() } catch (_: AssertionError) {}; settle(); it.performClick() }; settle() }
    private fun has(t: String, on: Boolean = true) = rule.onAllNodesWithText(t, substring = true).fetchSemanticsNodes().size.let { assertEquals("$t in $it places", on, it > 0) }

    private val rescue by lazy { req("A", HelpKind.RESCUE, say("Roof fell, two trapped"), say("House 22, by the mosque"), 4, people = 3, position = "24.71362,46.67530,12") }
    @Test fun list() {
        val shut = req("D", HelpKind.MEDICAL, "PRIVATE WORDS", say("House 9"), 6)
        start(state(rescue, req(me, HelpKind.WATER, say("Drinking water"), "", 20), shut, req("D", HelpKind.GENERAL, "NEVER"), req("B", HelpKind.FOOD, "", "", 40), req("C", HelpKind.MEDICAL, "", "", 25 * 60), req("C", HelpKind.HELP, state = HelpState.DONE), req("B", HelpKind.WATER, "HIDDEN").copy(hidden = true)))
        // The badge counts Maryam's rescue only
        rule.onNodeWithText("1").assertExists(); tap(r(R.string.help_list)); shot("90-help")
        listOf(R.string.help_g_mine, R.string.help_g_open).forEach { has(r(it)) }; has("PRIVATE WORDS", false); has("NEVER", false); has("HIDDEN", false); has(say("House 9")); has(r(R.string.help_blocked))
        rule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(9); shot("91-help-end"); has(r(R.string.help_g_silent)); has(r(R.string.help_g_over))
        rule.onAllNodes(hasScrollToIndexAction()).onFirst().performScrollToIndex(0); settle(); dark.value = true; shot("92-help-dark"); rule.onAllNodesWithText(r(R.string.k_food)).onFirst().performClick(); settle(); has(r(R.string.help_no_details)); has(say("Roof fell, two trapped"), false)
        rule.onNodeWithContentDescription(r(R.string.help_sounds)).performClick(); settle(); shot("93-sounds"); tap(r(R.string.help_silent)); assertEquals(listOf("sound GENERAL false"), done)
    }
    @Test fun publishing() {
        start(state()); tap(r(R.string.help_list)); has(r(R.string.help_none)); tap(r(R.string.help_ask)); shot("94-pick"); tap(r(R.string.k_rescue)); has(r(R.string.help_call_first))
        val phrase = r(R.string.kq_rescue).split('|')[0]; tap(phrase); tap(r(R.string.help_loc)); has(r(R.string.help_loc_on, "12"))
        repeat(2) { rule.onNodeWithContentDescription(r(R.string.help_more)).performScrollTo().performClick(); settle() }
        shot("95-form"); refuse = true; tap(r(R.string.help_publish)); has(r(R.string.help_too_long)); refuse = false; tap(r(R.string.help_publish)); listed(); shot("96-mine")
        assertEquals("position", done[0]); assertEquals(2, done.count { it == "publish RESCUE 3 |$phrase|24.71362,46.67530,12" }); has(r(R.string.help_yours)); has(r(R.string.help_no_offers)); assertEquals(1, stopped)
        tap(r(R.string.help_done)); assertEquals("change DONE null", done.last())
    }
    @Test fun aHiddenPersonAndAWrongDate() {
        start(state { it.copy(lost = true) }.copy(hidden = true)); tap(r(R.string.help_list)); tap(r(R.string.help_ask)); tap(r(R.string.k_general)); has(r(R.string.help_count), false); has(r(R.string.help_call_first), false)
        tap(r(R.string.help_unhide)); shot("97-time"); assertTrue(done.isEmpty()); tap(r(R.string.help_time_go)); assertEquals(listOf("time", "hidden false", "publish GENERAL null ||null"), done)
    }
    @Test fun threeAreEnough() {
        start(state(req(me, HelpKind.WATER), req(me, HelpKind.FOOD), req(me, HelpKind.HELP)) { it.copy(borrowed = now) }); tap(r(R.string.help_list)); tap(r(R.string.help_ask)); tap(r(R.string.k_medical)); has(r(R.string.help_three))
        rule.onNodeWithText(r(R.string.help_publish)).assertIsNotEnabled(); shot("98-three")
    }
    @Test fun offering() {
        start(state(rescue), Notices.HELP + rescue.key); shot("100-theirs"); has("24.71362, 46.67530"); has(r(R.string.hs_open)); tap(r(R.string.help_can)); shot("101-offer")
        tap(n(R.plurals.help_in, 30)); rule.onNode(hasSetTextAction()).performTextInput("Jack"); settle(); tap(r(R.string.help_offer_go)); assertEquals("offer true 30 Jack", done.last())
        flow.value = state(rescue.copy(offered = Offering(rescue.need.r, true, 30, "Jack"))); shot("102-offered"); has(r(R.string.help_can), false); tap(r(R.string.help_cannot)); assertEquals("offer false null ", done.last())
        flow.value = state(rescue, req("N", HelpKind.WATER)); open.value = Notices.HELP + flow.value.help.list[1].key; settle(); has(r(R.string.help_no_card)); has(r(R.string.help_can), false)
        flow.value = state(req("D", HelpKind.RESCUE, "Words"), req("N", HelpKind.WATER)); open.value = Notices.HELP + flow.value.help.list[0].key; shot("103-blocked"); has("Words"); has(r(R.string.help_blocked)); has(r(R.string.help_can), false); has(r(R.string.help_msg), false)
        tap(r(R.string.help_hide)); assertEquals("hide", done.last())
    }
    @Test fun offersToMe() {
        fun help(id: String, eta: Int?, on: Boolean = true) = Helper(id, eta, if (id == "B") say("I have a ladder") else "", now, on, true)
        val mine = req(me, HelpKind.RESCUE, say("Roof fell, two trapped"), "", 5).copy(servers = 3, helpers = listOf(help("B", 10), help("C", null), help("A", 5, on = false)), guests = setOf("C"))
        start(state(mine) { it.copy(redated = now) }, Notices.HELP + mine.key); shot("104-offers"); has(maryam, false); has(n(R.plurals.help_copies, 3)); has(r(R.string.hs_offer))
        // The one I accepted stands before the newcomer
        assertTrue(rule.onNodeWithText(say("Huda"), substring = true).fetchSemanticsNode().positionInRoot.y < rule.onNodeWithText("Yousef", substring = true).fetchSemanticsNode().positionInRoot.y)
        tap(r(R.string.help_coming)); assertEquals("change HELPED 10", done.last())
        fun later(h: HelpRequest) { flow.value = state(h); settle() }
        later(mine.copy(need = mine.need.copy(state = HelpState.HELPED, eta = 10))); shot("105-coming"); has(r(R.string.hs_coming)); has(r(R.string.help_coming), false); tap(r(R.string.help_nobody)); assertEquals("change OPEN null", done.last())
        later(mine.copy(need = mine.need.copy(state = HelpState.HELPED, eta = 2))); has(r(R.string.hs_late)); has(r(R.string.help_arrived))
        later(mine.copy(sent = false)); has(r(R.string.hs_saved)); later(mine.copy(sent = false, refused = true)); has(r(R.string.hs_refused))
        later(mine.copy(createdMs = now - 20 * 3_600_000, heardMs = now - 20 * 3_600_000)); shot("106-still"); tap(r(R.string.help_still_yes)); assertEquals("change OPEN null", done.last())
        later(mine.copy(need = mine.need.copy(state = HelpState.DONE, details = ""))); shot("107-keep"); tap("\u2068${say("Huda")}\u2069"); tap(r(R.string.help_keep_go)); assertEquals("keep [C]", done.last())
    }
    @Test fun roomAndHiddenMode() {
        db.addMessage(ChatMessage("1", ROOM_CHAT, "A", false, Engine.HELP + rescue.key, now, Status.DELIVERED, "server")); db.addMessage(ChatMessage("2", ROOM_CHAT, "A", false, Engine.HELP + "A|gone", now + 1, Status.DELIVERED, "server"))
        val mine = req(me, HelpKind.WATER)
        start(state(rescue, mine)); tap(r(R.string.tab_chats)); shot("108-chats"); has(r(R.string.help_line)); has(Engine.HELP, false); tap(r(R.string.room_title)); shot("109-room"); has(Engine.HELP, false); has(r(R.string.help_line))
        tap(headOf(rescue.need, { r(it) }, ::n)); has(r(R.string.help_from, "")); has(say("House 22, by the mosque"))
    }
    /** The heading and the details are written so that every state of a request fits its message, in every language. */
    @Test fun theLongestOfAllFits() = HelpKind.entries.forEach { k -> val x = Need(Need.newId(), Need.MAX_V, k, HelpState.HELPED, "\u0645".repeat(40), "\u0645".repeat(120), Need.ETA, 99.takeIf { k != HelpKind.GENERAL && k != HelpKind.HELP }, "-24.71362,-146.67530,999")
        assertNotNull("$k", x.body(headOf(x, { r(it) }, ::n)) ?: x.body("")) }
}
