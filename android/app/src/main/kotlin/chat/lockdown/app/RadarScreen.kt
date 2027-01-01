package chat.lockdown.app

import android.content.Context
import android.os.PowerManager
import android.provider.Settings
import androidx.compose.animation.core.*
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleStartEffect
import kotlin.math.*

private const val R1 = 72f; private const val R2 = 122f; private const val R3 = 168f
private const val W = 340f; private const val H = 346f

/** Distance of a blip from the centre, in dp. Signal strength, not distance. */
fun radiusOf(rssi: Int): Float = when {
    rssi >= -65 -> 46f + (-rssi - 35).coerceIn(0, 30) / 30f * (R1 - 46f - 4)
    rssi >= -79 -> R1 + 8 + (-rssi - 66) / 13f * (R2 - R1 - 16)
    else -> R2 + 6 + (-rssi - 80).coerceIn(0, 20) / 20f * (R3 - R2 - 22)
}

/** A stable angle per device taken from its id, shifted to avoid overlap. It is not a direction. */
fun layoutRadar(list: List<Blip>): Map<String, Offset> {
    val out = LinkedHashMap<String, Offset>()
    // The strength words on the rings are reserved
    val words = listOf(R1, R2, R3).map { Offset(it * .5f, it * .866f - 10) }
    list.forEach { b ->
        val r = radiusOf(b.rssi ?: return@forEach)
        val start = Math.floorMod(b.key.hashCode() * -1640531527, 360)
        val at = (0 until 24).map { i -> Math.toRadians((start + i * 15.0)) }.map { a -> Offset((r * cos(a)).toFloat(), (r * sin(a)).toFloat()) }
            .maxByOrNull { p -> (out.values + words).minOfOrNull { q -> val dx = abs(p.x - q.x) / 84; val dy = abs(p.y - q.y) / 66; min(1f, max(dx, dy)) } ?: 1f }!!
        out[b.key] = at
    }
    return out
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun RadarScreen(s: NodeState, act: Actions, stop: () -> Unit, onChat: (String) -> Unit, onSafety: (String) -> Unit, onTech: () -> Unit, onSettings: () -> Unit, onHood: () -> Unit, onChats: () -> Unit, onJoin: () -> Unit) {
    LifecycleStartEffect(Unit) { act.radar(true); onStopOrDispose { act.radar(false) } }
    var filter by rememberSaveable { mutableIntStateOf(0) }
    var picked by rememberSaveable { mutableStateOf<String?>(null) }
    val all = s.blips.sortedWith(compareBy<Blip> { it.kind != Kind.SERVER && it.kind != Kind.PERSON }.thenByDescending { it.rssi ?: -30 })
    val list = all.filter { when (filter) { 1 -> it.kind == Kind.WIFI || it.kind == Kind.SERVER; 2 -> it.kind == Kind.BLUETOOTH || it.kind == Kind.PERSON; else -> true } }
    val b = LocalBrand.current
    LazyColumn(Modifier.fillMaxSize().background(b.bg)) {
        item { Column(Modifier.fillMaxWidth().background(Field.sky).statusBarsPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
            Row(Modifier.fillMaxWidth().heightIn(min = 60.dp).padding(20.dp, 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
                Text(str(R.string.around), Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, color = Field.text)
                if (!s.paused) Row(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(Field.raised).clickable(onClick = onSettings).padding(horizontal = 12.dp), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
                    val on = !s.paused && !s.hidden && s.visible && s.bluetoothOn && s.bluetoothAllowed
                    Box(Modifier.size(10.dp).clip(CircleShape).background(if (on) DarkBrandColors.success else Field.soft))
                    Text(str(if (on) R.string.seen else R.string.hidden), style = MaterialTheme.typography.bodyMedium, color = Field.text, fontWeight = FontWeight.Bold)
                }
                if (!s.paused) Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(Field.raised).clickable(role = androidx.compose.ui.semantics.Role.Button, onClick = stop).padding(horizontal = 14.dp), Alignment.Center) { Text(str(R.string.stop_all), style = MaterialTheme.typography.bodyMedium, color = Field.text, fontWeight = FontWeight.Bold) }
            }
            Radar(list.filter { it.rssi != null }.take(12), s.paused) { picked = it }
            Text(str(R.string.radar_note), Modifier.fillMaxWidth().padding(20.dp, 4.dp, 20.dp, 12.dp), style = MaterialTheme.typography.labelSmall, color = Field.soft)
        } }
        item { Row(Modifier.fillMaxWidth().background(b.surfaceRaised).clickable(onClick = onTech).heightIn(min = 56.dp).padding(20.dp, 6.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Glyph(Icon.WIFI, size = 22.dp, color = b.accent); Glyph(Icon.BLUETOOTH, size = 22.dp, color = b.accent)
            Text(str(R.string.your_tech), Modifier.weight(1f), style = MaterialTheme.typography.titleSmall); Glyph(Icon.NEXT, size = 20.dp, color = b.inkSoft)
        } }
        s.update?.let { u -> item { UpdateCard(u, act, Modifier.padding(16.dp, 8.dp)) } }
        s.invite?.let { c -> item { Alert(str(R.string.invite, "\u2068${c.name}\u2069"), str(R.string.invite_b), str(R.string.join)) { act.answerInvite(c.id, true) }
            TextButton({ act.answerInvite(c.id, false) }, Modifier.padding(horizontal = 12.dp)) { Text(str(R.string.not_now), style = MaterialTheme.typography.titleSmall, color = b.accent) } } }
        if (s.askLan) item { Column(Modifier.padding(16.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(b.surfaceRaised).padding(16.dp), Arrangement.spacedBy(10.dp)) {
            Text(str(R.string.lan_ask), style = MaterialTheme.typography.titleSmall); Text(str(R.string.lan_ask_b), style = MaterialTheme.typography.bodyMedium)
            Primary(str(R.string.turn_on)) { act.answerLan(true) }; TextButton({ act.answerLan(false) }, Modifier.fillMaxWidth().heightIn(min = 48.dp)) { Text(str(R.string.lan_no), color = b.accent) } } }
        if (s.paused || !s.visible && !s.hidden) Unit
        else if (!s.bluetoothAllowed) item { Alert(str(R.string.need_ble), str(R.string.need_ble_b), str(R.string.allow), act::askConnection)
            TextButton({ act.settings(Settings.ACTION_APPLICATION_DETAILS_SETTINGS) }, Modifier.padding(horizontal = 12.dp)) { Text(str(R.string.open_settings), style = MaterialTheme.typography.titleSmall, color = b.accent) } }
        else if (!s.bluetoothOn) item { Alert(str(R.string.ble_off), str(R.string.ble_off_b), str(R.string.turn_on)) { act.settings(Settings.ACTION_BLUETOOTH_SETTINGS) } }
        if (s.paused || !s.overWifi) Unit
        else if (!s.wifiOn) item { Alert(str(R.string.cs_wifi), str(R.string.wifi_off_b), str(R.string.turn_on)) { act.settings(Settings.ACTION_WIFI_SETTINGS) } }
        else if (!s.wifiListAllowed) item { Alert(str(R.string.need_loc), str(R.string.need_loc_b), str(R.string.allow), act::askWifiList) }
        else if (!s.locationOn) item { Alert(str(R.string.loc_off), str(R.string.loc_off_b), str(R.string.turn_on)) { act.settings(Settings.ACTION_LOCATION_SOURCE_SETTINGS) } }
        if (s.servers.isNotEmpty() && s.phase != ServerPhase.OFF && s.phase != ServerPhase.ONLINE && s.phase != ServerPhase.CONNECTING) item { Alert(str(R.string.lost, s.servers.first().name), str(s.problem ?: R.string.lost_b), str(R.string.retry)) { act.connect(s.servers.first()) } }
        item { Row(Modifier.horizontalScroll(rememberScrollState()).padding(20.dp, 12.dp, 20.dp, 4.dp), Arrangement.spacedBy(8.dp)) {
            listOf(R.string.f_all to all, R.string.wifi to all.filter { it.kind == Kind.WIFI || it.kind == Kind.SERVER }, R.string.bluetooth to all.filter { it.kind == Kind.BLUETOOTH || it.kind == Kind.PERSON }).forEachIndexed { i, (t, l) ->
                Box(Modifier.heightIn(min = 44.dp).clip(RoundedCornerShape(22.dp)).background(if (filter == i) b.ink else b.surfaceRaised).clickable { filter = i }.padding(horizontal = 16.dp), Alignment.Center) {
                    Text("${str(t)} ${l.size}", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = if (filter == i) b.bg else b.ink)
                }
            }
        } }
        if (s.phase == ServerPhase.ONLINE) item { Row(Modifier.padding(20.dp, 8.dp).fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).clickable(onClick = onHood).padding(14.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
            Glyph(Icon.HOOD, color = b.accent); Text(str(R.string.members_line, "${s.online.size}", "\u2068${s.serverName}\u2069"), style = MaterialTheme.typography.bodyMedium)
        } } else if (s.servers.isEmpty() && !s.paused) item { Box(Modifier.padding(20.dp, 8.dp)) { Primary(str(R.string.scan_server), onClick = onJoin) } }
        items(list, key = { it.key }) { x ->
            Line(x.name ?: str(R.string.no_name), x.detail, { KindBadge(x) }, { x.rssi?.let { Column(horizontalAlignment = Alignment.End, verticalArrangement = Arrangement.spacedBy(3.dp)) { Bars(it); Text(strength(it), style = MaterialTheme.typography.labelSmall, color = b.inkSoft) } } }) { picked = x.key }
        }
        if (all.isEmpty() && s.bluetoothAllowed && !s.paused) item { Column(Modifier.padding(24.dp, 12.dp), Arrangement.spacedBy(12.dp)) {
            Text(str(R.string.empty_t), style = head(22, 32)); Text(str(R.string.empty_b), color = b.inkSoft); Text(str(R.string.empty_1)); Text(str(R.string.empty_2)); Primary(str(R.string.write_msg), onClick = onChats)
        } }
        item { Spacer(Modifier.height(20.dp)) }
    }
    val p = s.blips.firstOrNull { it.key == picked }
    if (p != null) ModalBottomSheet({ picked = null }, containerColor = b.surface, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.padding(24.dp, 0.dp, 24.dp, 28.dp).navigationBarsPadding(), Arrangement.spacedBy(12.dp)) {
            Row(horizontalArrangement = Arrangement.spacedBy(14.dp), verticalAlignment = Alignment.CenterVertically) { KindBadge(p); Column { Text(p.name ?: str(R.string.no_name), style = MaterialTheme.typography.titleLarge); Text(p.detail, style = MaterialTheme.typography.bodyMedium, color = b.inkSoft) } }
            p.rssi?.let { Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) { Bars(it); Text("${strength(it)} · \u2066$it dBm\u2069", color = b.inkSoft) } }
            when {
                p.personId != null -> { Text(str(if (p.personId in s.links.able) R.string.can_direct else R.string.can_chat)); Primary(str(R.string.write_msg)) { picked = null; onChat(p.personId) }; Quiet(str(R.string.safety)) { picked = null; onSafety(p.personId) } }
                p.server != null -> ServerDetails(p.server, s, act, onHood) { picked = null }
                p.kind == Kind.WIFI && isServerNetwork(p.name) -> { Text(str(R.string.srv_wifi)); Primary(str(R.string.wifi_settings)) { act.settings(Settings.ACTION_WIFI_SETTINGS) } }
                p.kind == Kind.SERVER -> Primary(str(R.string.tab_room)) { picked = null; onHood() }
                else -> Text(str(R.string.not_app), color = b.inkSoft)
            }
        }
    }
}

@Composable
private fun Radar(list: List<Blip>, asleep: Boolean, pick: (String) -> Unit) {
    val c = LocalContext.current
    // No pulse with reduced motion or battery saver
    val still = remember { Settings.Global.getFloat(c.contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) == 0f || (c.getSystemService(Context.POWER_SERVICE) as? PowerManager)?.isPowerSaveMode == true }
    val pulse = if (still || asleep) null else rememberInfiniteTransition(label = "pulse").animateFloat(.1f, 1f, infiniteRepeatable(tween(3200, easing = LinearOutSlowInEasing)), label = "r")
    val spots = remember(list) { layoutRadar(list) }
    val described = str(R.string.radar_cd, "${list.size}")
    // Blip positions do not mirror with the language, hence absoluteOffset
    Box(Modifier.size(W.dp, H.dp).semantics { contentDescription = described }, Alignment.Center) {
        Canvas(Modifier.fillMaxSize()) {
            stars { (it - center).getDistance() < (R3 + 10).dp.toPx() }
            listOf(R1, R2, R3).forEach { drawCircle(Field.glow.copy(alpha = .28f), it.dp.toPx(), style = Stroke(1.5.dp.toPx())) }
            pulse?.value?.let { v -> drawCircle(Field.server.copy(alpha = (1 - v) * .8f), (R3 * v).dp.toPx(), style = Stroke(2.dp.toPx())) }
        }
        listOf(R1 to R.string.s3, R2 to R.string.s2, R3 to R.string.s1).forEach { (r, t) -> Text(str(t), Modifier.absoluteOffset((r * .5f).dp, (r * .866f - 10).dp), style = MaterialTheme.typography.labelSmall, color = Field.soft) }
        Box(Modifier.size(40.dp).clip(CircleShape).background(Field.glow), Alignment.Center) { Text(str(R.string.you), style = MaterialTheme.typography.labelMedium, color = Field.ink, fontWeight = FontWeight.Bold) }
        list.forEach { b -> spots[b.key]?.let { at -> key(b.key) { Spot(b, Modifier.absoluteOffset(at.x.coerceIn(-W / 2 + 44, W / 2 - 44).dp, at.y.coerceIn(-H / 2 + 26, H / 2 - 26).dp)) { pick(b.key) } } } }
    }
}

@Composable
private fun Spot(b: Blip, m: Modifier, go: () -> Unit) {
    val name = b.name ?: str(R.string.no_name)
    Column(m.width(88.dp).heightIn(min = 48.dp).clip(RoundedCornerShape(8.dp)).clickable(onClick = go), Arrangement.Center, Alignment.CenterHorizontally) {
        when (b.kind) {
            Kind.SERVER -> Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(Field.server), Alignment.Center) { Glyph(Icon.HOUSE, size = 24.dp, color = Field.ink) }
            Kind.PERSON -> Box(Modifier.size(32.dp).rotate(45f).clip(RoundedCornerShape(6.dp)).background(Field.bluetooth), Alignment.Center) { Text(name.take(1), Modifier.rotate(-45f), color = Field.ink, fontWeight = FontWeight.Bold) }
            Kind.WIFI -> Box(Modifier.size(16.dp).border(2.dp, Field.wifi, CircleShape))
            Kind.BLUETOOTH -> Box(Modifier.padding(2.dp).size(13.dp).rotate(45f).border(2.dp, Field.bluetooth))
        }
        Text(name, Modifier.padding(top = if (b.kind == Kind.PERSON) 7.dp else 2.dp), style = MaterialTheme.typography.labelSmall, color = if (b.kind == Kind.WIFI || b.kind == Kind.BLUETOOTH) Field.soft else Field.text, maxLines = 1, overflow = TextOverflow.Ellipsis, textAlign = TextAlign.Center)
    }
}
