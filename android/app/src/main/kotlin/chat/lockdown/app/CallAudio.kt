package chat.lockdown.app

import android.annotation.SuppressLint
import android.content.Context
import android.media.*
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Process
import chat.lockdown.core.JitterBuffer
import chat.lockdown.core.OpusPack
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

/** Turns 48 kHz mono samples into Opus packets of 40 ms, with the phone's own encoder (Android 10 and later). */
class VoiceEncoder(kbps: Int = 24, private val out: (ByteArray) -> Unit) {
    private val codec = MediaCodec.createEncoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var samples = 0L
    private var half: ByteArray? = null
    init {
        codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, RATE, 1).apply {
            setInteger(MediaFormat.KEY_BIT_RATE, kbps * 1000); setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, FRAME * 2)
        }, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE)
        codec.start()
    }

    /** @param pcm [FRAME] samples */
    fun encode(pcm: ShortArray) {
        val i = codec.dequeueInputBuffer(20_000)
        if (i >= 0) {
            codec.getInputBuffer(i)!!.order(ByteOrder.nativeOrder()).asShortBuffer().put(pcm)
            codec.queueInputBuffer(i, 0, pcm.size * 2, samples * 1_000_000 / RATE, 0)
            samples += pcm.size
        }
        drain(0)
    }

    /** Waits for the last packets of a recording. */
    fun finish() { drain(100_000); half?.let(out); half = null }

    private fun drain(wait: Long) {
        while (true) {
            val o = codec.dequeueOutputBuffer(info, wait)
            if (o < 0) { if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return else continue }
            val packet = ByteArray(info.size).also { codec.getOutputBuffer(o)!!.position(info.offset).let { b -> (b as ByteBuffer).get(it) } }
            codec.releaseOutputBuffer(o, false)
            if (info.flags and MediaCodec.BUFFER_FLAG_CODEC_CONFIG == 0 && packet.isNotEmpty()) pack(packet)
        }
    }

    private fun pack(p: ByteArray) {
        val first = half
        if (first == null) { half = p; return }
        half = null
        val both = OpusPack.pair(first, p)
        if (both != null) out(both) else { out(first); half = p }
    }

    fun close() = codec.release()

    companion object {
        const val RATE = 48_000
        const val FRAME = RATE / 50
        val available by lazy { Build.VERSION.SDK_INT >= 29 && MediaCodecList(MediaCodecList.REGULAR_CODECS).codecInfos.any { c -> c.isEncoder && c.supportedTypes.any { it.equals(MediaFormat.MIMETYPE_AUDIO_OPUS, true) } } }
    }
}

class VoiceDecoder {
    private val codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_OPUS)
    private val info = MediaCodec.BufferInfo()
    private var n = 0L
    init {
        fun le(size: Int) = ByteBuffer.allocate(size).order(ByteOrder.LITTLE_ENDIAN)
        val skip = 312
        val head = le(19).put("OpusHead".toByteArray()).put(1).put(1).putShort(skip.toShort()).putInt(VoiceEncoder.RATE).putShort(0).put(0)
        val native = { v: Long -> ByteBuffer.allocate(8).order(ByteOrder.nativeOrder()).putLong(v).apply { flip() } }
        codec.configure(MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_OPUS, VoiceEncoder.RATE, 1).apply {
            setByteBuffer("csd-0", head.apply { flip() }); setByteBuffer("csd-1", native(skip * 1_000_000_000L / VoiceEncoder.RATE)); setByteBuffer("csd-2", native(80_000_000))
        }, null, null, 0)
        codec.start()
    }

    /** Samples ready after this packet. Usually those of the packet itself. */
    fun decode(packet: ByteArray): ShortArray {
        val i = codec.dequeueInputBuffer(20_000)
        if (i < 0) return ShortArray(0)
        codec.getInputBuffer(i)!!.put(packet)
        codec.queueInputBuffer(i, 0, packet.size, n++ * 40_000, 0)
        var all = ShortArray(0); var wait = 15_000L
        while (true) {
            val o = codec.dequeueOutputBuffer(info, wait)
            if (o == MediaCodec.INFO_TRY_AGAIN_LATER) return all
            if (o < 0) continue
            val b = codec.getOutputBuffer(o)!!.order(ByteOrder.nativeOrder()); b.position(info.offset); b.limit(info.offset + info.size)
            all += ShortArray(info.size / 2).also { b.asShortBuffer().get(it) }
            codec.releaseOutputBuffer(o, false); wait = 0
        }
    }

    fun close() = codec.release()
}

/** The microphone and speaker of one call. */
class CallAudio(private val ctx: Context, private val send: (ByteArray) -> Unit) {
    @Volatile private var on = false
    @Volatile var muted = false
    /** Set while the call cannot carry voice, so nothing is recorded. */
    @Volatile var paused = false
    private val buffer = JitterBuffer()
    private val manager = ctx.getSystemService(AudioManager::class.java)
    private var threads = emptyList<Thread>()
    /** Called if this phone's sound system refuses to start. */
    var failed: () -> Unit = {}

