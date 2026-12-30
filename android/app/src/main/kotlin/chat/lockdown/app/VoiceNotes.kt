package chat.lockdown.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.os.Process
import android.os.SystemClock
import chat.lockdown.core.VoiceClip
import kotlinx.coroutines.flow.MutableStateFlow
import kotlin.concurrent.thread

/** Records one voice message. The microphone is open only between [start] and [stop]. */
class VoiceRecorder(private val began: () -> Unit, private val done: (clip: ByteArray?, ms: Int) -> Unit) {
    @Volatile private var on = false
    @Volatile private var keep = false
    private var worker: Thread? = null

    fun start() { if (worker != null) return; on = true; worker = thread(name = "voice-note") { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); run() } }
    /** Closes the microphone, then reports the clip, or null if [send] is false. */
    fun stop(send: Boolean) { keep = send; on = false }

    @SuppressLint("MissingPermission") // Asked for by the button
    private fun run() {
        val packets = ArrayList<ByteArray>(); var ms = 0; var bytes = 0
        val good = try {
            val size = AudioRecord.getMinBufferSize(VoiceEncoder.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(VoiceEncoder.FRAME * 8)
            val mic = AudioRecord(MediaRecorder.AudioSource.MIC, VoiceEncoder.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            var encoder: VoiceEncoder? = null
            try {
                check(mic.state == AudioRecord.STATE_INITIALIZED) { "no microphone" }
                encoder = VoiceEncoder(16) { packets += it; bytes += it.size + 2 }
                mic.startRecording(); check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone in use" }
                val pcm = ShortArray(VoiceEncoder.FRAME); var first = true
                while (on && ms < VoiceClip.MAX_MS && bytes < VoiceClip.MAX_BYTES - 1000) {
                    var n = 0
                    while (n < pcm.size) { val r = mic.read(pcm, n, pcm.size - n); check(r > 0) { "microphone error $r" }; n += r }
                    // The signal to speak comes only once sound is really being captured
                    if (first) { first = false; began() }
                    encoder.encode(pcm); ms += 20
                }
                mic.stop(); encoder.finish()
                // The time limit stops the recording, but sending stays the user's choice
                while (on) Thread.sleep(30)
            } finally { mic.release(); encoder?.close() }
            true
        } catch (e: Exception) { android.util.Log.w("lockdown", "voice note", e); false }
        val clip = if (good && keep && packets.isNotEmpty()) VoiceClip.pack(packets) else null
        done(clip?.takeIf { it.size <= VoiceClip.MAX_BYTES }, if (good) ms else -1)
    }
}

/** Plays voice messages one at a time. */
class VoicePlayer(ctx: Context) {
    data class Now(val key: String, val ms: Int)
    val now = MutableStateFlow<Now?>(null)
    val speed = MutableStateFlow(1f)
    private val manager = ctx.getSystemService(AudioManager::class.java)
    private var worker: Thread? = null

    /** @param next the key and clip to play after this one ends, or null */
    @Synchronized fun play(key: String, clip: ByteArray, next: () -> Pair<String, ByteArray>?) {
        stop()
        worker = thread(name = "voice-play") {
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(LOOK).build()
            manager.requestAudioFocus(focus)
            try { var item: Pair<String, ByteArray>? = key to clip; while (item != null && mine()) { one(item.first, item.second); item = if (mine()) next() else null } }
            catch (e: Exception) { if (mine()) android.util.Log.w("lockdown", "voice play", e) }
            finally { manager.abandonAudioFocusRequest(focus); if (mine()) now.value = null }
        }
    }
    @Synchronized fun stop() { worker = null; now.value = null }
    private fun mine() = worker == Thread.currentThread()

    private fun one(key: String, clip: ByteArray) {
        now.value = Now(key, 0)
        val size = AudioTrack.getMinBufferSize(VoiceEncoder.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT) * 2
        val track = AudioTrack.Builder().setAudioAttributes(LOOK).setAudioFormat(AudioFormat.Builder().setSampleRate(VoiceEncoder.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
        val decoder = VoiceDecoder()
        try {
            track.play()
            var written = 0; var pace = 0f
            fun tell() { if (mine()) now.value = Now(key, (track.playbackHeadPosition.toLong() * 1000 / VoiceEncoder.RATE).toInt()) }
            for (p in VoiceClip.unpack(clip).orEmpty()) {
                if (!mine()) return
                if (speed.value != pace) { pace = speed.value; track.playbackParams = PlaybackParams().setSpeed(pace).setPitch(1f) }
                val pcm = decoder.decode(p); written += pcm.size
                if (pcm.isNotEmpty() && track.write(pcm, 0, pcm.size) < 0) error("speaker error")
                tell()
            }
            val tail = ShortArray(size / 2); track.write(tail, 0, tail.size)
            val limit = SystemClock.elapsedRealtime() + 3000
            while (mine() && track.playbackHeadPosition < written && SystemClock.elapsedRealtime() < limit) { tell(); Thread.sleep(40) }
        } finally { decoder.close(); track.release() }
    }

    private companion object { val LOOK: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() }
}
