package chat.lockdown.app

import android.text.format.Formatter
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp

/** A newer version: what it brings, how far it is, and the one button that continues. */
@Composable
fun UpdateCard(u: UpdateView, act: Actions, modifier: Modifier = Modifier) {
    val b = LocalBrand.current; val c = LocalContext.current
    fun size(n: Long) = "\u2068" + Formatter.formatShortFileSize(c, n) + "\u2069"
    Column(modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).padding(16.dp), Arrangement.spacedBy(10.dp)) {
        Text(str(R.string.up_title, u.version), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.titleSmall)
        if (u.notes.isNotBlank()) Text(u.notes, style = MaterialTheme.typography.bodyMedium)
        when (u.phase) {
            UpdatePhase.MOVING, UpdatePhase.WAITING -> {
                LinearProgressIndicator({ u.done.toFloat() / u.size }, Modifier.fillMaxWidth(), color = b.accent, trackColor = b.divider)
                Text(if (u.phase == UpdatePhase.WAITING) str(R.string.up_wait) else str(R.string.up_moving, size(u.done), size(u.size)), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
            }
            UpdatePhase.INSTALLING -> Text(str(R.string.up_installing), style = MaterialTheme.typography.bodySmall, color = b.inkSoft)
            else -> {
                u.problem?.let { Text(str(it), style = MaterialTheme.typography.bodyMedium, color = b.danger) }
                if (u.problem == R.string.up_allow) Quiet(str(R.string.up_open_settings)) { act.allowInstall() }
                Primary(if (u.phase == UpdatePhase.READY) str(R.string.up_install) else str(R.string.up_get, size(u.size))) { act.takeUpdate() }
            }
        }
    }
}