    fun start(speaker: Boolean) {
        if (on) return
        on = true
        // Changing the phone's sound path can take seconds, and messages must keep moving meanwhile
        path.execute { manager.mode = AudioManager.MODE_IN_COMMUNICATION; choose(speaker) }
        threads = listOf(thread(name = "call-mic") { guarded(::record) }, thread(name = "call-ear") { guarded(::playAll) })
    }

    fun stop() {
        if (!on) return
        on = false
        val old = threads
        path.execute {
            old.forEach { it.join(500) }
            if (Build.VERSION.SDK_INT >= 31) manager.clearCommunicationDevice() else loud(false)
            manager.mode = AudioManager.MODE_NORMAL
        }
    }

    fun play(packet: ByteArray, seq: Long) = buffer.put(seq, packet)

    /** Without the loudspeaker, a headset is preferred to the earpiece. */
    fun route(speaker: Boolean) = path.execute { if (on) choose(speaker) }
    private fun choose(speaker: Boolean) {
        if (Build.VERSION.SDK_INT < 31) return loud(speaker)
        val all = manager.availableCommunicationDevices
        val order = if (speaker) listOf(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER) else listOf(AudioDeviceInfo.TYPE_BLE_HEADSET, AudioDeviceInfo.TYPE_BLUETOOTH_SCO, AudioDeviceInfo.TYPE_WIRED_HEADSET, AudioDeviceInfo.TYPE_WIRED_HEADPHONES, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_BUILTIN_EARPIECE)
        order.firstNotNullOfOrNull { t -> all.firstOrNull { it.type == t } }?.let(manager::setCommunicationDevice)
    }

    @Suppress("DEPRECATION") private fun loud(on: Boolean) { manager.isSpeakerphoneOn = on }

    private fun guarded(work: () -> Unit) {
        Process.setThreadPriority(Process.THREAD_PRIORITY_URGENT_AUDIO)
        try { work() } catch (e: Exception) { if (on) { android.util.Log.w("lockdown", "call audio", e); failed() } }
    }

    @SuppressLint("MissingPermission") // The call screen asks before a call starts
    private fun record() {
        val size = AudioRecord.getMinBufferSize(VoiceEncoder.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT).coerceAtLeast(VoiceEncoder.FRAME * 8)
        val mic = AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, VoiceEncoder.RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, size)
        val effects = listOfNotNull(if (AcousticEchoCanceler.isAvailable()) AcousticEchoCanceler.create(mic.audioSessionId) else null, if (NoiseSuppressor.isAvailable()) NoiseSuppressor.create(mic.audioSessionId) else null)
        var encoder: VoiceEncoder? = null
        try {
            check(mic.state == AudioRecord.STATE_INITIALIZED) { "no microphone" }
            effects.forEach { it.enabled = true }
            encoder = VoiceEncoder { if (!paused) send(it) }
            val pcm = ShortArray(VoiceEncoder.FRAME)
            var recording = false
            while (on) {
                if (paused) { if (recording) { mic.stop(); recording = false }; Thread.sleep(50); continue }
                if (!recording) { mic.startRecording(); recording = true }
                var n = 0
                while (n < pcm.size && on) { val r = mic.read(pcm, n, pcm.size - n); check(r >= 0) { "microphone error $r" }; n += r }
                if (muted) pcm.fill(0)
                if (n == pcm.size) encoder.encode(pcm)
            }
        } finally { effects.forEach { it.release() }; encoder?.close(); mic.release() }
    }

    private fun playAll() {
        val size = AudioTrack.getMinBufferSize(VoiceEncoder.RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val track = AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_VOICE_COMMUNICATION).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(VoiceEncoder.RATE).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).setEncoding(AudioFormat.ENCODING_PCM_16BIT).build())
            .setBufferSizeInBytes(size).setTransferMode(AudioTrack.MODE_STREAM).build()
        var decoder: VoiceDecoder? = null
        try {
            decoder = VoiceDecoder()
            track.play()
            var last = ShortArray(0); val silence = ShortArray(VoiceEncoder.FRAME)
            while (on) {
                val n = buffer.next()
                val pcm = when (n.kind) {
                    JitterBuffer.Kind.PLAY -> decoder.decode(n.packet!!).also { last = it }
                    // One lost packet is covered by a fading repeat of the one before it
                    JitterBuffer.Kind.LOST -> ShortArray(last.size) { (last[it] * (last.size - it) / last.size / 2).toShort() }.also { last = ShortArray(0) }
                    JitterBuffer.Kind.WAIT -> silence
                }
                if (track.write(if (pcm.isEmpty()) silence else pcm, 0, if (pcm.isEmpty()) silence.size else pcm.size) < 0) error("speaker error")
            }
        } finally { decoder?.close(); track.release() }
    }

    /** One thread for all calls, so the end of one never undoes the start of the next. */
    private companion object { val path: java.util.concurrent.ExecutorService = java.util.concurrent.Executors.newSingleThreadExecutor { thread(start = false, name = "call-path", isDaemon = true) { it.run() } } }
}
