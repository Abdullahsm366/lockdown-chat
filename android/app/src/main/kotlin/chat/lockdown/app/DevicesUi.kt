package chat.lockdown.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*

// One account on several devices: the list, linking, joining two accounts, and the recovery code.

@Composable private fun soft(t: String) = Text(t, style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
@Composable private fun title(t: String) = Text(t, Modifier.padding(top = 12.dp).semantics { heading() }, style = MaterialTheme.typography.titleMedium)
@Composable private fun Warn(t: String) = Text(t, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, color = LocalTints.current.warnText)
/** Words of another device keep their own direction. */
private fun apart(t: String) = "\u2068$t\u2069"
@Composable private fun nameOf(d: MyDevice) = apart(d.name.ifEmpty { str(R.string.dev_unnamed) })

/** Shows [content] only after the owner of the phone proved who they are. [must]: a phone without any lock does not get through. */
@Composable
fun Owner(title: String, lock: LockView, act: Actions, must: Boolean, back: () -> Unit, content: @Composable () -> Unit) {
    // Not kept through a rotation
    var known by remember { mutableStateOf(false) }; var none by remember { mutableStateOf(false) }
    val b = LocalBrand.current
    when {
        known -> content()
        lock.on -> Page(title, back) { BackHandler(onBack = back); AskPin(str(R.string.lock_enter), act, b.ink, b.inkSoft, b.surfaceRaised) { known = true } }
        none -> Page(title, back) { BackHandler(onBack = back); Warn(str(R.string.rec_no_lock)) }
        else -> Page(title, back) {
            BackHandler(onBack = back)
            fun ask() = act.askOwner { r -> when (r) { OwnerAnswer.YES -> known = true; OwnerAnswer.NO_LOCK -> if (must) none = true else known = true; OwnerAnswer.NO -> {} } }
            LaunchedEffect(Unit) { ask() }
            Text(str(R.string.own_ask), style = MaterialTheme.typography.titleMedium); soft(str(R.string.own_ask_b))
            Primary(str(R.string.own_go)) { ask() }
        }
    }
}

// ---- The list ----

@Composable
fun DevicesScreen(s: NodeState, act: Actions, back: () -> Unit, link: (use: String, isNew: Boolean) -> Unit, join: () -> Unit, code: () -> Unit) = Page(str(R.string.dev_title), back) {
    val d = s.devices; val b = LocalBrand.current
    if (d.gone) return@Page GoneCard(act)
    soft(str(R.string.dev_what))
    if (d.untold) Warn(str(R.string.dev_untold))
    d.news.forEach { (x, may) -> NewDevice(x, may, act) }
    var sure by rememberSaveable { mutableStateOf<String?>(null) }
    d.list.forEach { x ->
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).padding(16.dp, 12.dp), Arrangement.spacedBy(4.dp)) {
            Text(nameOf(x), style = MaterialTheme.typography.titleSmall)
            val about = listOfNotNull(if (x.main) str(R.string.dev_main) else null, if (x.here) str(R.string.dev_here) else null, if (x.sinceMs > 0) str(R.string.dev_since, day(x.sinceMs)) else null)
            if (about.isNotEmpty()) soft(about.joinToString(" · "))
            if (!d.linked && !x.main) TextButton({ if (sure == x.id) { act.removeDevice(x.id); sure = null } else sure = x.id }, contentPadding = PaddingValues(0.dp)) { Text(str(if (sure == x.id) R.string.dev_remove_sure else R.string.dev_remove), color = b.danger) }
        }
    }
    if (d.list.size > 1) soft(str(if (d.linked) R.string.dev_only_main else R.string.dev_remove_b))
    if (d.taking) soft(str(R.string.dev_taking))
    d.list.filter { it.id in d.mayGive }.forEach { Give(it, d, act) }
    if (!d.linked) {
        if (d.list.size > DeviceList.MOST) soft(str(R.string.dev_full)) else Primary(str(R.string.dev_add)) { link(Linking.LINK, false) }
        d.joining.forEach { j -> Joining(j, act, true) }
        title(str(R.string.join_title)); soft(str(R.string.join_what))
        if (d.joining.isEmpty()) Quiet(str(R.string.join_title), onClick = join)
        title(str(R.string.rec_title)); soft(str(R.string.rec_what))
        Quiet(str(R.string.rec_show), onClick = code)
    } else {
        d.joining.forEach { j -> Joining(j, act, false) }
        title(str(R.string.rec_title)); soft(str(R.string.rec_linked))
    }
}

