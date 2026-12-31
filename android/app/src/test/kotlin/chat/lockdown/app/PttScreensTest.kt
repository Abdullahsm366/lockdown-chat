package chat.lockdown.app

import android.graphics.Bitmap
import android.os.SystemClock
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.collectAsState
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** The talk panel in each of its states, and what each touch asks for. Pictures go to build/shots. */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [35], qualifiers = "w390dp-h844dp-xhdpi", application = android.app.Application::class)
open class PttScreensTest {
    protected open val language = "en"
    protected open val friend = "Maryam"
    @get:Rule val rule = createAndroidComposeRule<ComponentActivity>()
    private fun r(id: Int, vararg a: Any) = Lang.wrap(rule.activity, language).getString(id, *a)
    private val talk = MutableStateFlow(TalkState()); private val mic = MutableStateFlow(true); private val near = MutableStateFlow(true); private val dark = MutableStateFlow(false)
    private val asked = ArrayList<String>()
    private val act = PttActions({ asked += "press" }, { asked += "send $it" }, { asked += "cancelling $it" }, { asked += "mic" }, { asked += "keyboard" })

    private fun settle() { repeat(4) { rule.mainClock.advanceTimeBy(120); org.robolectric.shadows.ShadowLooper.idleMainLooper() } }
    private fun start() { rule.mainClock.autoAdvance = false
        rule.setContent { Localized(language) { LockdownTheme(dark.collectAsState().value) { Column(Modifier.fillMaxWidth()) {
            TalkPanel(talk.collectAsState().value, "m", near.collectAsState().value, mic.collectAsState().value, { friend }, act)
            Column(Modifier.padding(16.dp2), Arrangement.spacedBy(12.dp2)) { AutoPlayToggle("m", talk.collectAsState().value) { asked += "auto $it" }; TalkSettings(talk.collectAsState().value, { asked += "mute $it" }) { asked += "two $it" } }
        } } } }; settle() }
    private val Int.dp2 get() = androidx.compose.ui.unit.Dp(toFloat())
    private fun shot(n: String) { settle(); rule.onRoot().captureToImage().asAndroidBitmap().compress(Bitmap.CompressFormat.PNG, 90, File(File("build/shots").apply { mkdirs() }, "$language-ptt-$n.png").outputStream()) }
    private fun button() = rule.onNode(hasContentDescription(r(R.string.ptt_title)) or hasContentDescription(r(R.string.send)))
    private fun since(ms: Long) = SystemClock.elapsedRealtime() - ms

    @Test fun holdAndLetGo() {
        start(); shot("1-ready"); val at = button().fetchSemanticsNode().boundsInRoot
        button().performTouchInput { down(center) }; settle(); assertEquals(listOf("press"), asked)
        talk.value = TalkState("m"); shot("2-wait"); rule.onNodeWithText(r(R.string.ptt_wait)).assertExists()
        SystemClock.setCurrentTimeMillis(60_000)
        talk.value = TalkState("m", since(7_000), true); shot("3-talking"); rule.onNodeWithText("0:07 / 0:30", useUnmergedTree = true)
        assertEquals("the button stays under the finger", at, button().fetchSemanticsNode().boundsInRoot)
        button().performTouchInput { up() }; settle(); assertEquals(listOf("press", "send true"), asked)
    }

    @Test fun slideUpCancelsAndBackAgain() {
        start(); button().performTouchInput { down(center) }; SystemClock.setCurrentTimeMillis(60_000); talk.value = TalkState("m", since(27_000), true); settle()
        button().performTouchInput { moveBy(Offset(0f, -200f)) }; shot("4-cancel"); rule.onNodeWithText(r(R.string.ptt_cancel)).assertExists(); rule.onNodeWithText(r(R.string.ptt_cancel_live)).assertExists()
        button().performTouchInput { moveBy(Offset(0f, 200f)) }; shot("5-last-seconds")
        button().performTouchInput { moveBy(Offset(0f, -200f)) }; settle(); button().performTouchInput { up() }; settle()
        assertEquals(listOf("press", "cancelling true", "cancelling false", "cancelling true", "send false"), asked)
    }

    @Test fun twoTaps() {
        talk.value = TalkState(twoTaps = true); start(); shot("6-two-taps"); button().performTouchInput { click() }; settle(); assertEquals(listOf("press"), asked)
        SystemClock.setCurrentTimeMillis(60_000); talk.value = TalkState("m", since(3000), twoTaps = true); shot("7-two-taps-talking")
        rule.onNodeWithText(r(R.string.cancel)).performClick(); button().performTouchInput { click() }; settle(); assertEquals(listOf("press", "send false", "send true"), asked)
    }

    @Test fun screenReaderActsWithoutHolding() {
        start(); button().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); talk.value = TalkState("m", 1); settle()
        button().performSemanticsAction(androidx.compose.ui.semantics.SemanticsActions.OnClick); assertEquals(listOf("press", "send true"), asked)
    }

    @Test fun otherStates() {
        SystemClock.setCurrentTimeMillis(60_000)
        start(); near.value = false; settle(); rule.onNodeWithText(r(R.string.ptt_saved)).assertExists()
        talk.value = TalkState(from = "x"); dark.value = true; shot("8-other-talks"); rule.onNodeWithText(r(R.string.ptt_from, friend)).assertExists()
        talk.value = TalkState(shortAt = since(100)); settle(); rule.onNodeWithText(r(R.string.ptt_short)).assertExists()
        mic.value = false; dark.value = false; shot("9-denied"); rule.onNodeWithText(r(R.string.ptt_allow)).performClick(); rule.onNodeWithContentDescription(r(R.string.ptt_keyboard)).performClick(); assertEquals(listOf("mic", "keyboard"), asked)
    }

    @Test fun choices() {
        talk.value = TalkState(auto = setOf("m"), muted = true); start(); rule.onNodeWithText(r(R.string.ptt_auto_muted)).assertExists()
        rule.onNodeWithText(r(R.string.ptt_auto)).performClick(); talk.value = TalkState(auto = setOf("m")); settle(); rule.onNodeWithText(r(R.string.ptt_auto_on)).assertExists()
        rule.onNodeWithText(r(R.string.ptt_auto)).performClick(); rule.onNodeWithText(r(R.string.ptt_mute)).performClick(); rule.onNodeWithText(r(R.string.ptt_two)).performClick()
        assertEquals(listOf("auto true", "auto false", "mute true", "two true"), asked)
    }
}
