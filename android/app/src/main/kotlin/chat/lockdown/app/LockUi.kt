package chat.lockdown.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*
import kotlinx.coroutines.delay

// The app's lock: the page that covers everything, and its settings.

/** The seconds left before another attempt, as m:ss. Null when there is no wait. */
@Composable
private fun waiting(act: Actions, again: Int): String? {
    val ms by produceState(act.lockWait(), again) { while (true) { value = act.lockWait(); delay(500) } }
    return if (ms <= 0) null else ((ms + 999) / 1000).let { "%d:%02d".format(java.util.Locale.ROOT, it / 60, it % 60) }
}

/** The number, on keys of the app itself, so that no other keyboard sees it. */
@Composable
private fun Pad(title: String, line: String?, bad: Boolean, enabled: Boolean, text: Color, soft: Color, key: Color, done: (String) -> Unit) {
    // Not kept through a rotation, and never stored
    var pin by remember { mutableStateOf("") }
    val entered = str(R.string.lock_digits, "${pin.length}")
    Column(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp), Alignment.CenterHorizontally) {
        Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge, color = text, textAlign = TextAlign.Center)
        Row(Modifier.heightIn(min = 20.dp).semantics { contentDescription = entered; liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            repeat(maxOf(AppLock.LEAST, pin.length)) { i -> Box(Modifier.size(14.dp).clip(CircleShape).then(if (i < pin.length) Modifier.background(text) else Modifier.border(1.5.dp, soft, CircleShape))) }
        }
        Text(line.orEmpty(), Modifier.heightIn(min = 40.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = if (bad) text else soft, fontWeight = if (bad) FontWeight.Bold else null, textAlign = TextAlign.Center, style = MaterialTheme.typography.bodyMedium)
        // The keys stand as on every phone, also in a language that runs from right to left
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Column(Modifier.widthIn(max = 320.dp), Arrangement.spacedBy(12.dp)) {
                listOf("123", "456", "789", "<0>").forEach { r -> Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(16.dp)) { r.forEach { c ->
                    val ok = enabled && when (c) { '<' -> pin.isNotEmpty(); '>' -> pin.length >= AppLock.LEAST; else -> pin.length < AppLock.MOST }
                    val name = when (c) { '<' -> str(R.string.lock_erase); '>' -> str(R.string.lock_ok); else -> "$c" }
                    Box(Modifier.weight(1f).height(60.dp).clip(RoundedCornerShape(16.dp)).background(if (c == '>' && ok) LocalBrand.current.lamp else key).clickable(ok, role = Role.Button) {
                        when (c) { '<' -> pin = pin.dropLast(1); '>' -> { val p = pin; pin = ""; done(p) }; else -> pin += c }
                    }.semantics { contentDescription = name }, Alignment.Center) {
                        if (c.isDigit()) Text("$c", Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.headlineSmall, color = if (enabled) text else soft)
                        else Glyph(if (c == '<') Icon.BACK else Icon.CHECK, color = if (c == '>' && ok) LocalBrand.current.onLamp else if (ok) text else soft)
                    }
                } } }
            }
        }
    }
}

/** Asks for the number until it is right. */
@Composable
fun AskPin(title: String, act: Actions, text: Color, soft: Color, key: Color, hint: String? = null, opened: () -> Unit = {}) {
    var said by remember { mutableStateOf<AppLock.Tried?>(null) }; var busy by remember { mutableStateOf(false) }; var tries by remember { mutableIntStateOf(0) }
    val wait = waiting(act, tries)
    Pad(title, if (wait != null) str(R.string.lock_wait, wait) else if (said == AppLock.Tried.WRONG) str(R.string.lock_wrong) else hint, wait != null || said == AppLock.Tried.WRONG, !busy && wait == null, text, soft, key) { p ->
        busy = true; act.unlock(p) { r -> busy = false; said = r; tries++; if (r == AppLock.Tried.OPEN) opened() }
    }
}

private enum class Ask { NO, PICK, SURE, SENT, FAILED }

