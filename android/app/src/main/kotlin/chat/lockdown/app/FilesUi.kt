package chat.lockdown.app

import android.content.ActivityNotFoundException
import android.content.Intent
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.PickVisualMediaRequest
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTransformGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.FileProvider
import chat.lockdown.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.withContext
import java.io.File
import java.io.IOException
import java.util.Locale

@Composable
fun sizeOf(bytes: Long): String = when {
    bytes < 1024 -> str(R.string.size_b, "$bytes")
    bytes < 1024 * 1024 -> str(R.string.size_kb, "${bytes / 1024}")
    else -> str(R.string.size_mb, "%.1f".format(Locale.ROOT, bytes / 1048576.0).removeSuffix(".0"))
}

/** What the person chose to attach, until it is sent or dropped. */
class Attach(val chosen: MutableState<String?>, val asFile: MutableState<Boolean>, val photo: () -> Unit, val film: () -> Unit, val gallery: () -> Unit, val file: () -> Unit)

@Composable
fun rememberAttach(act: Actions): Attach {
    val c = LocalContext.current
    val chosen = rememberSaveable { mutableStateOf<String?>(null) }; val asFile = rememberSaveable { mutableStateOf(false) }; var shot by rememberSaveable { mutableStateOf<String?>(null) }
    fun take(u: Uri?, plain: Boolean) { if (u != null) { asFile.value = plain; chosen.value = u.toString() } }
    val gallery = rememberLauncherForActivityResult(ActivityResultContracts.PickVisualMedia()) { take(it, false) }
    val file = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { take(it, true) }
    val photo = rememberLauncherForActivityResult(ActivityResultContracts.TakePicture()) { if (it) take(shot?.let(Uri::parse), false) }
    val film = rememberLauncherForActivityResult(ActivityResultContracts.CaptureVideo()) { if (it) take(shot?.let(Uri::parse), false) }
    fun target(end: String) = FileProvider.getUriForFile(c, c.packageName + ".files", Media.fresh(c, end)).also { shot = it.toString() }
    fun open(go: () -> Unit) = try { go() } catch (_: ActivityNotFoundException) { android.widget.Toast.makeText(c, Lang.wrap(c).getString(R.string.no_app), android.widget.Toast.LENGTH_LONG).show() }
    return remember(act) { Attach(chosen, asFile, { act.camera { open { photo.launch(target(".jpg")) } } }, { act.camera { open { film.launch(target(".mp4")) } } },
        { open { gallery.launch(PickVisualMediaRequest(ActivityResultContracts.PickVisualMedia.ImageAndVideo)) } }, { open { file.launch(arrayOf("*/*")) } }) }
}

/** Shows what will be sent. Nothing leaves before the button. */
@Composable
fun AttachScreen(a: Attach, chat: String, to: String?, online: Boolean, max: Long, act: Actions) {
    val c = LocalContext.current; val b = LocalBrand.current
    val uri = a.chosen.value ?: return
    fun close() { a.chosen.value = null }
    BackHandler { close() }
    var wrong by remember(uri) { mutableStateOf<Exception?>(null) }
    val p by produceState<Picked?>(null, uri) { value = withContext(Dispatchers.IO) { try { Media.take(c, Uri.parse(uri), a.asFile.value, max) } catch (e: IOException) { wrong = e; null } catch (e: SecurityException) { wrong = e; null } } }
    var sent by remember(uri) { mutableStateOf(false) }
    val latest by rememberUpdatedState(p)
    DisposableEffect(uri) { onDispose { if (!sent) latest?.file?.delete() } }
    AttachPage(p, wrong, to, online, max, ::close) { sent = true; act.sendFile(chat, it); close() }
}

@Composable
fun AttachPage(p: Picked?, wrong: Exception?, to: String?, online: Boolean, max: Long, close: () -> Unit, send: (Picked) -> Unit) {
    val b = LocalBrand.current
    Page(str(R.string.preview), close) {
        if (wrong != null) return@Page Text(if (wrong is Media.TooBig) str(R.string.too_big, sizeOf(wrong.size), sizeOf(max)) else str(R.string.cannot_open), color = b.danger)
        if (p == null) return@Page Row(horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.CenterVertically) { CircularProgressIndicator(Modifier.size(24.dp)); Text(str(R.string.preparing)) }
        val size = if (p.isVideo) Media.estimate(p, max) else p.file.length()
        val fits = size != null
        p.thumb?.let { t -> Box(contentAlignment = Alignment.Center) {
            Image(t.asImageBitmap(), p.name, Modifier.fillMaxWidth().heightIn(max = 420.dp).clip(RoundedCornerShape(16.dp)).background(b.surfaceRaised), contentScale = ContentScale.Fit)
            if (p.isVideo) Mark(Icon.PLAY)
        } }
        Text("\u2068${p.name}\u2069", style = MaterialTheme.typography.titleSmall)
        if (p.isVideo) Text(if (size != null) str(R.string.video_about, clockOf(p.ms), sizeOf(size)) else str(R.string.video_long, clockOf(p.ms), sizeOf(max)), color = if (fits) b.ink else b.danger)
        else Text(sizeOf(p.file.length()))
        Text(str(if (p.isVideo || p.thumb != null) R.string.no_place else R.string.as_is), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
        if (to == null) Text(str(R.string.room_file), Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalTints.current.warnBg).padding(16.dp, 12.dp), style = MaterialTheme.typography.bodyMedium, color = LocalTints.current.warnText)
        if (!online) Text(str(R.string.file_waits), style = MaterialTheme.typography.bodyMedium, color = b.inkSoft)
        Primary(if (to == null) str(R.string.send) else str(R.string.send_to, to), enabled = fits) { send(p) }
    }
}

