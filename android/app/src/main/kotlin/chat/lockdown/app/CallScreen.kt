package chat.lockdown.app

import android.content.Context
import android.graphics.SurfaceTexture
import android.os.SystemClock
import android.util.Size
import android.view.Surface
import android.view.TextureView
import androidx.activity.compose.BackHandler
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.Preview
import androidx.camera.core.resolutionselector.ResolutionSelector
import androidx.camera.core.resolutionselector.ResolutionStrategy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import chat.lockdown.core.*
import kotlinx.coroutines.delay
import java.util.concurrent.Executors

private val Scrim = Color(0xB3041A2B)
private val Danger = Color(0xFFC62F3B)

@Composable
fun CallScreen(v: CallView, s: NodeState, act: Actions, db: Db, node: Node?, talk: () -> Unit, locked: Boolean = false, fold: () -> Unit) {
    TopSigns(light = true)
    val name by dbState<String?>(null, v.peerId, s.revision) { db.card(v.peerId)?.name }
    // While the app is locked a call can be answered, without saying whose it is
    val who = if (locked) str(R.string.lock_call) else name ?: str(R.string.unknown_person)
    when (v.phase) {
        CallPhase.ACTIVE -> Active(v, who, s, act, db, node, locked, fold)
        CallPhase.INCOMING -> Waiting(who, str(if (v.video) R.string.call_in_video else R.string.call_in), fold) {
            Big(Icon.PHONE, str(R.string.decline), Danger, turned = true, onClick = act::hangUp)
            if (v.video) Big(Icon.PHONE, str(R.string.voice_only), Field.raised) { act.accept(true) }
            Big(if (v.video) Icon.VIDEO else Icon.PHONE, str(R.string.accept), Field.server, Field.ink) { act.accept(!v.video) }
        }
        CallPhase.ENDED -> Waiting(who, if (v.end == CallEnd.OFFLINE) whyNoCall(v.peerId, who, s) else if (v.end == CallEnd.MAIN_ONLY) str(R.string.dev_nocall) else str(if (v.end == CallEnd.BUSY) R.string.busy else R.string.no_answer), act::closeEnded) {
            if (locked) return@Waiting Big(Icon.CHECK, str(R.string.lock_ok), Field.raised, onClick = act::closeEnded)
            Big(Icon.CHAT, str(R.string.write_msg), Field.raised, onClick = fold)
            // Without a server another try fails the same way, so offer what works
            if (v.end == CallEnd.OFFLINE && s.canRecord) Big(Icon.MIC, str(R.string.ptt_title), if (mayCall(v.peerId, s)) Field.raised else Field.server, if (mayCall(v.peerId, s)) Color.White else Field.ink, onClick = talk)
            if (v.end != CallEnd.MAIN_ONLY && (v.end != CallEnd.OFFLINE || mayCall(v.peerId, s))) Big(if (v.video) Icon.VIDEO else Icon.PHONE, str(R.string.call_again), Field.server, Field.ink) { act.call(v.peerId, v.video) }
        }
        else -> Waiting(who, str(if (v.phase == CallPhase.RINGING) R.string.ringing else R.string.calling), fold) { Big(Icon.PHONE, str(R.string.end_call), Danger, turned = true, onClick = act::hangUp) }
    }
}

/** The two phones are on servers that reach each other, or on one Wi-Fi. Without that a call cannot begin. */
fun mayCall(id: String, s: NodeState) = s.phase == ServerPhase.ONLINE && id in s.online || !s.paused && id in s.links.able
/** This phone reaches that one without a server. */
fun direct(id: String, s: NodeState) = !s.paused && id in s.nearby

/** Which of the two is not on the neighborhood network, and what works instead. */
@Composable
fun whyNoCall(id: String, who: String, s: NodeState): String {
    val name = "\u2068$who\u2069"
    val why = if (s.paused) str(R.string.nocall_stopped) else if (!s.serverOn) str(R.string.nocall_way) else if (s.phase != ServerPhase.ONLINE) str(R.string.nocall_me) else if (id !in s.online) str(R.string.nocall_them, name) else str(R.string.nocall_was, name)
    return if (direct(id, s) && !mayCall(id, s)) why + " " + str(if (s.canRecord) R.string.nocall_near else R.string.nocall_near_text) else why
}