/** With the time, because two computers may have the same name. */
@Composable private fun day(ms: Long): String { val c = LocalStrings.current ?: androidx.compose.ui.platform.LocalContext.current; val at = java.util.Date(ms); return android.text.format.DateFormat.getMediumDateFormat(c).format(at) + " " + android.text.format.DateFormat.getTimeFormat(c).format(at) }

@Composable
private fun NewDevice(x: MyDevice, may: Boolean, act: Actions) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp), Arrangement.spacedBy(6.dp)) {
    Text(str(R.string.dev_new, nameOf(x)), style = MaterialTheme.typography.titleSmall, color = LocalTints.current.warnText); Text(str(R.string.dev_new_b), style = MaterialTheme.typography.bodyMedium, color = LocalTints.current.warnText)
    if (may) TextButton(act::closeNews) { Text(str(R.string.dev_new_ok), color = LocalTints.current.warnText) }
}

@Composable
private fun GoneCard(act: Actions) {
    var sure by rememberSaveable { mutableStateOf(false) }
    Warn(str(R.string.dev_gone)); Text(str(R.string.dev_gone_b))
    Quiet(str(if (sure) R.string.delete_sure else R.string.dev_gone_go), color = LocalBrand.current.danger) { if (sure) act.startOver() else sure = true }
}

@Composable
private fun Joining(j: Joining, act: Actions, may: Boolean) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp), Arrangement.spacedBy(6.dp)) {
    val ink = LocalTints.current.warnText; val c = LocalStrings.current ?: androidx.compose.ui.platform.LocalContext.current; val at = java.util.Date(j.notBeforeMs)
    Text(str(R.string.join_line, apart(j.fromName), apart(j.toName)), style = MaterialTheme.typography.titleSmall, color = ink)
    Text(str(if (j.twice) R.string.join_twice else R.string.join_when, android.text.format.DateFormat.getMediumDateFormat(c).format(at) + " " + android.text.format.DateFormat.getTimeFormat(c).format(at)), style = MaterialTheme.typography.bodyMedium, color = ink)
    if (may) TextButton({ act.stopJoining(j.from) }, contentPadding = PaddingValues(0.dp)) { Text(str(R.string.join_stop), color = LocalBrand.current.danger) }
}

/** What was written before a device was linked goes to it only when the person says so. */
@Composable
private fun Give(x: MyDevice, d: DevicesView, act: Actions) {
    title(str(R.string.dev_give, nameOf(x)))
    val g = d.giving[x.id]
    if (g == null) soft(str(R.string.dev_give_b)) else g.let { (at, all) -> soft(when { all == null -> str(R.string.dev_give_failed); all == 0 -> str(R.string.dev_give_none); at == all -> str(R.string.dev_given); else -> str(R.string.dev_giving, "$at", "$all") }) }
    if (g == null || g.second == null || g.first == g.second) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Quiet(str(R.string.dev_give_30), Modifier.weight(1f)) { act.devices { give(x.id, 30) } }
        Quiet(str(R.string.dev_give_all), Modifier.weight(1f)) { act.devices { give(x.id, 0) } }
    }
}

