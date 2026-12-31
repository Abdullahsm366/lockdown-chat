package chat.lockdown.app

import android.graphics.ImageFormat
import android.media.*
import android.os.Build
import android.os.Bundle
import android.util.Size
import android.view.Surface
import kotlinx.coroutines.flow.MutableStateFlow
import java.nio.ByteBuffer
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

private const val AVC = MediaFormat.MIMETYPE_VIDEO_AVC

/** One plane of a picture, as the camera and the encoder both describe it. */
class Plane(val data: ByteBuffer, val row: Int, val pixel: Int)

/** Copies a plane between two layouts. Fast when both are packed, which is usual for brightness. */
internal fun copyPlane(from: Plane, to: Plane, w: Int, h: Int) {
    val a = from.data.duplicate(); val b = to.data.duplicate(); val a0 = a.position(); val b0 = b.position()
    if (from.pixel == 1 && to.pixel == 1) {
        for (y in 0 until h) { a.limit(a0 + y * from.row + w); a.position(a0 + y * from.row); b.position(b0 + y * to.row); b.put(a) }
        return
    }
    val line = ByteArray((w - 1) * from.pixel + 1)
    for (y in 0 until h) {
        a.position(a0 + y * from.row); a.get(line)
        val start = b0 + y * to.row
        for (x in 0 until w) b.put(start + x * to.pixel, line[x * from.pixel])
    }
}

/** Camera pictures to H.264 baseline. Use from one thread. */
class VideoEncoder(private val out: (ByteArray, Boolean) -> Unit) {
    private var codec: MediaCodec? = null
    private var size = Size(0, 0)
    private val info = MediaCodec.BufferInfo()
    private var config = ByteArray(0)
    private var lastUs = 0L
    private var setKbps = 0
    @Volatile var kbps = 300
    @Volatile private var wantKey = false
    fun whole() { wantKey = true }

    fun encode(planes: List<Plane>, w0: Int, h0: Int, timeUs: Long) {
        if (timeUs - lastUs < 1_000_000 / FPS * 3 / 4) return
        lastUs = timeUs
        val w = w0 and 15.inv(); val h = h0 and 15.inv()
        if (codec == null || size.width != w || size.height != h) open(w, h)
        val c = codec!!
        if (kbps != setKbps) { setKbps = kbps; c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_VIDEO_BITRATE, kbps * 1000) }) }
        if (wantKey) { wantKey = false; c.setParameters(Bundle().apply { putInt(MediaCodec.PARAMETER_KEY_REQUEST_SYNC_FRAME, 0) }) }
        val i = c.dequeueInputBuffer(10_000)
        if (i >= 0) {
            val img = c.getInputImage(i)!!
            img.planes.forEachIndexed { k, p -> copyPlane(planes[k], Plane(p.buffer, p.rowStride, p.pixelStride), if (k == 0) w else w / 2, if (k == 0) h else h / 2) }
            c.queueInputBuffer(i, 0, w * h * 3 / 2, timeUs, 0)
        }
        drain(c)
    }

    private fun drain(c: MediaCodec) {
        var wait = 15_000L
        while (true) {
            val o = c.dequeueOutputBuffer(info, wait)
            if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return
            if (o < 0) continue
            val b = c.getOutputBuffer(o)!!; b.position(info.offset); b.limit(info.offset + info.size)
            val data = ByteArray(info.size).also(b::get)
            c.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG != 0) { config = data; continue }
            val key = info.flags and MediaCodec.BUFFER_FLAG_KEY_FRAME != 0
            // The other side can start only from a picture that carries its settings
            if (data.isNotEmpty()) { wait = 0; out(if (key && !startsWithSettings(data)) config + data else data, key) }
        }
    }

    private fun startsWithSettings(b: ByteArray): Boolean { val i = b.indexOfFirst { it.toInt() == 1 }; return i in 2..3 && i + 1 < b.size && b[i + 1].toInt() and 0x1f == 7 }

    private fun open(w: Int, h: Int) {
        codec?.release(); size = Size(w, h); setKbps = kbps
        fun format(strict: Boolean) = MediaFormat.createVideoFormat(AVC, w, h).apply {
            setInteger(MediaFormat.KEY_COLOR_FORMAT, MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible)
            setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000); setInteger(MediaFormat.KEY_FRAME_RATE, FPS); setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 10)
            if (strict) {
                setInteger(MediaFormat.KEY_BITRATE_MODE, MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR)
                setInteger(MediaFormat.KEY_PROFILE, MediaCodecInfo.CodecProfileLevel.AVCProfileBaseline); setInteger(MediaFormat.KEY_LEVEL, MediaCodecInfo.CodecProfileLevel.AVCLevel31)
            }
        }
        codec = try { start(format(true)) } catch (_: Exception) { start(format(false)) }
    }
    private fun start(f: MediaFormat): MediaCodec {
        val c = MediaCodec.createEncoderByType(AVC)
        try { c.configure(f, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE); c.start() } catch (e: Exception) { c.release(); throw e }
        return c
    }

    fun close() { codec?.release(); codec = null }

    companion object { const val FPS = 15 }
}

/** Shows the other side's pictures on a surface as soon as they arrive. */
class VideoView(private val needWhole: () -> Unit) {
    private val queue = LinkedBlockingQueue<ByteArray>(30)
    val size = MutableStateFlow<Size?>(null)
    @Volatile private var worker: Thread? = null

    fun picture(h264: ByteArray) { if (worker != null && !queue.offer(h264)) { queue.clear(); needWhole() } }

    fun attach(s: Surface) {
        detach()
        queue.clear()
        worker = thread(name = "call-video") { while (worker == Thread.currentThread()) try { show(s) } catch (e: Exception) { android.util.Log.w("lockdown", "call video", e); Thread.sleep(200); if (!s.isValid) break } }
        needWhole()
    }
    fun detach() { worker?.let { worker = null; it.interrupt(); it.join(1000) }; size.value = null }

    private fun show(s: Surface) {
        val codec = MediaCodec.createDecoderByType(AVC)
        try {
            codec.configure(MediaFormat.createVideoFormat(AVC, 480, 640).apply {
                setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 1 shl 20)
                if (Build.VERSION.SDK_INT >= 30) setInteger(MediaFormat.KEY_LOW_LATENCY, 1)
            }, s, null, 0)
            codec.start()
            val info = MediaCodec.BufferInfo(); val begun = System.nanoTime()
            while (worker == Thread.currentThread()) {
                val p = try { queue.poll(20, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { return }
                if (p != null) {
                    val i = codec.dequeueInputBuffer(50_000)
                    if (i < 0) { queue.clear(); needWhole() } else { codec.getInputBuffer(i)!!.put(p); codec.queueInputBuffer(i, 0, p.size, (System.nanoTime() - begun) / 1000, 0) }
                }
                while (true) {
                    val o = codec.dequeueOutputBuffer(info, if (p != null) 5000 else 0)
                    if (o == MediaCodec.INFO_TRY_AGAIN_LATER) break
                    if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) size.value = codec.outputFormat.run {
                        if (containsKey("crop-right")) Size(getInteger("crop-right") - getInteger("crop-left") + 1, getInteger("crop-bottom") - getInteger("crop-top") + 1) else Size(getInteger(MediaFormat.KEY_WIDTH), getInteger(MediaFormat.KEY_HEIGHT)) }
                    if (o >= 0) codec.releaseOutputBuffer(o, info.size > 0)
                }
            }
        } catch (e: Exception) { queue.clear(); needWhole(); throw e } finally { codec.release() }
    }
}
