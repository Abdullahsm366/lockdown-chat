package chat.lockdown.app

import androidx.compose.ui.text.style.TextAlign
import java.util.Locale
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.*
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.*

/** Line icons on a 24 grid. [mirror] for those with a direction. */
enum class Icon(val d: String, val mirror: Boolean = false) {
    BACK("M15 5l-7 7 7 7", true), RADAR("M12 9.8a2.2 2.2 0 1 0 0 4.4a2.2 2.2 0 1 0 0-4.4M12 6a6 6 0 1 0 0 12a6 6 0 1 0 0-12M12 2a10 10 0 1 0 0 20a10 10 0 1 0 0-20"),
    CHAT("M4 5h16v11H11l-5 4v-4H4z", true), HOOD("M3 11l6-5 6 5v9H3zM15 12l3-2.5 3 2.5v8h-6M9 20v-5"), GEAR("M4 7h9M17 7h3M4 17h3M11 17h9M15 4.8a2.2 2.2 0 1 0 0 4.4a2.2 2.2 0 1 0 0-4.4M9 14.8a2.2 2.2 0 1 0 0 4.4a2.2 2.2 0 1 0 0-4.4"),
    WIFI("M2.5 9a14 14 0 0 1 19 0M6 13a9 9 0 0 1 12 0M9.3 16.6a4 4 0 0 1 5.4 0M12 20h.01"), BLUETOOTH("M7 7.5l10 9L12 21V3l5 4.5-10 9"), HOUSE("M4 11l8-7 8 7v9h-5v-6H9v6H4z"),
    SEND("M4 12h14M12 5.5l7 6.5-7 6.5", true), LOCK("M6 11h12v9H6zM8.5 11V8a3.5 3.5 0 0 1 7 0v3"), WARN("M12 4l9 16H3zM12 10v4.5M12 17.3h.01"), QR("M4 4h6v6H4zM14 4h6v6h-6zM4 14h6v6H4zM14 14h2v2M20 14v6h-6v-2"),
    PIN("M12 21c4-5 6.5-8 6.5-11a6.5 6.5 0 0 0-13 0c0 3 2.500 6 6.500 11zM12 7.800a2.200 2.200 0 1 0 0 4.400a2.200 2.200 0 1 0 0-4.400"), BELL("M6 16V11a6 6 0 0 1 12 0v5l1.500 2h-15zM10 21h4"), CHECK("M5 12.500l4.500 4.500L19 7.500"),
    NEXT("M9 5l7 7-7 7", true), DOT("M12 11.900h.01"),
    PHONE("M5 4h4l2 5-2.500 1.800a12 12 0 0 0 5 5L15 13.500l5 2v4c-9 1-16.500-7-15-15.500z"), VIDEO("M5 6h8a2 2 0 0 1 2 2v8a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2V8a2 2 0 0 1 2-2zM15 11l6-3.500v9L15 13z"),
    MIC("M12 4a3 3 0 0 0-3 3v4a3 3 0 0 0 6 0V7a3 3 0 0 0-3-3zM6 11a6 6 0 0 0 12 0M12 17v3"), MIC_OFF("M12 4a3 3 0 0 0-3 3v4a3 3 0 0 0 6 0V7a3 3 0 0 0-3-3zM6 11a6 6 0 0 0 12 0M12 17v3M4 4l16 16"),
    FILE("M7 3h7l4 4v14H7zM14 3v4h4"), CAMERA("M4 8h3.500l1.500-2.500h6L16.500 8H20v11H4zM12 10a3.200 3.200 0 1 0 0 6.400a3.200 3.200 0 1 0 0-6.400"), PICTURE("M4 5h16v14H4zM4 16l5-5 4 4 2-2 5 5M15.500 9h.01"),
    PLUS("M12 5v14M5 12h14"), PLAY("M8 5l11 7-11 7z"), PAUSE("M8 5v14M16 5v14"), CLOSE("M6 6l12 12M18 6L6 18"),
    SPEAKER("M4 10h3.500L12 6v12l-4.500-4H4zM15.500 9.500a4 4 0 0 1 0 5M18 7a8 8 0 0 1 0 10"), FLIP("M4 12a8 8 0 0 1 13.500-5.700L20 8.500M20 4v4.500h-4.500M20 12a8 8 0 0 1-13.500 5.700L4 15.500M4 20v-4.500h4.500"),
    RESCUE("M12 3a9 9 0 1 0 0 18a9 9 0 1 0 0-18M12 8.500a3.500 3.500 0 1 0 0 7a3.500 3.500 0 1 0 0-7M5.700 5.700l3.800 3.800M14.500 14.500l3.800 3.800M18.300 5.700l-3.800 3.800M9.500 14.500l-3.800 3.800"), MEDICAL("M12 20.500C6 16 3 12.800 3 9a4.700 4.700 0 0 1 9-2a4.700 4.700 0 0 1 9 2c0 3.800-3 7-9 11.500M3.700 12.500H8l2-3.500l3 6l1.800-2.500h5.500"), WATER("M12 3.500s6.500 6.800 6.500 11a6.500 6.500 0 0 1 -13 0c0-4.200 6.500-11 6.500-11M9 15a3 3 0 0 0 3 3"), FOOD("M3.500 11.500h17a8.500 8.500 0 0 1 -5 7.700v1.300h-7v-1.300a8.500 8.500 0 0 1 -5-7.700M9.500 8c-1-1.500 1-2.500 0-4.500M14.500 8c-1-1.500 1-2.500 0-4.500"), HAND("M7.500 12V6.500a1.500 1.500 0 0 1 3 0V11V4.500a1.500 1.500 0 0 1 3 0V11V6a1.500 1.500 0 0 1 3 0v8a6.500 6.500 0 0 1 -6.500 6.500c-2.500 0-3.900-1.200-5-3.300L3.300 14a1.500 1.500 0 0 1 2.600-1.500L7.500 14.500V12"), HORN("M4 10v4h3.500L17 18.500v-13L7.500 10H4M7.500 14l1.500 5.500h2.500l-1.200-4.200M20 9.500a4 4 0 0 1 0 5", true),
}

