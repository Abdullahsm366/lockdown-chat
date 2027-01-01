package chat.lockdown.app

import kotlin.math.abs
import androidx.compose.ui.draw.drawBehind
import org.json.JSONObject
import org.json.JSONArray
import android.provider.Settings
import android.text.format.DateFormat
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Date

enum class Tab(val title: Int, val icon: Icon) {
    RADAR(R.string.tab_radar, Icon.RADAR), CHATS(R.string.tab_chats, Icon.CHAT), HELP(R.string.help_list, Icon.RESCUE), HOOD(R.string.tab_room, Icon.HOOD), SETTINGS(R.string.tab_settings, Icon.GEAR)
}

@Composable
fun <T> dbState(initial: T, vararg keys: Any?, read: () -> T): State<T> =
    produceState(initial, *keys) { value = withContext(Dispatchers.IO) { read() } }

/** What came is read only while the person can see it. A chat left open behind another app, a dark screen or a lock keeps its notice. */
@Composable
fun Seen(list: List<ChatMessage>, chat: String, act: Actions) {
    val page = androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    LaunchedEffect(page, chat, list.size, list.lastOrNull()?.key) {
        if (list.isNotEmpty()) page.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // Coming back, a lock takes the place of this page with the next picture, and that ends this
            repeat(2) { withFrameNanos { } }
            while (act.covered()) delay(300)
            act.read(chat)
        }
    }
}

/** Pages above the tabs, as strings so they survive rotation. */
private const val FILE = "file:"; private const val WIFI = "wifi"; private const val JOIN = "join"; private const val TECH = "tech"; private const val LICENSES = "licenses"; private const val LEGAL = "legal:"
private const val REQUESTS = "requests"; private const val SHUT = "shut"; private const val CALLS = "calls"; private const val HIDDEN = "hidden"; private const val LOCK = "lock"; private const val RECORD = "record"
private const val HELP = Notices.HELP; private const val HELP_PICK = "helppick"; private const val HELP_FORM = "helpform:"; private const val HELP_SOUNDS = "helpsounds"
/** A request to open a chat with push to talk ready. */
private const val TALK = "talk:"
private const val DEVICES = Notices.DEVICES; private const val LINK = "link:"; private const val JOINING = "joining"; private const val RECOVERY = "recovery"
private const val PROBLEMS = "problems"; private const val REPORT = "report:"
private const val SAFETY = "safety:"; private const val WHERE = "where:"; private const val CHAT = "chat:"

@Composable
fun Root(s: NodeState, lang: String, act: Actions, db: Db, chatRequest: MutableStateFlow<String?>, node: Node? = null, lock: LockView = LockView(), phoneLocked: Boolean = false) {
    if (s.broken) return BrokenScreen(act::startOver)
    if (!s.loaded) { Box(Modifier.fillMaxSize().background(Field.bg)); return }
    var onboarding by rememberSaveable { mutableStateOf(false) }
    if (s.myName == null || onboarding || s.devices.flow?.step == LinkFlow.Step.DONE && s.devices.flow.isNew && s.devices.flow.use == Linking.LINK) { Onboarding(s, lang, act, { onboarding = it }); return }

    // Asked before the pages, because the notice's button also leads here
    var stopping by rememberSaveable { mutableStateOf(false) }
    val wants by chatRequest.collectAsState()
    LaunchedEffect(wants, lock.locked) { if (lock.locked) stopping = false else if (wants == Notices.STOP) { stopping = !s.paused; chatRequest.value = null } }
    if (stopping && !lock.locked && !phoneLocked) AlertDialog({ stopping = false }, { TextButton({ stopping = false; act.pause(true) }) { Text(str(R.string.stop_all), color = LocalBrand.current.danger) } }, dismissButton = { TextButton({ stopping = false }) { Text(str(R.string.cancel)) } },
        title = { Text(str(R.string.stop_q), style = MaterialTheme.typography.titleLarge) }, text = { Text(str(R.string.stop_b), style = MaterialTheme.typography.bodyMedium) }, containerColor = LocalBrand.current.surface)

    val keep = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
    val call = s.call ?: s.ended
    var folded by rememberSaveable(call?.id, call?.phase == CallPhase.INCOMING) { mutableStateOf(false) }
    // Only the page of an incoming call may cover the phone's own lock, and only while it shows
    val over = s.call?.outgoing == false && (!folded || lock.locked)
    LaunchedEffect(over) { act.overPhoneLock(over) }
    if (phoneLocked && s.call == null) { Box(Modifier.fillMaxSize().background(Field.bg)); return }
    if (lock.locked) return if (call != null) CallScreen(call, s, act, db, node, {}, true) { if (s.call == null) act.closeEnded() } else LockScreen(s, lock, act)
    if (lock.used.isNotEmpty() && !phoneLocked) UsedNote(lock.used, act)
    if (call != null && (!folded || phoneLocked)) return CallScreen(call, s, act, db, node, { act.closeEnded(); chatRequest.value = TALK + call.peerId }) { act.pastPhoneLock { if (s.call == null) act.closeEnded() else folded = true; chatRequest.value = call.peerId } }
    if (s.serverAsk != null) return ServerAskScreen(s.serverAsk, act)
    // The place in the pages stays while the lock or a call covers them
    keep.SaveableStateProvider("pages") {
        if (call != null) Column(Modifier.background(Field.server)) { CallBar(call) { folded = false }; Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) { Pages(s, lang, act, db, chatRequest, node, lock) { stopping = true } } }
        else if (s.paused) Column(Modifier.background(Field.bg)) { StoppedBar { act.pause(false) }; Box(Modifier.weight(1f).consumeWindowInsets(WindowInsets.statusBars)) { Pages(s, lang, act, db, chatRequest, node, lock) {} } }
        else Pages(s, lang, act, db, chatRequest, node, lock) { stopping = true }
    }
}

