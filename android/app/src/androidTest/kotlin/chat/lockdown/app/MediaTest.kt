package chat.lockdown.app

import android.graphics.SurfaceTexture
import android.media.ImageReader
import android.graphics.ImageFormat
import androidx.test.ext.junit.runners.AndroidJUnit4
import chat.lockdown.core.PictureJoiner
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.nio.ByteBuffer
import kotlin.math.*

/** Runs the phone's real encoders and decoders, without a microphone or camera. */
@RunWith(AndroidJUnit4::class)
class MediaTest {
    private fun power(pcm: List<Short>, hz: Double): Double {
        var re = 0.0; var im = 0.0
        pcm.forEachIndexed { i, s -> val a = 2 * PI * hz * i / VoiceEncoder.RATE; re += s * cos(a); im += s * sin(a) }
        return hypot(re, im) / pcm.size
    }

    @Test fun voiceSurvivesTheCodecs() {
        val packets = ArrayList<ByteArray>()
        val e = VoiceEncoder { packets += it }
        val frames = 100
        for (f in 0 until frames) e.encode(ShortArray(VoiceEncoder.FRAME) { i -> (8000 * sin(2 * PI * 440 * (f * VoiceEncoder.FRAME + i) / VoiceEncoder.RATE)).toInt().toShort() })
        Thread.sleep(200); e.encode(ShortArray(VoiceEncoder.FRAME)); e.close()
        println("kinds ${packets.map { it[0].toInt() and 0xff }}"); println("voice packets ${packets.size}, average ${packets.map { it.size }.average()} bytes, first byte ${packets[5][0].toInt() and 0xff}")
        assertTrue("packets: ${packets.size}", packets.size in 45..52)
        assertTrue("nearly all hold two frames", packets.count { it[0].toInt() and 3 == 0 } <= 4)
        val d = VoiceDecoder(); val pcm = ArrayList<Short>()
        packets.forEach { pcm += d.decode(it).toList() }
        d.close()
        assertTrue("samples ${pcm.size}", pcm.size > 85 * VoiceEncoder.FRAME)
        val middle = pcm.subList(pcm.size / 4, pcm.size * 3 / 4)
        val tone = power(middle, 440.0); val other = power(middle, 1000.0)
        println("440 Hz $tone, 1000 Hz $other")
        assertTrue("tone $tone against $other", tone > 1500 && tone > 20 * other)
    }

    private fun scene(n: Int, w: Int, h: Int): List<Plane> {
        val y = ByteBuffer.allocateDirect(w * h); for (r in 0 until h) for (c in 0 until w) y.put(r * w + c, (if ((c + n * 8) / 64 % 2 == 0) 200 else 60).toByte())
        // Colour planes interleaved, as cameras usually give them
        val uv = ByteBuffer.allocateDirect(w * h / 2); for (i in 0 until w * h / 4) { uv.put(2 * i, 90); uv.put(2 * i + 1, 170.toByte()) }
        return listOf(Plane(y, w, 1), Plane(uv, w, 2), Plane(uv.duplicate().apply { position(1) }.slice(), w, 2))
    }

    @Test fun picturesSurviveTheCodecs() {
        val sent = ArrayList<Pair<ByteArray, Boolean>>()
        val e = VideoEncoder { b, key -> sent += b to key }
        for (n in 0 until 45) { if (n == 30) e.whole(); if (n == 20) e.kbps = 150; e.encode(scene(n, 480, 640), 480, 640, n * 66_667L + 1_000_000) }
        e.close()
        println("pictures ${sent.size}, whole at ${sent.withIndex().filter { it.value.second }.map { it.index }}, sizes ${sent.map { it.first.size }}")
        assertTrue("pictures ${sent.size}", sent.size >= 40)
        assertTrue(sent[0].second && PictureJoiner.hasIdr(sent[0].first))
        assertTrue("a whole one on request", sent.drop(25).any { it.second })
        assertTrue("the first bytes are the settings", sent.filter { it.second }.all { (b, _) -> val i = b.indexOfFirst { it.toInt() == 1 }; b[i + 1].toInt() and 0x1f == 7 })
        assertTrue(sent.none { it.first.size > 255 * 15 * 1024 })

        val reader = ImageReader.newInstance(480, 640, ImageFormat.YUV_420_888, 4)
        var asked = 0
        val v = VideoView { asked++ }
        v.attach(reader.surface)
        val seen = ArrayList<List<Int>>()
        Thread.sleep(300)
        for ((b, _) in sent) {
            v.picture(b); Thread.sleep(40)
            reader.acquireLatestImage()?.use { im -> val p = im.planes[0]; seen += listOf(8, 40, 72, 104).map { p.buffer.get(320 * p.rowStride + it).toInt() and 0xff } }
        }
        val size = v.size.value; v.detach(); reader.close()
        println("asked $asked shown ${seen.size}, size $size, samples ${seen.take(4)}")
        assertEquals(480, size?.width); assertEquals(640, size?.height)
        // A slow emulator skips many of them
        assertTrue("shown ${seen.size}", seen.size >= 5)
        assertTrue("bright and dark bars", seen.last().let { it.max() > 160 && it.min() < 100 })
    }