/** Covers the whole app. From here only a call for rescue or a doctor can go out. */
@Composable
fun LockScreen(s: NodeState, lock: LockView, act: Actions) {
    TopSigns(light = true)
    var ask by rememberSaveable { mutableStateOf(Ask.NO) }; var kind by rememberSaveable { mutableStateOf(HelpKind.RESCUE) }; var busy by remember { mutableStateOf(false) }; var askTime by remember { mutableStateOf(false) }
    val full = s.help.list.count { it.from == s.device && !it.ended } >= HelpBook.EACH
    fun publish() { busy = true; if (s.hidden) { act.lockUsed(Used.SHOWN); act.hidden(false) }; if (s.paused) { act.lockUsed(Used.TURNED_ON); act.pause(false) }; act.publishHelp(kind, null, "", "", null) { k -> busy = false; if (k != null) act.lockUsed(Used.SENT); ask = if (k != null) Ask.SENT else Ask.FAILED } }
    LaunchedEffect(Unit) { act.opened(null); act.askTouch() }
    BackHandler(ask != Ask.NO) { ask = if (ask == Ask.SURE) Ask.PICK else Ask.NO }
    Column(Modifier.fillMaxSize().background(Field.sky).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp, 20.dp), Arrangement.spacedBy(20.dp), Alignment.CenterHorizontally) {
        if (ask == Ask.NO) {
            Image(androidx.compose.ui.res.painterResource(R.drawable.ic_mark_on_dark), null, Modifier.size(84.dp))
            AskPin(str(R.string.lock_enter), act, Field.text, Field.soft, Field.raised, if (lock.renewed) str(R.string.lock_renewed) else null)
            if (lock.touch && lock.canTouch && !lock.renewed) TextButton(act::askTouch, Modifier.heightIn(min = 48.dp)) { Text(str(R.string.lock_touch_again), color = Field.text) }
            Button({ ask = Ask.PICK }, Modifier.fillMaxWidth().heightIn(min = 52.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(LocalBrand.current.dangerFill, LocalBrand.current.onDangerFill)) { Text(str(R.string.lock_help)) }
        } else {
            val title = when (ask) { Ask.PICK -> R.string.lock_help; Ask.SENT -> R.string.lock_sent; Ask.FAILED -> R.string.lock_failed; else -> helpName(kind) }
            Text(str(title), Modifier.fillMaxWidth().padding(top = 24.dp).semantics { heading(); liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.headlineMedium, color = Field.text)
            @Composable fun red(t: Int, go: () -> Unit) = Button(go, Modifier.fillMaxWidth().heightIn(min = 64.dp), !busy, shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(LocalBrand.current.dangerFill, LocalBrand.current.onDangerFill)) { Text(str(t)) }
            when (ask) {
                Ask.PICK -> { Text(str(R.string.help_call_first), Modifier.fillMaxWidth(), color = Field.text); red(helpName(HelpKind.RESCUE)) { kind = HelpKind.RESCUE; ask = Ask.SURE }; red(helpName(HelpKind.MEDICAL)) { kind = HelpKind.MEDICAL; ask = Ask.SURE } }
                Ask.SURE -> {
                    Text(str(R.string.lock_sure), Modifier.fillMaxWidth(), color = Field.text)
                    if (s.hidden) Text(str(R.string.lock_sure_hidden), Modifier.fillMaxWidth(), color = Field.text)
                    if (s.paused) Text(str(R.string.lock_sure_stopped), Modifier.fillMaxWidth(), color = Field.text)
                    red(if (s.hidden) R.string.lock_show_send else if (s.paused) R.string.on_send else R.string.lock_send) { if (full) ask = Ask.FAILED else if (s.help.lost) askTime = true else publish() }
                }
                Ask.SENT -> Text(str(R.string.lock_sent_b), Modifier.fillMaxWidth(), color = Field.text)
                else -> Text(str(R.string.lock_failed_b), Modifier.fillMaxWidth(), color = Field.text)
            }
            TextButton({ ask = Ask.NO }, Modifier.fillMaxWidth().heightIn(min = 52.dp)) { Text(str(if (ask == Ask.SENT || ask == Ask.FAILED) R.string.lock_back else R.string.cancel), color = Field.text) }
        }
    }
    // A phone whose clock is years behind would date it so that others drop it
    if (askTime) TimeSheet(true, { askTime = false }) { act.setTime(it); askTime = false; publish() }
}

/** Told once after opening. */
@Composable
fun UsedNote(all: Set<Used>, act: Actions) = AlertDialog({ act.lockUsed(null) }, { TextButton({ act.lockUsed(null) }) { Text(str(R.string.lock_ok)) } }, title = { Text(str(R.string.lock_used), style = MaterialTheme.typography.titleLarge) },
    text = { Text(all.sorted().map { u -> str(when (u) { Used.SENT -> R.string.lock_used_sent; Used.TURNED_ON -> R.string.lock_used_on; Used.SHOWN -> R.string.lock_used_shown }) }.joinToString("\n\n"), style = MaterialTheme.typography.bodyMedium) }, containerColor = LocalBrand.current.surface)

/** Turning the lock on, changing it and turning it off. The number is asked before anything changes. */
@Composable
fun LockSettings(lock: LockView, act: Actions, back: () -> Unit) {
    val b = LocalBrand.current
    // 0 the settings, 1 a new number, 2 the same once more
    var step by rememberSaveable { mutableIntStateOf(0) }; var known by remember { mutableStateOf(!lock.on) }; var first by remember { mutableStateOf("") }; var wrong by remember { mutableStateOf<Int?>(null) }; var off by remember { mutableStateOf(false) }
    // The number itself is not kept through a rotation, so begin with the first again
    if (step == 2 && first.isEmpty()) step = 1
    // Whoever comes back to this page shows again that it is them
    val now by rememberUpdatedState(lock)
    androidx.lifecycle.compose.LifecycleStartEffect(Unit) { onStopOrDispose { if (now.on) { known = false; step = 0; first = "" } } }
    Page(str(R.string.lock), if (step > 0) ({ step = 0; first = "" }) else back) {
        BackHandler(step > 0) { step = 0; first = "" }
        when {
            !known -> AskPin(str(R.string.lock_enter), act, b.ink, b.inkSoft, b.surfaceRaised) { known = true }
            step == 1 -> Pad(str(R.string.lock_new), str(wrong ?: R.string.lock_new_b), wrong != null, true, b.ink, b.inkSoft, b.surfaceRaised) { if (AppLock.easy(it)) wrong = R.string.lock_easy else { first = it; wrong = null; step = 2 } }
            step == 2 -> key(2) { Pad(str(R.string.lock_same), null, false, true, b.ink, b.inkSoft, b.surfaceRaised) { p -> if (p == first) act.setLock(p) { step = 0 } else { wrong = R.string.lock_differ; step = 1 }; first = "" } }
            else -> {
                Text(str(R.string.lock_what))
                if (!lock.on) {
                    Text(str(R.string.lock_during), color = b.inkSoft)
                    Text(str(R.string.lock_rescue), color = b.inkSoft)
                    Text(str(R.string.lock_forget), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(14.dp, 12.dp), color = LocalTints.current.warnText)
                    Primary(str(R.string.lock_on)) { wrong = null; step = 1 }
                } else {
                    if (lock.canTouch || lock.touch) Toggle(str(R.string.lock_touch), str(R.string.lock_touch_b), lock.touch, act::lockTouch) else Text(str(R.string.lock_touch_no), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
                    Text(str(R.string.lock_after), Modifier.semantics { heading() }, style = MaterialTheme.typography.titleSmall)
                    Column(Modifier.selectableGroup()) { AppLock.AFTERS.forEach { ms -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).selectable(ms == lock.afterMs, role = Role.RadioButton) { act.lockAfter(ms) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                        RadioButton(ms == lock.afterMs, null); Text(if (ms == 0L) str(R.string.lock_now) else plural(R.plurals.lock_minutes, (ms / 60_000).toInt())) } } }
                    Text(str(R.string.lock_during), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
                    Text(str(R.string.lock_rescue), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
                    Text(str(R.string.lock_forget), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
                    Toggle(str(R.string.lock_talk), str(R.string.lock_talk_b), lock.talk, act::lockTalk)
                    Quiet(str(R.string.lock_change)) { wrong = null; step = 1 }
                    Quiet(str(if (off) R.string.lock_off_sure else R.string.lock_off), color = b.danger) { if (off) act.setLock(null) { off = false } else off = true }
                }
            }
        }
    }
}