@Composable
private fun Mark(i: Icon, modifier: Modifier = Modifier) = Box(modifier.size(56.dp).clip(CircleShape).background(Color.Black.copy(alpha = .55f)), Alignment.Center) { Glyph(i, color = Color.White) }

/** A picture, video or file inside a conversation. */
@Composable
fun FileCard(m: ChatMessage, n: FileNote, node: Node?, act: Actions, sample: Map<String, Transfers.Progress> = emptyMap(), open: () -> Unit) {
    val b = LocalBrand.current
    val p = (node?.transfers?.collectAsState()?.value ?: sample)[n.blob]
    // Read again whenever a transfer ends
    val here by produceState(m.mine, n.blob, p?.state) { value = withContext(Dispatchers.IO) { node?.shelf?.has(n) ?: m.mine } }
    val picture by produceState(remember(n.thumb) { n.thumb.unb64()?.takeIf { it.isNotEmpty() }?.let(::small) }, n.blob, here) { if (here && n.isPicture && node != null) withContext(Dispatchers.IO) { node.shelf.bytes(n)?.let { Media.read(it, 800) } }?.let { value = it } }
    val moving = p != null && p.state in setOf(Transfers.State.MOVING, Transfers.State.PACKING)
    Column(Modifier.width(240.dp), Arrangement.spacedBy(6.dp)) {
        val shown = picture
        if (shown != null) Box(Modifier.fillMaxWidth().aspectRatio(if (n.w > 0 && n.h > 0) (n.w.toFloat() / n.h).coerceIn(.6f, 1.9f) else shown.width.toFloat() / shown.height).clip(RoundedCornerShape(12.dp)).clickable(here, role = Role.Button, onClick = open), Alignment.Center) {
            Image(shown.asImageBitmap(), str(if (n.isVideo) R.string.video else R.string.photo), Modifier.fillMaxSize(), contentScale = ContentScale.Crop)
            if (n.isVideo && here && !moving) Mark(Icon.PLAY)
            if (n.isVideo && n.ms > 0) Text(clockOf(n.ms), Modifier.align(Alignment.BottomEnd).padding(8.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black.copy(alpha = .55f)).padding(6.dp, 2.dp), style = MaterialTheme.typography.labelSmall, color = Color.White)
        } else Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).clickable(here, role = Role.Button, onClick = open).padding(vertical = 4.dp), Arrangement.spacedBy(10.dp), Alignment.CenterVertically) {
            Glyph(Icon.FILE, color = b.accent)
            Column { Text("\u2068${n.name}\u2069", style = MaterialTheme.typography.titleSmall, maxLines = 2, overflow = TextOverflow.MiddleEllipsis); Text(sizeOf(n.size), style = MaterialTheme.typography.labelSmall, color = b.inkSoft) }
        }
        val out = m.mine && m.status == Status.SAVED && m.key.startsWith("out:")
        if (moving) Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f), Arrangement.spacedBy(4.dp)) {
                LinearProgressIndicator({ if (p.size > 0) (p.done.toFloat() / p.size).coerceIn(0f, 1f) else 0f }, Modifier.fillMaxWidth(), color = b.accent, trackColor = b.outline.copy(alpha = .4f), drawStopIndicator = {})
                Text(if (p.state == Transfers.State.PACKING) str(R.string.packing) else str(R.string.moved, sizeOf(p.done), sizeOf(p.size)), style = MaterialTheme.typography.labelSmall, color = b.inkSoft)
            }
            RoundButton(Icon.CLOSE, str(R.string.cancel), b.inkSoft) { act.stopFile(m.key) }
        } else {
            val word = when (p?.state) {
                Transfers.State.WAITING -> if (p.done > 0) str(R.string.stopped_at, sizeOf(p.done), sizeOf(p.size)) else if (out) str(R.string.file_turn) else str(if (n.phone) R.string.file_near else R.string.file_later)
                Transfers.State.LIMIT -> str(R.string.day_limit)
                Transfers.State.TOO_BIG -> str(R.string.too_big_here)
                Transfers.State.GONE -> str(if (n.phone) R.string.file_near_gone else R.string.file_gone)
                Transfers.State.FAILED -> str(if (out) R.string.cannot_open else R.string.file_failed)
                else -> null
            }
            word?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = b.inkSoft) }
            if (out) TextButton({ act.stopFile(m.key) }) { Text(str(R.string.cancel)) }
            else if (!here && p?.state != Transfers.State.WAITING) Quiet(if (p == null) str(R.string.download, sizeOf(n.size)) else str(R.string.again)) { act.fetchFile(m.key) }
        }
    }
}

