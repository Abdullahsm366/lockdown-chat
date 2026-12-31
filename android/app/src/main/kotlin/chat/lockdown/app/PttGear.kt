package chat.lockdown.app

import android.annotation.SuppressLint
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.os.PowerManager
import android.os.Process
import android.os.SystemClock
import android.util.Log
import androidx.core.app.NotificationCompat
import chat.lockdown.core.*
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlin.concurrent.thread

/** Records one press and hands out each packet as it is ready. The same packets make the voice message. */
class PttMic(private val began: () -> Unit, private val frame: (ByteArray) -> Unit, private val done: (packets: List<ByteArray>, ok: Boolean) -> Unit) {
    @Volatile private var on = true
    fun start() = apply { thread(name = "ptt-mic") { Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO); run() } }
    /** Closes the microphone shortly after, so the last word is not cut. */
    fun stop() { on = false }

    @SuppressLint("MissingPermission") // The panel shows no button without it
    private fun run() {
        val packets = ArrayList<ByteArray>(); var bytes = 0
        val ok = try {
            val size = AudioRecord.getMinBufferSize(VoiceEncoder.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(VoiceEncoder.FRAME * 8)
            val mic = AudioRecord(MediaRecorder.AudioSource.MIC, VoiceEncoder.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
            var encoder: VoiceEncoder? = null; var echo: AcousticEchoCanceler? = null
            val tone = try { ToneGenerator(AudioManager.STREAM_MUSIC, 70) } catch (_: RuntimeException) { null }
            try {
                check(mic.state == AudioRecord.STATE_INITIALIZED) { "no microphone" }
                if (AcousticEchoCanceler.isAvailable()) echo = AcousticEchoCanceler.create(mic.audioSessionId)?.apply { enabled = true }
                encoder = VoiceEncoder(KBPS) { packets += it; bytes += it.size + 2; frame(it) }
                mic.startRecording(); check(mic.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "microphone in use" }
                val pcm = ShortArray(VoiceEncoder.FRAME)
                fun read() { var n = 0; while (n < pcm.size) { val r = mic.read(pcm, n, pcm.size - n); check(r > 0) { "microphone error $r" }; n += r } }
                read()
                // Sound is really being captured now. The signal to speak is not part of the recording
                tone?.startTone(ToneGenerator.TONE_PROP_BEEP, TONE_MS)
                var skip = SKIP; while (skip-- > 0 && on) read()
                if (on) {
                    began()
                    var left = TAIL
                    while ((on || left-- > 0) && packets.size < MAX_PACKETS && bytes < VoiceClip.MAX_BYTES - 1000) { read(); encoder.encode(pcm) }
                    mic.stop(); encoder.finish()
                }
            } finally { mic.release(); echo?.release(); encoder?.close(); tone?.release() }
            true
        } catch (e: Exception) { Log.w("lockdown", "push to talk", e); false }
        done(packets.toList(), ok)
    }

    private companion object {
        const val KBPS = 16; const val TONE_MS = 80
        /** Frames of 20 ms. */
        const val SKIP = 8; const val TAIL = 6
        const val MAX_PACKETS = VoiceClip.MAX_MS / 40 - 1
    }
}

/** Plays live speech from its queue. Says honestly whether sound really came out. */
class PttPlayer(private val ctx: Context, private val done: (PttQueue, Boolean) -> Unit) {
    private val manager = ctx.getSystemService(AudioManager::class.java)
    @Volatile private var worker: Thread? = null
    /** With the phone set to silent, or its volume at zero, nothing plays by itself. */
    val audible get() = manager.ringerMode == AudioManager.RINGER_MODE_NORMAL && manager.getStreamVolume(AudioManager.STREAM_MUSIC) > 0

    @Synchronized fun play(q: PttQueue) {
        worker = thread(name = "ptt-ear") {
            Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
            val awake = ctx.getSystemService(PowerManager::class.java).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lockdown:ptt").apply { setReferenceCounted(false); acquire(120_000) }
            val focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_MAY_DUCK).setAudioAttributes(LOOK).build()
            val ok = try {
                // Android 17 refuses this, without any error later, when the app may not sound from the background
                manager.requestAudioFocus(focus) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED && run(q)
            } catch (e: Exception) { if (mine()) Log.w("lockdown", "push to talk player", e); false }
            finally { manager.abandonAudioFocusRequest(focus); awake.release() }
            if (mine()) done(q, ok)
        }
    }
    @Synchronized fun stop() { worker = null }
    private fun mine() = worker == Thread.currentThread()

    private fun run(q: PttQueue): Boolean {
        val size = AudioTrack.getMinBufferSize(VoiceEncoder.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioAttributes(LOOK).setAudioFormat(AudioFormat.Builder().setSampleRate(VoiceEncoder.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
        var decoder: VoiceDecoder? = null
        try {
            decoder = VoiceDecoder(); track.play()
            val silence = ShortArray(VoiceEncoder.FRAME); var last = ShortArray(0); var written = 0
            fun write(pcm: ShortArray) { if (pcm.isNotEmpty()) { check(track.write(pcm, 0, pcm.size) >= 0) { "speaker error" }; written += pcm.size } }
            while (mine()) {
                val s = q.next()
                when (s.kind) {
                    PttQueue.Kind.PLAY -> write(decoder.decode(s.packet!!).also { last = it })
                    // A fading repeat covers the start of what was lost
                    PttQueue.Kind.LOST -> { write(ShortArray(last.size) { (last[it] * (last.size - it) / last.size / 2).toShort() }); last = ShortArray(0) }
                    PttQueue.Kind.WAIT -> write(silence)
                    PttQueue.Kind.END -> {
                        val end = written; write(ShortArray(size / 2))
                        val limit = SystemClock.elapsedRealtime() + 2000
                        while (mine() && track.playbackHeadPosition < end && SystemClock.elapsedRealtime() < limit) Thread.sleep(20)
                        // The loudspeaker must have moved, or nobody heard anything
                        return track.playbackHeadPosition > 0
                    }
                }
            }
            return false
        } finally { decoder?.close(); track.release() }
    }

    private companion object { val LOOK: AudioAttributes = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build() }
}

/** What the talk panel shows. */
data class TalkState(
    /** Who I am talking to. */ val to: String? = null, /** When sound began to be captured, on the phone's steady clock. 0 until then. */ val since: Long = 0,
    val live: Boolean = false, /** Whose live voice sounds or waits for me. */ val from: String? = null, /** When a press was too short to send. */ val shortAt: Long = 0,
    /** People whose voice may play by itself. */ val auto: Set<String> = emptySet(), val muted: Boolean = false, val twoTaps: Boolean = false,
)

/** Push-to-talk on this phone: joins [Ptt] to the microphone, the loudspeaker and the messages. Runs on the engine thread. */
class PttDesk(private val ctx: Context, private val host: Host) {
    interface Host {
        /** The app is locked, and nobody's voice may be heard by itself. */
        fun hushed() = false
        val db: Db; val me: Identity; val engine: Engine; val player: VoicePlayer
        /** The server's clock as closely as known. */
        fun exactNow(): Long
        fun post(b: () -> Unit)
        fun later(ms: Long, b: () -> Unit)
        fun live(to: String, priority: Int, data: ByteArray): Boolean
        fun inCall(): Boolean
        /** [usesSound] changed. */
        fun soundTaken()
        fun notify(m: ChatMessage)
        /** Something on screen changed. */
        fun touch()
        fun micFailed()
        fun buzz()
    }

    private val db = host.db
    private var playing: PttQueue? = null
    private var talking = false
    /** The microphone or speaker is in use here. */
    val usesSound get() = talking || playing != null
    private val ear = PttPlayer(ctx) { q, ok -> host.post { if (playing === q) { playing = null; host.soundTaken() }; ptt.played(q, ok) } }
    private val ptt: Ptt = Ptt(host.me, db, host::exactNow, host::later, object : Ptt.Host {
        override fun live(to: String, priority: Int, data: ByteArray) = host.live(to, priority, data)
        override fun inCall() = host.inCall()
        override fun allowed(from: String) = mayPlay(from)
        override fun soundBusy() = host.player.now.value != null
        override fun play(q: PttQueue) { playing = q; host.soundTaken(); ear.play(q) }
        override fun stopPlaying() { ear.stop(); if (playing != null) { playing = null; host.soundTaken() } }
        override fun changed() = host.touch()
    }, host.engine.family)
    init { CoroutineScope(Dispatchers.Default).launch { host.player.now.collect { if (it == null) host.post(ptt::playNext) } } }

    private var mic: PttMic? = null
    private var to: String? = null
    private var since = 0L
    private var shortAt = 0L
    private var keep = true
    private var auto = db[AUTO].orEmpty().split(',').filter { it.isNotEmpty() }.toSet()
    private var muted = db[MUTED] == "1"
    private var twoTaps = db[TWO_TAPS] == "1"
    val state get() = ptt.view.let { TalkState(to, since, it.live, it.from, shortAt, auto, muted, twoTaps) }

    private fun mayPlay(from: String) = !muted && from in auto && ear.audible && !host.hushed()

    // ---- The button ----

    fun press(chat: String) {
        if (mic != null || host.inCall() || !VoiceEncoder.available) return
        host.player.stop(); ptt.hold(); host.engine.accept(chat)
        to = chat; since = 0; shortAt = 0; keep = true
        var id: String? = null
        talking = true; host.soundTaken()
        mic = PttMic(
            { host.post { id = ptt.begin(chat); since = SystemClock.elapsedRealtime(); host.buzz(); host.touch() } },
            { p -> host.post { ptt.frame(p) } },
            { all, ok -> host.post {
                ptt.release(); mic = null; to = null; since = 0; talking = false; host.soundTaken()
                val ms = all.sumOf(::opusMs); val rec = id
                if (!ok) host.micFailed()
                else if (keep && (ms < MIN_MS || rec == null)) shortAt = SystemClock.elapsedRealtime()
                else if (keep) { if (ms > VoiceClip.MAX_MS - 100) host.buzz(); host.engine.sendVoice(chat, ms, VoiceClip.pack(all), rec!!) }
                host.touch()
            } },
        ).start()
        host.touch()
    }
    /** The finger is where letting go cancels. It also counts when time runs out there. */
    fun cancelling(on: Boolean) { if (mic != null) keep = !on }
    fun letGo(send: Boolean) { mic?.let { keep = send; it.stop() } }

    /** A call rings or begins. What was said so far is sent. */
    fun callBegan() { mic?.stop(); ptt.silence() }
    /** The user plays something by hand. */
    fun quiet() = ptt.silence()

    // ---- From the network ----

    /** @return false if it belongs to a call. */
    fun onLive(from: String, data: ByteArray) = ptt.onLive(from, data)
    fun onNotOnline(to: String?) = ptt.onNotOnline(to)

    /** A voice message was stored. */
    fun onVoice(m: ChatMessage, id: String) {
        val packets = db.media(m.key)?.let(VoiceClip::unpack).orEmpty()
        host.touch()
        ptt.onClip(m.senderId, id, packets.sumOf(::opusMs)) { h -> when {
            h == Ptt.Heard.ALL -> heard(m)
            // Hours later it would only startle. Then it waits like any message
            h == Ptt.Heard.NONE && mayPlay(m.senderId) && !host.inCall() && host.exactNow() - m.timeMs < FRESH -> ptt.playClip(m.senderId, id, packets) { if (it == Ptt.Heard.ALL) heard(m) else host.notify(m) }
            else -> host.notify(m)
        } }
    }
    private fun heard(m: ChatMessage) { db.markHeard(m.key); host.touch() }

    // ---- Choices ----

    /** Allowing one person also lifts the general mute, as the screen says. */
    fun allow(id: String, on: Boolean) { auto = if (on) auto + id else auto - id; db[AUTO] = auto.joinToString(","); if (on) mute(false) else ptt.silence(id); host.touch() }
    fun mute(on: Boolean) { muted = on; db[MUTED] = if (on) "1" else "0"; if (on) ptt.silence(); host.touch() }
    fun twoTaps(on: Boolean) { twoTaps = on; db[TWO_TAPS] = if (on) "1" else "0"; host.touch() }

    companion object {
        private const val AUTO = "ptt:auto"; private const val MUTED = "ptt:muted"; private const val TWO_TAPS = "ptt:two"
        const val MIN_MS = 1000; private const val FRESH = 5 * 60_000L
        fun listens(db: Db) = !db[AUTO].isNullOrEmpty() && db[MUTED] != "1"
    }
}

/** After a restart Android lets no app make sound before its owner opens it, so say so to those who expect it. */
class PttBoot : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action != Intent.ACTION_BOOT_COMPLETED) return
        val wait = goAsync()
        thread {
            try {
                val db = Node.of(c).db; val stopped = try { db["paused"] == "1" } catch (_: IllegalStateException) { return@thread }
                // Requests for help do not arrive while it is stopped, so do not let that be forgotten
                if (stopped) Notices.stopped(c, true)
                else if (try { PttDesk.listens(db) } catch (_: IllegalStateException) { false }) {
                    Notices.channels(c); val t = Lang.wrap(c)
                    c.getSystemService(NotificationManager::class.java).notify(74, NotificationCompat.Builder(c, Notices.MESSAGES).setSmallIcon(R.drawable.ic_stat_lockdown)
                        .setContentTitle(t.getString(R.string.app_name)).setContentText(t.getString(R.string.ptt_reopen)).setAutoCancel(true).setContentIntent(Notices.open(c, null)).build())
                }
            } finally { wait.finish() }
        }
    }
}
