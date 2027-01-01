package chat.lockdown.app

import android.graphics.Bitmap
import androidx.activity.ComponentActivity
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import chat.lockdown.core.*
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The question after a crash, the choice how reports go, and the page that shows what goes. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h1400dp-xhdpi", application = android.app.Application::class)
open class ProblemsScreensTest {
    protected open val language = "en"
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private val words by lazy { Lang.wrap(rule.activity, language) }
    private fun r(id: Int, vararg a: Any) = words.getString(id, *a)
    private val me = Identity.generate(); private val home = Recipient("a".repeat(64), "Home"); private val other = Recipient("b".repeat(64), "Other")
    private val db by lazy { Db { cb -> androidx.sqlite.db.framework.FrameworkSQLiteOpenHelperFactory().create(androidx.sqlite.db.SupportSQLiteOpenHelper.Configuration.builder(rule.activity).name(null).callback(cb).build()) } }
    private val done = ArrayList<String>(); private var kept: Triple<JSONObject, Boolean, Recipient?>? = null
    private val file = File.createTempFile("journal", "").apply { delete() }
    private val journal = Journal(file, Maker("android", "0.9.0", "11", "Android 16", "Google Pixel 9", "arm64")) { System.currentTimeMillis() }
    private val kv = HashMap<String, String>(); private val reports = Reports(journal, Faults.maker, kv::get, kv::set, System::currentTimeMillis)
    private val actions = object : Actions {
        override fun reporting(m: Reporting, to: Recipient?) { done += "$m ${to?.name}" }
        override fun draftReport(done: (String) -> Unit) = done(reports.draft().toString())
        override fun crashShown() { done += "shown" }
        override fun draftSeen(id: String) { done += "seen $id" }
        override fun dropReport(draft: String) { done += "drop" }
        override fun keepReport(draft: String, note: String, site: Boolean, to: Recipient?) { kept = Triple(Reports.with(JSONObject(draft), note), site, to) }
    }
    private val flow = MutableStateFlow(NodeState(true))
    private fun state(p: ProblemsView, phase: ServerPhase = ServerPhase.ONLINE) = NodeState(true, me.id, "Salem", phase = phase, problems = p)
    private fun start(s: NodeState) { db.putCard(me.card("Salem", 1)); flow.value = s; rule.mainClock.autoAdvance = false; val open = MutableStateFlow<String?>(null); rule.setContent { Localized(language) { LockdownTheme(false) { Root(flow.collectAsState().value, language, actions, db, open) } } }; settle() }
    private fun settle() { repeat(12) { rule.mainClock.advanceTimeBy(120); Thread.sleep(25); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun shot(n: String) { settle(); val f = File("build/shots").apply { mkdirs() }; rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(f, "$language-$n.png").outputStream()) }
    private fun tap(id: Int, vararg a: Any) { rule.onAllNodesWithText(r(id, *a)).filter(hasClickAction()).onLast().performSemanticsAction(SemanticsActions.OnClick); settle() }
    private fun see(id: Int, vararg a: Any) = rule.onAllNodesWithText(r(id, *a), substring = true).onFirst().assertExists()
    private fun hidden(id: Int, vararg a: Any) = rule.onAllNodesWithText(r(id, *a), substring = true).assertCountEquals(0)
    private fun name(x: Recipient) = "\u2068${x.name}\u2069"
    private fun settings() { tap(R.string.tab_settings); tap(R.string.rep_title) }

    /** What is on the screen is what goes, with the note that was typed. */
    @Test fun afterACrashItAsksOnceAndShowsAll() {
        journal.note("crash", "call.audio", java.io.IOException("Salem 192.168.1.9"))
        start(state(ProblemsView(fresh = true, server = home, passes = true))); see(R.string.rep_sign); assertTrue("shown" in done); shot("140-crash-line")
        tap(R.string.rep_sign); see(R.string.rep_now, name(home)); see(R.string.rep_site_b)
        rule.onNode(hasSetTextAction()).performTextInput("It broke\u202e"); shot("141-report")
        val shown = rule.onNodeWithText("\"events\"", substring = true).fetchSemanticsNode().config[androidx.compose.ui.semantics.SemanticsProperties.Text].joinToString("")
        assertFalse("192.168" in shown || "Salem" in shown)
        tap(R.string.rep_send); val (o, site, to) = kept!!; assertTrue(site); assertEquals(home, to); assertNull(ProblemReport.check(o)); assertEquals("It broke", o.getString("note"))
        assertTrue(JSONObject(shown).toString() == o.toString()); see(R.string.rep_thanks, name(home)); shot("142-report-done")
    }

    @Test fun neverDuringACallOrARequest() {
        val p = ProblemsView(fresh = true, server = home); start(state(p)); see(R.string.rep_sign)
        flow.value = state(p.copy(mode = Reporting.NEVER)); settle(); hidden(R.string.rep_sign)
        assertFalse(askAboutCrash(state(p).copy(call = CallView(me.id, true, CallPhase.ACTIVE, false))))
    }

    @Test fun withoutAServerItStaysADraft() {
        start(state(ProblemsView(), ServerPhase.SEARCHING)); settings(); see(R.string.rep_auto_no); shot("143-problems")
        rule.onAllNodesWithText(r(R.string.rep_auto)).filterToOne(hasClickAction()).assertIsNotEnabled(); tap(R.string.rep_never); assertTrue("NEVER null" in done)
        tap(R.string.rep_go); see(R.string.rep_no_server); shot("144-report-draft"); tap(R.string.rep_save); assertNull(kept!!.third); see(R.string.rep_saved)
        assertEquals(Reports.BY_HAND, kept!!.first.getJSONArray("events").getJSONObject(0).getString("code"))
        flow.value = state(ProblemsView()); tap(R.string.rep_done); tap(R.string.rep_go); see(R.string.rep_old_server)
    }

    @Test fun aDraftIsOfferedToAServerWithAName() {
        reports.keep(reports.draft(), "old words", false, null); val k = reports.kept.single()
        start(state(ProblemsView(server = home, passes = false, kept = listOf(k)))); see(R.string.rep_draft_sign); tap(R.string.rep_draft_sign); assertTrue("seen ${k.id}" in done)
        see(R.string.rep_site_off); rule.onNodeWithText("old words").assertExists(); tap(R.string.rep_send); assertEquals(k.id, kept!!.first.getString("id")); assertFalse(kept!!.second); assertEquals(home, kept!!.third)
    }

    @Test fun showsWhatWaitsAndWhatWent() {
        reports.keep(reports.draft(), "", true, other); val k = reports.kept.single()
        start(state(ProblemsView(Reporting.AUTO, server = home, passes = true, auto = other, kept = listOf(k), sent = listOf(SentReport("0123456789abcdef".repeat(2), "2026-12-31", "Home"), SentReport("f".repeat(32), "2026-12-31", "Home", true))), ServerPhase.ONLINE)); hidden(R.string.rep_draft_sign)
        settings(); tap(R.string.rep_ask); assertTrue("ASK Home" in done); see(R.string.rep_auto_b, name(other)); see(R.string.rep_waits, name(other)); rule.onNodeWithText("0123456789abcdef".repeat(2), substring = true).assertExists(); see(R.string.rep_refused); shot("145-problems-auto")
        tap(R.string.rep_waits, name(other)); tap(R.string.rep_delete); assertTrue("drop" in done)
    }
}
