package chat.lockdown.app

import android.content.ClipData
import android.content.ClipboardManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*
import java.util.Calendar

// Requests for help: the list, publishing one, one request, and what makes a sound.

fun helpName(k: HelpKind) = when (k) { HelpKind.RESCUE -> R.string.k_rescue; HelpKind.MEDICAL -> R.string.k_medical; HelpKind.WATER -> R.string.k_water; HelpKind.FOOD -> R.string.k_food; HelpKind.HELP -> R.string.k_help; HelpKind.GENERAL -> R.string.k_general }
private fun example(k: HelpKind) = when (k) { HelpKind.RESCUE -> R.string.kx_rescue; HelpKind.MEDICAL -> R.string.kx_medical; HelpKind.WATER -> R.string.kx_water; HelpKind.FOOD -> R.string.kx_food; HelpKind.HELP -> R.string.kx_help; HelpKind.GENERAL -> R.string.kx_general }
private fun quick(k: HelpKind) = when (k) { HelpKind.RESCUE -> R.string.kq_rescue; HelpKind.MEDICAL -> R.string.kq_medical; HelpKind.WATER -> R.string.kq_water; HelpKind.FOOD -> R.string.kq_food; HelpKind.HELP -> R.string.kq_help; HelpKind.GENERAL -> R.string.kq_general }
private fun icon(k: HelpKind) = when (k) { HelpKind.RESCUE -> Icon.RESCUE; HelpKind.MEDICAL -> Icon.MEDICAL; HelpKind.WATER -> Icon.WATER; HelpKind.FOOD -> Icon.FOOD; HelpKind.HELP -> Icon.HAND; HelpKind.GENERAL -> Icon.HORN }
/** "Rescue, 3 people" in owner's language */
fun headOf(n: Need, str: (Int) -> String, plural: (Int, Int) -> String) = str(helpName(n.kind)) + (n.people?.let { (if (str(helpName(n.kind)).any { c -> c in '\u0600'..'\u06ff' }) "\u060c " else ", ") + plural(R.plurals.help_people, it) } ?: "")

@Composable fun plural(id: Int, n: Int): String = (LocalStrings.current ?: LocalContext.current).resources.getQuantityString(id, n, n)
@Composable private fun head(n: Need): String { val c = LocalStrings.current ?: LocalContext.current; return headOf(n, c::getString) { id, k -> c.resources.getQuantityString(id, k, k) } }
@Composable private fun ago(ms: Long): String { val m = (System.currentTimeMillis() - ms) / 60_000
    return if (m < 1) str(R.string.ago_now) else if (m < 60) str(R.string.ago_min, "$m") else if (m < 24 * 60) str(R.string.ago_hour, "${m / 60}") else clock(ms) }
/** Words of someone else keep their own direction. */
private fun apart(s: String) = "\u2068$s\u2069"

/** Red is for rescue and medical only. */
@Composable private fun colors(k: HelpKind): Pair<Color, Color> = LocalBrand.current.let { b -> when (k) { HelpKind.RESCUE -> b.dangerFill to b.onDangerFill; HelpKind.MEDICAL -> LocalTints.current.badBg to b.danger; else -> b.surfaceRaised to b.ink } }

