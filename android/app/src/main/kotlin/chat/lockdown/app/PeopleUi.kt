package chat.lockdown.app

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*

// People who may or may not write to me, the call log, and servers that need an answer first.

/** The start of an identity, for telling two people of one name apart. */
private fun short(id: String) = "\u2066${id.take(8)}\u2069"

@Composable
fun RequestsScreen(s: NodeState, act: Actions, db: Db, back: () -> Unit, open: (String) -> Unit) {
    val list by dbState(emptyList<Pair<Waiting, String?>>(), s.revision) { db.requests().map { it to db.card(it.id)?.name } }
    val lost by dbState(0, s.revision) { db.lost }
    DisposableEffect(Unit) { onDispose { act.requestsSeen() } }
    LazyColumn(Modifier.fillMaxSize().background(LocalBrand.current.bg).safeDrawingPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Header(str(R.string.requests), back) }
        item { Text(str(R.string.requests_b), Modifier.padding(20.dp, 4.dp, 20.dp, 12.dp), color = LocalBrand.current.inkSoft) }
        if (lost > 0) item { Alert(str(R.string.requests_lost, "$lost"), "", null) {} }
        if (list.isEmpty()) item { Text(str(R.string.requests_none), Modifier.padding(20.dp)) }
        items(list, key = { it.first.id }) { (w, name) ->
            Line(name ?: str(R.string.unknown_person), "${short(w.id)} · ${str(R.string.request_count, "${w.messages}")}", { Initial(name, 48.dp) }, { Text(clock(w.sinceMs), style = MaterialTheme.typography.labelSmall, color = LocalBrand.current.inkSoft) }) { open(w.id) }
        }
    }
}