@Composable
private fun Portrait(name: String) = Box(Modifier.size(196.dp).drawBehind { drawCircle(Color.White.copy(alpha = .08f), 98.dp.toPx()); drawCircle(Color.White.copy(alpha = .13f), 80.dp.toPx()) }, Alignment.Center) {
    Box(Modifier.size(132.dp).clip(CircleShape).background(Field.text), Alignment.Center) { if (name == str(R.string.lock_call)) Glyph(Icon.PHONE, size = 52.dp, color = Field.ink) else Text(name.trim().take(1), style = MaterialTheme.typography.displaySmall, color = Field.ink) }
}

@Composable
private fun Waiting(who: String, line: String, back: () -> Unit, buttons: @Composable RowScope.() -> Unit) {
    BackHandler(onBack = back)
    Column(Modifier.fillMaxSize().background(Field.sky).safeDrawingPadding(), horizontalAlignment = Alignment.CenterHorizontally) {
        Column(Modifier.weight(1f).padding(horizontal = 24.dp), Arrangement.spacedBy(10.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) {
            Portrait(who)
            Spacer(Modifier.height(8.dp))
            Text(who, style = MaterialTheme.typography.displaySmall, color = Field.text, textAlign = TextAlign.Center, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(line, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = Field.soft, textAlign = TextAlign.Center)
        }
        Row(Modifier.fillMaxWidth().padding(20.dp, 0.dp, 20.dp, 48.dp), Arrangement.SpaceAround, Alignment.Top, buttons)
    }
}

@Composable
private fun Big(i: Icon, label: String, bg: Color, ink: Color = Color.White, turned: Boolean = false, onClick: () -> Unit) =
    Column(Modifier.widthIn(max = 116.dp), Arrangement.spacedBy(10.dp), Alignment.CenterHorizontally) {
        Box(Modifier.size(72.dp).clip(CircleShape).background(bg).clickable(role = Role.Button, onClick = onClick).semantics { contentDescription = label }, Alignment.Center) { Glyph(i, if (turned) Modifier.rotate(135f) else Modifier, 28.dp, ink) }
        Text(label, Modifier.clearAndSetSemantics {}, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Bold, color = Field.text, textAlign = TextAlign.Center)
    }

@Composable
private fun Control(i: Icon, label: String, on: Boolean = false, onClick: () -> Unit) =
    Box(Modifier.size(56.dp).clip(CircleShape).background(if (on) Field.text else Field.raised).toggleable(on, label, onClick), Alignment.Center) { Glyph(i, color = if (on) Field.ink else Field.text) }
private fun Modifier.toggleable(on: Boolean, label: String, go: () -> Unit) = clickable(role = Role.Button, onClick = go).semantics { contentDescription = label; selected = on }

@Composable
private fun Active(v: CallView, who: String, s: NodeState, act: Actions, db: Db, node: Node?, locked: Boolean, fold: () -> Unit) {
    BackHandler(onBack = fold)
    var writing by rememberSaveable(v.id) { mutableStateOf(false) }
    var front by rememberSaveable(v.id) { mutableStateOf(true) }
    // What was written stays behind the phone's own lock
    val behind by produceState(act.phoneLocked()) { while (true) { value = act.phoneLocked(); delay(500) } }
    val text = !locked && !behind && (writing || v.level == Level.CHAT)
    val seconds by produceState(0L, v.id, s.callSince) { while (true) { value = ((SystemClock.elapsedRealtime() - s.callSince) / 1000).coerceAtLeast(0); delay(1000) } }
    Column(Modifier.fillMaxSize().background(Field.bg).imePadding()) {
        Box(Modifier.weight(1f).fillMaxWidth()) {
            if (v.level == Level.VIDEO) {
                Remote(node)
                if (!text) Box(Modifier.align(Alignment.TopEnd).safeDrawingPadding().padding(top = 72.dp, end = 16.dp).size(96.dp, 128.dp).clip(RoundedCornerShape(12.dp)).background(Field.raised).border(2.dp, Color.White, RoundedCornerShape(12.dp))) { Mine(node, front) }
            }
            if (text) Words(v.peerId, s, act, db, if (v.level == Level.VIDEO) Scrim else Field.bg)
            else if (v.level != Level.VIDEO) Column(Modifier.fillMaxSize().background(Field.sky).padding(24.dp), Arrangement.spacedBy(20.dp, Alignment.CenterVertically), Alignment.CenterHorizontally) { Portrait(who) }
            Row(Modifier.safeDrawingPadding().padding(12.dp, 10.dp), Arrangement.spacedBy(6.dp), Alignment.CenterVertically) {
                if (!locked) Box(Modifier.clip(CircleShape).background(Scrim)) { RoundButton(Icon.BACK, str(R.string.back), Field.text, fold) }
                Column(Modifier.clip(RoundedCornerShape(12.dp)).background(Scrim).padding(14.dp, 6.dp)) {
                    Text(who, style = MaterialTheme.typography.titleMedium, color = Field.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    Text(if (v.level == Level.CHAT) str(R.string.voice_paused) else "%d:%02d".format(java.util.Locale.ROOT, seconds / 60, seconds % 60), style = MaterialTheme.typography.bodySmall, color = Field.soft)
                }
            }
        }
        Column(Modifier.fillMaxWidth().background(Field.bg).navigationBarsPadding().padding(16.dp, 12.dp, 16.dp, 16.dp), Arrangement.spacedBy(12.dp)) {
            Levels(v, act)
            v.route?.takeIf { it.isNotEmpty() && !locked }?.let { Route(it, who, v.level < v.wanted) }
            Text(note(v), Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = MaterialTheme.typography.bodySmall, color = Field.soft)
            if (text) Write { act.send(v.peerId, it) }
            Row(Modifier.fillMaxWidth(), Arrangement.SpaceBetween, Alignment.CenterVertically) {
                Control(if (s.muted) Icon.MIC_OFF else Icon.MIC, str(R.string.mute), s.muted) { act.mute(!s.muted) }
                Control(Icon.SPEAKER, str(R.string.speaker), s.speaker) { act.speaker(!s.speaker) }
                if (v.level == Level.VIDEO) Control(Icon.FLIP, str(R.string.flip)) { front = !front }
                if (v.level != Level.CHAT && !locked) Control(Icon.CHAT, str(R.string.write), writing) { if (writing) writing = false else act.pastPhoneLock { writing = true } }
                val end = str(R.string.end_call)
                Box(Modifier.size(64.dp).clip(CircleShape).background(Danger).clickable(role = Role.Button, onClick = act::hangUp).semantics { contentDescription = end }, Alignment.Center) { Glyph(Icon.PHONE, Modifier.rotate(135f), color = Color.White) }
            }
        }
    }
}

/** What the user asked for: a video call unless they lowered it. */
private val CallView.wanted get() = minOf(cap, if (video) Level.VIDEO else Level.VOICE)

@Composable
private fun note(v: CallView) = str(when {
    v.cap == Level.CHAT -> if (v.possible > Level.CHAT) R.string.you_paused else R.string.too_weak
    v.level == Level.CHAT -> R.string.too_weak
    v.level < v.wanted -> R.string.video_weak
    v.level < v.possible && v.video -> R.string.can_video
    else -> R.string.level_auto
})

@Composable
private fun Levels(v: CallView, act: Actions) = Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(16.dp)).background(Field.raised).padding(4.dp), Arrangement.spacedBy(4.dp)) {
    listOfNotNull(if (v.video) Level.VIDEO to R.string.l_video else null, Level.VOICE to R.string.l_voice, Level.CHAT to R.string.l_chat).forEach { (l, t) ->
        val on = v.level == l; val can = l <= v.possible
        Box(Modifier.weight(1f).heightIn(min = 48.dp).clip(RoundedCornerShape(12.dp)).background(if (on) Field.server else Color.Transparent).clickable(can, role = Role.RadioButton) { act.callLevel(l) }.semantics { selected = on }, Alignment.Center) {
            Text(str(t), style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = if (on) Field.ink else if (can) Field.text else Field.soft.copy(alpha = .5f), textAlign = TextAlign.Center)
        }
    }
}

/** Every station between the two phones, with the response time of each link. The slowest is dashed when the call had to come down. */
@Composable
private fun Route(links: List<PathLink>, who: String, down: Boolean) {
    val slowest = if (down) links.maxOf { it.ms }.takeIf { it >= 0 } else null
    val c = LocalContext.current
    Row(Modifier.fillMaxWidth().then(if (links.size > 4) Modifier.horizontalScroll(rememberScrollState()) else Modifier), Arrangement.spacedBy(6.dp), Alignment.Top) {
        @Composable fun Stop(t: String) = Text(t, Modifier.widthIn(max = 64.dp), style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = Field.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
        Stop(str(R.string.you))
        links.forEachIndexed { i, l ->
            val slow = l.ms == slowest
            Column((if (links.size > 4) Modifier.width(64.dp) else Modifier.weight(1f)).padding(top = 8.dp), Arrangement.spacedBy(4.dp), Alignment.CenterHorizontally) {
                Box(Modifier.fillMaxWidth().height(4.dp).drawBehind { drawLine(if (slow) Color(0xFFFFC857) else Field.server, Offset(0f, size.height / 2), Offset(size.width, size.height / 2), 4.dp.toPx(), StrokeCap.Butt, if (slow) PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 5.dp.toPx())) else null) })
                Text(if (l.ms < 0) str(R.string.not_measured) else str(R.string.ms, "${l.ms}"), style = MaterialTheme.typography.labelSmall, color = Field.soft, maxLines = 1)
            }
            Stop(if (i == links.lastIndex) who else l.name)
        }
    }
}