private enum class Tone { BAD, WARN, GOOD, ACCENT, CALM }
private class Said(val title: String, val sub: String, val tone: Tone)
@Composable
private fun said(h: HelpRequest, s: NodeState): Said {
    val now = System.currentTimeMillis(); val mine = h.from == s.device; val offers = h.helpers.count { it.on }
    return when {
        h.ended -> Said(str(R.string.hs_over), str(R.string.hs_over_b), Tone.CALM)
        mine && !h.sent && h.refused -> Said(str(R.string.hs_refused), str(R.string.hs_refused_b), Tone.WARN)
        mine && !h.sent -> Said(str(R.string.hs_saved), str(R.string.hs_saved_b), Tone.WARN)
        h.stale(now) && !mine -> Said(str(R.string.hs_silent, clock(h.sinceMs)), str(R.string.hs_silent_b), Tone.WARN)
        h.overdue(now) -> Said(str(R.string.hs_late), str(if (mine) R.string.hs_unread else R.string.hs_open_b), if (h.urgent) Tone.BAD else Tone.CALM)
        h.need.state == HelpState.HELPED -> Said(str(R.string.hs_coming), str(if (mine) R.string.hs_coming_mine else R.string.hs_coming_b), Tone.GOOD)
        mine -> Said(if (h.servers > 0) plural(R.plurals.help_copies, h.servers) else str(R.string.hs_sent), str(R.string.hs_unread), Tone.ACCENT).let { if (offers > 0) Said(str(R.string.hs_offer), it.title + ". " + it.sub, Tone.ACCENT) else it }
        h.offered != null -> Said(str(R.string.hs_offered_t, apart(s.help.name(h.from) ?: str(R.string.unknown_person))), str(R.string.hs_offered_b), Tone.ACCENT)
        else -> Said(str(if (h.need.kind == HelpKind.GENERAL) R.string.hs_open_g else R.string.hs_open), str(R.string.hs_open_b), if (h.urgent) Tone.BAD else Tone.CALM)
    }
}
@Composable private fun Tone.ink() = LocalBrand.current.let { b -> when (this) { Tone.BAD -> b.danger; Tone.WARN -> LocalTints.current.warnText; Tone.GOOD -> b.success; Tone.ACCENT -> b.accent; Tone.CALM -> b.inkSoft } }

/** What the badge on the tab counts: open urgent ones of others. */
fun HelpView.calls(me: String) = System.currentTimeMillis().let { t -> list.count { it.from != me && it.urgent && !it.ended && !it.hidden && !it.stale(t) && !isBlocked(it.from) } }
private fun HelpView.shown(me: String) = list.filter { it.from == me || !it.hidden && !(isBlocked(it.from) && (!it.urgent || it.ended)) }

@Composable
private fun Chip(text: String, on: Boolean, onClick: () -> Unit) = LocalBrand.current.let { b ->
    Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(if (on) b.lamp else b.surfaceRaised).clickable(role = Role.Button, onClick = onClick).semantics { selected = on }.padding(horizontal = 16.dp, vertical = 8.dp), Alignment.Center) {
        Text(text, color = if (on) b.onLamp else b.ink, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium) } }

/** The one red button of the app outside a call. */
@Composable
private fun Urgent(text: String, enabled: Boolean = true, onClick: () -> Unit) = LocalBrand.current.let { b ->
    Button(onClick, Modifier.fillMaxWidth().heightIn(min = 60.dp), enabled, shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(b.dangerFill, b.onDangerFill)) { Text(text) } }

@Composable
private fun KindTile(k: HelpKind) { val (bg, fg) = colors(k); Box(Modifier.size(48.dp).clip(RoundedCornerShape(14.dp)).background(bg), Alignment.Center) { Glyph(icon(k), size = 26.dp, color = fg) } }

// ---- The list ----

@Composable
fun HelpScreen(s: NodeState, act: Actions, sounds: () -> Unit, ask: () -> Unit, open: (String) -> Unit) {
    val b = LocalBrand.current; val now = System.currentTimeMillis()
    var only by rememberSaveable { mutableStateOf<HelpKind?>(null) }
    LaunchedEffect(s.help.list.size) { act.helpSeen() }
    val all = s.help.shown(s.device).filter { only == null || it.need.kind == only }
    val (mine, rest) = all.partition { it.from == s.device && !it.ended }
    val groups = listOf(R.string.help_g_mine to mine, R.string.help_g_open to rest.filter { !it.ended && !it.stale(now) }, R.string.help_g_silent to rest.filter { it.stale(now) }, R.string.help_g_over to rest.filter { it.ended }.take(30))
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 20.dp)) {
        item { Header(str(R.string.help_list), null) { RoundButton(Icon.BELL, str(R.string.help_sounds), b.accent, sounds) } }
        item { Box(Modifier.padding(20.dp, 4.dp, 20.dp, 12.dp)) { Urgent(str(R.string.help_ask), onClick = ask) } }
        item { Row(Modifier.horizontalScroll(rememberScrollState()).padding(20.dp, 0.dp, 20.dp, 8.dp), Arrangement.spacedBy(8.dp)) {
            Chip(str(R.string.k_all), only == null) { only = null }; HelpKind.entries.forEach { k -> Chip(str(helpName(k)), only == k) { only = k } } } }
        if (all.isEmpty()) item { Text(str(R.string.help_none), Modifier.fillMaxWidth().padding(24.dp, 36.dp), color = b.inkSoft, textAlign = androidx.compose.ui.text.style.TextAlign.Center) }
        groups.filter { it.second.isNotEmpty() }.forEach { (t, l) ->
            item(key = t) { Text(str(t), Modifier.padding(20.dp, 12.dp, 20.dp, 4.dp).semantics { heading() }, style = MaterialTheme.typography.labelMedium, color = b.inkSoft, fontWeight = FontWeight.Bold) }
            items(l, key = { it.key }) { HelpRow(it, s) { open(it.key) } }
        }
    }
}

