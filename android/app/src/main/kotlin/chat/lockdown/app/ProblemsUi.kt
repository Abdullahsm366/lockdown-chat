package chat.lockdown.app

import androidx.compose.foundation.background
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*
import org.json.JSONObject

/** [fresh]: the app closed by itself and nobody was asked about it yet. [server]: the connected one, if it takes reports, and whether it [passes] them on. */
data class ProblemsView(val mode: Reporting = Reporting.ASK, val site: Boolean = true, val fresh: Boolean = false, val server: Recipient? = null, val passes: Boolean = false,
    val auto: Recipient? = null, val kept: List<KeptReport> = emptyList(), val sent: List<SentReport> = emptyList())

/** One quiet line, and never while something matters more. */
private fun calm(s: NodeState) = s.call == null && s.ended == null && s.help.list.none { !it.ended && (it.from == s.myId || it.from == s.device) }
fun askAboutCrash(s: NodeState) = s.problems.fresh && s.problems.mode == Reporting.ASK && calm(s)
/** A draft that can go now, because there is a server to name. */
fun askAboutDraft(s: NodeState) = if (s.problems.server == null || !calm(s)) null else s.problems.kept.firstOrNull { it.to == null && !it.asked }

private fun named(r: Recipient) = "\u2068${r.name}\u2069"
/** Why no server can be named now. */
@Composable private fun noServer(s: NodeState) = str(if (s.phase == ServerPhase.ONLINE) R.string.rep_old_server else R.string.rep_no_server)

@Composable
fun ProblemsScreen(s: NodeState, act: Actions, back: () -> Unit, report: (String) -> Unit) = Page(str(R.string.rep_title), back) {
    val b = LocalBrand.current; val p = s.problems
    Text(str(R.string.rep_what), style = MaterialTheme.typography.bodyMedium)
    Column(Modifier.selectableGroup()) {
        listOf(Reporting.ASK to R.string.rep_ask, Reporting.AUTO to R.string.rep_auto, Reporting.NEVER to R.string.rep_never).forEach { (m, t) ->
            val may = m != Reporting.AUTO || p.server != null || p.mode == m
            Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).selectable(m == p.mode, may, Role.RadioButton) { if (m != p.mode) act.reporting(m, p.server) }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
                RadioButton(m == p.mode, null, enabled = may); Text(str(t), color = if (may) b.ink else b.inkSoft) }
        }
    }
    Text(when (p.mode) { Reporting.ASK -> str(R.string.rep_ask_b); Reporting.AUTO -> str(R.string.rep_auto_b, p.auto?.let(::named).orEmpty()); Reporting.NEVER -> str(R.string.rep_never_b) }, style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
    if (p.mode != Reporting.AUTO) Text(if (p.server != null) str(R.string.rep_auto_for, named(p.server)) else str(R.string.rep_auto_no), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
    if (p.mode == Reporting.AUTO) Site(s, p.site, act::reportSite)
    Primary(str(R.string.rep_go)) { report("") }
    if (p.kept.isNotEmpty()) Text(str(R.string.rep_kept), style = MaterialTheme.typography.titleSmall)
    p.kept.asReversed().forEach { k -> Quiet(k.to?.let { str(R.string.rep_waits, named(it)) } ?: str(R.string.rep_draft)) { report(k.id) }; if (k.later) Text(str(R.string.rep_slow), style = MaterialTheme.typography.bodySmall, color = b.inkSoft) }
    if (p.sent.isNotEmpty()) { Text(str(R.string.rep_sent), style = MaterialTheme.typography.titleSmall); Text(str(R.string.rep_sent_b), style = MaterialTheme.typography.bodySmall, color = b.inkSoft) }
    p.sent.asReversed().forEach { x -> SelectionContainer { Text("\u2068${x.day}\u2069 \u00b7 \u2068${x.to}\u2069\n\u2068${x.id}\u2069" + if (x.refused) "\n" + str(R.string.rep_refused) else "", style = MaterialTheme.typography.bodySmall) } }
}

@Composable private fun Site(s: NodeState, on: Boolean, set: (Boolean) -> Unit) = Toggle(str(R.string.rep_site), str(if (s.problems.server != null && !s.problems.passes) R.string.rep_site_off else R.string.rep_site_b), on, set)

/** Shows exactly what goes and to whom, before it goes. [id] is a report that is kept already, or empty for a new one. */
@Composable
fun ReportScreen(id: String, s: NodeState, act: Actions, back: () -> Unit) {
    val old = remember { s.problems.kept.firstOrNull { it.id == id } }
    var draft by rememberSaveable { mutableStateOf(old?.let { Reports.with(it.report, "").toString() }) }
    var note by rememberSaveable { mutableStateOf(old?.report?.optString("note").orEmpty()) }
    var site by rememberSaveable { mutableStateOf(old?.site ?: s.problems.site) }
    /** What became of it, in words. */
    var end by rememberSaveable { mutableStateOf<String?>(null) }
    LaunchedEffect(Unit) { if (draft == null) act.draftReport { draft = it } else if (old != null) act.draftSeen(id) }
    Page(str(R.string.rep_go), back) {
        val b = LocalBrand.current
        end?.let { Text(it); Primary(str(R.string.rep_done), onClick = back); return@Page }
        val d = draft ?: return@Page
        val to = s.problems.server
        Text(str(R.string.rep_what), style = MaterialTheme.typography.bodyMedium)
        Text(if (to != null) str(R.string.rep_now, named(to)) else noServer(s), style = MaterialTheme.typography.titleSmall)
        old?.to?.takeIf { it.id != to?.id }?.let { Text(str(R.string.rep_waits, named(it)), style = MaterialTheme.typography.bodyMedium) }
        OutlinedTextField(note, { note = ProblemReport.note(it) }, Modifier.fillMaxWidth(), label = { Text(str(R.string.rep_note)) }, supportingText = { Text(str(R.string.rep_note_b)) }, minLines = 2, shape = RoundedCornerShape(12.dp))
        Site(s, site) { site = it }
        Text(str(R.string.rep_exact), style = MaterialTheme.typography.titleSmall)
        val shown = remember(d, note) { Reports.with(JSONObject(d), note).toString(2).replace("\\/", "/") }
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { SelectionContainer { Text(shown, Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).heightIn(max = 340.dp).verticalScroll(rememberScrollState()).padding(12.dp), style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace) } }
        val sent = to?.let { str(R.string.rep_thanks, named(it)) } ?: str(R.string.rep_saved)
        // One that waits for another server stays with it, unless its owner approves this one
        if (to != null || old?.to == null) Primary(str(if (to != null) R.string.rep_send else R.string.rep_save)) { act.keepReport(d, note, site, to); end = sent }
        Quiet(str(R.string.rep_delete), color = b.danger) { act.dropReport(d); back() }
    }
}
