package chat.lockdown.app

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import chat.lockdown.core.*
import java.util.UUID

/** A Bluetooth device as it advertises itself, or a phone running the app. */
data class BleSeen(val key: String, val name: String?, val rssi: Int, val isApp: Boolean, val atMs: Long)

/**
 * Bluetooth Low Energy link. Every phone advertises and scans together. See docs/BLE-LINK.md
 * All state is read and written on [handler] only.
 */
@SuppressLint("MissingPermission") // start is called after Node checks the permissions
class BleMesh(private val ctx: Context, private val handler: Handler, private val host: Host) {
    interface Host {
        fun session(send: (ByteArray, (Boolean) -> Unit) -> Unit, ready: (Card) -> Unit, close: () -> Unit, hosting: Boolean): PeerSession
        fun myId(): String
        fun changed()
        /** A home computer announced itself. Only a hint: nothing in it is signed. */
        fun heard(hint: BleHint, rssi: Int) {}
    }

    private val manager = ctx.getSystemService(BluetoothManager::class.java)
    private val adapter: BluetoothAdapter? = manager?.adapter
    private var server: BluetoothGattServer? = null
    private var tx: BluetoothGattCharacteristic? = null
    private var token = Crypto.randomBytes(8)
    private val channels = LinkedHashSet<Channel>()
    private val retryAt = HashMap<String, Long>()
    private val failures = HashMap<String, Int>()
    private val firstSeen = HashMap<String, Long>()
    private var running = false
    private var wide = false
    private var scanning: Boolean? = null
    var advertiseProblem: Int? = null; private set
    val seen = HashMap<String, BleSeen>()
    private val beacons = BleBeacons()

    fun peers(): List<Card> = channels.filterNot { it.session.isServer }.mapNotNull { it.card }.distinctBy { it.id }
    /** Home servers' computers connected over Bluetooth. */
    fun computers(): List<Card> = channels.filter { it.session.isServer }.mapNotNull { it.card }.distinctBy { it.id }
    fun rssiOf(id: String): Int? = channels.firstOrNull { it.card?.id == id }?.let { c -> seen[c.key]?.rssi }
    fun isPeer(key: String) = channels.any { it.key == key && it.card != null }

    fun start() {
        if (running || adapter?.isEnabled != true) return
        running = true
        token = Crypto.randomBytes(8)
        openServer()
        advertise()
        scan()
        sweep()
    }

    fun stop() {
        if (!running) return
        running = false
        handler.removeCallbacks(sweepTask)
        try { adapter?.bluetoothLeScanner?.stopScan(scanCb) } catch (_: IllegalStateException) {}
        try { adapter?.bluetoothLeAdvertiser?.stopAdvertising(advCb) } catch (_: IllegalStateException) {}
        scanning = null
        channels.toList().forEach { it.drop() }
        server?.close(); server = null
        seen.clear(); firstSeen.clear()
        host.changed()
    }

    /** Radar visible: scan every device. Otherwise only this app, using less power. */
    fun setWide(on: Boolean) { if (wide != on) { wide = on; if (running) scan() } }

    // ---- Advertising and scanning ----

    private fun advertise() {
        val adv = adapter?.bluetoothLeAdvertiser
        if (adv == null) { advertiseProblem = R.string.b_noadv; return }
        val settings = AdvertiseSettings.Builder().setAdvertiseMode(AdvertiseSettings.ADVERTISE_MODE_BALANCED)
            .setTxPowerLevel(AdvertiseSettings.ADVERTISE_TX_POWER_HIGH).setConnectable(true).build()
        val data = AdvertiseData.Builder().addServiceUuid(ParcelUuid(SERVICE)).build()
        // Random token per run. No name or identity is broadcast; the apps exchange them after connecting.
        val reply = AdvertiseData.Builder().addServiceData(ParcelUuid(SERVICE), token).build()
        adv.startAdvertising(settings, data, reply, advCb)
    }

    private val advCb = object : AdvertiseCallback() {
        override fun onStartSuccess(s: AdvertiseSettings) { handler.post { advertiseProblem = null; host.changed() } }
        override fun onStartFailure(code: Int) { handler.post { advertiseProblem = R.string.b_fail; host.changed() } }
    }