@Composable
private fun Pages(s: NodeState, lang: String, act: Actions, db: Db, chatRequest: MutableStateFlow<String?>, node: Node?, lock: LockView, stop: () -> Unit) {
    var tab by rememberSaveable { mutableStateOf(Tab.RADAR) }
    var stack by rememberSaveable { mutableStateOf(listOf<String>()) }
    var talkIn by rememberSaveable { mutableStateOf<String?>(null) }
    fun open(p: String) { stack = stack + p }
    fun back() { stack = stack.dropLast(1) }
    val requested by chatRequest.collectAsState()
    LaunchedEffect(requested) { requested?.takeIf { it != Notices.STOP }?.let { if (it.startsWith(HELP)) { tab = Tab.HELP; stack = if (it == HELP) emptyList() else listOf(it) } else { talkIn = it.takeIf { r -> r.startsWith(TALK) }?.removePrefix(TALK); stack = listOf(if (it == Notices.REQUESTS) REQUESTS else if (it == DEVICES) DEVICES else CHAT + it.removePrefix(TALK)) }; chatRequest.value = null } }
    val top = stack.lastOrNull()
    LaunchedEffect(top) { act.opened(top?.takeIf { it.startsWith(CHAT) }?.removePrefix(CHAT)) }

    if (top != null) {
        BackHandler { back() }
        when {
            top == JOIN -> ScanScreen(::back, act::joinShared) { act.connect(it); if (it.wifiSsid != null) act.joinWifi(it); stack = emptyList(); tab = Tab.HOOD }
            top.startsWith(FILE) -> chat.lockdown.core.FileNote.fromText(top.removePrefix(FILE))?.let { n -> node?.let { FileScreen(n, it::openCopy, ::back) } }
            top == WIFI -> WifiShareScreen(s, null, null, act, db, ::back)
            top.startsWith("$WIFI:") -> WifiShareScreen(s, null, top.removePrefix("$WIFI:"), act, db, ::back)
            top.startsWith("$WIFI=") -> WifiShareScreen(s, chat.lockdown.core.WifiShare.fromText(top.removePrefix("$WIFI=")), null, act, db, ::back)
            top.startsWith(TECH) -> TechPages(top.removePrefix(TECH), s, act, db, ::back) { open(TECH + it) }
            top == REQUESTS -> RequestsScreen(s, act, db, ::back) { open(CHAT + it) }
            top == SHUT -> ShutOutScreen(s, act, db, ::back)
            top == CALLS -> CallLogScreen(s, act, db, ::back) { open(CHAT + it) }
            top == HELP_PICK -> HelpPickScreen(::back) { open(HELP_FORM + it.name) }
            top.startsWith(HELP_FORM) -> HelpFormScreen(HelpKind.valueOf(top.removePrefix(HELP_FORM)), s, act, ::back) { stack = listOf(HELP + it) }
            top == HELP_SOUNDS -> HelpSoundsScreen(s, act, ::back)
            top.startsWith(HELP) -> HelpDetailScreen(top.removePrefix(HELP), s, act, ::back) { open(CHAT + it) }
            top == DEVICES -> DevicesScreen(s, act, ::back, { use, isNew -> open("$LINK$use:$isNew") }, { open(JOINING) }) { open(RECOVERY) }
            top == JOINING -> JoinScreen(::back) { isNew -> open("$LINK${Linking.MERGE}:$isNew") }
            top.startsWith(LINK) -> top.removePrefix(LINK).split(':').let { (use, isNew) -> Owner(str(if (use == Linking.MERGE) R.string.join_title else R.string.dev_add), lock, act, false, ::back) { LinkScreen(use, isNew.toBoolean(), s, act, ::back) { stack = listOf(DEVICES) } } }
            top == RECOVERY -> Owner(str(R.string.rec_title), lock, act, true, ::back) { RecoveryScreen(act, ::back) }
            top == PROBLEMS -> ProblemsScreen(s, act, ::back) { open(REPORT + it) }
            top.startsWith(REPORT) -> ReportScreen(top.removePrefix(REPORT), s, act, ::back)
            top == LOCK -> LockSettings(lock, act, ::back)
            top == HIDDEN -> HiddenScreen(s, act, ::back)
            top == RECORD -> RecordScreen(s, ::back)
            top == LICENSES -> LicensesScreen(::back)
            top.startsWith(LEGAL) -> LegalScreen(top.removePrefix(LEGAL), lang, ::back)
            top.startsWith(SAFETY) -> SafetyScreen(top.removePrefix(SAFETY), s, act, db, ::back) { stack = emptyList() }
            top.startsWith(WHERE) -> WhereScreen(top.removePrefix(WHERE), s, act, db, ::back)
            top == CHAT + ROOM_CHAT -> RoomScreen(s, act, db, node, ::back, ::open)
            else -> top.removePrefix(CHAT).let { id -> ChatScreen(id, s, act, db, node, talkIn == id, { talkIn = null; back() }, { open(SAFETY + id) }, { open(it) }) { open(WHERE + it) } }
        }
        return
    }
    BackHandler(tab != Tab.RADAR) { tab = Tab.RADAR }
    val unread by dbState(0, s.revision) { db.chats().sumOf { it.unread } + db.requests().size + db.unread(ROOM_CHAT) }
    val calls = s.help.calls(s.device)
    Column(Modifier.fillMaxSize().background(LocalBrand.current.bg)) {
        Box(Modifier.weight(1f)) {
            when (tab) {
                Tab.RADAR -> { if (s.call == null && !s.paused) TopSigns(light = true); RadarScreen(s, act, stop, onChat = { open(CHAT + it) }, onSafety = { open(SAFETY + it) }, onTech = { open(TECH) }, onSettings = { tab = Tab.SETTINGS }, onHood = { tab = Tab.HOOD }, onChats = { tab = Tab.CHATS }, onJoin = { open(JOIN) }) }
                Tab.CHATS -> ChatsScreen(s, db, { open(REQUESTS) }, { open(CALLS) }) { open(CHAT + it) }
                Tab.HELP -> HelpScreen(s, act, { open(HELP_SOUNDS) }, { open(HELP_PICK) }) { open(HELP + it) }
                Tab.HOOD -> HoodScreen(s, act, { open(JOIN) }, { open(WIFI) }) { open(CHAT + it) }
                Tab.SETTINGS -> SettingsScreen(s, lock, lang, act, db, stop, ::open)
            }
        }
        Signs(s, { open(DEVICES) }, { open(RECORD) }, { open(TECH) }, { open(REPORT + it) }, act::crashShown) { tab = Tab.SETTINGS }
        HorizontalDivider(color = LocalBrand.current.divider)
        Row(Modifier.navigationBarsPadding().fillMaxWidth().padding(horizontal = 6.dp)) {
            Tab.entries.forEach { t ->
                val c = if (t == tab) LocalBrand.current.accent else LocalBrand.current.inkSoft
                Column(Modifier.weight(1f).heightIn(min = 64.dp).clickable(role = androidx.compose.ui.semantics.Role.Tab) { tab = t }.padding(vertical = 8.dp), Arrangement.spacedBy(4.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
                    BadgedBox({ if (t == Tab.HELP && calls > 0) Badge(containerColor = LocalBrand.current.dangerFill, contentColor = LocalBrand.current.onDangerFill) { Text(if (calls > 99) "99+" else "$calls") } else if (t == Tab.CHATS && unread > 0) Badge(containerColor = LocalBrand.current.lamp, contentColor = LocalBrand.current.onLamp) { Text(if (unread > 99) "99+" else "$unread") } }) { Glyph(t.icon, color = c) }
                    Text(str(t.title), style = MaterialTheme.typography.labelSmall, color = c, fontWeight = if (t == tab) FontWeight.Bold else FontWeight.Medium, maxLines = 1)
                }
            }
        }
    }
}

// ---- First run ----

@Composable
private fun Onboarding(s: NodeState, lang: String, act: Actions, busy: (Boolean) -> Unit) {
    var step by rememberSaveable { mutableIntStateOf(if (s.myName != null) 2 else if (s.back) 1 else 0) }
    if (step == LINKING) return LinkScreen(Linking.LINK, true, s, act, { step = 0 }) { busy(true); step = 2 }
    if (step == RECOVERING) return RecoverScreen(act) { step = 0 }
    var name by rememberSaveable { mutableStateOf("") }
    BackHandler(step > 0 && s.myName == null && !s.back) { step-- }
    if (step == 0) TopSigns(light = true)
    when (step) {
        0 -> Column(Modifier.fillMaxSize().background(Field.sky).safeDrawingPadding().verticalScroll(rememberScrollState()).padding(24.dp), Arrangement.spacedBy(14.dp)) {
            Row(Modifier.fillMaxWidth(), Arrangement.End) { LanguagePick(lang, true, act::language) }
            Box(Modifier.fillMaxWidth().height(190.dp).drawBehind { stars { abs(it.x - center.x) < 76.dp.toPx() && it.y > 30.dp.toPx() } }, Alignment.BottomCenter) {
                Image(painterResource(R.drawable.ic_mark_on_dark), null, Modifier.size(144.dp))
            }
            Text(str(R.string.app_name), Modifier.fillMaxWidth(), style = MaterialTheme.typography.headlineSmall, color = Field.text, textAlign = TextAlign.Center)
            Spacer(Modifier.height(56.dp))
            Text(str(R.string.welcome_title), style = MaterialTheme.typography.displaySmall, color = Field.text)
            Text(str(R.string.welcome_body), color = Field.soft)
            Text(str(R.string.welcome_log), color = Field.soft, style = MaterialTheme.typography.bodyMedium)
            Spacer(Modifier.height(8.dp))
            Button({ step = 1 }, Modifier.fillMaxWidth().heightIn(min = 56.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(Field.text, Field.ink)) { Text(str(R.string.start)) }
            // Whoever has an account already must not begin a second one by mistake
            TextButton({ step = LINKING }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(str(R.string.link_mine), color = Field.text, textAlign = TextAlign.Center) }
            TextButton({ step = RECOVERING }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(str(R.string.rec_have), color = Field.text, textAlign = TextAlign.Center) }
            ByLine(Field.soft)
        }
        1 -> Page(str(R.string.name_title), if (s.back) null else ({ step = 0 })) {
            if (s.back) Text(str(R.string.rec_back), style = MaterialTheme.typography.bodyMedium)
            Text(str(R.string.name_label), style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
            Text(str(R.string.name_hint), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
            Toggle(str(R.string.visible), str(if (s.visible) R.string.visible_new else R.string.visible_off), s.visible, act::visible)
            Spacer(Modifier.height(24.dp))
            Primary(str(R.string.next), enabled = Card.validName(name.trim())) { busy(true); act.setName(name); step = 2 }
        }
        else -> Page(str(R.string.perm_title), null) {
            Perm(Icon.BLUETOOTH, R.string.perm_near, R.string.perm_near_b); Perm(Icon.PIN, R.string.perm_loc, R.string.perm_loc_b); Perm(Icon.BELL, R.string.perm_note, R.string.perm_note_b)
            Text(str(R.string.perm_later), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
            Spacer(Modifier.height(16.dp))
            Primary(str(R.string.allow)) { act.askAll(); busy(false) }
            Quiet(str(R.string.not_now)) { busy(false) }
        }
    }
}

private const val LINKING = 10; private const val RECOVERING = 11

@Composable private fun Perm(i: Icon, t: Int, b: Int) = Row(Modifier.padding(vertical = 8.dp), Arrangement.spacedBy(16.dp)) {
    Glyph(i, color = LocalBrand.current.accent)
    Column { Text(str(t), style = MaterialTheme.typography.titleSmall); Text(str(b), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft) }
}

@Composable private fun ByLine(c: androidx.compose.ui.graphics.Color) = Text(str(R.string.by_line, str(R.string.author)), Modifier.fillMaxWidth().padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = c, textAlign = TextAlign.Center)

/** A page with a title, back and scrolling content. */
@Composable
fun Page(title: String, back: (() -> Unit)?, content: @Composable ColumnScope.() -> Unit) =
    Column(Modifier.fillMaxSize().background(LocalBrand.current.bg).safeDrawingPadding()) {
        Header(title, back)
        Column(Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(24.dp, 12.dp, 24.dp, 28.dp), Arrangement.spacedBy(12.dp), content = content)
    }

// ---- Chats ----

/** How this person can be reached now, promising nothing we do not know. */
@Composable
fun reach(id: String, s: NodeState): String = str(when {
    s.links.peers[id]?.isNotEmpty() == true -> R.string.reach_near
    id in s.nearby && id in s.online -> R.string.reach_both
    id in s.nearby -> R.string.reach_ble
    id in s.online -> R.string.reach_server
    s.phase == ServerPhase.ONLINE -> R.string.reach_wait_server
    s.links.slow.isNotEmpty() -> R.string.reach_slow
    else -> R.string.reach_wait_phone
})

@Composable
private fun ChatsScreen(s: NodeState, db: Db, requests: () -> Unit, calls: () -> Unit, open: (String) -> Unit) {
    val b = LocalBrand.current
    val chats by dbState(emptyList<ChatRow>(), s.revision) { db.chats() }
    val people by dbState(emptyList<Card>(), s.revision) { db.cards().filter { it.id != s.myId && it.id != s.device && !db.isBlocked(it.id) && !db.isRequest(it.id) } }
    val waiting by dbState(0, s.revision) { db.requests().size }
    val room by dbState<Pair<ChatMessage?, Int>>(null to 0, s.revision) { db.messages(ROOM_CHAT).lastOrNull() to db.unread(ROOM_CHAT) }
    val roomName by dbState<String?>(null, s.revision, room) { room.first?.let { db.card(it.senderId)?.name } }
    var query by rememberSaveable { mutableStateOf("") }
    val withChat = chats.map { it.id }.toSet()
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding(), contentPadding = PaddingValues(bottom = 20.dp)) {
        item { Header(str(R.string.tab_chats), null) { RoundButton(Icon.PHONE, str(R.string.call_log), b.accent, calls) } }
        if (waiting > 0) item { Line(str(R.string.requests), str(R.string.requests_line), { Glyph(Icon.LOCK, Modifier.padding(12.dp), color = b.accent) }, { Badge(containerColor = b.lamp, contentColor = b.onLamp) { Text("$waiting") } }, requests) }
        item {
            Column(Modifier.padding(16.dp, 4.dp, 16.dp, 12.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Field.bg).clickable { open(ROOM_CHAT) }.padding(18.dp), Arrangement.spacedBy(6.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(str(R.string.room_title), Modifier.weight(1f), style = head(20, 30), color = Field.text)
                    if (room.second > 0) Box(Modifier.defaultMinSize(28.dp, 28.dp).clip(RoundedCornerShape(12.dp)).background(Field.server).padding(horizontal = 8.dp), Alignment.Center) { Text("${room.second}", color = Field.ink, fontWeight = FontWeight.Bold) }
                }
                room.first?.let { val t = shownText(it.text, it.mine) { id -> str(id) }; Text((if (it.mine) str(R.string.you_prefix, t) else "${roomName ?: str(R.string.no_card)}: $t"), color = Field.text, maxLines = 1, overflow = TextOverflow.Ellipsis) }
                Text(str(R.string.room_public), style = MaterialTheme.typography.bodySmall, color = Field.soft)
            }
        }
        if (people.size > 6) item { OutlinedTextField(query, { query = it }, Modifier.fillMaxWidth().padding(20.dp, 0.dp, 20.dp, 8.dp), placeholder = { Text(str(R.string.search_people)) }, singleLine = true, shape = RoundedCornerShape(12.dp)) }
        items(chats.filter { query.isBlank() || it.name.orEmpty().contains(query.trim(), true) }, key = { "c" + it.id }) { c ->
            Line(c.name ?: str(R.string.unknown_person), shownText(c.lastText) { str(it) }.lineSequence().first().let { if (c.lastMine) str(R.string.you_prefix, it) else it }, { Initial(c.name, 48.dp) }, {
                Column(horizontalAlignment = Alignment.End) {
                    Text(clock(c.timeMs), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
                    if (c.unread > 0) Badge(containerColor = b.lamp, contentColor = b.onLamp) { Text("${c.unread}") }
                }
            }) { open(c.id) }
        }
        val rest = people.filter { it.id !in withChat && (query.isBlank() || it.name.contains(query.trim(), true)) }.sortedByDescending { it.id in s.nearby || it.id in s.online }
        if (rest.isNotEmpty()) item { Text(str(R.string.neighbours), Modifier.padding(20.dp, 16.dp, 20.dp, 4.dp), style = MaterialTheme.typography.titleMedium) }
        items(rest, key = { "p" + it.id }) { p -> Line(p.name, reach(p.id, s), { Initial(p.name, 48.dp) }) { open(p.id) } }
        if (chats.isEmpty() && people.isEmpty()) item { Text(str(R.string.nobody), Modifier.padding(20.dp), color = b.inkSoft) }
    }
}

@Composable
fun clock(ms: Long): String {
    val c = LocalStrings.current ?: LocalContext.current
    fun day(t: Long) = Calendar.getInstance().run { timeInMillis = t; get(Calendar.YEAR) * 1000 + get(Calendar.DAY_OF_YEAR) }
    return (if (day(ms) == day(System.currentTimeMillis())) DateFormat.getTimeFormat(c) else DateFormat.getDateFormat(c)).format(Date(ms))
}

@Composable
private fun Composer(hint: String, enabled: Boolean, note: String?, voice: Pair<NodeState, Actions>? = null, chat: String = "", attach: Attach? = null, wifi: (() -> Unit)? = null, talk: (() -> Unit)? = null, send: (String) -> Unit) {
    val b = LocalBrand.current
    var draft by rememberSaveable { mutableStateOf("") }
    Column(Modifier.fillMaxWidth().imePadding().navigationBarsPadding()) {
        HorizontalDivider(color = b.divider)
        note?.let { Text(it, Modifier.fillMaxWidth().padding(16.dp, 8.dp, 16.dp, 0.dp), style = MaterialTheme.typography.labelSmall, color = b.inkSoft) }
        Row(Modifier.padding(12.dp, 10.dp), Arrangement.spacedBy(8.dp), Alignment.Bottom) {
            if (attach != null && enabled) Box(Modifier.padding(bottom = 4.dp)) {
                var menu by remember { mutableStateOf(false) }
                RoundButton(Icon.PLUS, str(R.string.more), b.accent) { menu = true }
                DropdownMenu(menu, { menu = false }) {
                    @Composable fun row(i: Icon, t: Int, go: () -> Unit) = DropdownMenuItem({ Text(str(t)) }, { menu = false; go() }, leadingIcon = { Glyph(i) })
                    row(Icon.CAMERA, R.string.take_photo, attach.photo); row(Icon.VIDEO, R.string.record_video, attach.film); row(Icon.PICTURE, R.string.from_gallery, attach.gallery); row(Icon.FILE, R.string.a_file, attach.file)
                    if (wifi != null) row(Icon.WIFI, R.string.share_wifi, wifi)
                }
            }
            val recording = voice != null && voice.first.recording == chat
            if (recording) RecordingBar(voice!!.first, Modifier.weight(1f)) { voice.second.endVoice(false) }
            else OutlinedTextField(draft, { draft = it.take(Engine.MAX_TEXT) }, Modifier.weight(1f), enabled = enabled, maxLines = 5, placeholder = { Text(hint) }, shape = RoundedCornerShape(12.dp))
            val on = enabled && draft.isNotBlank(); val label = str(R.string.send)
            if (talk != null && enabled && draft.isBlank()) { val open = str(R.string.ptt_title); Box(Modifier.padding(bottom = 4.dp).size(52.dp).clip(RoundedCornerShape(12.dp)).background(b.lamp).clickable(onClick = talk).semantics { contentDescription = open }, Alignment.Center) { Glyph(Icon.MIC, color = b.onLamp) } }
            else if (voice != null && enabled && draft.isBlank()) TalkButton(recording, { voice.second.recordVoice(chat) }, voice.second::endVoice)
            else Box(Modifier.padding(bottom = 4.dp).size(52.dp).clip(RoundedCornerShape(12.dp)).background(if (on) b.lamp else b.surfaceRaised).clickable(on) { send(draft); draft = "" }.semantics { contentDescription = label }, Alignment.Center) { Glyph(Icon.SEND, color = if (on) b.onLamp else b.outline) }
        }
    }
}

@Composable
private fun NoCall(fix: Pair<String, () -> Unit>?, why: String, close: () -> Unit, talk: (() -> Unit)?, again: (() -> Unit)?) {
    val t = LocalTints.current
    Column(Modifier.fillMaxWidth().background(t.warnBg).padding(16.dp, 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(10.dp)) {
        Text(str(R.string.nocall), style = MaterialTheme.typography.titleSmall, color = t.warnText)
        Text(why, style = MaterialTheme.typography.bodyMedium, color = t.warnText)
        if (fix != null) Primary(fix.first, onClick = fix.second) else if (talk != null) Primary(str(R.string.ptt_title), onClick = talk)
        Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp)) {
            if (again != null) TextButton(again, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(str(R.string.nocall_try), color = t.warnText) }
            TextButton(close, Modifier.weight(1f).heightIn(min = 48.dp)) { Text(str(R.string.nocall_close), color = t.warnText) }
        }
    }
}

/** Only radios that carry text are left. */
private fun slowOnly(s: NodeState, id: String?) = noFast(s, id) && s.links.slow.isNotEmpty()
private fun noRoute(s: NodeState, id: String?) = noFast(s, id) && s.links.slow.isEmpty()
private fun noFast(s: NodeState, id: String?) = s.phase != ServerPhase.ONLINE && if (id == null) s.nearby.isEmpty() else id !in s.nearby

@Composable
private fun ChatScreen(id: String, s: NodeState, act: Actions, db: Db, node: Node?, talk: Boolean, back: () -> Unit, safety: () -> Unit, open: (String) -> Unit, where: (String) -> Unit) {
    val b = LocalBrand.current
    val list by dbState(emptyList<ChatMessage>(), id, s.revision) { db.messages(id) }
    val card by dbState<Card?>(null, id, s.revision) { db.card(id) }
    val blocked by dbState(false, id, s.revision) { db.isBlocked(id) }
    val asks by dbState<Boolean?>(null, id, s.revision) { db.isRequest(id) }
    if (asks == null) return Box(Modifier.fillMaxSize().background(b.bg))
    if (asks == true) return RequestScreen(id, s, act, db, back) {}
    val unheard by dbState(emptySet<String>(), id, s.revision) { db.unheard(id).toSet() }
    val attach = rememberAttach(act)
    if (attach.chosen.value != null) return AttachScreen(attach, id, card?.name ?: "", s.phase == ServerPhase.ONLINE || id in s.links.able, node?.maxFile ?: 0, act)
    val scroll = rememberLazyListState()
    var talking by rememberSaveable(id) { mutableStateOf(talk) }
    /** The person asked for a call that cannot begin now. true for one with video. */
    var noCall by rememberSaveable(id) { mutableStateOf<Boolean?>(null) }
    val may = mayCall(id, s)
    LaunchedEffect(may) { if (may) noCall = null }
    fun call(video: Boolean) { if (may) act.call(id, video) else noCall = video }
    LaunchedEffect(list.size) { if (list.isNotEmpty()) scroll.scrollToItem(list.size) }
    Seen(list, id, act)
    Column(Modifier.fillMaxSize().background(b.bg).statusBarsPadding()) {
        Row(Modifier.fillMaxWidth().heightIn(min = 68.dp).padding(8.dp, 6.dp), verticalAlignment = Alignment.CenterVertically) {
            RoundButton(Icon.BACK, str(R.string.back), onClick = back)
            Column(Modifier.weight(1f).clip(RoundedCornerShape(12.dp)).clickable(onClick = safety).padding(8.dp, 4.dp)) {
                Text(card?.name ?: str(R.string.unknown_person), style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis)
                Text(reach(id, s), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
            }
            if (!slowOnly(s, id) && s.canCall && card != null && !blocked && s.call == null) {
                RoundButton(Icon.PHONE, str(R.string.voice_call), if (may) b.accent else b.outline) { call(false) }
                RoundButton(Icon.VIDEO, str(R.string.video_call), if (may) b.accent else b.outline) { call(true) }
            }
            RoundButton(Icon.LOCK, str(R.string.safety), b.accent, safety)
        }
        noCall?.let { video -> NoCall(when { s.paused -> str(R.string.turn_on) to { act.pause(false) }; !s.serverOn -> str(R.string.ways_server_on) to { act.serverWay(true) }; else -> null }, whyNoCall(id, card?.name ?: str(R.string.unknown_person), s), { noCall = null }, if (s.canRecord) ({ noCall = null; talking = true }) else null,
            // The server may not have told us yet that the person came
            if (s.phase == ServerPhase.ONLINE) ({ noCall = null; act.call(id, video) }) else null) }
        if (noCall == null && !s.paused && noRoute(s, id)) Alert(str(R.string.no_route), str(R.string.no_route_b), null) {}
        if (slowOnly(s, id)) SlowBar(s)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), scroll, contentPadding = PaddingValues(16.dp, 14.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            item { Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally), Alignment.CenterVertically) { Glyph(Icon.LOCK, size = 16.dp, color = b.inkSoft); Text(str(R.string.encrypted), style = MaterialTheme.typography.bodySmall, color = b.inkSoft) } }
            items(list, key = { it.key }) { m ->
                Bubble(m, where, node, m.key in unheard, act, open, s.links.slow.firstOrNull().takeIf { slowOnly(s, id) })
                if (m.key == list.last().key && m.mine && m.status != Status.DELIVERED && list.none { !it.mine || it.status == Status.DELIVERED }) Text(str(R.string.first_hint), Modifier.fillMaxWidth().padding(vertical = 6.dp), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
                if (m.text == Engine.MISSED && !m.mine && s.canCall && s.call == null && !blocked) TextButton({ call(false) }) { Text(str(R.string.call)) }
            }
        }
        // The panel stays while a press lasts, even if a call or a block arrives
        if (s.talk.to == id || talking && s.canRecord && !slowOnly(s, id) && card != null && !blocked) TalkPanel(s.talk, id, mayCall(id, s), micAllowed(), { p -> db.card(p)?.name },
            PttActions({ act.talk { press(id) } }, { act.talk { letGo(it) } }, { act.talk { cancelling(it) } }, act::allowMic, { talking = false }))
        else Composer(str(if (blocked) R.string.blocked_hint else R.string.write), card != null && !blocked, null, null, id, attach.takeIf { !slowOnly(s, id) }, { open("$WIFI:$id") }, if (s.canRecord && !slowOnly(s, id)) ({ talking = true }) else null) { act.send(id, it) }
    }
}

@Composable
private fun Bubble(m: ChatMessage, where: (String) -> Unit, node: Node?, fresh: Boolean, act: Actions, open: (String) -> Unit, slow: String? = null) {
    val b = LocalBrand.current
    // My messages sit at the end side
    Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
        val shape = RoundedCornerShape(topStart = if (m.mine) 20.dp else 4.dp, topEnd = if (m.mine) 4.dp else 20.dp, bottomEnd = 20.dp, bottomStart = 20.dp)
        val saved = m.mine && m.status == Status.SAVED
        Box(Modifier.widthIn(max = 286.dp).clip(shape).background(if (saved) b.bg else if (m.mine) b.bubbleMine else b.surfaceRaised).then(if (saved) Modifier.dashed(b.outline) else Modifier).padding(15.dp, 10.dp)) {
            val ms = Engine.voiceMs(m.text)
            val wifi = WifiShare.fromText(m.text)
            val file = chat.lockdown.core.FileNote.fromText(m.text)
            if (file != null) FileCard(m, file, node, act) { open(FILE + m.text) } else if (ms != null) VoiceRow(m.key, ms, fresh, node, act) else if (wifi != null) WifiCard(wifi, m.mine, act) { open("$WIFI=${m.text}") } else Text(shownText(m.text, m.mine) { str(it) })
        }
        val time = clock(m.timeMs)
        if (m.mine) Text(if (saved && slow != null && !m.text.startsWith(Engine.VOICE) && !m.text.startsWith(Engine.FILE)) str(R.string.st_slow, str(viaName(slow))) else status(m), Modifier.clip(RoundedCornerShape(8.dp)).clickable { where(m.key) }.heightIn(min = 32.dp).padding(6.dp, 6.dp), style = MaterialTheme.typography.labelSmall, color = if (m.status == Status.ON_WAY) b.accent else if (m.status == Status.EXPIRED) b.danger else b.inkSoft)
        else Text(if (plain(m.via)) time else "$time · ${str(R.string.via, str(viaName(m.via)))}", Modifier.padding(horizontal = 6.dp, vertical = 4.dp), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
    }
}

/** Whether there is nothing to say of the way: the server is the usual one, and of what another device of mine told, this phone knows no way. */
private fun plain(via: String) = via.isEmpty() || via == ServerClient.VIA || via == Family.MAIN || via == Family.DEVICE

@Composable
fun status(m: ChatMessage) = when (m.status) {
    Status.SAVED -> str(R.string.st_saved)
    Status.EXPIRED -> str(R.string.st_expired)
    Status.ON_WAY -> str(if (m.via == ServerClient.VIA) R.string.st_server else if (plain(m.via)) R.string.st_sent else R.string.st_way)
    else -> if (plain(m.via)) str(R.string.st_delivered) else str(R.string.st_delivered_via, str(viaName(m.via)))
}

@Composable
private fun RoomScreen(s: NodeState, act: Actions, db: Db, node: Node?, back: () -> Unit, open: (String) -> Unit) {
    val b = LocalBrand.current
    val attach = rememberAttach(act)
    if (attach.chosen.value != null) return AttachScreen(attach, ROOM_CHAT, null, s.phase == ServerPhase.ONLINE, node?.maxFile ?: 0, act)
    val list by dbState(emptyList<ChatMessage>(), s.revision) { db.messages(ROOM_CHAT) }
    val names by dbState(emptyMap<String, String>(), s.revision) { db.cards().associate { it.id to it.name } }
    val scroll = rememberLazyListState()
    LaunchedEffect(list.size) { if (list.isNotEmpty()) scroll.scrollToItem(list.lastIndex) }
    Seen(list, ROOM_CHAT, act)
    Column(Modifier.fillMaxSize().background(b.bg).statusBarsPadding()) {
        Header(str(R.string.room_title), back)
        Text(str(R.string.room_warn), Modifier.fillMaxWidth().background(LocalTints.current.warnBg).padding(20.dp, 10.dp), style = MaterialTheme.typography.bodyMedium, color = LocalTints.current.warnText)
        LazyColumn(Modifier.weight(1f).fillMaxWidth(), scroll, contentPadding = PaddingValues(20.dp, 16.dp), verticalArrangement = Arrangement.spacedBy(18.dp)) {
            if (list.isEmpty()) item { Text(str(R.string.room_empty), color = b.inkSoft) }
            items(list, key = { it.key }) { m ->
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    val n = if (m.mine) s.myName else names[m.senderId]
                    Initial(n, 40.dp)
                    Column {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                            Text(n ?: str(R.string.no_card), style = MaterialTheme.typography.titleSmall)
                            Text(clock(m.timeMs), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
                        }
                        val ms = Engine.voiceMs(m.text)
                        val file = chat.lockdown.core.FileNote.fromText(m.text)
                        if (m.text.startsWith(Engine.HELP)) HelpLine(m.text.removePrefix(Engine.HELP), s) { open(HELP + it) } else if (file != null) FileCard(m, file, node, act) { open(FILE + m.text) } else if (ms != null) VoiceRow(m.key, ms, false, node, act) else Text(shownText(m.text, m.mine) { str(it) })
                        if (m.mine && m.status == Status.SAVED) Text(str(R.string.st_saved), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
                    }
                }
            }
        }
        if (slowOnly(s, null)) SlowBar(s)
        Composer(str(if (s.hidden) R.string.hidden_room else R.string.write_room), !s.hidden, if (noRoute(s, null)) str(R.string.no_route_b) else null, attach = attach.takeIf { !slowOnly(s, null) }) { act.send(ROOM_CHAT, it) }
    }
}

@Composable
private fun WhereScreen(key: String, s: NodeState, act: Actions, db: Db, back: () -> Unit) {
    val m by dbState<ChatMessage?>(null, s.revision) { db.message(key) }
    Page(str(R.string.where_title), back) {
        val msg = m ?: return@Page
        Text(shownText(msg.text, true) { str(it) }, Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(LocalBrand.current.bubbleMine).padding(15.dp, 10.dp), maxLines = 4, overflow = TextOverflow.Ellipsis)
        Spacer(Modifier.height(8.dp))
        Step(true, str(R.string.w_phone), clock(msg.timeMs))
        if (msg.via == ServerClient.VIA || msg.status == Status.ON_WAY && !plain(msg.via)) Step(true, str(if (msg.via == ServerClient.VIA) R.string.w_server else R.string.w_near), "")
        Step(msg.status == Status.DELIVERED, status(msg).takeIf { msg.status == Status.DELIVERED } ?: str(R.string.w_not_yet), "")
        if (msg.via == Family.MAIN) Text(str(R.string.dev_via_main))
        if (msg.status == Status.EXPIRED) { Text(str(R.string.w_expired)); Primary(str(R.string.resend)) { act.resend(key); back() } }
        else if (msg.status != Status.DELIVERED) Text(str(R.string.w_keep, "${s.keepDays}"), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalBrand.current.surfaceRaised).padding(16.dp, 14.dp), style = MaterialTheme.typography.bodyMedium)
        Text(str(R.string.w_read), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
    }
}

@Composable private fun Step(done: Boolean, title: String, sub: String) = Row(Modifier.padding(vertical = 6.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    val b = LocalBrand.current
    Box(Modifier.size(34.dp).clip(CircleShape).background(if (done) b.lamp else b.bg).border(2.dp, if (done) b.lamp else b.outline, CircleShape), Alignment.Center) { if (done) Glyph(Icon.CHECK, size = 20.dp, color = b.onLamp) }
    Column { Text(title, style = MaterialTheme.typography.titleSmall); if (sub.isNotEmpty()) Text(sub, style = MaterialTheme.typography.bodyMedium, color = b.inkSoft) }
}

@Composable
private fun SafetyScreen(id: String, s: NodeState, act: Actions, db: Db, back: () -> Unit, gone: () -> Unit) {
    val b = LocalBrand.current
    val card by dbState<Card?>(null, id, s.revision) { db.card(id) }
    val blocked by dbState(false, id, s.revision) { db.isBlocked(id) }
    var sure by rememberSaveable { mutableStateOf(false) }
    Page(str(R.string.safety), back) {
        Text(card?.name ?: str(R.string.unknown_person), style = MaterialTheme.typography.titleMedium)
        Text(str(R.string.safety_body), color = b.inkSoft)
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            val g = remember(id) { Crypto.safetyNumber(Bytes.unhex(s.myId), Bytes.unhex(id)).split(' ') }
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(b.surfaceRaised).padding(20.dp), Arrangement.spacedBy(10.dp)) {
                g.chunked(3).forEach { r -> Row(Modifier.fillMaxWidth(), Arrangement.SpaceEvenly) { r.forEach { Text(it, style = head(22, 32)) } } }
            }
        }
        if (s.canRecord && card != null && !blocked) AutoPlayToggle(id, s.talk) { act.talk { allow(id, it) } }
        Spacer(Modifier.height(16.dp))
        Quiet(str(if (blocked) R.string.unblock else R.string.block)) { act.block(id, !blocked) }
        Quiet(str(if (sure) R.string.delete_sure else R.string.delete_chat), color = b.danger) { if (sure) { act.deleteChat(id); gone() } else sure = true }
    }
}

// ---- Neighbourhood ----

@Composable
fun phaseText(s: NodeState) = when (s.phase) {
    ServerPhase.OFF -> str(if (s.paused) R.string.stopped else R.string.ph_off)
    ServerPhase.NONE -> str(R.string.ph_none)
    ServerPhase.NO_WIFI -> str(R.string.ph_nowifi)
    ServerPhase.SEARCHING -> str(R.string.ph_search)
    ServerPhase.CONNECTING -> str(R.string.ph_conn)
    ServerPhase.ONLINE -> str(R.string.ph_online, "\u2068${s.serverName}\u2069")
    ServerPhase.STOPPED -> str(R.string.ph_stopped)
}

/** Neighbourhood status and servers. */
@Composable
private fun HoodScreen(s: NodeState, act: Actions, join: () -> Unit, wifi: () -> Unit, chat: (String) -> Unit) {
    val b = LocalBrand.current
    var address by rememberSaveable { mutableStateOf("") }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    s.nearbyServers.firstOrNull { it.key == picked }?.let { ServerSheet(it, s, act) { picked = null } }
    LazyColumn(Modifier.fillMaxSize().statusBarsPadding().imePadding(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item { Header(str(R.string.tab_room), null) }
        item { Column(Modifier.padding(16.dp, 4.dp).fillMaxWidth().clip(RoundedCornerShape(20.dp)).background(Field.bg).padding(18.dp), Arrangement.spacedBy(8.dp)) {
            Text(phaseText(s), style = head(20, 30), color = Field.text)
            if (s.phase == ServerPhase.ONLINE) Text(str(R.string.online_count, "${s.online.size}"), color = Field.soft)
            else Text(str(R.string.offline_hint), color = Field.soft)
        } }
        if (s.phase == ServerPhase.ONLINE && s.areaKnown > 0) item { Column(Modifier.padding(20.dp, 8.dp), Arrangement.spacedBy(4.dp)) {
            Text(str(R.string.area_count, "${s.area.size + 1}", "${maxOf(s.areaKnown, s.area.size + 1)}"), style = MaterialTheme.typography.titleMedium)
            Text((listOf(s.serverName) + s.area.map { it.name.ifBlank { it.id.take(8) } }).joinToString(" · ") { "\u2068$it\u2069" }, style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
        } }
        s.problem?.let { p -> item { Alert(str(p), "", null) {} } }
        item { Column(Modifier.padding(20.dp, 8.dp), Arrangement.spacedBy(10.dp)) {
            Primary(str(R.string.scan_server), onClick = join)
            Quiet(str(R.string.room_title)) { chat(ROOM_CHAT) }
            Quiet(str(R.string.share_wifi), onClick = wifi)
        } }
        val near = s.nearbyServers.filter { it.id == null || it.id != s.serverId || s.phase != ServerPhase.ONLINE }
        if (near.isNotEmpty()) item { Text(str(R.string.on_network), Modifier.padding(20.dp, 12.dp, 20.dp, 0.dp), style = MaterialTheme.typography.titleMedium) }
        items(near, key = { "n" + it.key }) { n -> Line(n.name.ifBlank { str(R.string.server_word) }, serverLine(n, str(serverWord(n, false))), { KindBadge(Blip("", Kind.SERVER, null, null, "")) }, { TextButton({ picked = n.key }) { Text(str(R.string.connect), color = b.accent, style = MaterialTheme.typography.titleSmall) } }) { picked = n.key } }
        if (s.servers.isNotEmpty()) item { Text(str(R.string.saved_servers), Modifier.padding(20.dp, 12.dp, 20.dp, 0.dp), style = MaterialTheme.typography.titleMedium) }
        items(s.servers, key = { "s" + it.serverId }) { v -> ServerLine(v, "\u2066${v.host}\u2069", str(R.string.delete)) { act.forget(v.serverId!!) } }
        item { Column(Modifier.padding(20.dp, 12.dp), Arrangement.spacedBy(10.dp)) {
            Text(str(R.string.or_address), style = MaterialTheme.typography.titleMedium)
            OutlinedTextField(address, { address = it.trim() }, Modifier.fillMaxWidth(), placeholder = { Text("192.168.1.10") }, singleLine = true, shape = RoundedCornerShape(12.dp))
            Text(str(R.string.address_hint), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
            val manual = manualAddress(address)
            if (address.isNotEmpty()) Primary(str(R.string.connect), enabled = manual != null) { act.connect(manual!!) }
        } }
    }
}

@Composable private fun ServerLine(v: ServerInfo, sub: String, button: String, go: () -> Unit) =
    Line(v.name.ifBlank { str(R.string.server_word) }, sub, { KindBadge(Blip("", Kind.SERVER, null, null, "")) }, { TextButton(go) { Text(button, color = LocalBrand.current.accent, style = MaterialTheme.typography.titleSmall) } })

fun manualAddress(t: String): ServerInfo? {
    val m = Regex("(?:https?://)?([0-9A-Za-z.-]+)(?::(\\d{1,5}))?/?").matchEntire(t) ?: return null
    val port = m.groupValues[2].toIntOrNull()
    // 7443 is the spec's default TLS port; the browser page port does not work here
    return ServerInfo(m.groupValues[1], if (port == null || t.startsWith("http")) 7443 else port).takeIf { it.tlsPort in 1..65535 }
}

// ---- Settings and technologies ----

@Composable
private fun SettingsScreen(s: NodeState, lock: LockView, lang: String, act: Actions, db: Db, stop: () -> Unit, open: (String) -> Unit) {
    val b = LocalBrand.current
    var name by rememberSaveable(s.myName) { mutableStateOf(s.myName.orEmpty()) }
    val carried by dbState(0, s.revision) { db.carriedForOthers() }
    Column(Modifier.fillMaxSize().statusBarsPadding().imePadding().verticalScroll(rememberScrollState())) {
        Header(str(R.string.tab_settings), null)
        Column(Modifier.padding(20.dp, 8.dp, 20.dp, 24.dp), Arrangement.spacedBy(14.dp)) {
            s.update?.let { UpdateCard(it, act) }
            OutlinedTextField(name, { name = it.take(60) }, Modifier.fillMaxWidth(), label = { Text(str(R.string.name)) }, singleLine = true, shape = RoundedCornerShape(12.dp))
            if (name.trim() != s.myName) Primary(str(R.string.save_name), enabled = Card.validName(name.trim())) { act.setName(name) }
            Toggle(str(R.string.flow), str(if (s.paused) R.string.stopped_b else R.string.flow_on), !s.paused) { if (it) act.pause(false) else stop() }
            OpenToPick(s.openTo, act::openTo)
            Quiet(str(if (lock.on) R.string.lock_is_on else R.string.lock)) { open(LOCK) }
            Quiet(str(R.string.dev_title)) { open(DEVICES) }
            Quiet(str(R.string.shut_out)) { open(SHUT) }
            Quiet(str(R.string.call_log)) { open(CALLS) }
            Toggle(str(R.string.hide_mode), str(if (s.hidden) R.string.hidden_is_on else R.string.hidden_is_off), s.hidden) { if (it) open(HIDDEN) else act.hidden(false) }
            if (!s.hidden) Toggle(str(R.string.visible), str(if (s.visible) R.string.visible_new else R.string.visible_off), s.visible, act::visible)
            s.bluetoothProblem?.let { Text(str(it), style = MaterialTheme.typography.bodyMedium, color = b.danger) }
            if (!s.hidden) Toggle(str(R.string.relay), str(R.string.relay_b), s.relay, act::relay)
            if (carried > 0) Text(str(R.string.carrying, "$carried"), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
            if (s.canRecord) TalkSettings(s.talk, { act.talk { mute(it) } }) { act.talk { twoTaps(it) } }
            if (Lang.all.size > 1) Row(verticalAlignment = Alignment.CenterVertically) { Text(str(R.string.language), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); LanguagePick(lang, false, act::language) }
            Quiet(str(R.string.your_tech)) { open(TECH) }
            Quiet(str(R.string.share_app)) { act.shareApp() }
            Text(str(R.string.share_app_b, BuildConfig.VERSION_NAME), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
            Text(str(if (s.sealed) R.string.sealed else R.string.not_sealed), style = MaterialTheme.typography.bodySmall, color = if (s.sealed) b.inkSoft else b.danger)
            Quiet(str(R.string.rep_title)) { open(PROBLEMS) }
            Quiet(str(R.string.privacy)) { open(LEGAL + "privacy") }
            Quiet(str(R.string.terms)) { open(LEGAL + "terms") }
            Quiet(str(R.string.licenses)) { open(LICENSES) }
            ByLine(b.inkSoft)
        }
    }
}

@Composable
private fun LicensesScreen(back: () -> Unit) {
    val c = LocalContext.current
    val t by produceState("") { value = withContext(Dispatchers.IO) { c.assets.open("licenses.txt").bufferedReader().readText() } }
    Page(str(R.string.licenses), back) { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Text(t, style = MaterialTheme.typography.bodySmall) } }
}

/** Privacy policy or terms, from assets/legal.json (and legal-xx.json for other languages in the build). */
@Composable
private fun LegalScreen(which: String, lang: String, back: () -> Unit) {
    val c = LocalContext.current
    val doc by produceState<JSONObject?>(null, which, lang) { value = withContext(Dispatchers.IO) {
        val file = if (lang == "en") "legal.json" else "legal-$lang.json"
        JSONObject(c.assets.open(file).bufferedReader().readText()).getJSONObject(which)
    } }
    Page(str(if (which == "terms") R.string.terms else R.string.privacy), back) {
        val d = doc ?: return@Page
        @Composable fun blocks(a: JSONArray) = repeat(a.length()) { i ->
            val x = a.getJSONObject(i)
            if (x.getString("type") == "li") Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) { Text("•"); Text(x.getString("text"), style = MaterialTheme.typography.bodyMedium) }
            else Text(x.getString("text"), style = MaterialTheme.typography.bodyMedium)
        }
        blocks(d.getJSONArray("intro"))
        val sections = d.getJSONArray("sections")
        repeat(sections.length()) { i -> sections.getJSONObject(i).let { Text(it.getString("heading"), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium); blocks(it.getJSONArray("blocks")) } }
    }
}

/** Words for messages that carry a mark instead of text. */
inline fun shownText(text: String, mine: Boolean = false, str: (Int) -> String) = Engine.voiceMs(text)?.let { str(R.string.voice_msg).replace("%1\$s", clockOf(it)) } ?: if (text.startsWith(Engine.HELP)) str(R.string.help_line) else if (text.startsWith(Engine.WIFI)) str(R.string.wifi_net) else if (text.startsWith(Engine.FILE)) chat.lockdown.core.FileNote.fromText(text).let { n -> if (n?.isPicture == true) str(R.string.photo) else if (n?.isVideo == true) str(R.string.video) else n?.name ?: str(R.string.a_file) } else when (text) {
    "" -> str(R.string.unreadable)
    Engine.MISSED -> str(if (mine) R.string.missed_mine else R.string.missed)
    Engine.UNSUPPORTED -> str(R.string.unsupported)
    else -> text
}