@Composable
fun JoinScreen(back: () -> Unit, go: (isNew: Boolean) -> Unit) = Page(str(R.string.join_title), back) {
    Text(str(R.string.join_what)); Text(str(R.string.join_72)); Warn(str(R.string.join_seen))
    Spacer(Modifier.height(8.dp))
    Primary(str(R.string.join_stay)) { go(false) }
    Quiet(str(R.string.join_go)) { go(true) }
}

// ---- Linking ----

@Composable
private fun sayWhy(why: String, waitMs: Long) = str(when (why) {
    "bad_code" -> R.string.le_code; "code_merge" -> R.string.le_code_merge; "code_link" -> R.string.le_code_link; "no_server" -> R.string.le_no_server; "other_server" -> R.string.le_other_server
    "away", "rate_limited", "blocked", "server_full" -> R.string.le_away; "old_server_link", "old_server" -> R.string.le_old_server; "time", "left", "closed", "stopped" -> R.string.le_time; "digits" -> R.string.le_digits
    "link_busy", "link_full", "slow_down" -> R.string.le_busy; "link_wait" -> R.string.le_pause; "wait_list" -> R.string.le_wait_list; "not_primary" -> R.string.le_main; "merge_hidden" -> R.string.le_hidden
    "merge_open" -> R.string.le_open; "merge_devices" -> R.string.le_has_devices; "too_many" -> R.string.dev_full; "removed" -> R.string.le_removed; else -> R.string.le_fault
}).let { t -> if (why != "link_wait") t else {
    val c = LocalStrings.current ?: androidx.compose.ui.platform.LocalContext.current
    c.getString(R.string.le_pause, android.text.format.DateFormat.getTimeFormat(c).format(java.util.Date(System.currentTimeMillis() + waitMs)))
} }

