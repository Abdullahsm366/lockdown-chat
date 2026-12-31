package chat.lockdown.links.radio

import android.annotation.SuppressLint
import android.bluetooth.*
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.ParcelUuid
import androidx.annotation.RequiresApi
import chat.lockdown.links.*
import java.io.IOException
import java.util.UUID
import kotlin.concurrent.thread

private fun hexOf(b: ByteArray) = b.joinToString("") { "%02x".format(it) }

/**
 * Classic Bluetooth between Android phones, about ten times as fast as the low energy kind. No pairing is needed, but
 * one phone must be visible: Android shows its own question for that ([visibleRequest]). Paired phones find each other
 * without it. An iPhone does not allow this to apps.
 */
@SuppressLint("MissingPermission") // Carrier.start checked permissions()
class ClassicCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, private val update: () -> Unit) : Carrier(ctx, loop, update) {
    override val via = Via.BT_CLASSIC
    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var server: BluetoothServerSocket? = null
    /** Addresses being called now, those that did not answer the last call, and those connected. For the list of [seen]. */
    val calling = HashSet<String>()
    val refused = HashSet<String>()
    val linked = HashSet<String>()
    private var registered = false
    /** Visible phones, by address, for a list the person taps. */
    val seen = LinkedHashMap<String, String?>()
    var searching = false; private set

    override fun supported() = adapter != null && has(PackageManager.FEATURE_BLUETOOTH)
    override fun permissions() = bluetoothPermissions()
    /** Start with startActivityForResult; the phone is then visible for two minutes. */
    fun visibleRequest() = Intent(BluetoothAdapter.ACTION_REQUEST_DISCOVERABLE).putExtra(BluetoothAdapter.EXTRA_DISCOVERABLE_DURATION, 120)

    private val events = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (!running) return
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    @Suppress("DEPRECATION") val d = if (Build.VERSION.SDK_INT >= 33) i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java) else i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
                    if (d != null && phone(d) && seen.size < 100) { seen[d.address] = d.name; update() }
                }
                BluetoothAdapter.ACTION_DISCOVERY_FINISHED -> { searching = false; update() }
            }
        }
    }
    private fun phone(d: BluetoothDevice) = d.bluetoothClass?.majorDeviceClass == BluetoothClass.Device.Major.PHONE

    override fun begin() {
        val a = adapter!!
        if (!a.isEnabled) { state = CarrierState.RADIO_OFF; return }
        val s = try { a.listenUsingInsecureRfcommWithServiceRecord("Lockdown Chat", SERVICE) } catch (_: IOException) { state = CarrierState.FAILED; return }
        server = s
        val f = IntentFilter().apply { addAction(BluetoothDevice.ACTION_FOUND); addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED) }
        if (Build.VERSION.SDK_INT >= 33) ctx.registerReceiver(events, f, null, loop.handler, Context.RECEIVER_EXPORTED) else ctx.registerReceiver(events, f, null, loop.handler)
        registered = true
        thread(name = "links-rfcomm", isDaemon = true) { try { while (true) s.accept().let { c -> loop.post { if (running && server === s) take(c, false) else c.close() } } } catch (_: IOException) {} }
        state = CarrierState.ON
        paired(s)
    }

    /** Phones the person paired before: try them now and then. */
    private fun paired(s: BluetoothServerSocket) {
        if (!running || server !== s) return
        if (!searching) adapter?.bondedDevices?.filter(::phone)?.take(5)?.forEach { call(it.address) }
        loop.later(5 * 60_000) { paired(s) }
    }

    /** Looks for visible phones for 12 seconds. It slows other Bluetooth traffic, so only on request. */
    fun search() { if (state == CarrierState.ON && !searching) { seen.clear(); refused.clear(); searching = adapter?.startDiscovery() == true; update() } }

    fun call(address: String) {
        if (state != CarrierState.ON || address in linked || hub.connected(via) >= 5) return
        val d = adapter?.getRemoteDevice(address) ?: return
        if (!calling.add(address)) return
        adapter.cancelDiscovery(); refused -= address; update()
        thread(name = "links-rfcomm-call", isDaemon = true) {
            val s = try { d.createInsecureRfcommSocketToServiceRecord(SERVICE) } catch (_: IOException) { null }
            val ok = try { s?.connect(); s != null } catch (_: IOException) { try { s?.close() } catch (_: IOException) {}; false }
            loop.post { calling -= address; if (ok) { if (running) take(s!!, true) else s!!.close() } else if (running) refused += address; update() }
        }
    }

    private fun take(s: BluetoothSocket, weCalled: Boolean) {
        val a = s.remoteDevice.address
        linked += a
        try { hub.adopt(via, s.inputStream, s.outputStream, s, weCalled, 7) { linked -= a } } catch (_: IOException) { linked -= a; s.close() }
    }

    override fun end() {
        if (registered) { ctx.unregisterReceiver(events); registered = false }
        if (searching) adapter?.cancelDiscovery()
        searching = false
        try { server?.close() } catch (_: IOException) {}
        server = null; hub.closeAll(via); seen.clear(); calling.clear(); refused.clear()
    }

    companion object { val SERVICE: UUID = UUID.fromString("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70020") }
}

