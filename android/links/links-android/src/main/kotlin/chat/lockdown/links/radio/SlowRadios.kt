package chat.lockdown.links.radio

import android.Manifest
import android.annotation.SuppressLint
import android.app.PendingIntent
import android.bluetooth.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.hardware.usb.*
import android.media.*
import android.os.Build
import android.telephony.SmsManager
import chat.lockdown.links.*
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.util.UUID
import java.util.concurrent.LinkedBlockingQueue
import kotlin.concurrent.thread
import kotlin.math.abs

/**
 * Sound as a radio. With [SoundModem] through the air to phones in the room, and with [Afsk] into a two-way radio.
 * Put the media volume up. It needs the RECORD_AUDIO permission.
 */
class SoundRadio(private val loop: Loop, private val modem: Modem, override val via: String, private val failed: () -> Unit = {}) : PacketRadio {
    var onPacket: (ByteArray) -> Unit = {}
    override val mtu = modem.mtu
    override fun airMs(bytes: Int) = modem.airMs(bytes)
    @Volatile private var up = false
    @Volatile private var playing = false
    @Volatile private var loudAt = 0L
    private val out = LinkedBlockingQueue<Pair<ByteArray, (Boolean) -> Unit>>()

    @SuppressLint("MissingPermission") // the app asks before it calls start
    fun start(): Boolean {
        if (up) return true
        val rate = modem.sampleRate
        val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT)
        if (min <= 0) return false
        // the voice sources remove everything that is not speech
        val rec = try { AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_FLOAT, maxOf(min, rate * 4)) } catch (_: IllegalArgumentException) { return false } catch (_: SecurityException) { return false }
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); return false }
        up = true
        thread(name = "links-hear", isDaemon = true) { hear(rec) }
        thread(name = "links-play", isDaemon = true) { play() }
        return true
    }
    fun stop() { up = false; out.offer(ByteArray(0) to {}) }

    private fun hear(rec: AudioRecord) {
        val b = FloatArray(modem.sampleRate / 25)
        var quiet = 0.01f
        try {
            rec.startRecording()
            while (up) {
                val n = rec.read(b, 0, b.size, AudioRecord.READ_BLOCKING)
                if (n < 0) { if (up) loop.post(failed); return }
                if (playing) { b.fill(0f); modem.decode(b, n) {}; continue }
                var level = 0f
                for (i in 0 until n) level += abs(b[i])
                level /= n
                quiet = minOf(quiet * 1.002f + 1e-6f, level + 1e-6f)
                if (level > quiet * 6) loudAt = System.nanoTime()
                modem.decode(b, n) { p -> loop.post { if (up) onPacket(p) } }
            }
        } catch (_: IllegalStateException) { if (up) loop.post(failed) } finally { up = false; rec.release() }
    }

    override fun send(packet: ByteArray, done: (Boolean) -> Unit) { if (up) out += packet to done else loop.later(1000) { done(false) } }

    private fun play() {
        while (up) {
            val (p, done) = out.take()
            if (p.isEmpty()) continue
            // wait while someone else is sending, but not for ever in a noisy room
            val until = System.nanoTime() + 8_000_000_000L
            while (up && System.nanoTime() - loudAt < 300_000_000L && System.nanoTime() < until) Thread.sleep(50)
            val ok = up && sound(modem.encode(p))
            loop.post { done(ok) }
        }
        while (true) { val (_, done) = out.poll() ?: break; loop.post { done(false) } }
    }

    private fun sound(s: FloatArray): Boolean {
        val t = try {
            AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_UNKNOWN).build())
                .setAudioFormat(AudioFormat.Builder().setSampleRate(modem.sampleRate).setEncoding(AudioFormat.ENCODING_PCM_FLOAT).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC).setBufferSizeInBytes(s.size * 4).build()
        } catch (_: UnsupportedOperationException) { return false }
        try {
            if (t.write(s, 0, s.size, AudioTrack.WRITE_BLOCKING) != s.size) return false
            playing = true
            t.play()
            val end = System.nanoTime() + (s.size * 1000L / modem.sampleRate + 1000) * 1_000_000
            while (up && t.playbackHeadPosition < s.size && System.nanoTime() < end) Thread.sleep(10)
            Thread.sleep(120) // what is still on its way to the speaker
            return true
        } catch (_: IllegalStateException) { return false } finally { playing = false; t.release() }
    }
}

/** A two-way line of bytes to an attached or paired device. */
interface Line : Closeable { val input: InputStream; val output: OutputStream; val usb: Boolean get() = false }

