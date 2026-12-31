package chat.lockdown.app

import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioManager
import android.media.MediaCodecList
import android.media.MediaFormat
import android.media.ToneGenerator
import android.net.wifi.WifiManager
import android.os.Build
import android.os.PowerManager
import chat.lockdown.core.*

/** Starts and stops the microphone, speaker and encoders as the call changes. Runs on the engine thread, except where noted. */
class CallGear(private val ctx: Context, private val post: (() -> Unit) -> Unit, private val calls: () -> Calls) {
    private fun has(f: String) = ctx.packageManager.hasSystemFeature(f)
    /** What this phone can do. Android before version 10 has no Opus encoder. */
    @Volatile var best: Level? = null; private set
    /** Asking for the codecs can take seconds, so this runs on a thread of its own. */
    fun look() {
        val avc = MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c -> c.isEncoder && c.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_VIDEO_AVC, true) } }
        best = if (!has(PackageManager.FEATURE_MICROPHONE) || !VoiceEncoder.available) null else if (avc && has(PackageManager.FEATURE_CAMERA_ANY)) Level.VIDEO else Level.VOICE
    }

    val view = VideoView { post { calls().refreshPicture() } }
    private var audio: CallAudio? = null
    private var tone: ToneGenerator? = null
    private var ringing = false
    var since = 0L; private set
    @Volatile private var level = Level.CHAT
    @Volatile private var kbps = 0
    private var encoder: VideoEncoder? = null
    private val locks by lazy {
        val pm = ctx.getSystemService(PowerManager::class.java); val wm = ctx.getSystemService(WifiManager::class.java)
        @Suppress("DEPRECATION") val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        Triple(pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lockdown:call"), wm?.createWifiLock(mode, "lockdown:call"), if (pm.isWakeLockLevelSupported(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK)) pm.newWakeLock(PowerManager.PROXIMITY_SCREEN_OFF_WAKE_LOCK, "lockdown:ear") else null)
    }

    var muted = false; set(v) { field = v; audio?.muted = v }
    var speaker = false; set(v) { field = v; audio?.route(v); ear() }

    /** When sound last came from the other phone. */
    @Volatile var soundAt = 0L; private set
    fun play(opus: ByteArray, seq: Long) { soundAt = android.os.SystemClock.elapsedRealtime(); audio?.play(opus, seq) }
    fun whole() { synchronized(this) { encoder }?.whole() }

    fun follow(v: CallView?) {
        ring(v?.phase == CallPhase.RINGING)
        level = v?.level ?: Level.CHAT; kbps = v?.videoKbps ?: 0
        if (v?.phase == CallPhase.ACTIVE) {
            if (audio == null) begin(v)
            audio?.paused = v.level < Level.VOICE
        } else if (audio != null) end()
        ear()
    }

    private fun begin(v: CallView) {
        NodeService.inCall(ctx, true); since = android.os.SystemClock.elapsedRealtime()
        locks.first.acquire(6 * 3_600_000L); locks.second?.acquire()
        speaker = v.level == Level.VIDEO; muted = false
        // Each packet goes out from the engine thread, in order
        audio = CallAudio(ctx) { p -> post { calls().sendAudio(p) } }.also { a -> a.failed = { post { if (audio === a) calls().cap(Level.CHAT) } }; a.start(speaker) }
    }

    private fun end() {
        audio?.stop(); audio = null
        locks.first.run { if (isHeld) release() }; locks.second?.run { if (isHeld) release() }
        cameraClosed()
        NodeService.inCall(ctx, false)
    }

    /** With the phone at the ear, the screen turns off so the cheek presses nothing. */
    private fun ear() { locks.third?.run { val want = audio != null && !speaker && level == Level.VOICE; if (want && !isHeld) acquire() else if (!want && isHeld) release() } }

    /** The tone the caller hears once the other phone confirms that it rings. */
    private fun ring(on: Boolean) {
        if (on == ringing) return
        ringing = on
        if (on) tone = try { ToneGenerator(AudioManager.STREAM_VOICE_CALL, 60).apply { startTone(ToneGenerator.TONE_SUP_RINGTONE) } } catch (_: RuntimeException) { null }
        else { tone?.stopTone(); tone?.release(); tone = null }
    }

    // ---- On the camera's thread ----

    fun camera(planes: List<Plane>, w: Int, h: Int, timeUs: Long) {
        if (level < Level.VIDEO) return
        synchronized(this) {
            val e = encoder ?: VideoEncoder { b, whole -> post { calls().sendPicture(b, whole) } }.also { encoder = it }
            if (kbps > 0) e.kbps = kbps
            try { e.encode(planes, w, h, timeUs) } catch (x: Exception) { android.util.Log.w("lockdown", "camera encoder", x); e.close(); encoder = null }
        }
    }
    fun cameraClosed() = synchronized(this) { encoder?.close(); encoder = null }
}