/**
 * Bluetooth low energy on the "coded" radio mode of Bluetooth 5, which trades speed for distance. Both phones need it.
 * It runs next to the normal Bluetooth link and does not replace it. An iPhone does not offer this mode to apps.
 */
@RequiresApi(29)
@SuppressLint("MissingPermission") // Carrier.start checked permissions()
class LongRangeCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, /** Tests without a long range radio use the normal one. */ private val phy: Int = BluetoothDevice.PHY_LE_CODED, changed: () -> Unit) : Carrier(ctx, loop, changed) {
    override val via = Via.BT_LONG_RANGE
    private val adapter: BluetoothAdapter? = ctx.getSystemService(BluetoothManager::class.java)?.adapter
    private var server: BluetoothServerSocket? = null
    private val calling = HashSet<String>()
    private val firstSeen = HashMap<String, Long>()
    private val retryAt = HashMap<String, Long>()
    /** Signal of phones in range, by token. */
    val seen = HashMap<String, Int>()

    override fun supported() = has(PackageManager.FEATURE_BLUETOOTH_LE) && adapter != null && (!adapter.isEnabled || adapter.isLeCodedPhySupported && adapter.isLeExtendedAdvertisingSupported)
    override fun permissions() = bluetoothPermissions()

    override fun begin() {
        val a = adapter!!
        if (!a.isEnabled) { state = CarrierState.RADIO_OFF; return }
        val s = try { a.listenUsingInsecureL2capChannel() } catch (_: IOException) { state = CarrierState.FAILED; return }
        server = s
        thread(name = "links-l2cap", isDaemon = true) { try { while (true) s.accept().let { c -> loop.post { if (running && server === s) take(c, false) {} else c.close() } } } catch (_: IOException) {} }
        val psm = s.psm
        val p = AdvertisingSetParameters.Builder().setLegacyMode(false).setConnectable(true).setScannable(false)
            .setPrimaryPhy(phy).setSecondaryPhy(phy)
            .setInterval(AdvertisingSetParameters.INTERVAL_MEDIUM).setTxPowerLevel(AdvertisingSetParameters.TX_POWER_HIGH).build()
        val d = AdvertiseData.Builder().addServiceData(ParcelUuid(SERVICE), hub.token + byteArrayOf((psm shr 8).toByte(), psm.toByte())).build()
        a.bluetoothLeAdvertiser?.startAdvertisingSet(p, d, null, null, null, advertised, loop.handler) ?: run { end(); state = CarrierState.FAILED; return }
        val f = listOf(ScanFilter.Builder().setServiceData(ParcelUuid(SERVICE), byteArrayOf(), byteArrayOf()).build())
        a.bluetoothLeScanner?.startScan(f, ScanSettings.Builder().setLegacy(false).setPhy(phy).setScanMode(ScanSettings.SCAN_MODE_BALANCED).build(), scan)
    }

    private val advertised = object : AdvertisingSetCallback() {
        override fun onAdvertisingSetStarted(set: AdvertisingSet?, power: Int, status: Int) {
            if (running) if (status == ADVERTISE_SUCCESS) state = CarrierState.ON else { end(); state = CarrierState.FAILED }
        }
    }

