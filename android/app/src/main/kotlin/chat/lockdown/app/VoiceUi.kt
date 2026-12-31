package chat.lockdown.app

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import chat.lockdown.core.VoiceClip
import kotlinx.coroutines.delay
import java.util.Locale

fun clockOf(ms: Int) = "%d:%02d".format(Locale.ROOT, (ms + 500) / 60_000, (ms + 500) / 1000 % 60)

/** Hold to talk and let go to send. A short tap keeps recording, and the next tap sends. */
@Composable
fun TalkButton(recording: Boolean, start: () -> Unit, end: (Boolean) -> Unit) {
    val b = LocalBrand.current
    val on by rememberUpdatedState(recording); val go by rememberUpdatedState(start); val stop by rememberUpdatedState(end)
    val label = str(if (recording) R.string.send else R.string.record)
    Box(Modifier.padding(bottom = 4.dp).size(52.dp).clip(if (recording) CircleShape else RoundedCornerShape(12.dp)).background(b.lamp)
        .pointerInput(Unit) { detectTapGestures(onPress = {
            if (on) { if (tryAwaitRelease()) stop(true) }
            else { val t = SystemClock.elapsedRealtime(); go(); val let = tryAwaitRelease(); if (SystemClock.elapsedRealtime() - t > HOLD_MS) stop(let) }
        }) }
        .semantics { contentDescription = label; role = Role.Button; onClick { if (on) stop(true) else go(); true } }, Alignment.Center) { Glyph(if (recording) Icon.SEND else Icon.MIC, color = b.onLamp) }
}
private const val HOLD_MS = 500

@Composable
fun RecordingBar(s: NodeState, modifier: Modifier, cancel: () -> Unit) {
    val b = LocalBrand.current
    val ms by produceState(0, s.recordingSince) { while (s.recordingSince > 0) { value = (SystemClock.elapsedRealtime() - s.recordingSince).toInt().coerceAtMost(VoiceClip.MAX_MS); delay(200) } }
    Row(modifier.heightIn(min = 56.dp).clip(RoundedCornerShape(12.dp)).background(b.surfaceRaised).padding(start = 16.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        Box(Modifier.size(12.dp).clip(CircleShape).background(if (s.recordingSince > 0) b.danger else b.outline))
        Column(Modifier.weight(1f).padding(vertical = 6.dp)) {
            Text(if (s.recordingSince == 0L) str(R.string.wait_mic) else "${clockOf(ms)} / ${clockOf(VoiceClip.MAX_MS)}", style = MaterialTheme.typography.titleSmall)
            Text(str(if (ms >= VoiceClip.MAX_MS) R.string.rec_full else R.string.rec_how), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
        }
        RoundButton(Icon.CLOSE, str(R.string.discard), b.inkSoft, cancel)
    }
}

@Composable
fun VoiceRow(key: String, ms: Int, fresh: Boolean, node: Node?, act: Actions) {
    val b = LocalBrand.current
    val now = node?.player?.now?.collectAsState()?.value?.takeIf { it.key == key }
    val speed = node?.player?.speed?.collectAsState()?.value ?: 1f
    Row(Modifier.width(224.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
        val label = str(if (now != null) R.string.stop_play else R.string.play)
        Box(Modifier.size(48.dp).clip(CircleShape).background(b.lamp).clickable(role = Role.Button) { act.playVoice(key) }.semantics { contentDescription = label }, Alignment.Center) { Glyph(if (now != null) Icon.PAUSE else Icon.PLAY, color = b.onLamp) }
        Column(Modifier.weight(1f), Arrangement.spacedBy(6.dp)) {
            LinearProgressIndicator({ if (ms > 0) ((now?.ms ?: 0).toFloat() / ms).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth(), color = b.accent, trackColor = b.outline.copy(alpha = .4f), drawStopIndicator = {})
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(clockOf(now?.ms ?: ms), Modifier.weight(1f), style = MaterialTheme.typography.labelMedium)
                if (fresh) Text(str(R.string.not_heard), style = MaterialTheme.typography.labelSmall, color = b.accent, fontWeight = FontWeight.Bold)
            }
        }
        if (now != null) { val how = str(R.string.speed); Box(Modifier.size(44.dp).clip(RoundedCornerShape(12.dp)).clickable(role = Role.Button, onClick = act::voiceSpeed).semantics { contentDescription = how }, Alignment.Center) { Text("${if (speed % 1f == 0f) speed.toInt() else speed}×", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold) } }
    }
}