    @Test fun videoIsMadeSmallerAndForgetsItsPlace() {
        val c = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val f = Media.fresh(c, ".mp4"); val out = Media.fresh(c, ".mp4")
        val w = 1280; val h = 720; val info = android.media.MediaCodec.BufferInfo()
        val mux = android.media.MediaMuxer(f.path, android.media.MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4).apply { setLocation(24.7f, 46.6f); setOrientationHint(90) }
        val e = android.media.MediaCodec.createEncoderByType("video/avc").apply {
            configure(android.media.MediaFormat.createVideoFormat("video/avc", w, h).apply { setInteger("bitrate", 6_000_000); setInteger("frame-rate", 15); setInteger("i-frame-interval", 1); setInteger("color-format", 0x7F420888) }, null, null, 1); start() }
        var track = -1; var sent = 0; var end = false
        while (!end) {
            if (sent <= 30) { val i = e.dequeueInputBuffer(10_000); if (i >= 0) {
                if (sent < 30) { val im = e.getInputImage(i)!!; scene(sent, w, h).forEachIndexed { k, p -> val q = im.planes[k]; for (r in 0 until if (k == 0) h else h / 2) for (x in 0 until if (k == 0) w else w / 2) q.buffer.put(r * q.rowStride + x * q.pixelStride, p.data.get(r * p.row + x * p.pixel)) }; e.queueInputBuffer(i, 0, w * h * 3 / 2, sent * 66_667L, 0) }
                else e.queueInputBuffer(i, 0, 0, sent * 66_667L, 4); sent++ } }
            val o = e.dequeueOutputBuffer(info, 10_000)
            if (o == -2) { track = mux.addTrack(e.outputFormat); mux.start() } else if (o >= 0) { if (info.flags and 2 == 0 && info.size > 0) mux.writeSampleData(track, e.getOutputBuffer(o)!!, info); end = info.flags and 4 != 0; e.releaseOutputBuffer(o, false) }
        }
        e.release(); mux.stop(); mux.release()
        fun meta(x: java.io.File, k: Int) = android.media.MediaMetadataRetriever().run { setDataSource(x.path); extractMetadata(k).also { release() } }
        assertNotNull("the test video has a place", meta(f, 23))
        val p = Media.take(c, android.net.Uri.fromFile(f).buildUpon().build(), false, 25_000_000).let { if (it.isVideo) it else Picked(f, "a.mp4", "video/mp4", 2000, h, w) }
        assertTrue("small enough to go as it is", Media.fits(p, 25_000_000)); assertFalse(Media.fits(p, 80_000))
        for (whole in listOf(true, false)) {
            val wait = java.util.concurrent.CountDownLatch(1); var ok = false
            Media.shrink(c, p, out, 25_000_000, whole, {}) { ok = it; wait.countDown() }
            assertTrue("finished", wait.await(150, java.util.concurrent.TimeUnit.SECONDS)); assertTrue(ok)
            println("video whole=$whole ${f.length()} -> ${out.length()}, ${meta(out, 18)}x${meta(out, 19)} turn ${meta(out, 24)}, ${meta(out, 9)} ms, place ${meta(out, 23)}")
            assertNull(meta(out, 23)); assertFalse("no trace of the place", String(out.readBytes(), Charsets.ISO_8859_1).contains("+24.7"))
            assertTrue("same length", meta(out, 9)!!.toInt() in 1900..2100)
            if (whole) { assertTrue("not blown up", out.length() < f.length() * 11 / 10); assertEquals("90", meta(out, 24)); assertEquals("1280", meta(out, 18)) }
            assertNotNull(Media.take(c, android.net.Uri.fromFile(out), true, 25_000_000)); out.delete()
        }
        f.delete()
    }

    @Test fun photoForgetsItsPlace() {
        val c = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().targetContext
        val f = java.io.File(java.io.File(c.cacheDir, "new").apply { mkdirs() }, "p.jpg")
        android.graphics.Bitmap.createBitmap(2400, 1200, android.graphics.Bitmap.Config.ARGB_8888).run { eraseColor(-256); f.outputStream().use { compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, it) } }
        android.media.ExifInterface(f.path).apply { setAttribute("GPSLatitude", "24/1,42/1,0/1"); setAttribute("GPSLatitudeRef", "N"); setAttribute("GPSLongitude", "46/1,36/1,0/1"); setAttribute("GPSLongitudeRef", "E"); setAttribute("Model", "SecretPhone"); setAttribute("Orientation", "6"); saveAttributes() }
        val p = Media.take(c, androidx.core.content.FileProvider.getUriForFile(c, c.packageName + ".files", f), false, 25_000_000)
        assertEquals("image/jpeg", p.mime); assertEquals("turned upright and made smaller", listOf(800, 1600), listOf(p.w, p.h))
        val x = android.media.ExifInterface(p.file.path); assertNull(x.getAttribute("GPSLatitude")); assertNull(x.getAttribute("Model")); assertFalse(String(p.file.readBytes(), Charsets.ISO_8859_1).contains("SecretPhone"))
        assertTrue(Media.thumb(p.thumb!!).length in 1..chat.lockdown.core.FileNote.MAX_THUMB)
    }
}
