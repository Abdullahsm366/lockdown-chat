package chat.lockdown.app

import android.provider.Settings
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.unit.dp
import chat.lockdown.core.*

/** What to say about a server found nearby. */
fun serverWord(s: NearServer, online: Boolean): Int = when {
    s.changed || s.twin -> R.string.srv_careful
    online -> R.string.d_srv_on
    s.trust == Trust.SAVED -> R.string.srv_yours
    s.trust == Trust.HINT -> R.string.srv_ble_only
    else -> R.string.srv_new
}

/** Its address, then [word]. */
fun serverLine(s: NearServer, word: String) = s.hosts.firstOrNull()?.let { "\u2066$it\u2069 · $word" } ?: word

/** Wi-Fi networks that home computers broadcast are named like this by default. The name proves nothing. */
fun isServerNetwork(ssid: String?) = ssid != null && (ssid == "Lockdown Chat" || ssid.startsWith("Lockdown "))

/** What a person sees before joining a server that was found without a QR code. */
@Composable
fun ServerDetails(v: NearServer, s: NodeState, act: Actions, open: () -> Unit, close: () -> Unit) {
    val b = LocalBrand.current
    val online = v.id != null && v.id == s.serverId && s.phase == ServerPhase.ONLINE
    var code by rememberSaveable(v.key) { mutableStateOf("") }
    val saved = s.servers.firstOrNull { it.serverId == v.id }
    if (v.hosts.isNotEmpty()) Text(str(R.string.srv_address, "\u2066${v.hosts.joinToString("  ")}\u2069"), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
    if (v.changed) return Alert(str(R.string.srv_changed), str(R.string.srv_changed_b), null) {}
    if (v.twin) Alert(str(R.string.srv_twin), str(R.string.srv_twin_b), null) {}
    if (online) return Primary(str(R.string.tab_room)) { close(); open() }
    if (v.trust == Trust.HINT) {
        Text(str(R.string.srv_far)); Primary(str(R.string.wifi_settings)) { act.settings(Settings.ACTION_WIFI_SETTINGS) }
        return
    }
    if (v.trust != Trust.SAVED) v.check?.let {
        Text(str(R.string.srv_check), style = MaterialTheme.typography.bodyMedium)
        Text("\u2066$it\u2069", style = head(22, 32))
    }
    if (v.join == "closed" && saved == null) Text(str(R.string.e_closed), color = b.inkSoft)
    if (v.join == "code" && saved == null) OutlinedTextField(code, { code = it }, Modifier.fillMaxWidth(), label = { Text(str(R.string.srv_code)) }, singleLine = true,
        shape = RoundedCornerShape(12.dp), keyboardOptions = KeyboardOptions(KeyboardCapitalization.Characters, autoCorrectEnabled = false))
    val clean = code.uppercase().filter { it.isLetterOrDigit() }
    Primary(str(if (saved != null) R.string.connect else R.string.join), enabled = saved != null || v.join != "code" || clean.isNotEmpty()) {
        v.info()?.let { i -> act.connect(saved?.copy(host = i.host, tlsPort = i.tlsPort) ?: i.copy(code = clean.ifEmpty { null })) }
        close(); open()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ServerSheet(v: NearServer, s: NodeState, act: Actions, close: () -> Unit) =
    ModalBottomSheet(close, containerColor = LocalBrand.current.surface, shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp)) {
        Column(Modifier.padding(24.dp, 0.dp, 24.dp, 28.dp).navigationBarsPadding(), Arrangement.spacedBy(12.dp)) {
            Text(v.name.ifEmpty { str(R.string.server_word) }, style = MaterialTheme.typography.titleLarge)
            ServerDetails(v, s, act, {}, close)
        }
    }
