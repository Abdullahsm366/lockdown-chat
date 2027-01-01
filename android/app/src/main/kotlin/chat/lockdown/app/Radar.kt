package chat.lockdown.app

import android.Manifest
import android.annotation.SuppressLint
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
import chat.lockdown.core.NearServer

enum class Kind { PERSON, SERVER, WIFI, BLUETOOTH }

/** A radar blip. [name] is what its owner really broadcasts, or null if none. */
data class Blip(val key: String, val kind: Kind, val name: String?, val rssi: Int?, val detail: String, val personId: String? = null, val server: NearServer? = null)


/** Scans nearby networks within Android's limit: four times every two minutes while the app is open. */
class WifiScanner(private val ctx: Context, private val handler: Handler, private val changed: () -> Unit) {
    private val wifi = ctx.getSystemService(WifiManager::class.java)
    var results: List<ScanResult> = emptyList(); private set
    private var on = false
    private val task = object : Runnable {
        override fun run() { if (!on) return; ask(); handler.postDelayed(this, 31_000) }
    }
    private val receiver = object : BroadcastReceiver() { override fun onReceive(c: Context, i: Intent) {
        if (i.action == WifiManager.WIFI_STATE_CHANGED_ACTION && enabled) ask()
        read()
    } }
    /** Whether the phone's Wi-Fi is on. Android can go on scanning for its location while it is off. */
    val enabled get() = wifi?.isWifiEnabled == true

    fun start() {
        if (on) return
        on = true
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION).apply { addAction(WifiManager.WIFI_STATE_CHANGED_ACTION); addAction(LocationManager.PROVIDERS_CHANGED_ACTION) }, null, handler, ContextCompat.RECEIVER_EXPORTED)
        read(); handler.post(task)
    }
    fun stop() { if (on) { on = false; handler.removeCallbacks(task); ctx.unregisterReceiver(receiver); results = emptyList() } }

    @Suppress("DEPRECATION")
    private fun ask() { try { wifi?.startScan() } catch (_: SecurityException) {} }

    @SuppressLint("MissingPermission")
    private fun read() {
        results = if (!enabled || !canScan(ctx)) emptyList() else try { wifi?.scanResults.orEmpty() } catch (_: SecurityException) { emptyList() }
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