    private val scan = object : ScanCallback() {
        override fun onScanResult(type: Int, r: ScanResult) { loop.post { found(r) } }
        override fun onScanFailed(code: Int) { loop.post { if (running) { end(); state = CarrierState.FAILED } } }
    }

    private fun found(r: ScanResult) {
        val b = r.scanRecord?.getServiceData(ParcelUuid(SERVICE)) ?: return
        if (!running || b.size != 10) return
        val token = b.copyOf(8); val k = hexOf(token); val now = loop.now()
        if (seen.size > 500) { seen.clear(); firstSeen.clear(); retryAt.clear() }
        seen[k] = r.rssi
        if (token.contentEquals(hub.token) || hub.has(via, token) || k in calling || calling.size >= 2 || hub.connected(via) >= 4 || (retryAt[k] ?: 0) > now) return
        if (hexOf(hub.token) > k && now - firstSeen.getOrPut(k) { now } < 25_000) return
        calling += k; retryAt[k] = now + 20_000
        Call(r.device, ((b[8].toInt() and 0xff) shl 8) or (b[9].toInt() and 0xff), k).start()
    }

    /** First a connection in coded mode, then the data channel, which uses the connection that is already there. */
    private inner class Call(private val d: BluetoothDevice, private val psm: Int, private val k: String) : BluetoothGattCallback() {
        private var gatt: BluetoothGatt? = null
        private var over = false
        private var opening = false
        fun start() {
            gatt = d.connectGatt(ctx, false, this, BluetoothDevice.TRANSPORT_LE, if (phy == BluetoothDevice.PHY_LE_CODED) BluetoothDevice.PHY_LE_CODED_MASK else BluetoothDevice.PHY_LE_1M_MASK, loop.handler)
            if (gatt == null) finish()
            loop.later(30_000) { if (k in calling) finish() }
        }
        override fun onConnectionStateChange(g: BluetoothGatt, status: Int, s: Int) {
            if (over) return
            if (s != BluetoothProfile.STATE_CONNECTED) return finish()
            if (opening) return
            opening = true
            g.setPreferredPhy(if (phy == BluetoothDevice.PHY_LE_CODED) BluetoothDevice.PHY_LE_CODED_MASK else BluetoothDevice.PHY_LE_1M_MASK, if (phy == BluetoothDevice.PHY_LE_CODED) BluetoothDevice.PHY_LE_CODED_MASK else BluetoothDevice.PHY_LE_1M_MASK, BluetoothDevice.PHY_OPTION_S8)
            thread(name = "links-l2cap-call", isDaemon = true) {
                val c = try { d.createInsecureL2capChannel(psm) } catch (_: IOException) { null }
                val ok = try { c?.connect(); c != null } catch (_: IOException) { false }
                loop.post { calling -= k; if (ok && running && !over) take(c!!, true, ::finish) else { try { c?.close() } catch (_: IOException) {}; finish() } }
            }
        }
        private fun finish() { if (over) return; over = true; calling -= k; gatt?.disconnect(); gatt?.close() }
    }

    private fun take(s: BluetoothSocket, weCalled: Boolean, ended: () -> Unit) {
        try { hub.adopt(via, s.inputStream, Pieces(s.outputStream), s, weCalled, 6, ended) } catch (_: IOException) { s.close(); ended() }
    }

    override fun end() {
        try { adapter?.bluetoothLeAdvertiser?.stopAdvertisingSet(advertised) } catch (_: IllegalStateException) {}
        try { adapter?.bluetoothLeScanner?.stopScan(scan) } catch (_: IllegalStateException) {}
        try { server?.close() } catch (_: IOException) {}
        server = null; hub.closeAll(via); seen.clear(); firstSeen.clear()
    }

    companion object { val SERVICE: UUID = UUID.fromString("8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70010") }
}

/** Android 35 damages the last bytes of a 65535 byte packet on this channel, which it makes from any longer write. Seen between two emulators. */
private class Pieces(private val o: java.io.OutputStream) : java.io.OutputStream() {
    override fun write(b: Int) = o.write(b)
    override fun write(b: ByteArray, off: Int, len: Int) { var i = off; while (i < off + len) { val n = minOf(4096, off + len - i); o.write(b, i, n); i += n } }
    override fun flush() = o.flush()
}
