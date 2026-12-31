package chat.lockdown.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.Activity
import android.app.PendingIntent
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.le.*
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.hardware.usb.UsbDevice
import android.hardware.usb.UsbManager
import android.net.wifi.WifiManager
import android.nfc.NfcAdapter
import android.os.Build
import android.os.Handler
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import chat.lockdown.core.*
import chat.lockdown.links.*
import chat.lockdown.links.glue.*
import chat.lockdown.links.radio.*

/** One technology as the screens show it. */
data class Way(val via: String, val state: CarrierState = CarrierState.OFF, val wanted: Boolean = false)
/** A small device that carries text. [ready] once it answers, [noRegion] while its owner has not chosen a country in it. */
data class Attached(val name: String, val how: String, val ready: Boolean = false, val noRegion: Boolean = false)
data class Found(val id: String, val name: String, val rssi: Int, /** How a call to it goes, for classic Bluetooth. */ val call: Call = Call.NONE) { enum class Call { NONE, TRYING, REFUSED, LINKED } }

/** Everything the technology screens need. */
data class LinksView(
    val ways: List<Way> = emptyList(),
    /** Phones that classic Bluetooth sees, while [searching] and after. */ val seen: List<Found> = emptyList(), val searching: Boolean = false,
    val hotspot: CarrierState = CarrierState.OFF, /** The network this phone opened. */ val network: WifiShare? = null, val joining: Boolean = false, val guests: Int = 0,
    val nfc: CarrierState = CarrierState.OFF, val touching: Boolean = false, val touched: Boolean = false,
    /** null: off, false: clear tones, true: nearly silent ones. */ val sound: Boolean? = null, val soundFailed: Boolean = false,
    val lora: Attached? = null, val radio: Attached? = null, val radioFailed: Boolean = false, val found: List<Found> = emptyList(),
    /** Who is connected directly, and over what. Bluetooth Low Energy is not in here. */
    val peers: Map<String, List<String>> = emptyMap(),
    /** Of those, the ones whose app takes calls and files this way. */ val able: Set<String> = emptySet(),
    /** The radios that carry only text and work now. */ val slow: List<String> = emptyList(),
)

/**
 * Every technology besides the home server and normal Bluetooth, in one place. All calls on [handler].
 * Each one is off until its owner turns it on, and the choice is remembered. [reachable]: a faster way to this person is open now.
 * [arrived]: messages or their states changed.
 */
