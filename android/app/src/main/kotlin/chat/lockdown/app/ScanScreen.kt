package chat.lockdown.app

import android.Manifest
import android.content.pm.PackageManager
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.core.Preview
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.camera.view.PreviewView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.LocalLifecycleOwner
import chat.lockdown.core.ServerInfo
import chat.lockdown.core.WifiShare
import com.google.zxing.BinaryBitmap
import com.google.zxing.DecodeHintType
import com.google.zxing.PlanarYUVLuminanceSource
import com.google.zxing.ReaderException
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.util.concurrent.Executors

/** Reads the code on the phone itself with ZXing, without Google services or internet. */
fun readQr(luma: ByteArray, stride: Int, w: Int, h: Int): String? = try {
    val src = PlanarYUVLuminanceSource(luma, stride, h, 0, 0, w, h, false)
    QRCodeReader().decode(BinaryBitmap(HybridBinarizer(src)), mapOf(DecodeHintType.TRY_HARDER to true, DecodeHintType.CHARACTER_SET to "UTF-8")).text
} catch (_: ReaderException) { null }

private fun ImageProxy.qr(): String? = use {
    val p = planes[0]; val b = ByteArray(p.buffer.remaining()).also(p.buffer::get)
    if (b.size < p.rowStride * (height - 1) + width) null else readQr(b.copyOf(p.rowStride * height), p.rowStride, width, height)
}

@Composable
fun ScanScreen(onClose: () -> Unit, onWifi: (WifiShare) -> Unit, onServer: (ServerInfo) -> Unit) {
    var wrong by remember { mutableStateOf(false) }
    var done by remember { mutableStateOf(false) }
    CameraPage(str(R.string.scan_server), str(R.string.scan_where), onClose, { if (wrong) Text(str(R.string.scan_wrong), color = MaterialTheme.colorScheme.error) }) { t ->
        val s = ServerInfo.fromQr(t); val w = WifiShare.fromQr(t)
        if (s == null && w == null) wrong = true else if (!done) { done = true; if (s != null) onServer(s) else { onWifi(w!!); onClose() } }
    }
}

/** The camera with [below] under it. [onText] gets every code it reads, on the main thread. */
@Composable
fun CameraPage(title: String, how: String, onClose: () -> Unit, below: @Composable () -> Unit, onText: (String) -> Unit) {
    val c = LocalContext.current; val owner = LocalLifecycleOwner.current
    var allowed by remember { mutableStateOf(c.checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) }
    val read by rememberUpdatedState(onText)
    val ask = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { allowed = it }
    LaunchedEffect(Unit) { if (!allowed) ask.launch(Manifest.permission.CAMERA) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.safeDrawingPadding().padding(20.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            Text(title, style = MaterialTheme.typography.headlineSmall)
            Text(how, color = MaterialTheme.colorScheme.onSurfaceVariant)
            if (allowed) {
                val worker = remember { Executors.newSingleThreadExecutor() }
                val view = remember { PreviewView(c) }
                DisposableEffect(owner) {
                    val main = ContextCompat.getMainExecutor(c)
                    val future = ProcessCameraProvider.getInstance(c)
                    var provider: ProcessCameraProvider? = null
                    var gone = false
                    future.addListener({
                        if (gone) return@addListener
                        val p = future.get().also { provider = it }
                        val preview = Preview.Builder().build().apply { surfaceProvider = view.surfaceProvider }
                        val analysis = ImageAnalysis.Builder().setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST).build()
                        analysis.setAnalyzer(worker) { img -> img.qr()?.let { t -> main.execute { if (!gone) read(t) } } }
                        p.unbindAll()
                        try { p.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, preview, analysis) } catch (_: IllegalArgumentException) { allowed = false }
                    }, main)
                    onDispose { gone = true; provider?.unbindAll(); worker.shutdown() }
                }
                AndroidView({ view }, Modifier.fillMaxWidth().weight(1f).clip(RoundedCornerShape(20.dp)))
                below()
            } else {
                Text(str(R.string.scan_nocam), Modifier.weight(1f))
                Button({ ask.launch(Manifest.permission.CAMERA) }, Modifier.fillMaxWidth()) { Text(str(R.string.allow_cam)) }
            }
            OutlinedButton(onClose, Modifier.fillMaxWidth()) { Text(str(R.string.cancel)) }
        }
    }
}
