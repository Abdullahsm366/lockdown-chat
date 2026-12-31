package chat.lockdown.app

import android.content.ClipData
import android.content.ClipDescription
import android.content.ClipboardManager
import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.PersistableBundle
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.dp
import chat.lockdown.core.WifiShare
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
fun QrCode(text: String, label: String, modifier: Modifier = Modifier) {
    val m = remember(text) { QRCodeWriter().encode(text, BarcodeFormat.QR_CODE, 0, 0, mapOf(EncodeHintType.CHARACTER_SET to "UTF-8", EncodeHintType.MARGIN to 3, EncodeHintType.ERROR_CORRECTION to ErrorCorrectionLevel.M)) }
    // Always dark on white: many cameras do not read the reverse
    Canvas(modifier.aspectRatio(1f).clip(RoundedCornerShape(16.dp)).background(Color.White).semantics { contentDescription = label }) {
        val k = size.width / m.width
        for (y in 0 until m.height) for (x in 0 until m.width) if (m[x, y]) drawRect(Color.Black, Offset(x * k, y * k), Size(k + .5f, k + .5f))
    }
}

/** Reads a code from a picture, such as a screenshot of the phone's own Wi-Fi settings. */
fun qrInPicture(c: Context, uri: Uri): String? = try {
    val size = BitmapFactory.Options().apply { inJustDecodeBounds = true }
    c.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, size) }
    val o = BitmapFactory.Options().apply { inSampleSize = Integer.highestOneBit((maxOf(size.outWidth, size.outHeight) / 1000).coerceAtLeast(1)) }
    c.contentResolver.openInputStream(uri).use { BitmapFactory.decodeStream(it, null, o) }?.let { b ->
        val px = IntArray(b.width * b.height).also { b.getPixels(it, 0, b.width, 0, 0, b.width, b.height) }
        readQr(ByteArray(px.size) { i -> val p = px[i]; (((p shr 16 and 255) * 3 + (p shr 8 and 255) * 6 + (p and 255)) / 10).toByte() }, b.width, b.width, b.height)
    }
} catch (_: java.io.IOException) { null } catch (_: SecurityException) { null }

private fun copySecret(c: Context, text: String) = c.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("", text).apply {
    // Keeps Android from showing the password in its copy preview
    description.extras = PersistableBundle().apply { putBoolean(if (android.os.Build.VERSION.SDK_INT >= 33) ClipDescription.EXTRA_IS_SENSITIVE else "android.content.extra.IS_SENSITIVE", true) }
})

/** @param to who gets it when opened from a chat. Without it the page only shows the code. */
@Composable
fun WifiShareScreen(s: NodeState, given: WifiShare?, to: String?, act: Actions, db: Db, back: () -> Unit) {
    val b = LocalBrand.current; val c = LocalContext.current; val scope = rememberCoroutineScope()
    val saved = remember { given ?: db["wifi"]?.let(WifiShare::fromText) }
    var ssid by rememberSaveable { mutableStateOf(saved?.ssid ?: s.servers.firstOrNull()?.wifiSsid.orEmpty()) }
    var pass by rememberSaveable { mutableStateOf(saved?.pass.orEmpty()) }
    var sec by rememberSaveable { mutableStateOf(saved?.sec ?: WifiShare.WPA) }
    var seen by rememberSaveable { mutableStateOf(false) }
    var code by rememberSaveable { mutableStateOf(given != null) }
    var wrong by remember { mutableStateOf(false) }
    val w = WifiShare(ssid.trim(), pass, if (pass.isEmpty()) WifiShare.OPEN else if (sec == WifiShare.OPEN) WifiShare.WPA else sec)
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { uri ->
        if (uri != null) scope.launch { val got = withContext(Dispatchers.IO) { qrInPicture(c, uri) }?.let(WifiShare::fromQr); wrong = got == null; if (got != null) { ssid = got.ssid; pass = got.pass; sec = got.sec; code = true } }
    }
    Page(str(R.string.share_wifi), { if (code && given == null) code = false else back() }) {
        if (code && w.isValid) {
            Text("\u2068${w.ssid}\u2069", style = MaterialTheme.typography.titleLarge)
            QrCode(w.toQr(), str(R.string.wifi_code, w.ssid), Modifier.fillMaxWidth().padding(horizontal = 24.dp))
            Text(str(R.string.wifi_scan_how), style = MaterialTheme.typography.bodyMedium)
            Text(str(R.string.wifi_photo), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
            Secret(w)
        } else {
            Text(str(R.string.wifi_name), style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(ssid, { ssid = it }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp))
            Text(str(R.string.wifi_pass), style = MaterialTheme.typography.titleSmall)
            OutlinedTextField(pass, { pass = it.take(64) }, Modifier.fillMaxWidth(), singleLine = true, shape = RoundedCornerShape(12.dp), visualTransformation = if (seen) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = { TextButton({ seen = !seen }) { Text(str(if (seen) R.string.hide_it else R.string.show_it)) } })
            Text(str(if (pass.isNotEmpty() && !w.isValid && ssid.isNotBlank()) R.string.wifi_short else R.string.wifi_type), style = MaterialTheme.typography.bodySmall, color = if (pass.isNotEmpty() && !w.isValid && ssid.isNotBlank()) b.danger else b.inkSoft)
            Quiet(str(R.string.wifi_import)) { pick.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageOnly)) }
            Text(str(if (wrong) R.string.wifi_no_code else R.string.wifi_import_how), style = MaterialTheme.typography.bodySmall, color = if (wrong) b.danger else b.inkSoft)
            Primary(str(R.string.show_code), enabled = w.isValid) { act.keepWifi(w); code = true }
            if (saved != null && given == null) TextButton({ act.forgetWifi(); ssid = ""; pass = "" }) { Text(str(R.string.wifi_forget)) }
        }
        if (to != null && given == null) {
            Text(str(R.string.wifi_warn), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp), style = MaterialTheme.typography.bodyMedium, color = LocalTints.current.warnText)
            Primary(str(R.string.send_to, db.card(to)?.name ?: ""), enabled = w.isValid) { act.keepWifi(w); act.sendWifi(to, w); back() }
        }
    }
}

@Composable
private fun Secret(w: WifiShare) {
    if (w.sec == WifiShare.OPEN) return Text(str(R.string.wifi_open), style = MaterialTheme.typography.bodyMedium)
    var seen by remember(w) { mutableStateOf(false) }; val c = LocalContext.current
    if (seen) Text(w.pass, style = head(20, 30).copy(textDirection = TextDirection.Ltr))
    Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        TextButton({ seen = !seen }) { Text(str(if (seen) R.string.hide_pass else R.string.show_pass)) }
        TextButton({ copySecret(c, w.pass) }) { Text(str(R.string.copy)) }
    }
}

/** A shared network inside a conversation. */
@Composable
fun WifiCard(w: WifiShare, mine: Boolean, act: Actions, code: () -> Unit) = Column(Modifier.width(230.dp), Arrangement.spacedBy(4.dp)) {
    Row(horizontalArrangement = Arrangement.spacedBy(10.dp), verticalAlignment = Alignment.CenterVertically) {
        Glyph(Icon.WIFI, color = LocalBrand.current.accent)
        Column { Text(str(R.string.wifi_net), style = MaterialTheme.typography.labelSmall, color = LocalBrand.current.inkSoft); Text("\u2068${w.ssid}\u2069", style = MaterialTheme.typography.titleSmall) }
    }
    Secret(w)
    if (!mine) Primary(str(R.string.join)) { act.joinShared(w) }
    TextButton(code) { Text(str(R.string.show_code)) }
}
