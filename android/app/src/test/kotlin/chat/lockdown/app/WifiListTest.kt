package chat.lockdown.app

import android.content.Intent
import android.location.LocationManager
import android.net.wifi.ScanResult
import android.net.wifi.WifiManager
import android.os.Handler
import android.os.Looper
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

/** Android keeps the last networks, and can go on looking for more, while the phone's Wi-Fi is off. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 35], application = android.app.Application::class)
class WifiListTest {
    @Suppress("DEPRECATION")
    @Test fun nothingWhileOff() {
        val c = RuntimeEnvironment.getApplication(); shadowOf(c).grantPermissions(android.Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(c.getSystemService(LocationManager::class.java)).setProviderEnabled(LocationManager.GPS_PROVIDER, true)
        val wifi = c.getSystemService(WifiManager::class.java); wifi.isWifiEnabled = true
        shadowOf(wifi).setScanResults(listOf(ScanResult().apply { SSID = "Home"; BSSID = "02:00:00:00:00:01"; capabilities = "" }))
        fun tell(action: String) { c.sendBroadcast(Intent(action)); shadowOf(Looper.getMainLooper()).idle() }
        val w = WifiScanner(c, Handler(Looper.getMainLooper())) {}
        w.start(); assertEquals(1, w.results.size)
        wifi.isWifiEnabled = false; tell(WifiManager.WIFI_STATE_CHANGED_ACTION); assertEquals("turned off", 0, w.results.size)
        tell(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION); assertEquals("a scan for the location", 0, w.results.size)
        wifi.isWifiEnabled = true; tell(WifiManager.WIFI_STATE_CHANGED_ACTION); assertEquals("on again", 1, w.results.size)
        w.stop(); assertEquals("not looking", 0, w.results.size)
    }
}
