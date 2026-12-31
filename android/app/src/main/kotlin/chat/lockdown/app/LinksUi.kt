package chat.lockdown.app

import android.annotation.SuppressLint
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import chat.lockdown.core.Card
import chat.lockdown.core.ServerClient
import chat.lockdown.core.WifiShare
import chat.lockdown.links.Ax25
import chat.lockdown.links.QrSeries
import chat.lockdown.links.Via
import chat.lockdown.links.radio.CarrierState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private const val MORE = ":more"; private const val HOTSPOT = ":hotspot"; private const val JOIN = ":join"; private const val TOUCH = ":touch"; private const val HAND = ":hand"
private const val SHOW = ":show"; private const val SCAN = ":scan"; private const val SOUND = ":sound"; private const val LORA = ":lora"; private const val RADIO = ":radio"

/** What people call the way a message came or went. */
fun viaName(via: String): Int = when (via) {
    ServerClient.VIA -> R.string.wn_server
    Via.LAN -> R.string.w_lan
    Via.HOTSPOT -> R.string.wn_hotspot
    Via.WIFI_DIRECT -> R.string.w_direct
    Via.WIFI_AWARE -> R.string.w_aware
    Via.BT_CLASSIC -> R.string.w_classic
    Via.BT_LONG_RANGE -> R.string.w_long
    Via.NFC -> R.string.wn_touch
    Via.SOUND -> R.string.wn_sound
    Via.LORA -> R.string.w_lora
    Via.RADIO -> R.string.wn_radio
    Links.BY_HAND -> R.string.wn_hand
    else -> R.string.bluetooth
}

@Composable
fun TechPages(page: String, s: NodeState, act: Actions, db: Db, back: () -> Unit, open: (String) -> Unit) = when (page) {
    MORE -> MoreScreen(s, back, open)
    HOTSPOT -> HotspotScreen(s, act, back) { open(JOIN) }
    JOIN -> CameraPage(str(R.string.w_join), str(R.string.join_how), back, {}) { t -> WifiShare.fromQr(t)?.let { w -> act.joinHotspotOrSettings(w); back() } }
    TOUCH -> TouchScreen(s, act, back)
    HAND -> HandScreen(act, back, open)
    SHOW -> ShowCodesScreen(s, act, db, back)
    SCAN -> ScanCodesScreen(act, back)
    SOUND -> SoundScreen(s, act, back)
    LORA -> LoraScreen(s, act, back)
    RADIO -> RadioScreen(s, act, back)
    else -> WaysScreen(s, act, db, back) { open(MORE) }
}

/** Before Android 10 an app cannot join a network by itself, so the person does it in the phone's settings. */
private fun Actions.joinHotspotOrSettings(w: WifiShare) = if (Build.VERSION.SDK_INT >= 29) link(Links.permissions(Via.HOTSPOT)) { it.joinHotspot(w) } else joinShared(w)

// ---- Those that run by themselves ----

@Composable
private fun stateText(via: String, st: CarrierState) = str(when (st) {
    CarrierState.OFF -> R.string.cs_off
    CarrierState.NO_HARDWARE -> R.string.cs_none
    CarrierState.NO_PERMISSION -> R.string.cs_ask
    CarrierState.RADIO_OFF -> if (via == Via.NFC) R.string.cs_nfc else if (via.startsWith("bt")) R.string.cs_bt else R.string.cs_wifi
    CarrierState.STARTING -> R.string.cs_starting
    CarrierState.ON -> R.string.cs_on
    CarrierState.FAILED -> R.string.cs_failed
})