@Composable
fun Glyph(i: Icon, modifier: Modifier = Modifier, size: Dp = 24.dp, color: Color = LocalContentColor.current) {
    val path = remember(i) { PathParser().parsePathString(i.d).toPath() }
    val flip = i.mirror && LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.size(size).scale(if (flip) -1f else 1f, 1f)) {
        val k = this.size.width / 24f
        scale(k, k, androidx.compose.ui.geometry.Offset.Zero) { drawPath(path, color, style = Stroke(2f, cap = StrokeCap.Round, join = StrokeJoin.Round)) }
    }
}

@Composable
fun RoundButton(i: Icon, label: String, color: Color = LocalContentColor.current, onClick: () -> Unit) =
    Box(Modifier.size(48.dp).clip(CircleShape).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, Alignment.Center) { Glyph(i, color = color) }

@Composable
fun Primary(text: String, modifier: Modifier = Modifier, enabled: Boolean = true, onClick: () -> Unit) =
    Button(onClick, modifier.fillMaxWidth().heightIn(min = 52.dp), enabled, shape = RoundedCornerShape(12.dp)) { Text(text, textAlign = TextAlign.Center) }

@Composable
fun Quiet(text: String, modifier: Modifier = Modifier.fillMaxWidth(), color: Color = LocalBrand.current.ink, onClick: () -> Unit) =
    Button(onClick, modifier.heightIn(min = 52.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(LocalBrand.current.surfaceRaised, color)) { Text(text, textAlign = TextAlign.Center) }

@Composable
fun Header(title: String, back: (() -> Unit)?, trailing: @Composable RowScope.() -> Unit = {}) =
    Row(Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(start = if (back == null) 20.dp else 8.dp, end = 8.dp, top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        back?.let { RoundButton(Icon.BACK, str(R.string.back), onClick = it); Spacer(Modifier.width(4.dp)) }
        Text(title, Modifier.weight(1f).semantics { heading() }, style = if (back == null) MaterialTheme.typography.headlineMedium else MaterialTheme.typography.titleLarge)
        trailing()
    }

@Composable
fun Alert(title: String, body: String, button: String?, go: () -> Unit) {
    val t = LocalTints.current
    Row(Modifier.fillMaxWidth().background(t.warnBg).padding(16.dp, 12.dp).semantics { liveRegion = LiveRegionMode.Polite }, Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        Glyph(Icon.WARN, color = t.warnText)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, color = t.warnText)
            if (body.isNotEmpty()) Text(body, style = MaterialTheme.typography.bodyMedium, color = t.warnText)
        }
        if (button != null) Button(go, Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(t.warnText, t.warnBg), contentPadding = PaddingValues(horizontal = 14.dp)) { Text(button, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold) }
    }
}

@Composable
fun Initial(name: String?, size: Dp) = Box(Modifier.size(size).clip(CircleShape).background(LocalBrand.current.surfaceRaised), Alignment.Center) {
    Text(name?.trim()?.let { it.substring(0, it.offsetByCodePoints(0, 1.coerceAtMost(it.length))) }.orEmpty().ifEmpty { "?" }, color = LocalBrand.current.accent, fontWeight = FontWeight.Bold)
}