/** The small picture came from someone else, so refuse one that would unpack into something huge. */
private fun small(b: ByteArray): android.graphics.Bitmap? {
    val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; BitmapFactory.decodeByteArray(b, 0, b.size, o)
    return if (o.outWidth in 1..512 && o.outHeight in 1..512) BitmapFactory.decodeByteArray(b, 0, b.size) else null
}

@Composable
fun FileScreen(n: FileNote, copy: (FileNote) -> File?, back: () -> Unit) {
    var failed by remember { mutableStateOf(false) }
    var handedOver by remember { mutableStateOf(false) }
    val f by produceState<File?>(null, n.blob) {
        // The open copy lives as long as this screen, or a little longer if another app shows it
        try { value = withContext(Dispatchers.IO) { copy(n) }; failed = value == null; awaitCancellation() } finally { if (!handedOver) value?.delete() }
    }
    val file = f ?: return Page("\u2068${n.name}\u2069", back) { if (failed) Text(str(R.string.cannot_open), color = LocalBrand.current.danger) else CircularProgressIndicator(Modifier.size(24.dp)) }
    OpenFile(n, file, { handedOver = true }, back)
}

@Composable
private fun OpenFile(n: FileNote, f: File, handOver: () -> Unit, back: () -> Unit) {
    val c = LocalContext.current; val b = LocalBrand.current
    var said by remember { mutableStateOf<Int?>(null) }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument(n.mime)) { u -> if (u != null) said = if (Media.write(c, f, u)) R.string.kept else R.string.not_kept }
    Page("\u2068${n.name}\u2069", back) {
        if (n.isPicture) {
            val pic by produceState<android.graphics.Bitmap?>(null, f) { value = withContext(Dispatchers.IO) { Media.read(f, 2400) } }
            var zoom by remember { mutableFloatStateOf(1f) }; var at by remember { mutableStateOf(Offset.Zero) }
            pic?.let { Image(it.asImageBitmap(), str(R.string.photo), Modifier.fillMaxWidth().heightIn(max = 560.dp).clip(RoundedCornerShape(12.dp)).pointerInput(Unit) { detectTransformGestures { _, pan, k, _ -> zoom = (zoom * k).coerceIn(1f, 6f); at = if (zoom == 1f) Offset.Zero else at + pan } }.graphicsLayer(zoom, zoom, translationX = at.x, translationY = at.y), contentScale = ContentScale.Fit) }
        } else if (n.isVideo) AndroidView({ v -> android.widget.VideoView(v).apply { setVideoPath(f.path); setMediaController(android.widget.MediaController(v).also { it.setAnchorView(this) }); setOnErrorListener { _, _, _ -> said = R.string.cannot_open; true }; setOnPreparedListener { start() } } },
            Modifier.fillMaxWidth().aspectRatio(if (n.w > 0 && n.h > 0) (n.w.toFloat() / n.h).coerceIn(.5f, 2.4f) else 1.6f).clip(RoundedCornerShape(12.dp)), onRelease = { it.stopPlayback() })
        Text(sizeOf(n.size), color = b.inkSoft)
        said?.let { Text(str(it), color = if (it == R.string.kept) b.accent else b.danger) }
        Primary(str(R.string.save)) { if ((n.isPicture || n.isVideo) && Media.keep(c, f, n)) said = R.string.kept else try { pick.launch(n.name) } catch (_: ActivityNotFoundException) { said = R.string.no_app } }
        if (!n.isPicture && !n.isVideo) Quiet(str(R.string.open_with)) {
            val i = Intent(Intent.ACTION_VIEW).setDataAndType(FileProvider.getUriForFile(c, c.packageName + ".files", f, n.name), n.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            handOver()
            try { c.startActivity(Intent.createChooser(i, null)) } catch (_: ActivityNotFoundException) { said = R.string.no_app }
        }
    }
}
