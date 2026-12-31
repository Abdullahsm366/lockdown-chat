package chat.lockdown.app

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.ImageDecoder
import android.graphics.Matrix
import android.media.ExifInterface
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper
import android.provider.MediaStore
import android.provider.OpenableColumns
import androidx.media3.common.MediaItem
import androidx.media3.common.MimeTypes
import androidx.media3.effect.Presentation
import androidx.media3.transformer.*
import chat.lockdown.core.FileNote
import chat.lockdown.core.b64
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

/** Something chosen and not sent yet. [file] is a copy of our own, because Android's permission to read the original is short. */
data class Picked(val file: File, val name: String, val mime: String, val ms: Int = 0, val w: Int = 0, val h: Int = 0, val thumb: Bitmap? = null) {
    val isVideo get() = mime.startsWith("video/")
}

object Media {
    private const val SIDE = 1600
    /** Room for a whole video before it is made smaller. */
    private const val MAX_VIDEO = 2L shl 30
    class TooBig(val size: Long) : IOException()

    fun fresh(c: Context, end: String) = File(File(c.cacheDir, "new").apply { mkdirs() }, "${System.nanoTime()}$end")

    /** Copies what was chosen. Pictures are written again without their hidden data, such as where they were taken. */
    fun take(c: Context, uri: Uri, asFile: Boolean, max: Long): Picked {
        val r = c.contentResolver
        var name = uri.lastPathSegment.orEmpty(); var size = -1L
        try { r.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME, OpenableColumns.SIZE), null, null, null)?.use { if (it.moveToFirst()) { it.getString(0)?.let { n -> name = n }; if (!it.isNull(1)) size = it.getLong(1) } } } catch (_: RuntimeException) {}
        val mime = r.getType(uri) ?: "application/octet-stream"
        val video = !asFile && mime.startsWith("video/")
        val limit = if (video) MAX_VIDEO else if (!asFile) 200L shl 20 else max
        if (size > limit) throw TooBig(size)
        val f = fresh(c, "")
        r.openInputStream(uri).use { i -> f.outputStream().use { o -> val b = ByteArray(65536); var n = 0L; while (true) { val k = (i ?: throw IOException("no data")).read(b); if (k < 0) break; n += k; if (n > limit) { f.delete(); throw TooBig(n) }; o.write(b, 0, k) } } }
        name = FileNote.cleanName(name)
        if (!asFile && mime.startsWith("image/")) return photo(c, f)
        if (video) return video(f)
        return Picked(f, name, mime)
    }

    // The original name often holds the date, so neither keeps it
    private fun photo(c: Context, f: File): Picked {
        val b = read(f, SIDE) ?: throw IOException("not a picture")
        val out = fresh(c, ".jpg")
        // Transparent parts would turn black in a JPEG
        val flat = if (!b.hasAlpha()) b else Bitmap.createBitmap(b.width, b.height, Bitmap.Config.ARGB_8888).also { android.graphics.Canvas(it).run { drawColor(-1); drawBitmap(b, 0f, 0f, null) } }
        out.outputStream().use { flat.compress(Bitmap.CompressFormat.JPEG, 82, it) }
        f.delete()
        return Picked(out, "photo.jpg", "image/jpeg", 0, b.width, b.height, flat)
    }

    private fun video(f: File): Picked = MediaMetadataRetriever().run {
        try {
            setDataSource(f.path)
            fun n(k: Int) = extractMetadata(k)?.toIntOrNull() ?: 0
            val turned = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION) % 180 != 0
            val w = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH); val h = n(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT)
            val ms = n(MediaMetadataRetriever.METADATA_KEY_DURATION)
            if (w == 0 || ms == 0) throw IOException("not a video")
            Picked(f, "video.mp4", "video/mp4", ms, if (turned) h else w, if (turned) w else h, getFrameAtTime(0))
        } catch (e: RuntimeException) { throw IOException(e) } finally { release() }
    }

    /** The right way up, and no larger than needed. */
    fun read(f: File, side: Int): Bitmap? = read({ if (Build.VERSION.SDK_INT >= 28) ImageDecoder.createSource(f) else error("") }, { f.inputStream() }, side)
    fun read(b: ByteArray, side: Int): Bitmap? = read({ if (Build.VERSION.SDK_INT >= 28) ImageDecoder.createSource(java.nio.ByteBuffer.wrap(b)) else error("") }, { b.inputStream() }, side)
    private fun read(new: () -> ImageDecoder.Source, open: () -> java.io.InputStream, side: Int): Bitmap? = try {
        if (Build.VERSION.SDK_INT >= 28) ImageDecoder.decodeBitmap(new()) { d, info, _ ->
            d.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val k = maxOf(info.size.width, info.size.height).toFloat() / side
            if (k > 1) d.setTargetSize((info.size.width / k).toInt().coerceAtLeast(1), (info.size.height / k).toInt().coerceAtLeast(1))
        } else {
            val o = BitmapFactory.Options().apply { inJustDecodeBounds = true }; open().use { BitmapFactory.decodeStream(it, null, o) }
            var s = 1; while (maxOf(o.outWidth, o.outHeight) / (s * 2) >= side) s *= 2
            open().use { BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = s }) }?.let { b ->
                val turn = when (open().use(::ExifInterface).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) { 3 -> 180f; 6 -> 90f; 8 -> 270f; else -> 0f }
                val k = minOf(1f, side.toFloat() / maxOf(b.width, b.height))
                if (turn == 0f && k == 1f) b else Bitmap.createBitmap(b, 0, 0, b.width, b.height, Matrix().apply { postScale(k, k); postRotate(turn) }, true)
            }
        }
    } catch (_: IOException) { null } catch (_: OutOfMemoryError) { null }

    /** A picture small enough to travel inside the message. */
    fun thumb(b: Bitmap): String {
        for ((side, q) in listOf(200 to 60, 160 to 50, 120 to 40, 80 to 30)) {
            val k = minOf(1f, side.toFloat() / maxOf(b.width, b.height))
            val s = Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
            val t = ByteArrayOutputStream().also { s.compress(Bitmap.CompressFormat.JPEG, q, it) }.toByteArray().b64()
            if (t.length <= FileNote.MAX_THUMB) return t
        }
        return ""
    }

    private const val SOUND = 96_000L
    /** Bits per second that keep the whole video under the limit, or null if it is too long to look like anything. Never more than it had. */
    fun bitrate(ms: Int, max: Long, size: Long = Long.MAX_VALUE / 8000): Int? = ((max * 8 * 92 / 100) * 1000 / ms.coerceAtLeast(1) - SOUND).coerceAtMost(2_000_000).takeIf { it >= LEAST }?.let { minOf(it, maxOf(LEAST, size * 8000 / ms.coerceAtLeast(1))) }?.toInt()
    /** The size it will have, or null if it cannot go. */
    fun estimate(p: Picked, max: Long): Long? = if (fits(p, max)) p.file.length() else bitrate(p.ms, max, p.file.length())?.let { (it + SOUND) * p.ms / 8000 }
    private const val LEAST = 250_000L

    /** Small enough already: making it again would only spoil it, and an encoder may even make it bigger. */
    fun fits(p: Picked, max: Long) = p.file.length().let { it <= max && it * 8000 / p.ms.coerceAtLeast(1) <= 2_000_000 + SOUND }

    /** Makes a video smaller, or copies it as it is if [whole]. Returns a way to stop it. Where it was filmed is left out in both cases. */
    fun shrink(c: Context, p: Picked, to: File, max: Long, whole: Boolean, progress: (Int) -> Unit, done: (Boolean) -> Unit): () -> Unit {
        val main = Handler(Looper.getMainLooper())
        var t: Transformer? = null; var over = false
        fun end(ok: Boolean?) { if (!over) { over = true; if (ok != null) done(ok) } }
        main.post {
            val rate = bitrate(p.ms, max, p.file.length())
            if (over || rate == null && !whole) return@post end(false)
            // A constant rate: with a variable one, Android 12 and later raise a low rate on their own, and a long video would pass the limit
            val made = Transformer.Builder(c).apply { if (!whole) setVideoMimeType(MimeTypes.VIDEO_H264).setAudioMimeType(MimeTypes.AUDIO_AAC) }
                .setEncoderFactory(DefaultEncoderFactory.Builder(c).setRequestedVideoEncoderSettings(VideoEncoderSettings.Builder().setBitrate(rate ?: 2_000_000).setBitrateMode(android.media.MediaCodecInfo.EncoderCapabilities.BITRATE_MODE_CBR).build()).build())
                // Otherwise 400 KB stay empty in every video, for playing while it downloads
                .setMuxerFactory(InAppMp4Muxer.Factory { it.clear() }.setAttemptStreamableOutputEnabled(false))
                .addListener(object : Transformer.Listener {
                    override fun onCompleted(composition: Composition, result: ExportResult) = end(true)
                    override fun onError(composition: Composition, result: ExportResult, e: ExportException) { android.util.Log.w("lockdown", "video", e); end(false) }
                }).build()
            t = made
            val short = minOf(p.w, p.h).coerceAtMost(if ((rate ?: 0) >= 1_200_000) 720 else 480) / 2 * 2
            made.start(EditedMediaItem.Builder(MediaItem.fromUri(Uri.fromFile(p.file))).apply { if (!whole) setEffects(Effects(emptyList(), listOf(Presentation.createForShortSide(short)))) }.build(), to.path)
            val holder = ProgressHolder()
            fun look() { main.postDelayed({ if (!over) { if (made.getProgress(holder) == Transformer.PROGRESS_STATE_AVAILABLE) progress(holder.progress); look() } }, 500) }
            look()
        }
        return { main.post { if (!over) { end(null); t?.cancel() } } }
    }

    /** Puts a copy among the phone's own pictures and videos. Android 10 and later need no permission for it. */
    fun keep(c: Context, f: File, n: FileNote): Boolean {
        if (Build.VERSION.SDK_INT < 29) return false
        val v = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, n.name); put(MediaStore.MediaColumns.MIME_TYPE, n.mime)
            put(MediaStore.MediaColumns.RELATIVE_PATH, (if (n.isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/Lockdown Chat")
        }
        return try {
            val u = c.contentResolver.insert(if (n.isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI else MediaStore.Images.Media.EXTERNAL_CONTENT_URI, v) ?: return false
            write(c, f, u)
        } catch (_: RuntimeException) { false }
    }
    fun write(c: Context, f: File, u: Uri) = try { c.contentResolver.openOutputStream(u).use { o -> f.inputStream().use { it.copyTo(o ?: throw IOException()) } }; true } catch (_: IOException) { false }
}