object Lines {
    fun tcp(host: String, port: Int): Line = Socket().run {
        connect(InetSocketAddress(host, port), 8000); tcpNoDelay = true
        val s = this
        object : Line { override val input = s.getInputStream(); override val output = s.getOutputStream(); override fun close() = s.close() }
    }

    /** A paired radio modem with a Bluetooth serial port. */
    @SuppressLint("MissingPermission")
    fun bluetoothSerial(d: BluetoothDevice): Line {
        val s = d.createRfcommSocketToServiceRecord(UUID.fromString("00001101-0000-1000-8000-00805F9B34FB"))
        try { s.connect() } catch (e: IOException) { s.close(); throw e }
        return object : Line { override val input = s.inputStream; override val output = s.outputStream; override fun close() = s.close() }
    }

    /** A USB serial port: standard CDC-ACM devices and the CP210x chip, which cover most LoRa boards. */
    fun usbSerial(m: UsbManager, d: UsbDevice, baud: Int = 115200): Line? = UsbSerial.open(m, d, baud)
}

private class UsbSerial(private val c: UsbDeviceConnection, private val ports: List<UsbInterface>, private val inEnd: UsbEndpoint, private val outEnd: UsbEndpoint) : Line {
    override val usb = true
    @Volatile private var up = true
    override val input = object : InputStream() {
        private val b = ByteArray(maxOf(512, inEnd.maxPacketSize)); private var at = 0; private var n = 0
        override fun read(): Int { val x = ByteArray(1); return if (read(x, 0, 1) < 0) -1 else x[0].toInt() and 0xff }
        override fun read(x: ByteArray, off: Int, len: Int): Int {
            while (at == n) { if (!up) return -1; at = 0; val t = System.nanoTime(); n = c.bulkTransfer(inEnd, b, b.size, 500).coerceAtLeast(0); if (n == 0 && System.nanoTime() - t < 5_000_000) { if (c.serial == null && c.fileDescriptor < 0) return -1; Thread.sleep(20) } }
            val k = minOf(len, n - at); System.arraycopy(b, at, x, off, k); at += k; return k
        }
    }
    override val output = object : OutputStream() {
        override fun write(b: Int) = write(byteArrayOf(b.toByte()), 0, 1)
        override fun write(b: ByteArray, off: Int, len: Int) { var o = off; while (o < off + len) { val n = c.bulkTransfer(outEnd, b, o, off + len - o, 2000); if (n <= 0) throw IOException("usb"); o += n } }
    }
    override fun close() { up = false; ports.forEach(c::releaseInterface); c.close() }

    companion object {
        private const val CP210X = 0x10C4
        fun open(m: UsbManager, d: UsbDevice, baud: Int): Line? {
            val all = (0 until d.interfaceCount).map(d::getInterface)
            fun ends(i: UsbInterface) = (0 until i.endpointCount).map(i::getEndpoint).filter { it.type == UsbConstants.USB_ENDPOINT_XFER_BULK }.let { l -> l.firstOrNull { it.direction == UsbConstants.USB_DIR_IN } to l.firstOrNull { it.direction == UsbConstants.USB_DIR_OUT } }
            val cp = d.vendorId == CP210X
            val data = all.firstOrNull { (cp || it.interfaceClass == UsbConstants.USB_CLASS_CDC_DATA) && ends(it).let { e -> e.first != null && e.second != null } } ?: return null
            val control = if (cp) null else all.firstOrNull { it.interfaceClass == UsbConstants.USB_CLASS_COMM }
            val c = m.openDevice(d) ?: return null
            val ports = listOfNotNull(control, data)
            if (!ports.all { c.claimInterface(it, true) }) { c.close(); return null }
            val speed = ByteArray(4) { (baud ushr (8 * it)).toByte() }
            fun ctl(type: Int, req: Int, value: Int, index: Int, b: ByteArray? = null) = c.controlTransfer(type, req, value, index, b, b?.size ?: 0, 1000)
            if (cp) { ctl(0x41, 0x00, 1, data.id); ctl(0x41, 0x1E, 0, data.id, speed); ctl(0x41, 0x03, 0x0800, data.id); ctl(0x41, 0x07, 0x0303, data.id) }
            else { val i = control?.id ?: 0; ctl(0x21, 0x20, 0, i, speed + byteArrayOf(0, 0, 8)); ctl(0x21, 0x22, 3, i) }
            val (a, b) = ends(data)
            return UsbSerial(c, ports, a!!, b!!)
        }
    }
}