/** Square for a server, circle for Wi-Fi, diamond for Bluetooth, filled with a letter for app users. */
@Composable
fun KindBadge(b: Blip) {
    val t = LocalTints.current; val c = LocalBrand.current
    Box(Modifier.size(44.dp), Alignment.Center) { when (b.kind) {
        Kind.SERVER -> Box(Modifier.size(40.dp).clip(RoundedCornerShape(10.dp)).background(t.server), Alignment.Center) { Glyph(Icon.HOUSE, size = 22.dp, color = c.accent) }
        Kind.WIFI -> Box(Modifier.size(40.dp).clip(CircleShape).background(t.wifi), Alignment.Center) { Glyph(Icon.WIFI, size = 22.dp, color = c.wifi) }
        else -> Box(Modifier.size(31.dp).rotate(45f).clip(RoundedCornerShape(6.dp)).background(t.bluetooth), Alignment.Center) { Box(Modifier.rotate(-45f)) {
            if (b.kind == Kind.PERSON) Text(b.name?.take(1).orEmpty(), color = c.bluetooth, fontWeight = FontWeight.Bold) else Glyph(Icon.BLUETOOTH, size = 19.dp, color = c.bluetooth) } }
    } }
}

/** Strength limits proposed by the design spec. */
fun level(rssi: Int) = if (rssi >= -65) 3 else if (rssi >= -79) 2 else 1
@Composable fun strength(rssi: Int) = str(when (level(rssi)) { 3 -> R.string.s3; 2 -> R.string.s2; else -> R.string.s1 })

@Composable
fun Bars(rssi: Int) = CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
    val c = LocalBrand.current.accent
    Row(horizontalArrangement = Arrangement.spacedBy(2.dp), verticalAlignment = Alignment.Bottom) {
        listOf(6, 11, 16).forEachIndexed { i, h -> Box(Modifier.size(4.dp, h.dp).clip(RoundedCornerShape(1.dp)).background(c.copy(alpha = if (i < level(rssi)) 1f else .25f))) }
    }
}

@Composable
fun Line(title: String, sub: String?, lead: @Composable () -> Unit, trail: @Composable () -> Unit = {}, onClick: (() -> Unit)? = null) =
    Row(Modifier.fillMaxWidth().then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier).heightIn(min = 68.dp).padding(20.dp, 8.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
        lead()
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleSmall, maxLines = 1, overflow = TextOverflow.Ellipsis)
            sub?.let { Text(it, style = MaterialTheme.typography.bodySmall, color = LocalBrand.current.inkSoft) }
        }
        trail()
    }

@Composable
fun Toggle(title: String, sub: String, on: Boolean, set: (Boolean) -> Unit) =
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalBrand.current.surfaceRaised).clickable(role = Role.Switch) { set(!on) }.padding(16.dp), Arrangement.spacedBy(14.dp), Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { Text(title, style = MaterialTheme.typography.titleSmall); Text(sub, style = MaterialTheme.typography.bodyMedium, color = LocalBrand.current.inkSoft) }
        Switch(on, set)
    }

@Composable
fun LanguagePick(lang: String, onField: Boolean = false, set: (String) -> Unit) {
    if (Lang.all.size < 2) return
    val b = LocalBrand.current
    Row(Modifier.clip(RoundedCornerShape(26.dp)).background(if (onField) Field.raised else b.surfaceRaised).padding(3.dp), Arrangement.spacedBy(2.dp)) {
        Lang.all.map { it to Locale.forLanguageTag(it).run { getDisplayLanguage(this) } }.forEach { (k, t) ->
            val on = lang == k
            Box(Modifier.heightIn(min = 46.dp).clip(RoundedCornerShape(23.dp)).background(if (on) b.lamp else Color.Transparent).selectableLang(on) { set(k) }.padding(horizontal = 14.dp), Alignment.Center) {
                Text(t, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = if (on) b.onLamp else if (onField) Field.text else b.ink)
            }
        }
    }
}
private fun Modifier.selectableLang(on: Boolean, go: () -> Unit) = clickable(role = Role.RadioButton, onClick = go).semantics { selected = on }

fun Modifier.dashed(c: Color) = drawBehind {
    drawRoundRect(c, cornerRadius = androidx.compose.ui.geometry.CornerRadius(20.dp.toPx()), style = Stroke(1.5.dp.toPx(), pathEffect = PathEffect.dashPathEffect(floatArrayOf(6.dp.toPx(), 5.dp.toPx()))))
}