@Composable
private fun HelpRow(h: HelpRequest, s: NodeState, go: () -> Unit) {
    val b = LocalBrand.current; val shut = s.help.isBlocked(h.from); val x = said(h, s)
    Row(Modifier.fillMaxWidth().clickable(onClick = go).padding(20.dp, 12.dp), Arrangement.spacedBy(12.dp)) {
        KindTile(h.need.kind)
        Column(Modifier.weight(1f), Arrangement.spacedBy(2.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) { Text(if (shut) str(helpName(h.need.kind)) else head(h.need), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Text(ago(h.sinceMs), style = MaterialTheme.typography.labelSmall, color = b.inkSoft) }
            // Of a blocked person only the kind and the place
            val words = (if (shut) listOf(h.need.place) else listOf(h.need.details, h.need.place)).filter { it.isNotEmpty() }
            if (!h.ended) Text(if (words.isEmpty()) str(R.string.help_no_details) else words.joinToString(" · ", transform = ::apart), style = MaterialTheme.typography.bodyMedium, maxLines = 3, overflow = TextOverflow.Ellipsis)
            Text(if (shut) str(R.string.help_blocked) else x.title + if (h.from != s.device && !h.ended && s.help.isNew(h.from)) ". " + str(R.string.help_new) else "", style = MaterialTheme.typography.labelMedium, color = if (shut) b.inkSoft else x.tone.ink())
        }
    }
}

/** One line in the public room that leads to the request. */
@Composable
fun HelpLine(key: String, s: NodeState, open: (String) -> Unit) {
    val h = s.help[key]; val b = LocalBrand.current
    Row(Modifier.clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).then(if (h != null) Modifier.clickable { open(key) } else Modifier).heightIn(min = 48.dp).padding(12.dp, 8.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Glyph(h?.let { icon(it.need.kind) } ?: Icon.RESCUE, color = if (h?.urgent == true && !h.ended) b.danger else b.accent)
        Text(h?.let { head(it.need) } ?: str(R.string.help_line), fontWeight = FontWeight.Medium)
        if (h != null) Glyph(Icon.NEXT, size = 18.dp, color = b.inkSoft)
    }
}

// ---- Publishing ----

@Composable
fun HelpPickScreen(back: () -> Unit, pick: (HelpKind) -> Unit) = Page(str(R.string.help_what), back) {
    HelpKind.entries.chunked(2).forEach { two -> Row(Modifier.height(IntrinsicSize.Min), Arrangement.spacedBy(12.dp)) { two.forEach { k ->
        val (bg, fg) = colors(k)
        Column(Modifier.weight(1f).fillMaxHeight().heightIn(min = if (k.urgent) 180.dp else 148.dp).clip(RoundedCornerShape(20.dp)).background(bg).clickable(role = Role.Button) { pick(k) }.padding(18.dp), Arrangement.SpaceBetween) {
            Glyph(icon(k), size = 44.dp, color = fg)
            Column { Text(str(helpName(k)), style = MaterialTheme.typography.headlineSmall, color = fg); Text(str(example(k)), style = MaterialTheme.typography.bodySmall, color = fg) }
        }
    } } }
    Text(str(R.string.help_everyone), Modifier.fillMaxWidth(), color = LocalBrand.current.inkSoft, style = MaterialTheme.typography.bodyMedium)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HelpFormScreen(k: HelpKind, s: NodeState, act: Actions, back: () -> Unit, published: (String) -> Unit) {
    val b = LocalBrand.current
    var details by rememberSaveable { mutableStateOf("") }; var place by rememberSaveable { mutableStateOf("") }; var people by rememberSaveable { mutableIntStateOf(1) }
    // Asked anew for every request, and never remembered
    var position by rememberSaveable { mutableStateOf<String?>(null) }; var seeking by remember { mutableStateOf(false) }; var lost by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }; var problem by remember { mutableStateOf<Int?>(null) }; var askTime by rememberSaveable { mutableStateOf(false) }
    DisposableEffect(Unit) { onDispose { act.stopPosition() } }
    val counts = k != HelpKind.GENERAL && k != HelpKind.HELP; val full = s.help.list.count { it.from == s.device && !it.ended } >= HelpBook.EACH
    fun publish() {
        if (busy) return
        busy = true; problem = null
        if (s.hidden) act.hidden(false)
        if (s.paused) act.pause(false)
        act.publishHelp(k, people.takeIf { counts }, place, details, position) { key -> busy = false; if (key != null) published(key) else problem = R.string.help_too_long }
    }
    Box { Column(Modifier.fillMaxSize().background(b.bg).safeDrawingPadding()) {
        Header(str(R.string.help_title, str(helpName(k))), back) { KindTile(k); Spacer(Modifier.width(8.dp)) }
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp, 12.dp), Arrangement.spacedBy(14.dp)) {
            if (k.urgent) Text(str(R.string.help_call_first), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.badBg).padding(14.dp, 12.dp), color = b.danger, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            Text(str(R.string.help_det), style = MaterialTheme.typography.titleSmall)
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { str(quick(k)).split('|').forEach { q -> Chip(q, details == q) { details = if (details == q) "" else q } } }
            Field(details, R.string.help_det_h, R.string.help_det, 120, Need.DETAILS, 2) { details = it }
            Text(str(R.string.help_where), style = MaterialTheme.typography.titleSmall)
            Field(place, R.string.help_where_h, R.string.help_where, 40, Need.PLACE, 1) { place = it }
            Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).clickable(!seeking, role = Role.Button) {
                if (position != null) position = null else { seeking = true; lost = false; act.position { p -> if (seeking) { seeking = false; position = p; lost = p == null } } }
            }.heightIn(min = 48.dp).padding(14.dp, 10.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Glyph(if (position != null) Icon.CHECK else Icon.PIN, size = 22.dp, color = b.accent)
                Text(position?.let { str(R.string.help_loc_on, it.substringAfterLast(',')) } ?: str(if (seeking) R.string.help_loc_wait else if (lost) R.string.help_loc_no else R.string.help_loc), style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
            }
            if (counts) Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(str(R.string.help_count), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall)
                Count("−", str(R.string.help_less)) { people = (people - 1).coerceAtLeast(1) }
                Text("$people", Modifier.widthIn(min = 40.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleLarge, textAlign = androidx.compose.ui.text.style.TextAlign.Center)
                Count("+", str(R.string.help_more)) { people = (people + 1).coerceAtMost(99) }
            }
        }
        HorizontalDivider(color = b.divider)
        Column(Modifier.padding(20.dp, 12.dp, 20.dp, 16.dp), Arrangement.spacedBy(10.dp)) {
            s.help.borrowed?.let { Text(str(R.string.help_borrowed, both(it)), color = LocalTints.current.warnText, style = MaterialTheme.typography.bodyMedium) }
            Text(str(if (k == HelpKind.MEDICAL) R.string.help_public_med else R.string.help_public), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
            (if (full) R.string.help_three else problem)?.let { Text(str(it), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = b.danger, style = MaterialTheme.typography.bodyMedium) }
            val label = str(if (s.hidden) R.string.help_unhide else if (s.paused) R.string.on_publish else R.string.help_publish); val go = { if (s.help.lost) askTime = true else publish() }
            if (k.urgent) Urgent(label, !full && !busy, go) else Primary(label, enabled = !full && !busy, onClick = go)
        }
    }
    if (askTime) TimeSheet(k.urgent, { askTime = false }) { act.setTime(it); askTime = false; publish() } }
}