/** The conversation during the call. The same messages as in the chat. */
@Composable
private fun Words(id: String, s: NodeState, act: Actions, db: Db, bg: Color) {
    val list by dbState(emptyList<ChatMessage>(), id, s.revision) { db.messages(id).takeLast(50) }
    val scroll = rememberLazyListState()
    LaunchedEffect(list.lastOrNull()?.key) { if (list.isNotEmpty()) scroll.scrollToItem(list.lastIndex) }
    Seen(list, id, act)
    LazyColumn(Modifier.fillMaxSize().background(bg).statusBarsPadding(), scroll, contentPadding = PaddingValues(16.dp, 76.dp, 16.dp, 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp, Alignment.Bottom)) {
        items(list, key = { it.key }) { m ->
            Column(Modifier.fillMaxWidth(), horizontalAlignment = if (m.mine) Alignment.End else Alignment.Start) {
                Text(shownText(m.text, m.mine) { str(it) }, Modifier.widthIn(max = 270.dp).clip(RoundedCornerShape(20.dp)).background(if (m.mine) Field.server else Field.raised).padding(15.dp, 10.dp), color = if (m.mine) Field.ink else Field.text)
                if (m.mine && m.status != Status.DELIVERED) Text(status(m), Modifier.padding(6.dp, 4.dp), style = MaterialTheme.typography.labelSmall, color = Field.soft)
            }
        }
    }
}