class Links(
    private val ctx: Context, handler: Handler, private val db: Db, private val engine: Engine, private val myCard: () -> Card,
    now: () -> Long, mayJoin: (Card) -> Boolean, private val reachable: (String) -> Boolean, private val arrived: () -> Unit, private val changed: () -> Unit,
) {
    private val loop = HandlerLoop(handler)
    private val fast = FastGlue(engine, db, myCard, loop, now, mayJoin, ::met)
    private val hub = StreamHub(loop, fast, seal = LinkSeal)
    private val hotspot = HotspotCarrier(ctx, loop, hub, changed)
    private val nfc = NfcCarrier(ctx, loop, hub, changed)
    private val classic = ClassicCarrier(ctx, loop, hub, changed)
    /** These run by themselves once they are on. */
    private val background: List<Carrier> = listOfNotNull(
        LanCarrier(ctx, loop, hub, changed),
        if (Build.VERSION.SDK_INT >= 29) WifiDirectCarrier(ctx, loop, hub, changed) else null,
        classic,
        if (Build.VERSION.SDK_INT >= 29) LongRangeCarrier(ctx, loop, hub, changed = changed) else null,
        if (Build.VERSION.SDK_INT >= 29) WifiAwareCarrier(ctx, loop, hub, changed) else null,
    )
    private var on = false
    /** Hidden mode: whatever would show this phone to others nearby stays off, also what is started by hand. */
    var barred = false; private set
    fun bar(yes: Boolean) { if (yes == barred) return; barred = yes; if (yes) stop() else changed() }
    private var joining = false

    // ---- those that run by themselves ----

    /** Phones on one router find each other from the start, as long as this one shows itself, because many homes have a router and no computer. The others wait until they are asked for. */
    private fun wanted(via: String) = db["link.$via"].let { if (via == Via.LAN && it.isNullOrEmpty()) db["lan.auto"] == "1" && db["hidden"] != "1" else it == "1" }
    /** After the person began or stopped to show this phone to others nearby. */
    fun follow() = background.filter { it.via == Via.LAN && db["link.${it.via}"].isNullOrEmpty() }.forEach { c -> if (!wanted(c.via)) c.stop() else if (on && !barred && c.state != CarrierState.ON && c.state != CarrierState.STARTING) c.start(); changed() }
    fun set(via: String, want: Boolean) {
        db["link.$via"] = if (want) "1" else "0"
        background.firstOrNull { it.via == via }?.let { it.stop(); if (want && on && !barred) it.start() }
        changed()
    }

    /** Leaves only [via] on. Null: as on a new phone. Radios and the hotspot that the person started by hand end too. */
    fun only(via: String?) {
        closeHotspot(); soundOff(); if (lora != null || !db["link.lora"].isNullOrEmpty()) dropLora(); if (Via.RADIO in slow || !db["link.radio"].isNullOrEmpty()) dropRadio()
        background.forEach { c -> if (via == null && c.via == Via.LAN) { val was = db["link.${c.via}"]; if (was != "0") { c.stop(); db["link.${c.via}"] = "" } } else if (wanted(c.via) != (c.via == via)) { set(c.via, c.via == via); if (c.via != via) db["link.${c.via}"] = SET_ASIDE } }
    }

    private val switched = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { loop.later(500) { if (on) again() } } }
    /** What could not start while Wi-Fi or Bluetooth was off, or before a permission was given. */
    private fun again() {
        if (barred) return
        background.filter { wanted(it.via) }.forEach { c ->
            val radio = if (c.via.startsWith("bt")) ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled == true else c.via == Via.LAN || ctx.getSystemService(WifiManager::class.java)?.isWifiEnabled == true
            if (!radio) c.stop() else if (c.state != CarrierState.ON && c.state != CarrierState.STARTING) c.start()
        }
        attachSaved(); changed()
    }

    /** With Node.start, which is also called after a permission was given. */
    fun start() {
        if (barred) return
        if (!on) {
            on = true
            val f = IntentFilter(BluetoothAdapter.ACTION_STATE_CHANGED).apply { addAction(WifiManager.WIFI_STATE_CHANGED_ACTION); addAction(UsbManager.ACTION_USB_DEVICE_DETACHED) }
            ContextCompat.registerReceiver(ctx, switched, f, null, loop.handler, ContextCompat.RECEIVER_EXPORTED)
        }
        again()
    }
    fun stop() {
        restore = null
        if (on) { on = false; ctx.unregisterReceiver(switched) }
        find(false); background.forEach { it.stop() }; closeHotspot(); nfc.stop(); slow.keys.toList().forEach(::off)
    }
    /** My name changed, and open connections still carry the old card. */
    fun renew() { if (!on) return; background.forEach { it.stop() }; loop.later(500) { if (on) again() } }

    /** Classic Bluetooth reaches paired phones by itself. Others must be visible, and the person picks one from the list. */
    fun search() { if (!barred) classic.search() }
    fun callPhone(address: String) { if (!barred) classic.call(address) }

    // ---- hotspot and touching phones ----

    fun openHotspot() { if (barred) return; joining = false; hotspot.open(); changed() }
    /** @return false if Android leaves this to the person, in the phone's settings. */
    fun joinHotspot(w: WifiShare): Boolean = barred || hotspot.join(HotspotCarrier.Wifi(w.ssid, w.pass)).also { joining = it && !barred; changed() }
    fun closeHotspot() { joining = false; hotspot.stop(); changed() }

    private var touching = false
    private var touched = false
    private fun met() { val n = fast.peers().values.any { Via.NFC in it }; if (n) touching = true else if (touching) { touching = false; touched = true }; stir() }
    private var stirring = false
    private fun stir() { if (!stirring) { stirring = true; loop.later(150) { stirring = false; arrived() } } }
    fun touch(a: Activity?) { touching = false; if (a != null && !barred) { touched = false; nfc.start(a) } else nfc.stop(); changed() }

    // ---- radios that carry only text ----

    private class Slow(val glue: SlowGlue, val name: String, val how: String, val close: () -> Unit) { var ready = false }
    private val slow = LinkedHashMap<String, Slow>()
    private var lora: Meshtastic? = null
    private var quiet = false
    private var soundFailed = false
    private var radioFailed = false

    private fun off(via: String) { slow.remove(via)?.run { glue.stop(); close() }; if (via == Via.LORA) lora = null; changed() }

    private fun attach(radio: PacketRadio, name: String, how: String, close: () -> Unit): Slow {
        off(radio.via)
        val g = SlowGlue(engine, db, myCard, radio, loop, { p -> db.cards().firstOrNull { it.id.startsWith(p) } }, { id -> reachable(id) || id in peers() }, ::stir)
        return Slow(g, name, how, close).also { slow[radio.via] = it }
    }
    private fun begin(s: Slow) { if (!s.ready) { s.ready = true; s.glue.start() }; changed() }

    // Sound: one microphone, so either through the air or into a two-way radio, and never during a call or a recording

    private var mic = false
    private var restore: (() -> Unit)? = null
    /** Before a call or a recording takes the microphone, and after it gave it back. */
    fun micTaken(taken: Boolean) {
        if (mic == taken) return
        mic = taken
        if (taken) {
            slow[Via.SOUND]?.let { val q = quiet; restore = { sound(q) }; off(Via.SOUND) }
            slow[Via.RADIO]?.takeIf { it.how == CABLE }?.let { val c = it.name; restore = { radioByCable(c) }; off(Via.RADIO) }
        } else { val r = restore; restore = null; loop.later(300) { if (!mic) r?.invoke() } }
    }
    /** Android gives the microphone only to an app on the screen. */
    fun hidden() { restore = null; off(Via.SOUND); if (slow[Via.RADIO]?.how == CABLE) off(Via.RADIO) }

    fun sound(quietly: Boolean) { quiet = quietly; soundFailed = !play(SoundModem(if (quietly) SoundModem.Profile.QUIET else SoundModem.Profile.AUDIBLE), Via.SOUND, ""); changed() }
    fun soundOff() { restore = null; soundFailed = false; off(Via.SOUND) }
    fun radioByCable(call: String) { db["link.call"] = call; radioFailed = !play(Afsk(Ax25(call)), Via.RADIO, call); changed() }
    private fun play(m: Modem, via: String, name: String): Boolean {
        if (mic || barred) return false
        off(Via.SOUND); if (via == Via.RADIO || slow[Via.RADIO]?.how == CABLE) off(Via.RADIO)
        val r = SoundRadio(loop, m, via) { if (via == Via.SOUND) soundFailed = true else radioFailed = true; off(via) }
        if (!r.start()) return false
        val s = attach(r, name, if (via == Via.RADIO) CABLE else "", r::stop)
        r.onPacket = s.glue.link::onPacket
        begin(s)
        return true
    }

    // Devices: remembered, and connected again when they come back

    private var trying = 0
    private fun attachSaved() {
        if (lora == null) db["link.lora"]?.takeIf(String::isNotEmpty)?.let(::openLora)
        if (slow[Via.RADIO] == null) db["link.radio"]?.takeIf(String::isNotEmpty)?.let(::openModem)
    }
    private fun lost(via: String) { off(via); val t = ++trying; loop.later(20_000) { if (on && t == trying) attachSaved() } }

    /** [id]: "bt:address:name", "usb:device name" or "net:host". */
    fun useLora(id: String) { db["link.lora"] = id; openLora(id) }
    fun dropLora() { db["link.lora"] = ""; off(Via.LORA) }
    @SuppressLint("MissingPermission")
    private fun openLora(id: String) {
        if (barred) return
        find(false)
        val (how, rest) = id.split(':', limit = 2)
        val ready = { val r = lora; if (r?.state == Meshtastic.State.READY) slow[Via.LORA]?.let(::begin); changed() }
        if (how == "bt") {
            val d = remote(rest.take(17)) ?: return
            val l = MeshtasticBluetooth(ctx, loop, d, ready) { lost(Via.LORA) }
            keep(l.radio, rest.drop(18), how, l::stop); l.start()
        } else {
            val usb = ctx.getSystemService(UsbManager::class.java)
            val d = if (how == "usb") usb?.deviceList?.values?.firstOrNull { it.deviceName == rest || usbName(it) == rest } ?: return else null
            if (d != null && !usb!!.hasPermission(d)) return askUsb(d) { useLora(id) }
            val l = MeshtasticLine(loop, { if (d != null) Lines.usbSerial(usb!!, d) else address(rest, Meshtastic.TCP_PORT).let { Lines.tcp(it.first, it.second) } }, ready) { lost(Via.LORA) }
            keep(l.radio, rest, how, l::stop); l.start()
        }
    }
    private fun keep(r: Meshtastic, name: String, how: String, stop: () -> Unit) { val s = attach(r, name, how, stop); r.onPacket = s.glue.link::onPacket; lora = r; changed() }
    private fun usbName(d: UsbDevice) = d.productName ?: d.deviceName
    fun usbDevices() = ctx.getSystemService(UsbManager::class.java)?.deviceList?.values.orEmpty().map(::usbName)

    /** [id]: as for LoRa. [call]: the owner's call sign, sent with every packet. */
    fun useModem(id: String, call: String) { db["link.call"] = call; db["link.radio"] = id; openModem(id) }
    fun dropRadio() { restore = null; radioFailed = false; db["link.radio"] = ""; off(Via.RADIO) }
    private fun openModem(id: String) {
        if (barred) return
        val call = db["link.call"].orEmpty()
        if (!Ax25.validCall(call)) return
        val (how, rest) = id.split(':', limit = 2)
        var s: Slow? = null
        val d = if (how == "bt") remote(rest.take(17)) ?: return else null
        val k = KissLine(loop, call, { if (d != null) Lines.bluetoothSerial(d) else address(rest, 8001).let { Lines.tcp(it.first, it.second) } }, { s?.glue?.link?.onPacket(it) }, { s?.let(::begin) }) { lost(Via.RADIO) }
        s = attach(k.radio, if (d != null) rest.drop(18) else rest, how, k::stop)
        k.start(); changed()
    }
    private fun address(t: String, port: Int) = t.substringBeforeLast(':', t) to (t.substringAfterLast(':', "").toIntOrNull()?.takeIf { it in 1..65535 } ?: port)
    private fun remote(a: String): BluetoothDevice? = if (mayBluetooth() && BluetoothAdapter.checkBluetoothAddress(a)) ctx.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled }?.getRemoteDevice(a) else null
    private fun mayBluetooth() = Carrier.bluetoothPermissions().all { ctx.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

    private fun askUsb(d: UsbDevice, then: () -> Unit) {
        val action = "${ctx.packageName}.USB"
        val r = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) { ctx.unregisterReceiver(this); if (ctx.getSystemService(UsbManager::class.java).hasPermission(d)) then() } }
        ContextCompat.registerReceiver(ctx, r, IntentFilter(action), null, loop.handler, ContextCompat.RECEIVER_NOT_EXPORTED)
        ctx.getSystemService(UsbManager::class.java).requestPermission(d, PendingIntent.getBroadcast(ctx, 7, Intent(action).setPackage(ctx.packageName), PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT))
    }

    // Looking for LoRa radios, only while their screen is open

    private val found = LinkedHashMap<String, Found>()
    private var finder: ScanCallback? = null
    @SuppressLint("MissingPermission")
    fun find(want: Boolean) {
        val s = ctx.getSystemService(BluetoothManager::class.java)?.adapter?.takeIf { it.isEnabled && mayBluetooth() }?.bluetoothLeScanner
        if (!want || barred || finder != null) { if (!want) { finder?.let { try { s?.stopScan(it) } catch (_: IllegalStateException) {} }; finder = null; if (found.isNotEmpty()) { found.clear(); changed() } }; return }
        s ?: return
        finder = object : ScanCallback() {
            override fun onScanResult(type: Int, r: ScanResult) { loop.post { if (finder === this) { val n = r.scanRecord?.deviceName ?: r.device.address; val id = "bt:${r.device.address}:$n"; found[id] = Found(id, n, r.rssi); changed() } } }
        }.also { s.startScan(listOf(ScanFilter.Builder().setServiceUuid(ParcelUuid.fromString(Meshtastic.SERVICE)).build()), ScanSettings.Builder().setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY).build(), it) }
    }
    /** Paired devices, for a radio modem. */
    @SuppressLint("MissingPermission")
    fun paired(): List<Found> = if (!mayBluetooth()) emptyList() else ctx.getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().map { Found("bt:${it.address}:${it.name ?: it.address}", it.name ?: it.address, 0) }

    // ---- by hand ----

    val parcel = Parcel(engine, db, myCard)
    /** @return how many messages were new, or -1 for a damaged or foreign file. */
    fun unpack(b: ByteArray): Int = parcel.open(b, BY_HAND).also { stir() }
    val call get() = db["link.call"].orEmpty()

    // ---- for the screens ----

    /** Calls and files without a server. */
    val near: Near get() = fast
    fun able() = fast.able()
    fun drop(id: String) = fast.drop(id)
    fun direct(d: FastGlue.Direct) { fast.direct = d }
    fun peers(): Map<String, List<String>> = fast.peers().entries.associate { it.key.id to it.value }
    fun view(): LinksView {
        val p = peers()
        return LinksView(background.map { c -> Way(c.via, if (wanted(c.via)) radioState(c) else if (c.supported()) CarrierState.OFF else CarrierState.NO_HARDWARE, wanted(c.via)) },
            classic.seen.map { (a, n) -> Found(a, n ?: a, 0, when (a) { in classic.linked -> Found.Call.LINKED; in classic.calling -> Found.Call.TRYING; in classic.refused -> Found.Call.REFUSED; else -> Found.Call.NONE }) }, classic.searching, hotspot.state, hotspot.opened?.let { WifiShare(it.name, it.password, WifiShare.WPA) }, joining, p.values.count { Via.HOTSPOT in it },
            if (!nfc.supported()) CarrierState.NO_HARDWARE else if (NfcAdapter.getDefaultAdapter(ctx)?.isEnabled != true) CarrierState.RADIO_OFF else nfc.state, touching, touched,
            quiet.takeIf { Via.SOUND in slow }, soundFailed, slow[Via.LORA]?.let { Attached(it.name, it.how, it.ready, lora?.state == Meshtastic.State.NO_REGION) }, slow[Via.RADIO]?.let { Attached(it.name, it.how, it.ready) }, radioFailed,
            found.values.sortedByDescending { it.rssi }, p, fast.able(), slow.filter { it.value.ready }.keys.toList())
    }
    private fun radioState(c: Carrier) = if (c.state == CarrierState.OFF || c.state == CarrierState.FAILED) (if (c.via.startsWith("bt")) ctx.getSystemService(BluetoothManager::class.java)?.adapter?.isEnabled else if (c.via == Via.LAN) true else ctx.getSystemService(WifiManager::class.java)?.isWifiEnabled).let { if (it == false) CarrierState.RADIO_OFF else c.state } else c.state

    companion object {
        /** Off because another way was chosen alone, and not turned off by itself. */
        private const val SET_ASIDE = "x"
        const val CABLE = "cable"; const val BY_HAND = "hand"
        /** The permissions a technology needs, for the button that asks. */
        fun permissions(via: String): List<String> = when (via) {
            Via.LAN -> if (Build.VERSION.SDK_INT >= 37) listOf("android.permission.ACCESS_LOCAL_NETWORK") else emptyList()
            Via.WIFI_DIRECT, Via.WIFI_AWARE, Via.HOTSPOT -> Carrier.wifiPermissions()
            Via.BT_CLASSIC, Via.BT_LONG_RANGE, Via.LORA -> Carrier.bluetoothPermissions()
            Via.SOUND, Via.RADIO -> listOf(Manifest.permission.RECORD_AUDIO)
            else -> emptyList()
        }
    }
}
