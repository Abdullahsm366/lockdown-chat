package chat.lockdown.app

import android.Manifest
import android.content.pm.PackageManager
import android.os.SystemClock
import android.view.accessibility.AccessibilityManager
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LifecycleEventEffect
import chat.lockdown.core.VoiceClip
import kotlinx.coroutines.delay

/** What the panel asks for. */
class PttActions(
    val press: () -> Unit = {}, /** true sends, false discards. */ val letGo: (Boolean) -> Unit = {}, val cancelling: (Boolean) -> Unit = {},
    val allowMic: () -> Unit = {}, val keyboard: () -> Unit = {},
)

/** Whether the microphone is allowed, read again each time the app comes back to the screen. */
@Composable
fun micAllowed(): Boolean {
    val c = LocalContext.current
    fun ask() = c.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    var ok by remember { mutableStateOf(ask()) }
    LifecycleEventEffect(Lifecycle.Event.ON_RESUME) { ok = ask() }
    return ok
}

/** The panel under a conversation with one person. The large button never moves, whatever the text above it says. */
@Composable
fun TalkPanel(t: TalkState, chat: String, reachable: Boolean, micOk: Boolean, nameOf: (String) -> String?, act: PttActions) {
    val b = LocalBrand.current
    val mine = t.to == chat; val ready = mine && t.since > 0
    var cancel by remember { mutableStateOf(false) }
    val reader = LocalContext.current.getSystemService(AccessibilityManager::class.java)?.isTouchExplorationEnabled == true
    val taps = t.twoTaps || reader
    val ms by produceState(0, t.since) { value = 0; while (t.since > 0) { value = (SystemClock.elapsedRealtime() - t.since).toInt().coerceAtMost(VoiceClip.MAX_MS); delay(100) } }
    val short by produceState(false, t.shortAt) { val left = SHORT_MS - (SystemClock.elapsedRealtime() - t.shortAt); value = t.shortAt > 0 && left > 0; if (value) { delay(left); value = false } }
    val who = t.from?.let { nameOf(it) ?: str(R.string.unknown_person) }

    Column(Modifier.fillMaxWidth().background(b.surface).navigationBarsPadding().padding(16.dp, 12.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.fillMaxWidth().height(112.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            @Composable fun big(s: String, c: androidx.compose.ui.graphics.Color = b.ink) = Text(s, style = MaterialTheme.typography.titleMedium, color = c, textAlign = TextAlign.Center)
            @Composable fun small(s: String) = Text(s, style = MaterialTheme.typography.bodySmall, color = b.inkSoft, textAlign = TextAlign.Center)
            when {
                !micOk -> { big(str(R.string.ptt_denied)); small(str(R.string.ptt_denied_b)) }
                mine && !ready -> { big(str(R.string.ptt_wait)); small(str(R.string.ptt_wait_b)) }
                ready && cancel -> { big(str(R.string.ptt_cancel), b.danger); small(str(if (t.live) R.string.ptt_cancel_live else R.string.ptt_cancel_b)) }
                ready -> {
                    // The clock changes every second, and a screen reader should not read each one
                    Text("${clockOf(ms - 500)} / ${clockOf(VoiceClip.MAX_MS)}", Modifier.clearAndSetSemantics {}, style = head(25, 36, FontWeight.Bold), color = if (ms > VoiceClip.MAX_MS - 5000) b.danger else b.ink)
                    small(str(R.string.ptt_talking) + " · " + str(if (taps) R.string.ptt_tap_send else R.string.ptt_slide))
                }
                short -> { big(str(R.string.ptt_short)); small(str(if (taps) R.string.ptt_short_tap else R.string.ptt_short_b)) }
                who != null -> { big(str(R.string.ptt_from, who), b.bluetooth); small(str(R.string.ptt_after, who)) }
                else -> { big(str(if (taps) R.string.ptt_tap else R.string.ptt_hold)); small(str(if (reachable) R.string.ptt_live else R.string.ptt_saved)) }
            }
        }
        Box(Modifier.fillMaxWidth().padding(vertical = 8.dp).height(128.dp), Alignment.Center) {
            Box(Modifier.align(Alignment.CenterStart)) { if (!mine) RoundButton(Icon.CHAT, str(R.string.ptt_keyboard), b.accent, act.keyboard) else if (taps) TextButton({ act.letGo(false) }) { Text(str(R.string.cancel), color = b.danger) } }
            if (!micOk) Button(act.allowMic, Modifier.heightIn(min = 56.dp)) { Text(str(R.string.ptt_allow)) }
            else {
                val on by rememberUpdatedState(mine); val a by rememberUpdatedState(act)
                val label = str(if (!mine) R.string.ptt_title else R.string.send)
                val fill = when { ready && cancel -> b.dangerFill; mine && !ready -> b.outline; else -> b.lamp }
                val ring = when { ready -> b.lamp; who != null -> b.bluetooth; else -> androidx.compose.ui.graphics.Color.Transparent }
                Box(Modifier.size(128.dp).border(4.dp, ring, CircleShape).padding(10.dp).clip(CircleShape).background(fill)
                    .pointerInput(taps) { val far = CANCEL_DP.dp.toPx(); awaitEachGesture {
                        val down = awaitFirstDown(); down.consume()
                        if (taps) {
                            var up = false; while (!up) { val e = awaitPointerEvent(); e.changes.forEach { it.consume() }; up = e.changes.none { it.pressed } }
                            if (on) a.letGo(true) else a.press()
                        } else if (!on) {
                            a.press()
                            try { while (true) {
                                val c = awaitPointerEvent().changes.firstOrNull { it.id == down.id }
                                if (c == null || !c.pressed) { a.letGo(!cancel); break }
                                c.consume()
                                val out = down.position.y - c.position.y > far
                                if (out != cancel) { cancel = out; a.cancelling(out) }
                            } } catch (e: java.util.concurrent.CancellationException) { a.letGo(!cancel); throw e } finally { cancel = false }
                        }
                    } }
                    .semantics { contentDescription = label; role = Role.Button; onClick { if (on) a.letGo(true) else a.press(); true } }, Alignment.Center) {
                    Glyph(if (ready && cancel) Icon.CLOSE else if (mine && taps) Icon.SEND else Icon.MIC, size = 48.dp, color = if (ready && cancel) b.onDangerFill else b.onLamp)
                }
            }
        }
    }
}
private const val SHORT_MS = 3000L
private const val CANCEL_DP = 60

/** For the page that opens from a person's name. */
@Composable
fun AutoPlayToggle(id: String, t: TalkState, set: (Boolean) -> Unit) {
    val on = id in t.auto && !t.muted
    Toggle(str(R.string.ptt_auto), str(if (id in t.auto && t.muted) R.string.ptt_auto_muted else if (on) R.string.ptt_auto_on else R.string.ptt_auto_off), on, set)
}

/** For the settings page. */
@Composable
fun TalkSettings(t: TalkState, mute: (Boolean) -> Unit, twoTaps: (Boolean) -> Unit) {
    Toggle(str(R.string.ptt_mute), str(R.string.ptt_mute_b), t.muted, mute)
    Toggle(str(R.string.ptt_two), str(R.string.ptt_two_b), t.twoTaps, twoTaps)
}