@Composable private fun Count(sign: String, label: String, go: () -> Unit) = Box(Modifier.size(52.dp).clip(RoundedCornerShape(12.dp)).background(LocalBrand.current.surfaceRaised).clickable(role = Role.Button, onClick = go).semantics { contentDescription = label }, Alignment.Center) { Text(sign, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.titleLarge) }

/** Text that fits the message in every script: [most] characters and [bytes] once written out. */
@Composable
private fun Field(value: String, hint: Int, label: Int, most: Int, bytes: Int, lines: Int, set: (String) -> Unit) { val name = str(label)
    OutlinedTextField(value, { t -> t.replace('\n', ' ').let { if (it.length <= most && it.toByteArray().size <= bytes) set(it) } }, Modifier.fillMaxWidth().semantics { contentDescription = name }, minLines = lines, maxLines = 4, singleLine = lines == 1, placeholder = { Text(str(hint)) }, shape = RoundedCornerShape(12.dp)) }

@Composable private fun both(ms: Long): String { val c = LocalStrings.current ?: LocalContext.current; val d = java.util.Date(ms); return android.text.format.DateFormat.getDateFormat(c).format(d) + " " + android.text.format.DateFormat.getTimeFormat(c).format(d) }

@Composable
internal fun TimeSheet(urgent: Boolean, cancel: () -> Unit, go: (Long) -> Unit) {
    val c = LocalContext.current; var ms by rememberSaveable { mutableLongStateOf(Node.BORN + 12 * 3_600_000L) }
    Sheet(str(R.string.help_time_t), cancel) {
        Text(str(R.string.help_time_b))
        val at = Calendar.getInstance().apply { timeInMillis = ms }; val sys = LocalStrings.current ?: c
        Line(str(R.string.help_date), android.text.format.DateFormat.getLongDateFormat(sys).format(at.time), {}) {
            android.app.DatePickerDialog(c, { _, y, m, d -> ms = (at.clone() as Calendar).apply { set(y, m, d) }.timeInMillis }, at[Calendar.YEAR], at[Calendar.MONTH], at[Calendar.DAY_OF_MONTH]).apply { datePicker.minDate = Node.BORN }.show() }
        Line(str(R.string.help_time), android.text.format.DateFormat.getTimeFormat(sys).format(at.time), {}) {
            android.app.TimePickerDialog(c, { _, h, m -> ms = (at.clone() as Calendar).apply { set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m) }.timeInMillis }, at[Calendar.HOUR_OF_DAY], at[Calendar.MINUTE], android.text.format.DateFormat.is24HourFormat(c)).show() }
        if (urgent) Urgent(str(R.string.help_time_go), ms >= Node.BORN) { go(ms) } else Primary(str(R.string.help_time_go), enabled = ms >= Node.BORN) { go(ms) }
        Quiet(str(R.string.cancel), onClick = cancel)
    }
}