/** Runs a [Line]: reads on its own thread, writes on another, and reports the end once, on the loop. */
class LineRunner(private val loop: Loop, private val open: () -> Line?, private val opened: () -> Unit, private val input: (ByteArray, Int) -> Unit, private val ended: () -> Unit) {
    private val out = LinkedBlockingQueue<ByteArray>()
    @Volatile private var line: Line? = null
    @Volatile private var up = true
    fun start() = thread(name = "links-line", isDaemon = true) {
        val l = try { open() } catch (_: IOException) { null } catch (_: SecurityException) { null }
        if (l != null && up) {
            line = l
            loop.post { if (up) opened() }
            thread(name = "links-line-out", isDaemon = true) { try { while (true) { val b = out.take(); if (b.isEmpty()) break; l.output.write(b); l.output.flush() } } catch (_: IOException) { l.close() } }
            val b = ByteArray(1024)
            try { while (true) { val n = l.input.read(b); if (n < 0) break; val c = b.copyOf(n); loop.post { if (up) input(c, n) } } } catch (_: IOException) {}
        }
        try { l?.close() } catch (_: IOException) {}
        out += ByteArray(0)
        loop.post { if (up) { up = false; ended() } }
    }
    fun write(b: ByteArray) { if (up && b.isNotEmpty()) out += b }
    fun stop() { up = false; out += ByteArray(0); thread(isDaemon = true) { try { line?.close() } catch (_: IOException) {} } }
}

/** A Meshtastic LoRa radio over USB or the network. For Bluetooth see [MeshtasticBluetooth]. */
class MeshtasticLine(loop: Loop, open: () -> Line?, changed: () -> Unit, ended: () -> Unit) {
    private val frames = MeshtasticStream { radio.onFromRadio(it) }
    private val runner: LineRunner = LineRunner(loop, open, { begin() }, { b, n -> frames.input(b, n) }, { radio.stop(); ended() })
    val radio: Meshtastic = Meshtastic(loop, { runner.write(MeshtasticStream.wrap(it)) }, changed)
    private fun begin() { runner.write(MeshtasticStream.WAKE); radio.start() }
    fun start() { runner.start() }
    fun stop() { radio.stop(); runner.stop() }
}

/** A Meshtastic LoRa radio over Bluetooth. Android asks for its PIN the first time. */
@SuppressLint("MissingPermission") // the app holds the Bluetooth permissions already
class MeshtasticBluetooth(private val ctx: Context, private val loop: HandlerLoop, private val device: BluetoothDevice, changed: () -> Unit, private val ended: () -> Unit) {
    private val toRadio = ArrayDeque<ByteArray>()
    private var gatt: BluetoothGatt? = null
    private var service: BluetoothGattService? = null
    private var busy = true
    private var pull = false
    private var over = false
    val radio: Meshtastic = Meshtastic(loop, { toRadio += it; next() }, changed)

    fun start() { gatt = device.connectGatt(ctx, false, cb, BluetoothDevice.TRANSPORT_LE, BluetoothDevice.PHY_LE_1M_MASK, loop.handler); if (gatt == null) finish() }
    fun stop() { if (!over) { over = true; radio.stop(); gatt?.disconnect(); gatt?.close() } }
    private fun finish() { if (!over) { stop(); ended() } }

    private fun char(id: String) = service?.getCharacteristic(UUID.fromString(id))

    /** One operation at a time: first what we send, then empty the radio's outbox. */
    @Suppress("DEPRECATION")
    private fun next() {
        val g = gatt ?: return
        if (busy || over) return
        val b = toRadio.removeFirstOrNull()
        if (b != null) {
            val c = char(Meshtastic.TO_RADIO) ?: return finish()
            busy = true; pull = true
            val ok = if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, b, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
                else { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; c.value = b; g.writeCharacteristic(c) }
            if (!ok) finish()
        } else if (pull) { busy = true; if (!g.readCharacteristic(char(Meshtastic.FROM_RADIO) ?: return finish())) finish() }
    }