/** @param use [Linking.LINK] or [Linking.MERGE] @param isNew this phone goes into the account of the other device @param done the person goes on after it worked */
@Composable
fun LinkScreen(use: String, isNew: Boolean, s: NodeState, act: Actions, back: () -> Unit, done: () -> Unit) {
    val fresh = s.myName == null; val d = s.devices; val f = d.flow
    val joined = use == Linking.MERGE
    var server by rememberSaveable { mutableStateOf<String?>(null) }
    var scanning by rememberSaveable { mutableStateOf(false) }
    val near = s.nearbyServers.filter { it.id != null }
    // The invitation of a server, for a Wi-Fi where phones do not hear it
    var invited by rememberSaveable { mutableStateOf<String?>(null) }
    val invite = invited?.let(ServerInfo::fromQr)
    val at = invite ?: (near.firstOrNull { it.key == server } ?: near.singleOrNull())?.info()
    fun leave() { act.devices { stop() }; back() }
    fun begin(text: String?) = act.devices { begin(use, isNew, text, at.takeIf { fresh }) }
    fun read(text: String) { if (fresh && ServerInfo.fromQr(text) != null) invited = text else begin(text) }
    val head = str(if (joined) R.string.join_title else if (isNew) R.string.link_mine else R.string.dev_add)
    LaunchedEffect(Unit) { if (fresh) act.seekServers() }
    if (scanning && f == null) return CameraPage(str(R.string.link_scan), str(R.string.link_scan_b), { scanning = false }, {}) { if (scanning) { scanning = false; read(it) } }
    val over = f?.step == LinkFlow.Step.DONE
    BackHandler { if (over) { act.devices { stop() }; done() } else leave() }
    Page(head, if (over) null else ::leave) {
        when (f?.step) {
            null -> {
                d.why?.let { Warn(sayWhy(it, d.waitMs)) }
                Text(str(R.string.link_how)); soft(str(R.string.link_open_there))
                if (fresh) {
                    title(str(R.string.link_server))
                    if (invite != null) Row(Modifier.fillMaxWidth().heightIn(min = 48.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { Glyph(Icon.CHECK, color = LocalBrand.current.accent); Text(str(R.string.link_invited)) }
                    else if (near.isEmpty()) { Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); soft(str(R.string.link_searching)) }; soft(str(R.string.link_none)) }
                    if (invite == null) near.forEach { n -> Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.RadioButton) { server = n.key }.semantics { selected = n.info() == at }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { RadioButton(n.info() == at, null); Text(apart(n.name.ifBlank { str(R.string.server_word) })) } }
                } else if (s.phase != ServerPhase.ONLINE) Warn(str(R.string.le_away)) else soft(str(R.string.link_need))
                val may = if (fresh) at != null || near.isNotEmpty() else s.phase == ServerPhase.ONLINE
                Primary(str(R.string.link_show), enabled = if (fresh) at != null else may) { begin(null) }
                Quiet(str(R.string.link_scan)) { if (may || fresh) scanning = true }
                var code by rememberSaveable { mutableStateOf("") }
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                    OutlinedTextField(code, { code = it.take(600) }, Modifier.fillMaxWidth(), label = { Text(str(R.string.link_type)) }, singleLine = true, shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, false, KeyboardType.Ascii))
                }
                if (fresh && ServerInfo.fromQr(code) != null) Primary(str(R.string.link_go_on)) { read(code); code = "" }
                else if (LinkCode.read(code) != null) Primary(str(R.string.link_go_on), enabled = may) { begin(code) }
                Warn(str(R.string.link_saw))
            }
            LinkFlow.Step.OPEN -> {
                if (f.code.isNotEmpty() && f.waiting) {
                    QrCode(f.qr, str(R.string.link_code_label), Modifier.fillMaxWidth().widthIn(max = 320.dp).align(Alignment.CenterHorizontally))
                    Digits(f.code)
                    soft(str(R.string.link_open_there))
                }
                Busy(str(R.string.link_wait))
                Quiet(str(R.string.cancel), onClick = ::leave)
            }
            LinkFlow.Step.DIGITS -> {
                if (f.digits.isNotEmpty()) { Text(str(R.string.link_digits_show), style = MaterialTheme.typography.titleMedium); Digits(f.digits.chunked(3).joinToString(" ")) }
                if (f.type) TypeDigits(str(if (f.isNew) R.string.link_digits_then else R.string.link_digits_type), f.wrong) { t -> act.devices { type(t) } } else Busy(str(R.string.link_wait))
                Quiet(str(R.string.cancel), onClick = ::leave)
            }
            LinkFlow.Step.REPLY -> {
                if (f.digits.isNotEmpty()) { Text(str(R.string.link_digits_show), style = MaterialTheme.typography.titleMedium); Digits(f.digits.chunked(3).joinToString(" ")) }
                Busy(str(R.string.link_wait)); Quiet(str(R.string.cancel), onClick = ::leave)
            }
            LinkFlow.Step.CONFIRM -> {
                Text(str(if (joined) R.string.join_confirm else R.string.link_confirm, apart(f.name)), style = MaterialTheme.typography.titleLarge)
                Text(str(R.string.link_confirm_b, apart(f.label.ifEmpty { str(R.string.dev_unnamed) })))
                if (joined) { Text(str(R.string.join_confirm_b, "${f.chats}", "${f.myChats}")); Text(str(R.string.join_72)); Warn(str(R.string.join_seen)) }
                Primary(str(if (joined) R.string.join_yes else R.string.link_yes)) { act.devices { agree() } }
                Quiet(str(R.string.cancel), onClick = ::leave)
            }
            LinkFlow.Step.SAVING -> Busy(str(R.string.link_saving))
            LinkFlow.Step.DONE -> {
                Text(if (joined) str(R.string.join_signed) else if (isNew) str(R.string.link_done_here) else str(R.string.link_done_there, apart(f.label.ifEmpty { str(R.string.dev_unnamed) })), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge)
                if (!isNew) { if (!joined) d.list.lastOrNull { it.id in d.mayGive }?.let { Give(it, d, act) }; Warn(str(R.string.rec_advice)) }
                Primary(str(R.string.link_go_on)) { act.devices { stop() }; done() }
            }
            LinkFlow.Step.FAILED -> {
                Text(str(R.string.link_ended), style = MaterialTheme.typography.titleLarge); Warn(sayWhy(f.why, d.waitMs))
                Primary(str(R.string.link_again)) { act.devices { stop() } }
                Quiet(str(R.string.cancel), onClick = ::leave)
            }
        }
    }
}