/** A question over the page, at its foot. */
@Composable
private fun Sheet(title: String, close: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) {
    BackHandler { close?.invoke() }
    Box(Modifier.fillMaxSize().background(DarkBrandColors.bg.copy(alpha = .8f)).pointerBlock(close), Alignment.BottomCenter) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)).background(LocalBrand.current.bg).pointerBlock(null).imePadding().navigationBarsPadding().verticalScroll(rememberScrollState()).padding(20.dp), Arrangement.spacedBy(14.dp)) {
            Text(title, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleLarge); content()
        }
    }
}
@Composable private fun Modifier.pointerBlock(go: (() -> Unit)?) = clickable(remember { androidx.compose.foundation.interaction.MutableInteractionSource() }, null, onClick = { go?.invoke() })

// ---- One request ----

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun HelpDetailScreen(key: String, s: NodeState, act: Actions, back: () -> Unit, chat: (String) -> Unit) {
    val h = s.help[key]
    // One published a moment ago may not be in the list yet
    if (h == null) { LaunchedEffect(key) { kotlinx.coroutines.delay(2_000); back() }; return Box(Modifier.fillMaxSize().background(LocalBrand.current.bg)) }
    val b = LocalBrand.current; val mine = h.from == s.device; val now = System.currentTimeMillis(); val name = s.help.name(h.from); val shut = s.help.isBlocked(h.from)
    var offering by rememberSaveable { mutableStateOf(false) }
    val guests = h.guests.toList()
    Box { Column(Modifier.fillMaxSize().background(b.bg).safeDrawingPadding()) {
        Header(if (mine) str(R.string.help_yours) else str(R.string.help_from, apart(name ?: str(R.string.unknown_person))), back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(20.dp, 8.dp, 20.dp, 16.dp), Arrangement.spacedBy(14.dp)) {
            val (bg, fg) = colors(h.need.kind)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(bg).padding(18.dp), Arrangement.spacedBy(8.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { Glyph(icon(h.need.kind), size = 36.dp, color = fg); Text(head(h.need), style = MaterialTheme.typography.headlineSmall, color = fg) }
                if (h.need.details.isNotEmpty()) Text(apart(h.need.details), style = MaterialTheme.typography.bodyLarge, fontWeight = FontWeight.Medium, color = fg)
                if (h.need.place.isNotEmpty()) Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) { Glyph(Icon.PIN, size = 20.dp, color = fg); Text(apart(h.need.place), color = fg) }
            }
            h.need.position?.let { p -> val c = LocalContext.current; val point = p.substringBeforeLast(',').replace(",", ", "); var copied by remember { mutableStateOf(false) }
                Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).padding(14.dp, 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("\u2066$point\u2069\n" + str(R.string.help_accuracy, p.substringAfterLast(',')), Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                    TextButton({ c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(null, point)); copied = true }) { Text(str(if (copied) R.string.help_copied else R.string.help_copy), color = b.accent) }
                } }
            Text(str(R.string.help_by, apart(name ?: if (mine) s.myName.orEmpty() else str(R.string.unknown_person)), ago(h.sinceMs)) + if (mine) "" else if (shut) ". " + str(R.string.help_blocked) else if (s.help.isNew(h.from)) ". " + str(R.string.help_new) else "", color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
            val x = said(h, s); val t = LocalTints.current
            val (sb, sf) = when (x.tone) { Tone.BAD -> t.badBg to b.danger; Tone.WARN -> t.warnBg to t.warnText; else -> b.surfaceRaised to b.ink }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(sb).padding(16.dp, 14.dp).semantics { liveRegion = LiveRegionMode.Polite }) { Text(x.title, style = MaterialTheme.typography.titleSmall, color = sf); Text(x.sub, style = MaterialTheme.typography.bodyMedium, color = sf) }
            if (mine && !h.ended) s.help.redated?.let { Text(str(R.string.help_redated, both(it)), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(t.warnBg).padding(16.dp, 12.dp), color = t.warnText, style = MaterialTheme.typography.bodyMedium) }
            if (mine) {
                // Those I accepted, then those known for longer, then newcomers
                val offers = h.helpers.filter { it.on }.sortedWith(compareBy({ s.help.people[it.id]?.knows ?: Knows.NEW }, { it.atMs }))
                if (!h.ended || offers.isNotEmpty()) Text(str(if (offers.isEmpty()) R.string.help_no_offers else R.string.help_offers), style = MaterialTheme.typography.titleSmall)
                offers.forEach { o -> Column(Modifier.fillMaxWidth().border(1.dp, b.divider, RoundedCornerShape(16.dp)).padding(14.dp), Arrangement.spacedBy(10.dp)) {
                    Column {
                        Text(apart(s.help.name(o.id) ?: str(R.string.unknown_person)), style = MaterialTheme.typography.titleSmall)
                        Text(o.eta?.let { plural(R.plurals.help_eta, it) } ?: str(R.string.help_can), style = MaterialTheme.typography.bodyMedium)
                        if (o.text.isNotEmpty()) Text(apart(o.text), style = MaterialTheme.typography.bodyMedium)
                        if (s.help.isNew(o.id)) Text(str(R.string.help_new), style = MaterialTheme.typography.labelMedium, color = b.inkSoft)
                    }
                    // One above the other: side by side they do not fit in every language
                    if (!h.ended && !h.helperOn(now)) Primary(str(R.string.help_coming)) { act.changeHelp(key, HelpState.HELPED, o.eta) }
                    Quiet(str(R.string.help_msg)) { chat(o.id) }
                } }
            }
        }
        if (!h.ended) { HorizontalDivider(color = b.divider); Column(Modifier.padding(20.dp, 12.dp, 20.dp, 16.dp), Arrangement.spacedBy(8.dp)) {
            if (mine) {
                if (h.need.state == HelpState.HELPED) { Text(str(R.string.help_arrived), Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center); Quiet(str(R.string.help_nobody)) { act.changeHelp(key, HelpState.OPEN) } }
                else if (h.wearing(now)) { Text(str(R.string.help_still), Modifier.fillMaxWidth(), style = MaterialTheme.typography.titleSmall, textAlign = androidx.compose.ui.text.style.TextAlign.Center); Primary(str(R.string.help_still_yes)) { act.changeHelp(key, HelpState.OPEN) } }
                if (h.need.state == HelpState.HELPED) Primary(str(R.string.help_done)) { act.changeHelp(key, HelpState.DONE) } else Quiet(str(R.string.help_done)) { act.changeHelp(key, HelpState.DONE) }
            } else if (h.from !in s.help.own) {
                if (h.offered != null) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) { Quiet(str(R.string.help_cannot), Modifier.weight(1f)) { act.offerHelp(key, false, null, "") }; Primary(str(R.string.help_msg), Modifier.weight(1f)) { chat(h.from) } }
                else if (shut) Quiet(str(R.string.unblock)) { act.block(h.from, false) }
                else if (name == null) Text(str(R.string.help_no_card), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
                else Primary(str(R.string.help_can), Modifier.heightIn(min = 60.dp)) { offering = true }
                if (h.offered == null) TextButton({ act.hideHelp(key); back() }, Modifier.fillMaxWidth().heightIn(min = 44.dp)) { Text(str(R.string.help_hide), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium) }
            }
        } }
    }
    if (offering) OfferSheet(s.paused, { offering = false }) { eta, text -> if (s.paused) act.pause(false); act.offerHelp(key, true, eta, text); offering = false }
    if (h.ended && guests.isNotEmpty()) {
        var keep by rememberSaveable { mutableStateOf(listOf<String>()) }
        Sheet(str(R.string.help_keep), back) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { guests.forEach { id -> Chip(apart(s.help.name(id) ?: str(R.string.unknown_person)), id in keep) { keep = if (id in keep) keep - id else keep + id } } }
            Text(str(R.string.help_keep_b), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
            Primary(str(R.string.help_keep_go)) { act.keepHelpers(key, keep.toSet()) }
        }
    } }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun OfferSheet(paused: Boolean, cancel: () -> Unit, send: (Int?, String) -> Unit) = Sheet(str(R.string.help_when), cancel) {
    var eta by rememberSaveable { mutableStateOf<Int?>(10) }; var text by rememberSaveable { mutableStateOf("") }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) { listOf(10, 30, 60, null).forEach { m -> Chip(m?.let { plural(R.plurals.help_in, it) } ?: str(R.string.help_unsure), eta == m) { eta = m } } }
    Field(text, R.string.help_word, R.string.help_word, 100, 400, 1) { text = it }
    Text(str(R.string.help_offer_b), color = LocalBrand.current.inkSoft, style = MaterialTheme.typography.bodySmall)
    Primary(str(if (paused) R.string.on_send else R.string.help_offer_go)) { send(eta, text) }
    Quiet(str(R.string.cancel), onClick = cancel)
}

// ---- Sounds ----

@Composable
fun HelpSoundsScreen(s: NodeState, act: Actions, back: () -> Unit) = Page(str(R.string.help_sounds), back) {
    val b = LocalBrand.current
    Text(str(R.string.help_sounds_b))
    HelpKind.entries.forEach { k -> Row(Modifier.heightIn(min = 64.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Glyph(icon(k), size = 26.dp); Text(str(helpName(k)), Modifier.weight(1f), fontWeight = FontWeight.Medium)
        Row(Modifier.clip(RoundedCornerShape(22.dp)).background(b.surfaceRaised).padding(2.dp)) { listOf(true to R.string.help_sound, false to R.string.help_silent).forEach { (on, t) -> Chip(str(t), (k in s.help.sounds) == on) { act.helpSound(k, on) } } }
    } }
    Text(str(R.string.help_sounds_c), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
}