@Composable
private fun Write(send: (String) -> Unit) {
    var draft by rememberSaveable { mutableStateOf("") }
    Row(Modifier.fillMaxWidth(), Arrangement.spacedBy(8.dp), Alignment.CenterVertically) {
        TextField(draft, { draft = it.take(Engine.MAX_TEXT) }, Modifier.weight(1f), placeholder = { Text(str(R.string.write), color = Field.soft) }, maxLines = 3, shape = RoundedCornerShape(26.dp),
            colors = TextFieldDefaults.colors(focusedTextColor = Field.text, unfocusedTextColor = Field.text, focusedContainerColor = Field.raised, unfocusedContainerColor = Field.raised, cursorColor = Field.text, focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent))
        val label = str(R.string.send)
        Box(Modifier.size(52.dp).clip(CircleShape).background(Field.server).clickable(draft.isNotBlank(), role = Role.Button) { send(draft); draft = "" }.semantics { contentDescription = label }, Alignment.Center) { Glyph(Icon.SEND, color = Field.ink) }
    }
}

/** Shown above the other pages while a call goes on behind them. */
@Composable
fun CallBar(v: CallView, onClick: () -> Unit) { TopSigns(light = false); Row(Modifier.fillMaxWidth().background(Field.server).clickable(role = Role.Button, onClick = onClick).statusBarsPadding().heightIn(min = 48.dp).padding(horizontal = 20.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
    Glyph(Icon.PHONE, size = 20.dp, color = Field.ink); Text(str(if (v.phase == CallPhase.INCOMING) R.string.call_in else R.string.back_to_call), style = MaterialTheme.typography.titleSmall, color = Field.ink)
} }

// ---- Pictures ----

@Composable
private fun Remote(node: Node?) {
    if (node == null) return
    val size by node.video.size.collectAsState()
    Box(Modifier.fillMaxSize().background(Color.Black), Alignment.Center) {
        AndroidView({ c: Context -> TextureView(c).apply {
            surfaceTextureListener = object : TextureView.SurfaceTextureListener {
                private var surface: Surface? = null
                override fun onSurfaceTextureAvailable(t: SurfaceTexture, w: Int, h: Int) { surface = Surface(t).also(node.video::attach) }
                override fun onSurfaceTextureSizeChanged(t: SurfaceTexture, w: Int, h: Int) {}
                override fun onSurfaceTextureDestroyed(t: SurfaceTexture): Boolean { node.video.detach(); surface?.release(); return true }
                override fun onSurfaceTextureUpdated(t: SurfaceTexture) {}
            }
        } }, (size?.let { Modifier.aspectRatio(it.width.toFloat() / it.height) } ?: Modifier.fillMaxSize()))
    }
}

/** My picture, and the source of what is sent. Leaving the screen closes the camera. */
@Composable
private fun Mine(node: Node?, front: Boolean) {
    if (node == null) return
    val c = LocalContext.current; val owner = LocalLifecycleOwner.current
    val view = remember { PreviewView(c).apply { implementationMode = PreviewView.ImplementationMode.COMPATIBLE } }
    DisposableEffect(owner, front) {
        val worker = Executors.newSingleThreadExecutor()
        val future = ProcessCameraProvider.getInstance(c)
        var provider: ProcessCameraProvider? = null; var gone = false
        future.addListener({
            if (gone) return@addListener
            val p = future.get().also { provider = it }
            val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
            val pictures = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).setOutputImageRotationEnabled(true)
                .setResolutionSelector(ResolutionSelector.Builder().setResolutionStrategy(ResolutionStrategy(Size(640, 480), ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER)).build()).build()
            pictures.setAnalyzer(worker) { i -> i.use { node.cameraPicture(i.planes.map { Plane(it.buffer, it.rowStride, it.pixelStride) }, i.width, i.height, i.imageInfo.timestamp / 1000) } }
            val wanted = if (front) CameraSelector.DEFAULT_FRONT_CAMERA else CameraSelector.DEFAULT_BACK_CAMERA
            val pick = listOf(wanted, CameraSelector.DEFAULT_BACK_CAMERA, CameraSelector.DEFAULT_FRONT_CAMERA).firstOrNull { try { p.hasCamera(it) } catch (_: Exception) { false } }
            p.unbindAll()
            if (pick != null) try { p.bindToLifecycle(owner, pick, preview, pictures) } catch (e: IllegalArgumentException) { Faults.note("call.camera", "camera", e) }
        }, ContextCompat.getMainExecutor(c))
        onDispose { gone = true; provider?.unbindAll(); worker.execute(node::cameraClosed); worker.shutdown() }
    }
    AndroidView({ view }, Modifier.fillMaxSize())
}

/** Shown above every page while sending and receiving is stopped. */
@Composable
fun StoppedBar(on: () -> Unit) { TopSigns(light = true); Row(Modifier.fillMaxWidth().background(Field.bg).statusBarsPadding().padding(20.dp, 8.dp, 12.dp, 10.dp), Arrangement.spacedBy(12.dp), Alignment.CenterVertically) {
    Column(Modifier.weight(1f).semantics(mergeDescendants = true) { liveRegion = LiveRegionMode.Polite }) {
        Text(str(R.string.stopped), style = MaterialTheme.typography.titleMedium, color = Field.text); Text(str(R.string.stopped_b), style = MaterialTheme.typography.bodySmall, color = Field.soft)
    }
    Button(on, Modifier.heightIn(min = 48.dp), shape = RoundedCornerShape(12.dp), colors = ButtonDefaults.buttonColors(Field.server, Field.ink)) { Text(str(R.string.turn_on)) }
} }