@Composable
private fun WaysScreen(s: NodeState, act: Actions, db: Db, back: () -> Unit, more: () -> Unit) {
    val b = LocalBrand.current
    val names by dbState(emptyMap<String, String>(), s.revision, s.nearby) { s.nearby.mapNotNull { id -> db.card(id)?.let { id to it.name } }.toMap() }
    val count = s.links.ways.count { it.wanted } + (if (s.serverOn) 1 else 0) + if (s.visible) 1 else 0
    @Composable fun way(via: String, title: String, sub: String, state: String, color: androidx.compose.ui.graphics.Color, on: Boolean, can: Boolean, people: List<String>?, set: (Boolean) -> Unit) = Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised)) {
        Row(Modifier.fillMaxWidth().clickable(can, role = Role.Switch) { set(!on) }.padding(16.dp, 14.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                Text(sub, style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
                Text(state, style = MaterialTheme.typography.bodyMedium, color = color)
                // Working is not the same as connected, so say with whom
                if (people != null) Text(if (people.isEmpty()) str(R.string.way_alone) else str(R.string.way_with, people.map { names[it] ?: str(R.string.unknown_person) }.sorted().joinToString(" · ") { "\u2068$it\u2069" }), Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium, fontWeight = if (people.isEmpty()) null else androidx.compose.ui.text.font.FontWeight.Bold, color = if (people.isEmpty()) b.inkSoft else b.accent)
            }
            if (can) Switch(on, set)
        }
        val only = str(R.string.way_only)
        if (can && !(on && count == 1)) TextButton({ act.onlyWay(via) }, Modifier.padding(start = 4.dp).heightIn(min = 48.dp).semantics { contentDescription = "$only: $title" }) { Text(only, color = b.accent) }
    }
    Page(str(R.string.your_tech), back) {
        Text(str(R.string.ways_how))
        Text(str(R.string.ways_less), color = b.inkSoft, style = MaterialTheme.typography.bodyMedium)
        if (s.hidden) Alert(str(R.string.hide_mode), str(R.string.hidden_ways), null) {}
        way(ServerClient.VIA, str(R.string.ways_server), str(R.string.ways_server_b), if (s.serverOn) phaseText(s) else str(R.string.cs_off), if (s.phase == ServerPhase.ONLINE) b.accent else b.inkSoft, s.serverOn, true, null, act::serverWay)
        val warn = LocalTints.current.warnText
        val ble = if (!s.visible) R.string.cs_off else if (s.paused || s.hidden) R.string.stopped else if (!s.bluetoothAllowed) R.string.cs_ask else if (!s.bluetoothOn) R.string.cs_bt else R.string.cs_on
        way(Node.BLE, str(R.string.t_ble), str(R.string.ble_does), str(ble), when (ble) { R.string.cs_ask, R.string.cs_bt -> warn; R.string.cs_on -> b.accent; else -> b.inkSoft }, s.visible, true, if (ble == R.string.cs_on) s.overBle.toList() else null) { if (it && !s.bluetoothAllowed) act.askConnection(); act.visible(it) }
        s.links.ways.forEach { w ->
            val st = stateText(w.via, w.state)
            val sub = when (w.via) { Via.LAN -> R.string.w_lan_b; Via.WIFI_DIRECT -> R.string.w_android_b; Via.BT_CLASSIC -> R.string.w_classic_b; else -> R.string.w_both_b }
            val color = when (w.state) { CarrierState.NO_PERMISSION, CarrierState.RADIO_OFF -> warn; CarrierState.FAILED -> b.danger; CarrierState.ON -> b.accent; else -> b.inkSoft }
            way(w.via, str(viaName(w.via)), str(sub), if (s.paused && w.wanted) str(R.string.stopped) else st, color, w.wanted, w.state != CarrierState.NO_HARDWARE, if (w.state == CarrierState.ON) s.links.peers.filterValues { w.via in it }.keys.toList() else null) { on ->
                // While a permission is missing, a tap asks for it again
                val want = on || w.state == CarrierState.NO_PERMISSION
                act.link(if (want) Links.permissions(w.via) else emptyList()) { it.set(w.via, want) }
            }
            if (w.via == Via.BT_CLASSIC && w.state == CarrierState.ON) ClassicPart(s.links, act)
        }
        if (!(s.serverOn && s.visible)) Quiet(str(R.string.ways_usual)) { act.onlyWay(null) }
        Quiet(str(R.string.more_ways), onClick = more)
        Text(str(R.string.more_ways_b), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
    }
}

/** Phones that were never paired: one becomes visible, the other looks and picks it. */
@Composable
private fun ClassicPart(l: LinksView, act: Actions) = Column(Modifier.padding(start = 16.dp), Arrangement.spacedBy(8.dp)) {
    Text(str(R.string.classic_how), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
    Quiet(str(R.string.classic_show)) { act.settings(android.bluetooth.BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE) }
    if (l.searching) Text(str(R.string.lora_looking), Modifier.semantics { liveRegion = LiveRegionMode.Polite }) else Quiet(str(R.string.classic_look)) { act.link { it.search() } }
    l.seen.forEach { f ->
        val how = when (f.call) { Found.Call.NONE -> null; Found.Call.TRYING -> R.string.classic_trying; Found.Call.REFUSED -> R.string.classic_refused; Found.Call.LINKED -> R.string.classic_linked }
        Line(f.name, how?.let { str(it) }, { Glyph(Icon.BLUETOOTH, color = LocalBrand.current.bluetooth) }) { act.link { it.callPhone(f.id) } }
    }
}

@Composable private fun Fact(i: Icon, title: String, sub: String) = Row(Modifier.fillMaxWidth().padding(vertical = 6.dp), Arrangement.spacedBy(16.dp), Alignment.CenterVertically) {
    Glyph(i, color = LocalBrand.current.accent)
    Column { Text(title, style = MaterialTheme.typography.titleSmall); Text(sub, style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft) }
}

@Composable
private fun MoreScreen(s: NodeState, back: () -> Unit, open: (String) -> Unit) = Page(str(R.string.more_ways), back) {
    val l = s.links
    if (s.hidden) Alert(str(R.string.hide_mode), str(R.string.hidden_ways), null) {}
    Text(str(R.string.more_intro), color = LocalBrand.current.inkSoft)
    @Composable fun way(i: Icon, title: Int, sub: Int, page: String, on: Boolean) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalBrand.current.surfaceRaised).clickable(role = Role.Button) { open(page) }.padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Glyph(i, color = LocalBrand.current.accent)
        Column(Modifier.weight(1f)) {
            Text(str(title), style = MaterialTheme.typography.titleSmall); Text(str(sub), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
            if (on) Text(str(R.string.cs_on), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.accent)
        }
        Glyph(Icon.NEXT, color = LocalBrand.current.inkSoft)
    }
    way(Icon.WIFI, R.string.hotspot, R.string.hotspot_b, HOTSPOT, l.hotspot == CarrierState.ON)
    way(Icon.PHONE, R.string.touch, R.string.touch_b, TOUCH, false)
    way(Icon.QR, R.string.hand, R.string.hand_b, HAND, false)
    way(Icon.SPEAKER, R.string.sound, R.string.sound_b, SOUND, l.sound != null)
    way(Icon.RADAR, R.string.w_lora, R.string.lora_b, LORA, l.lora?.ready == true)
    way(Icon.MIC, R.string.walkie, R.string.walkie_b, RADIO, l.radio?.ready == true)
}

// ---- Hotspot ----

@Composable
private fun HotspotScreen(s: NodeState, act: Actions, back: () -> Unit, join: () -> Unit) = Page(str(R.string.hotspot), back) {
    val l = s.links; val b = LocalBrand.current; val w = l.network
    Text(str(R.string.hotspot_long))
    if (w != null) {
        Status(str(R.string.hotspot_open), true)
        QrCode(w.toQr(), str(R.string.wifi_code, w.ssid), Modifier.fillMaxWidth().padding(horizontal = 24.dp))
        Text(str(R.string.hotspot_how), style = MaterialTheme.typography.bodyMedium)
        Pair(str(R.string.wifi_name), w.ssid); Pair(str(R.string.wifi_pass), w.pass)
    } else if (l.joining && l.hotspot != CarrierState.OFF) Status(if (l.hotspot == CarrierState.ON) str(R.string.hotspot_joined) else stateText(Via.HOTSPOT, l.hotspot), l.hotspot == CarrierState.ON, l.hotspot == CarrierState.FAILED)
    else Status(if (l.hotspot == CarrierState.OFF) str(R.string.hotspot_closed) else stateText(Via.HOTSPOT, l.hotspot), false, l.hotspot == CarrierState.FAILED)
    if (l.hotspot == CarrierState.ON) Text(str(R.string.guests, "${l.guests}"), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    if (l.hotspot == CarrierState.ON || l.hotspot == CarrierState.STARTING) Quiet(str(if (l.joining) R.string.disconnect else R.string.hotspot_close)) { act.link { it.closeHotspot() } }
    else {
        Primary(str(R.string.hotspot_start)) { act.link(Links.permissions(Via.HOTSPOT)) { it.openHotspot() } }
        Quiet(str(R.string.w_join), onClick = join)
    }
    Text(str(R.string.hotspot_note), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
}

@Composable private fun Pair(title: String, value: String) = Column {
    Text(title, style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) { Text(value, style = head(20, 28).copy(textDirection = TextDirection.Ltr)) }
}
@Composable private fun Status(t: String, good: Boolean, bad: Boolean = false) = Text(t, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium, color = LocalBrand.current.run { if (bad) danger else if (good) accent else inkSoft })

// ---- Touching two phones ----

@Composable
private fun TouchScreen(s: NodeState, act: Actions, back: () -> Unit) {
    LifecycleStartEffect(Unit) { act.touchPhones(true); onStopOrDispose { act.touchPhones(false) } }
    Page(str(R.string.touch), back) {
        val l = s.links
        if (l.nfc == CarrierState.NO_HARDWARE || l.nfc == CarrierState.RADIO_OFF) {
            Status(stateText(Via.NFC, l.nfc), false, true)
            if (l.nfc == CarrierState.RADIO_OFF) Primary(str(R.string.open_settings)) { act.settings(android.provider.Settings.ACTION_NFC_SETTINGS) }
        } else {
            Status(str(if (l.touching) R.string.touch_now else if (l.touched) R.string.touch_done else R.string.touch_start), l.touching || l.touched)
            Text(str(if (l.touching) R.string.touch_now_b else if (l.touched) R.string.touch_done_b else R.string.touch_start_b))
            if (!l.touched) Text(str(R.string.touch_note), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
        }
    }
}

// ---- By hand: a file or codes ----

/** What opening a file or the codes brought. */
@Composable private fun Opened(n: Int?) { n?.let { Text(if (it < 0) str(R.string.file_bad) else if (it == 0) str(R.string.file_none) else str(R.string.file_new, "$it"), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = if (it < 0) LocalBrand.current.danger else LocalBrand.current.accent, style = MaterialTheme.typography.titleSmall) } }

@Composable
private fun HandScreen(act: Actions, back: () -> Unit, open: (String) -> Unit) {
    val c = LocalContext.current; val scope = rememberCoroutineScope(); val main = remember { androidx.core.content.ContextCompat.getMainExecutor(c) }
    var saved by rememberSaveable { mutableStateOf<Boolean?>(null) }; var got by rememberSaveable { mutableStateOf<Int?>(null) }
    val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { u -> if (u != null) act.link { l ->
        val bytes = l.parcel.pack()
        main.execute { scope.launch { saved = withContext(Dispatchers.IO) { try { c.contentResolver.openOutputStream(u, "wt")!!.use { it.write(bytes) }; true } catch (_: java.io.IOException) { false } } } }
    } }
    val load = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { u -> if (u != null) scope.launch {
        val bytes = withContext(Dispatchers.IO) { readLimited(c, u) }
        if (bytes == null) got = -1 else act.link { l -> val n = l.unpack(bytes); main.execute { got = n } }
    } }
    Page(str(R.string.hand), back) {
        Text(str(R.string.hand_long))
        Text(str(R.string.by_codes), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
        Text(str(R.string.by_codes_b), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
        Primary(str(R.string.codes_show)) { open(SHOW) }
        Quiet(str(R.string.codes_scan)) { open(SCAN) }
        Text(str(R.string.by_file), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
        Text(str(R.string.by_file_b), style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft)
        Primary(str(R.string.file_save)) { got = null; save.launch("messages.lockdown") }
        saved?.let { Text(str(if (it) R.string.file_saved else R.string.file_not_saved), color = if (it) LocalBrand.current.accent else LocalBrand.current.danger) }
        Quiet(str(R.string.file_open)) { saved = null; load.launch(arrayOf("*/*")) }
        Opened(got)
        Text(str(R.string.hand_safe), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
    }
}
private const val MAX_PARCEL = 64 * 1024 * 1024
@SuppressLint("Recycle")
private fun readLimited(c: android.content.Context, u: Uri): ByteArray? = try {
    c.contentResolver.openInputStream(u)?.use { i ->
        val o = java.io.ByteArrayOutputStream(); val b = ByteArray(65536)
        while (true) { val n = i.read(b); if (n < 0) break; o.write(b, 0, n); if (o.size() > MAX_PARCEL) return null }
        o.toByteArray()
    }
} catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }

@Composable
private fun ShowCodesScreen(s: NodeState, act: Actions, db: Db, back: () -> Unit) {
    val people by dbState(emptyList<Card>(), s.revision) { db.cards().filter { it.id != s.myId && it.id != s.device && !db.isBlocked(it.id) } }
    val main = androidx.core.content.ContextCompat.getMainExecutor(LocalContext.current)
    var to by rememberSaveable { mutableStateOf<String?>(null) }
    var codes by remember { mutableStateOf<List<String>?>(null) }; var many by remember { mutableStateOf(false) }
    var slow by rememberSaveable { mutableStateOf(false) }; var at by remember { mutableIntStateOf(0) }
    LaunchedEffect(to) { codes = null; many = false; to?.let { id -> act.link { l -> val c = QrSeries.split(l.parcel.pack(id)); main.execute { if (to == id) { codes = c; many = c == null; at = 0 } } } } }
    Page(str(R.string.codes_show), back) {
        if (to == null) {
            Text(str(R.string.codes_for), style = MaterialTheme.typography.titleMedium)
            people.forEach { p -> Line(p.name, null, { Initial(p.name, 44.dp) }) { to = p.id } }
            if (people.isEmpty()) Text(str(R.string.nobody), color = LocalBrand.current.inkSoft)
        } else {
            Row(verticalAlignment = Alignment.CenterVertically) { Text("${str(R.string.codes_for)} \u2068${people.firstOrNull { it.id == to }?.name.orEmpty()}\u2069", Modifier.weight(1f), style = MaterialTheme.typography.titleMedium); TextButton({ to = null }) { Text(str(R.string.change)) } }
            if (many) Text(str(R.string.codes_many), color = LocalBrand.current.danger)
            codes?.let { c ->
                LaunchedEffect(c, slow) { while (true) { delay(if (slow) 1500 else 700); at = (at + 1) % c.size } }
                QrCode(c[at.coerceAtMost(c.lastIndex)], str(R.string.code_of, "${at + 1}", "${c.size}"), Modifier.fillMaxWidth())
                Text(str(R.string.code_of, "${at + 1}", "${c.size}"), style = MaterialTheme.typography.titleSmall)
                Text(str(R.string.codes_how), style = MaterialTheme.typography.bodyMedium)
                Toggle(str(R.string.slower), str(R.string.slower_b), slow) { slow = it }
            }
        }
    }
}

@Composable
private fun ScanCodesScreen(act: Actions, back: () -> Unit) {
    val main = androidx.core.content.ContextCompat.getMainExecutor(LocalContext.current)
    val reader = remember { QrSeries.Reader() }
    var have by remember { mutableIntStateOf(0) }; var got by remember { mutableStateOf<Int?>(null) }; var busy by remember { mutableStateOf(false) }
    if (got != null) return Page(str(R.string.codes_scan), back) { Opened(got); Primary(str(R.string.next), onClick = back) }
    CameraPage(str(R.string.codes_scan), str(R.string.codes_scan_how), back, { if (reader.count > 0) Text(str(R.string.codes_read, "$have", "${reader.count}"), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleMedium) }) { t ->
        if (busy) return@CameraPage
        val all = reader.add(t); have = reader.have
        if (all != null) { busy = true; act.link { l -> val n = l.unpack(all); main.execute { got = n } } }
    }
}

// ---- Sound ----

@Composable
private fun SoundScreen(s: NodeState, act: Actions, back: () -> Unit) = Page(str(R.string.sound), back) {
    val on = s.links.sound; var quiet by rememberSaveable { mutableStateOf(on == true) }
    Text(str(R.string.sound_how))
    Text(str(R.string.sound_kind), style = MaterialTheme.typography.titleSmall)
    Choice(str(R.string.audible), str(R.string.audible_b), !quiet) { quiet = false; if (on == true) act.link { it.sound(false) } }
    Choice(str(R.string.silent), str(R.string.silent_b), quiet) { quiet = true; if (on == false) act.link { it.sound(true) } }
    Status(str(if (on != null) R.string.sound_on else if (s.links.soundFailed) R.string.cs_failed else R.string.sound_off), on != null, on == null && s.links.soundFailed)
    if (on != null) Quiet(str(R.string.stop)) { act.link { it.soundOff() } } else Primary(str(R.string.turn_on)) { act.link(Links.permissions(Via.SOUND)) { it.sound(quiet) } }
    Text(str(R.string.sound_mic), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
}

@Composable private fun Choice(title: String, sub: String, on: Boolean, pick: () -> Unit) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalBrand.current.surfaceRaised).clickable(role = Role.RadioButton, onClick = pick).padding(8.dp, 12.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
    RadioButton(on, pick)
    Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall); Text(sub, style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft) }
}

// ---- LoRa and two-way radios ----

@Composable
private fun AttachedPart(a: Attached, wait: String, act: () -> Unit) {
    Status(if (a.noRegion) str(R.string.no_region) else if (!a.ready) wait else str(when (a.how) { "bt" -> R.string.on_bt; "usb" -> R.string.on_usb; "net" -> R.string.on_net; else -> R.string.sound_on }), a.ready, a.noRegion)
    if (a.name.isNotEmpty()) Text("\u2068${a.name}\u2069", style = MaterialTheme.typography.titleSmall)
    if (a.ready) Text(str(R.string.slow_use))
    Quiet(str(R.string.disconnect), onClick = act)
}

private val HOST = Regex("[0-9A-Za-z.-]{1,253}(:\\d{1,5})?")
@Composable private fun Address(hint: String, go: (String) -> Unit) {
    var t by rememberSaveable { mutableStateOf("") }
    OutlinedTextField(t, { t = it.trim() }, Modifier.fillMaxWidth(), label = { Text(str(R.string.enter_address)) }, placeholder = { Text(hint) }, singleLine = true, shape = RoundedCornerShape(12.dp))
    if (t.isNotEmpty()) Primary(str(R.string.connect), enabled = HOST.matches(t)) { go("net:$t") }
}

@Composable
private fun LoraScreen(s: NodeState, act: Actions, back: () -> Unit) {
    val l = s.links; val main = androidx.core.content.ContextCompat.getMainExecutor(LocalContext.current)
    var usb by remember { mutableStateOf(emptyList<String>()) }
    LifecycleStartEffect(l.lora == null) { if (l.lora == null) act.link(Links.permissions(Via.LORA)) { it.find(true); val u = it.usbDevices(); main.execute { usb = u } }; onStopOrDispose { act.link { it.find(false) } } }
    Page(str(R.string.w_lora), back) {
        Text(str(R.string.lora_long))
        val a = l.lora
        if (a != null) AttachedPart(a, str(R.string.cs_starting)) { act.link { it.dropLora() } }
        else {
            Text(str(R.string.lora_bt), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
            if (l.found.isEmpty()) Text(str(if (!s.bluetoothOn) R.string.cs_bt else R.string.lora_looking), color = LocalBrand.current.inkSoft)
            l.found.forEach { f -> Line(f.name, str(if (level(f.rssi) == 1) R.string.weak else R.string.strong), { Glyph(Icon.BLUETOOTH, color = LocalBrand.current.bluetooth) }, { Bars(f.rssi) }) { act.link { it.useLora(f.id) } } }
            Text(str(R.string.lora_usb), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
            Text(str(R.string.lora_usb_b), color = LocalBrand.current.inkSoft)
            usb.forEach { u -> Quiet(u) { act.link { it.useLora("usb:$u") } } }
            Quiet(str(R.string.look_again)) { act.link { val u = it.usbDevices(); main.execute { usb = u } } }
            Text(str(R.string.lora_net), Modifier.padding(top = 10.dp), style = MaterialTheme.typography.titleMedium)
            Address("192.168.1.20") { id -> act.link { it.useLora(id) } }
        }
        Text(str(R.string.lora_slow), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
    }
}

@Composable
private fun RadioScreen(s: NodeState, act: Actions, back: () -> Unit) {
    val l = s.links; val main = androidx.core.content.ContextCompat.getMainExecutor(LocalContext.current)
    var call by rememberSaveable { mutableStateOf("") }; var modem by rememberSaveable { mutableStateOf(false) }; var paired by remember { mutableStateOf(emptyList<Found>()) }
    LaunchedEffect(Unit) { act.link { val c = it.call; main.execute { if (call.isEmpty()) call = c } } }
    LaunchedEffect(modem) { if (modem) act.link(Links.permissions(Via.LORA)) { val p = it.paired(); main.execute { paired = p } } }
    Page(str(R.string.walkie), back) {
        Text(str(R.string.walkie_long))
        val a = l.radio
        if (a != null) return@Page AttachedPart(a, str(R.string.cs_starting)) { act.link { it.dropRadio() } }
        OutlinedTextField(call, { call = it.trim().uppercase(java.util.Locale.ROOT).take(9) }, Modifier.fillMaxWidth(), label = { Text(str(R.string.call_sign)) }, singleLine = true, shape = RoundedCornerShape(12.dp))
        val ok = Ax25.validCall(call)
        Text(str(R.string.call_sign_b), style = MaterialTheme.typography.bodySmall, color = if (call.isNotEmpty() && !ok) LocalBrand.current.danger else LocalBrand.current.inkSoft)
        Text(str(R.string.walkie_how), style = MaterialTheme.typography.titleSmall)
        Choice(str(R.string.cable), str(R.string.cable_b), !modem) { modem = false }
        Choice(str(R.string.modem), str(R.string.modem_b), modem) { modem = true }
        if (!modem) Primary(str(R.string.turn_on), enabled = ok) { act.link(Links.permissions(Via.RADIO)) { it.radioByCable(call) } }
        else {
            if (paired.isNotEmpty()) Text(str(R.string.paired), style = MaterialTheme.typography.titleSmall)
            paired.forEach { p -> Line(p.name, null, { Glyph(Icon.BLUETOOTH, color = LocalBrand.current.bluetooth) }, onClick = if (ok) ({ act.link { it.useModem(p.id, call) } }) else null) }
            Address("192.168.1.20:8001") { id -> if (ok) act.link { it.useModem(id, call) } }
        }
        if (l.radioFailed) Status(str(R.string.cs_failed), false, true)
    }
}

/** Above a chat that only radios for text can reach. */
@Composable
fun SlowBar(s: NodeState) = s.links.slow.firstOrNull()?.let { via -> Column(Modifier.fillMaxWidth().background(LocalBrand.current.surfaceRaised).padding(16.dp, 10.dp).semantics { liveRegion = LiveRegionMode.Polite }) {
    Text(str(R.string.slow_title, str(viaName(via))), style = MaterialTheme.typography.titleSmall)
    if (via == Via.LORA) Text(str(R.string.slow_lora), style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft)
} } ?: Unit