/** What a stranger sent, as plain words. Nothing here can be opened, played or pressed. */
@Composable
fun RequestScreen(id: String, s: NodeState, act: Actions, db: Db, back: () -> Unit, accepted: () -> Unit) {
    val b = LocalBrand.current
    val list by dbState(emptyList<ChatMessage>(), id, s.revision) { db.messages(id) }
    val name by dbState<String?>(null, id, s.revision) { db.card(id)?.name }
    val twin by dbState(false, name) { name?.let { db.hasTwin(id, it) } == true }
    Page(name?.let { "\u2068$it\u2069" } ?: str(R.string.unknown_person), back) {
        Text(str(R.string.request_id, short(id)), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
        if (twin) Text(str(R.string.request_twin, name.orEmpty()), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp), color = LocalTints.current.warnText)
        list.forEach { m ->
            val file = FileNote.fromText(m.text)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(b.surfaceRaised).padding(15.dp, 10.dp), Arrangement.spacedBy(4.dp)) {
                Text(if (file == null) shownText(m.text) { str(it) } else str(if (file.isPicture) R.string.photo else if (file.isVideo) R.string.video else R.string.a_file) + " · " + sizeOf(file.size))
                Text(clock(m.timeMs), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
            }
        }
        Text(str(R.string.request_silent), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
        Primary(str(R.string.request_accept)) { act.acceptPerson(id); accepted() }
        Quiet(str(R.string.request_refuse)) { act.refuse(id); back() }
        Quiet(str(R.string.block), color = b.danger) { act.block(id, true); back() }
        Text(str(R.string.request_block_b), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
    }
}

@Composable
fun ShutOutScreen(s: NodeState, act: Actions, db: Db, back: () -> Unit) {
    val list by dbState<List<ShutOut>?>(null, s.revision) { db.shutOut() }
    LazyColumn(Modifier.fillMaxSize().background(LocalBrand.current.bg).safeDrawingPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Header(str(R.string.shut_out), back) }
        item { Text(str(R.string.shut_out_b), Modifier.padding(20.dp, 4.dp, 20.dp, 12.dp), color = LocalBrand.current.inkSoft) }
        if (list?.isEmpty() == true) item { Text(str(R.string.shut_out_none), Modifier.padding(20.dp)) }
        items(list.orEmpty(), key = { it.id }) { p ->
            Line(p.name ?: str(R.string.unknown_person), "${short(p.id)} · ${str(if (p.blocked) R.string.is_blocked else R.string.is_refused)}", { Initial(p.name, 48.dp) }, {
                TextButton({ if (p.blocked) act.block(p.id, false) else act.undoRefusal(p.id) }) { Text(str(if (p.blocked) R.string.unblock else R.string.undo), color = LocalBrand.current.accent, style = MaterialTheme.typography.titleSmall) }
            })
        }
    }
}

@Composable
fun OpenToPick(now: OpenTo, set: (OpenTo) -> Unit) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalBrand.current.surfaceRaised).padding(vertical = 10.dp)) {
    Text(str(R.string.open_to), Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.titleSmall)
    listOf(OpenTo.EVERYONE to R.string.open_everyone, OpenTo.ASK to R.string.open_ask, OpenTo.NOBODY to R.string.open_nobody).forEach { (v, t) ->
        Row(Modifier.fillMaxWidth().selectable(v == now, role = Role.RadioButton) { set(v) }.heightIn(min = 48.dp).padding(horizontal = 16.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) { RadioButton(v == now, null); Text(str(t)) }
    }
    Text(str(R.string.open_to_b), Modifier.padding(16.dp, 4.dp), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
}

// ---- Call log ----

@Composable
fun CallLogScreen(s: NodeState, act: Actions, db: Db, back: () -> Unit, chat: (String) -> Unit) {
    val b = LocalBrand.current
    val list by dbState<List<PastCall>?>(null, s.revision) { db.calls() }
    var sure by rememberSaveable { mutableStateOf(false) }
    LazyColumn(Modifier.fillMaxSize().background(b.bg).safeDrawingPadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Header(str(R.string.call_log), back) }
        item { Text(str(R.string.call_log_b), Modifier.padding(20.dp, 4.dp, 20.dp, 12.dp), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft) }
        if (list?.isEmpty() == true) item { Text(str(R.string.call_log_none), Modifier.padding(20.dp)) }
        items(list.orEmpty(), key = { it.id }) { c ->
            val missed = !c.outgoing && c.seconds == 0
            Row(Modifier.fillMaxWidth().clickable { chat(c.peer) }.heightIn(min = 68.dp).padding(20.dp, 8.dp, 8.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                Glyph(if (c.video) Icon.VIDEO else Icon.PHONE, color = if (missed) b.danger else b.accent)
                Column(Modifier.weight(1f)) {
                    Text(c.name ?: str(R.string.unknown_person), style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis, color = if (missed) b.danger else b.ink)
                    Text("${str(when { c.outgoing -> R.string.call_out; missed -> R.string.missed; c.seconds < 0 -> R.string.call_declined; else -> R.string.call_came })} · ${if (c.seconds > 0) clockOf(c.seconds * 1000) else if (c.outgoing) str(R.string.missed_mine) else ""}".removeSuffix(" · "), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
                    Text(fullTime(c.timeMs), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
                }
                RoundButton(Icon.CLOSE, str(R.string.delete), b.inkSoft) { act.forgetCalls(c.id) }
            }
        }
        if (!list.isNullOrEmpty()) item { Box(Modifier.padding(20.dp, 16.dp)) { Quiet(str(if (sure) R.string.delete_sure else R.string.call_log_clear), color = b.danger) { if (sure) act.forgetCalls(null); sure = !sure } } }
    }
}

@Composable
private fun fullTime(ms: Long): String {
    val c = LocalStrings.current ?: androidx.compose.ui.platform.LocalContext.current
    val d = java.util.Date(ms)
    return android.text.format.DateFormat.getMediumDateFormat(c).format(d) + " " + android.text.format.DateFormat.getTimeFormat(c).format(d)
}

// ---- Hidden mode and servers that need an answer ----

@Composable
fun HiddenScreen(s: NodeState, act: Actions, back: () -> Unit) = Page(str(R.string.hide_mode), back) {
    val mine = s.help.list.filter { it.from == s.device && !it.ended }
    Text(str(R.string.hidden_1)); Text(str(R.string.hidden_2)); Text(str(R.string.hidden_3)); Text(str(R.string.hidden_4))
    Spacer(Modifier.height(8.dp))
    if (mine.isNotEmpty()) {
        Text(str(R.string.hidden_help), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp), color = LocalTints.current.warnText)
        Primary(str(R.string.hidden_help_go)) { mine.forEach { act.changeHelp(it.key, HelpState.DONE) }; act.hidden(true); back() }
        Quiet(str(R.string.hidden_on)) { act.hidden(true); back() }
    } else Primary(str(R.string.hidden_on)) { act.hidden(true); back() }
    Quiet(str(R.string.cancel), onClick = back)
}

@Composable
private fun RecordText(r: Record) {
    Text(str(R.string.record_1, "${r.days}"))
    listOf(R.string.record_calls, R.string.record_devices).forEach { Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Text("•"); Text(str(it)) } }
    Text(str(R.string.record_not)); Text(str(R.string.record_who))
}

/** Shown before joining, and when the owner turns the record on. Leaving is always possible. */
@Composable
fun ServerAskScreen(a: ServerAsk, act: Actions) {
    BackHandler { act.answerServer(false) }
    val name = "\u2068${a.name.ifBlank { str(R.string.server_word) }}\u2069"
    Page(str(if (a.record != null) R.string.record_title else R.string.no_hide_title, name), null) {
        if (a.record != null) RecordText(a.record) else Text(str(R.string.no_hide_b))
        Spacer(Modifier.height(8.dp))
        Primary(str(if (a.record != null) R.string.record_agree else R.string.no_hide_go)) { act.answerServer(true) }
        Quiet(str(R.string.record_leave)) { act.answerServer(false) }
    }
}

@Composable
fun RecordScreen(s: NodeState, back: () -> Unit) = Page(str(R.string.record_sign), back) { s.record?.let { RecordText(it) } ?: Text(str(R.string.record_none)) }

/** Lasting signs above the tabs. */
@Composable
fun Signs(s: NodeState, devices: () -> Unit, record: () -> Unit, ways: () -> Unit, report: (String) -> Unit, crashShown: () -> Unit, hidden: () -> Unit) {
    @Composable fun sign(i: Icon, t: String, go: () -> Unit) = Row(Modifier.fillMaxWidth().background(LocalTints.current.warnBg).clickable(role = Role.Button, onClick = go).heightIn(min = 40.dp).padding(16.dp, 6.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Glyph(i, size = 20.dp, color = LocalTints.current.warnText); Text(t, style = MaterialTheme.typography.bodyMedium, color = LocalTints.current.warnText)
    }
    if (s.devices.gone) sign(Icon.WARN, str(R.string.dev_gone), devices)
    s.devices.news.firstOrNull()?.let { (d, _) -> sign(Icon.WARN, str(R.string.dev_new, "\u2068${d.name.ifEmpty { str(R.string.dev_unnamed) }}\u2069"), devices) }
    if (s.devices.joining.isNotEmpty()) sign(Icon.WARN, str(R.string.join_title), devices)
    if (s.record != null) sign(Icon.WARN, str(R.string.record_sign), record)
    if (!s.paused && !s.anyWay) sign(Icon.WARN, str(R.string.no_way_sign), ways)
    if (s.hidden) sign(Icon.LOCK, str(R.string.hidden_sign), hidden)
    if (askAboutCrash(s)) { sign(Icon.WARN, str(R.string.rep_sign)) { report("") }; LaunchedEffect(Unit) { crashShown() } }
    else askAboutDraft(s)?.let { k -> sign(Icon.WARN, str(R.string.rep_draft_sign)) { report(k.id) } }
}

@Composable
fun BrokenScreen(startOver: () -> Unit) {
    var sure by rememberSaveable { mutableStateOf(false) }
    Page(str(R.string.broken), null) {
        Text(str(R.string.broken_b))
        Quiet(str(if (sure) R.string.delete_sure else R.string.broken_go), color = LocalBrand.current.danger) { if (sure) startOver() else sure = true }
    }
}