    private val cb = object : BluetoothGattCallback() {
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, s: Int) { if (s == BluetoothProfile.STATE_CONNECTED) { if (!g.requestMtu(512)) finish() } else finish() }
        override fun onMtuChanged(g: BluetoothGatt, mtu: Int, status: Int) { if (service == null && !g.discoverServices()) finish() }
        @Suppress("DEPRECATION")
        override fun onServicesDiscovered(g: BluetoothGatt, status: Int) {
            service = g.getService(UUID.fromString(Meshtastic.SERVICE))
            val n = char(Meshtastic.FROM_NUM) ?: return finish()
            val d = n.getDescriptor(UUID.fromString("00002902-0000-1000-8000-00805f9b34fb"))
            if (d == null || !g.setCharacteristicNotification(n, true)) return finish()
            val v = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
            if (!(if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS else { d.value = v; g.writeDescriptor(d) })) finish()
        }
        override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) { if (status != BluetoothGatt.GATT_SUCCESS) return finish(); busy = false; radio.start() }
        override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { if (status != BluetoothGatt.GATT_SUCCESS) return finish(); busy = false; next() }
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray, status: Int) = read(value, status)
        @Deprecated("before Android 13")
        override fun onCharacteristicRead(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) { @Suppress("DEPRECATION") if (Build.VERSION.SDK_INT < 33) read(c.value ?: ByteArray(0), status) }
        private fun read(v: ByteArray, status: Int) {
            if (status != BluetoothGatt.GATT_SUCCESS) return finish()
            busy = false
            if (v.isEmpty()) pull = false else radio.onFromRadio(v)
            next()
        }
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { pull = true; next() }
        @Deprecated("before Android 13")
        override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) { if (Build.VERSION.SDK_INT < 33) { pull = true; next() } }
    }
}

/** A radio modem that speaks KISS, over Bluetooth serial, USB or the network. */
class KissLine(loop: Loop, call: String, open: () -> Line?, onPacket: (ByteArray) -> Unit, opened: () -> Unit, ended: () -> Unit) {
    private val runner: LineRunner = LineRunner(loop, open, opened, { b, n -> radio.input(b, n) }, ended)
    val radio: KissRadio = KissRadio(loop, Ax25(call), { runner.write(it) }, onPacket)
    fun start() { runner.start() }
    fun stop() = runner.stop()
}

/**
 * Data SMS to one person, for when the mobile network works but the internet does not. Each part is a paid message on
 * most plans, about 11 for one encrypted text, so the app must say so and ask. Some operators block data SMS.
 */
class SmsRadio(private val ctx: Context, private val loop: HandlerLoop, private val number: String, private val onPacket: (ByteArray) -> Unit) : PacketRadio {
    override val via = Via.SMS
    override val mtu = 133
    override fun airMs(bytes: Int) = 4000L
    private var up = false
    private val got = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            android.provider.Telephony.Sms.Intents.getMessagesFromIntent(i)?.forEach { m ->
                if (m?.originatingAddress?.let { android.telephony.PhoneNumberUtils.compare(it, number) } == true) m.userData?.let(onPacket)
            }
        }
    }
    fun permissions() = listOf(Manifest.permission.SEND_SMS, Manifest.permission.RECEIVE_SMS)

    fun start() {
        if (up) return
        up = true
        val f = IntentFilter("android.intent.action.DATA_SMS_RECEIVED").apply { addDataScheme("sms"); addDataAuthority("*", "$PORT") }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(got, f, Manifest.permission.BROADCAST_SMS, loop.handler, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(got, f, Manifest.permission.BROADCAST_SMS, loop.handler)
    }
    fun stop() { if (up) { up = false; ctx.unregisterReceiver(got) } }

    override fun send(packet: ByteArray, done: (Boolean) -> Unit) {
        val action = "${ctx.packageName}.links.SMS_SENT.${System.nanoTime()}"
        var told = false
        fun tell(ok: Boolean) { if (!told) { told = true; done(ok) } }
        val sent = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { ctx.unregisterReceiver(this); tell(resultCode == android.app.Activity.RESULT_OK) } }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(sent, IntentFilter(action), null, loop.handler, Context.RECEIVER_NOT_EXPORTED) else ctx.registerReceiver(sent, IntentFilter(action), null, loop.handler)
        val pi = PendingIntent.getBroadcast(ctx, 0, Intent(action).setPackage(ctx.packageName), PendingIntent.FLAG_ONE_SHOT or PendingIntent.FLAG_IMMUTABLE)
        try {
            @Suppress("DEPRECATION") val m = if (Build.VERSION.SDK_INT >= 31) ctx.getSystemService(SmsManager::class.java) else SmsManager.getDefault()
            m.sendDataMessage(number, null, PORT, packet, pi, null)
        } catch (_: SecurityException) { tell(false) } catch (_: IllegalArgumentException) { tell(false) } catch (_: UnsupportedOperationException) { tell(false) }
        loop.later(60_000) { tell(false) }
    }
    private companion object { const val PORT: Short = 17654 }
}