@Composable private fun Busy(t: String) = Row(Modifier.padding(vertical = 8.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(20.dp), strokeWidth = 2.dp); Text(t) }

/** Large, and from left to right in every language. */
@Composable
private fun Digits(t: String) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    Text(t, Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(LocalBrand.current.surfaceRaised).padding(12.dp, 18.dp), style = head(32, 42), textAlign = TextAlign.Center)
}

@Composable
private fun TypeDigits(label: String, wrong: Int, send: (String) -> Unit) {
    var t by remember(wrong) { mutableStateOf("") }
    Text(label, style = MaterialTheme.typography.titleMedium)
    if (wrong > 0) Warn(str(R.string.link_digits_wrong))
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        OutlinedTextField(t, { v -> t = v.filter(Char::isDigit).take(6) }, Modifier.fillMaxWidth(), label = { Text(str(R.string.link_digits_field)) }, textStyle = head(28, 36), singleLine = true, shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number))
    }
    Primary(str(R.string.link_go_on), enabled = t.length == 6) { send(t) }
}

// ---- The recovery code ----

@Composable
fun RecoveryScreen(act: Actions, back: () -> Unit) {
    var code by remember { mutableStateOf<String?>(null) }
    // No picture of it, and nothing in the list of recent apps
    DisposableEffect(code != null) { act.secret(code != null); onDispose { act.secret(false) } }
    // Whoever leaves the app shows again that it is them
    androidx.lifecycle.compose.LifecycleStartEffect(Unit) { onStopOrDispose { if (code != null) back() } }
    BackHandler(onBack = back)
    Page(str(R.string.rec_title), back) {
        val c = code
        if (c == null) { Text(str(R.string.rec_what)); Warn(str(R.string.rec_danger)); soft(str(R.string.rec_not_kept)); Primary(str(R.string.rec_show)) { act.recoveryCode { code = it } } }
        else {
            CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
                Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(LocalBrand.current.surfaceRaised).padding(16.dp), Arrangement.spacedBy(8.dp), Alignment.CenterHorizontally) {
                    c.split('-').chunked(2).forEachIndexed { i, two -> Text("${i + 1}.  " + two.joinToString("  "), style = head(24, 34)) }
                }
            }
            Warn(str(R.string.rec_danger)); Primary(str(R.string.rec_done), onClick = back)
        }
    }
}

/** On a phone without an account yet. */
@Composable
fun RecoverScreen(act: Actions, back: () -> Unit) {
    // Not kept through a rotation: it is the account itself
    var t by remember { mutableStateOf("") }; var wrong by remember { mutableStateOf(false) }; var found by remember { mutableStateOf(false) }
    DisposableEffect(Unit) { act.secret(true); onDispose { act.secret(false) } }
    BackHandler(!found, back)
    Page(str(R.string.rec_enter), if (found) null else back) {
        soft(str(R.string.rec_enter_b))
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            OutlinedTextField(t, { t = it.take(120); wrong = false }, Modifier.fillMaxWidth(), enabled = !found, label = { Text(str(R.string.rec_title)) }, minLines = 3, textStyle = head(20, 30), shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, false, KeyboardType.Password))
        }
        if (wrong) Warn(str(R.string.rec_wrong))
        if (found) Busy(str(R.string.rec_back)) else Primary(str(R.string.rec_go), enabled = t.isNotBlank()) { act.recover(t) { ok -> if (ok) { found = true; t = "" } else wrong = true } }
        Warn(str(R.string.rec_old_phone))
    }
}
