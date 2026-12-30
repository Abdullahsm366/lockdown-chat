package chat.lockdown.app

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Handler
import androidx.core.content.ContextCompat

enum class Kind { PERSON, SERVER, WIFI, BLUETOOTH }

/** A radar blip. [name] is what its owner really broadcasts, or null if none. */
data class Blip(val key: String, val kind: Kind, val name: String?, val rssi: Int?, val detail: String, val personId: String? = null)

enum class Support { READY, PLANNED }
data class Tech(val name: Int, val inPhone: Boolean, val support: Support, val note: Int)

/** Scans nearby networks within Android's limit: four times every two minutes while the app is open. */
class WifiScanner(private val ctx: Context, private val handler: Handler, private val changed: () -> Unit) {
    private val wifi = ctx.getSystemService(WifiManager::class.java)
    var results: List<ScanResult> = emptyList(); private set
    private var on = false
    private val task = object : Runnable {
        override fun run() { if (!on) return; ask(); handler.postDelayed(this, 31_000) }
    }
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) = read() }

    fun start() {
        if (on) return
        on = true
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION), null, handler, ContextCompat.RECEIVER_EXPORTED)
        read(); handler.post(task)
    }
    fun stop() { if (on) { on = false; handler.removeCallbacks(task); ctx.unregisterReceiver(receiver) } }

    @Suppress("DEPRECATION")
    private fun ask() { try { wifi?.startScan() } catch (_: SecurityException) {} }

    @SuppressLint("MissingPermission")
    private fun read() {
        results = if (!canScan(ctx)) emptyList() else try { wifi?.scanResults.orEmpty() } catch (_: SecurityException) { emptyList() }
        changed()
    }

    companion object {
        fun canScan(c: Context) = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED && locationOn(c)
        fun locationOn(c: Context) = c.getSystemService(LocationManager::class.java)?.let {
            if (Build.VERSION.SDK_INT >= 28) it.isLocationEnabled else it.isProviderEnabled(LocationManager.GPS_PROVIDER) || it.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
        } ?: false
    }
}

@Suppress("DEPRECATION")
fun ssidOf(r: ScanResult): String? = (if (Build.VERSION.SDK_INT >= 33) r.wifiSsid?.toString()?.removeSurrounding("\"") else r.SSID)?.ifBlank { null }

/** What the phone has, as the system reports it, against what the app uses today. */
fun technologies(c: Context): List<Tech> {
    val pm = c.packageManager
    fun has(f: String) = pm.hasSystemFeature(f)
    val adv = c.getSystemService(BluetoothManager::class.java)?.adapter?.isMultipleAdvertisementSupported == true
    return listOf(
        Tech(R.string.wifi, has(PackageManager.FEATURE_WIFI), Support.READY, R.string.tn_wifi),
        Tech(R.string.t_ble, has(PackageManager.FEATURE_BLUETOOTH_LE), Support.READY,
            if (adv) R.string.tn_ble else R.string.tn_ble_unsure),
        Tech(R.string.t_cam, has(PackageManager.FEATURE_CAMERA_ANY), Support.READY, R.string.tn_cam),
        Tech(R.string.t_direct, has(PackageManager.FEATURE_WIFI_DIRECT), Support.PLANNED, R.string.tn_direct),
        Tech(R.string.t_aware, has(PackageManager.FEATURE_WIFI_AWARE), Support.PLANNED, R.string.tn_aware),
        Tech(R.string.t_nfc, has(PackageManager.FEATURE_NFC), Support.PLANNED, R.string.tn_nfc),
        Tech(R.string.t_uwb, has("android.hardware.uwb"), Support.PLANNED, R.string.tn_uwb),
        Tech(R.string.t_sms, has(PackageManager.FEATURE_TELEPHONY), Support.PLANNED, R.string.tn_sms),
        Tech(R.string.t_sat, has("android.hardware.telephony.satellite"), Support.PLANNED, R.string.tn_sat),
    )
}