    private fun scan() {
        val sc = adapter?.bluetoothLeScanner ?: return
        if (scanning == wide) return
        if (scanning != null) sc.stopScan(scanCb)
        scanning = wide
        val filters = if (wide) emptyList() else listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid(SERVICE)).build(),
            ScanFilter.Builder().setManufacturerData(0xFFFF, byteArrayOf('L'.code.toByte(), 'D'.code.toByte()), byteArrayOf(-1, -1)).build())
        val mode = if (wide) ScanSettings.SCAN_MODE_LOW_LATENCY else ScanSettings.SCAN_MODE_LOW_POWER
        sc.startScan(filters, ScanSettings.Builder().setScanMode(mode).build(), scanCb)
    }

    private val scanCb = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) { handler.post { found(r) } }
        override fun onScanFailed(code: Int) { handler.post { scanning = null } }
    }

    private fun found(r: ScanResult) {
        if (!running) return
        val rec = r.scanRecord
        rec?.getManufacturerSpecificData(0xFFFF)?.let { beacons.accept(it, System.currentTimeMillis()) }?.let { return host.heard(it, r.rssi) }
        val isApp = rec?.serviceUuids?.contains(ParcelUuid(SERVICE)) == true
        val theirs = rec?.getServiceData(ParcelUuid(SERVICE))
        val key = theirs?.takeIf { it.size == 8 }?.let(Bytes::hex) ?: r.device.address
        val now = System.currentTimeMillis()
        // Moving average, so the blip does not jump on the radar
        val smooth = seen[key]?.let { (it.rssi * 3 + r.rssi) / 4 } ?: r.rssi
        seen[key] = BleSeen(key, rec?.deviceName?.take(40), smooth, isApp, now)
        if (!isApp || channels.any { it.key == key } || channels.count { it.gatt != null } >= MAX_OUT || channels.size >= MAX_ALL) return
        if ((retryAt[key] ?: 0) > now) return
        val first = firstSeen.getOrPut(key) { now }
        // The smaller token starts the connection; the other side waits, then tries as a fallback
        val iStart = theirs == null || Bytes.hex(token) < key
        if (!iStart && now - first < 20_000) return
        Channel(key, r.device, false).connect()
    }

    private val sweepTask = Runnable { sweep() }
    private fun sweep() {
        if (!running) return
        val old = System.currentTimeMillis() - 20_000
        seen.values.removeAll { it.atMs < old }
        firstSeen.keys.retainAll { k -> k in seen || channels.any { it.key == k } }
        if (scanning == null) scan()
        host.changed()
        handler.postDelayed(sweepTask, 3000)
    }

    // ---- Channel ----

    private inner class Channel(var key: String, val device: BluetoothDevice, hosting: Boolean) {
        var gatt: BluetoothGatt? = null
        var mtu = 23
        var card: Card? = null
        var open = false
        private var up = true
        private var rx: BluetoothGattCharacteristic? = null
        private val inbox = Reassembler()
        private val out = ArrayDeque<Pair<ByteArray, ((Boolean) -> Unit)?>>()
        private var busy = false
        private val opened = System.currentTimeMillis()
        val session = host.session(::enqueue, ::authenticated, ::drop, hosting)

        fun connect() {
            channels += this
            gatt = device.connectGatt(ctx, false, clientCb, BluetoothDevice.TRANSPORT_LE)
            if (gatt == null) return drop()
            guard()
        }

        /** Whoever does not finish the handshake within 30 seconds is cut off. */
        fun guard() { handler.postDelayed({ if (up && card == null) drop() }, 30_000) }

        private fun authenticated(c: Card) {
            card = c
            renew()
            failures.remove(key)
            // Two connections to one person: keep the one started by the smaller identity, a rule both sides reach
            val same = channels.filter { it.card?.id == c.id }
            if (same.size > 1) {
                val meFirst = host.myId() < c.id
                val keep = same.filter { (it.gatt != null) == meFirst }.maxByOrNull { it.opened } ?: same.maxBy { it.opened }
                same.filter { it !== keep }.forEach { it.drop() }
            }
            host.changed()
        }

        private fun renew() { handler.postDelayed({ if (up) { session.renewGrant(); renew() } }, 30 * 60_000L) }

        fun begin() { if (!open && up) { open = true; session.start() } }
        fun input(b: ByteArray) { inbox.accept(b)?.let { if (up) session.onFrame(it) } }

        private fun enqueue(frame: ByteArray, done: (Boolean) -> Unit) {
            if (!up || out.size > 4000) return done(false)
            val parts = Fragmenter.split(frame, (mtu - 3).coerceAtMost(512))
            parts.forEachIndexed { i, p -> out.addLast(p to if (i == parts.lastIndex) done else null) }
            next()
        }

        private fun next() {
            if (busy || !up) return
            val p = out.firstOrNull()?.first ?: return
            busy = true
            val ok = if (gatt != null) write(gatt!!, p) else indicate(p)
            if (!ok) drop()
        }

        fun sent(ok: Boolean) {
            if (!busy) return
            busy = false
            if (!ok) return drop()
            out.removeFirstOrNull()?.second?.invoke(true)
            next()
        }

        @Suppress("DEPRECATION")
        private fun write(g: BluetoothGatt, p: ByteArray): Boolean {
            val c = rx ?: return false
            return if (Build.VERSION.SDK_INT >= 33) g.writeCharacteristic(c, p, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT) == BluetoothStatusCodes.SUCCESS
            else { c.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT; c.value = p; g.writeCharacteristic(c) }
        }

        @Suppress("DEPRECATION")
        private fun indicate(p: ByteArray): Boolean {
            val s = server ?: return false; val c = tx ?: return false
            return if (Build.VERSION.SDK_INT >= 33) s.notifyCharacteristicChanged(device, c, true, p) == BluetoothStatusCodes.SUCCESS
            else { c.value = p; s.notifyCharacteristicChanged(device, c, true) }
        }

        fun drop() {
            if (!up) return
            up = false
            channels -= this
            session.stop()
            gatt?.let { it.disconnect(); it.close() } ?: server?.cancelConnection(device)
            val waiting = out.mapNotNull { it.second }; out.clear()
            waiting.forEach { it(false) }
            val n = (failures[key] ?: 0) + 1
            failures[key] = n
            retryAt[key] = System.currentTimeMillis() + (5000L shl (n - 1).coerceAtMost(6))
            if (retryAt.size > 500) { retryAt.clear(); failures.clear() }
            host.changed()
        }

        private val clientCb = object : BluetoothGattCallback() {
            private fun on(block: () -> Unit) { handler.post { if (up) block() } }
            override fun onConnectionStateChange(g: BluetoothGatt, status: Int, state: Int) = on {
                if (status != BluetoothGatt.GATT_SUCCESS || state == BluetoothProfile.STATE_DISCONNECTED) drop()
                else if (state == BluetoothProfile.STATE_CONNECTED && !g.requestMtu(517)) drop()
            }
            override fun onMtuChanged(g: BluetoothGatt, m: Int, status: Int) = on {
                if (status == BluetoothGatt.GATT_SUCCESS) mtu = m
                if (rx == null && !g.discoverServices()) drop()
            }
            override fun onServicesDiscovered(g: BluetoothGatt, status: Int) = on {
                val s = g.getService(SERVICE); val t = s?.getCharacteristic(TX); rx = s?.getCharacteristic(RX)
                val d = t?.getDescriptor(CCCD)
                if (rx == null || t == null || d == null || !g.setCharacteristicNotification(t, true) || !enable(g, d)) drop()
            }
            @Suppress("DEPRECATION")
            private fun enable(g: BluetoothGatt, d: BluetoothGattDescriptor): Boolean {
                val v = BluetoothGattDescriptor.ENABLE_INDICATION_VALUE
                return if (Build.VERSION.SDK_INT >= 33) g.writeDescriptor(d, v) == BluetoothStatusCodes.SUCCESS else { d.value = v; g.writeDescriptor(d) }
            }
            override fun onDescriptorWrite(g: BluetoothGatt, d: BluetoothGattDescriptor, status: Int) = on { if (status == BluetoothGatt.GATT_SUCCESS) begin() else drop() }
            override fun onCharacteristicWrite(g: BluetoothGatt, c: BluetoothGattCharacteristic, status: Int) = on { sent(status == BluetoothGatt.GATT_SUCCESS) }
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic, value: ByteArray) { val v = value.copyOf(); on { input(v) } }
            @Deprecated("before Android 13")
            override fun onCharacteristicChanged(g: BluetoothGatt, c: BluetoothGattCharacteristic) {
                if (Build.VERSION.SDK_INT < 33) { @Suppress("DEPRECATION") val v = c.value.copyOf(); on { input(v) } }
            }
        }
    }

    // ---- Hosting side ----

    private fun openServer() {
        val s = manager?.openGattServer(ctx, serverCb) ?: return
        val service = BluetoothGattService(SERVICE, BluetoothGattService.SERVICE_TYPE_PRIMARY)
        service.addCharacteristic(BluetoothGattCharacteristic(RX, BluetoothGattCharacteristic.PROPERTY_WRITE, BluetoothGattCharacteristic.PERMISSION_WRITE))
        val t = BluetoothGattCharacteristic(TX, BluetoothGattCharacteristic.PROPERTY_INDICATE, 0)
        t.addDescriptor(BluetoothGattDescriptor(CCCD, BluetoothGattDescriptor.PERMISSION_READ or BluetoothGattDescriptor.PERMISSION_WRITE))
        service.addCharacteristic(t)
        s.addService(service)
        server = s; tx = t
    }

    private val serverCb = object : BluetoothGattServerCallback() {
        private fun incoming(d: BluetoothDevice) = channels.firstOrNull { it.gatt == null && it.device == d }
        override fun onConnectionStateChange(d: BluetoothDevice, status: Int, state: Int) {
            handler.post { if (state == BluetoothProfile.STATE_DISCONNECTED) incoming(d)?.drop() }
        }
        private fun channel(d: BluetoothDevice): Channel? = incoming(d) ?: if (!running || channels.size >= MAX_ALL) null
            else Channel("in:${d.address}", d, true).also { channels += it; it.guard() }
        override fun onMtuChanged(d: BluetoothDevice, mtu: Int) { handler.post { channel(d)?.mtu = mtu } }
        override fun onDescriptorWriteRequest(d: BluetoothDevice, id: Int, desc: BluetoothGattDescriptor, prep: Boolean, resp: Boolean, off: Int, v: ByteArray) {
            val on = desc.uuid == CCCD && v.contentEquals(BluetoothGattDescriptor.ENABLE_INDICATION_VALUE)
            handler.post {
                val c = if (on) channel(d) else null
                if (resp) server?.sendResponse(d, id, if (c != null || !on) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, null)
                c?.begin()
            }
        }
        override fun onCharacteristicWriteRequest(d: BluetoothDevice, id: Int, c: BluetoothGattCharacteristic, prep: Boolean, resp: Boolean, off: Int, v: ByteArray) {
            val copy = v.copyOf()
            handler.post {
                val ch = incoming(d)
                val ok = ch != null && c.uuid == RX && !prep && off == 0
                if (ok) ch!!.input(copy)
                if (resp) server?.sendResponse(d, id, if (ok) BluetoothGatt.GATT_SUCCESS else BluetoothGatt.GATT_FAILURE, 0, null)
            }
        }
        override fun onNotificationSent(d: BluetoothDevice, status: Int) { handler.post { incoming(d)?.sent(status == BluetoothGatt.GATT_SUCCESS) } }
    }

    companion object {
        val SERVICE: UUID = UUID.fromString("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70001")
        val RX: UUID = UUID.fromString("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70002")
        val TX: UUID = UUID.fromString("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70003")
        private val CCCD: UUID = UUID.fromString("00002902-0000-1000-8000-00805f9b34fb")
        private const val MAX_OUT = 4
        private const val MAX_ALL = 7
    }
}
