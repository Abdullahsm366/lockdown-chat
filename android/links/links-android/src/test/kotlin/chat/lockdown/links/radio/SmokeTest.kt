package chat.lockdown.links.radio

import android.app.Activity
import android.content.Context
import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import chat.lockdown.links.*
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.time.Duration

/** Each technology starts and stops on each Android version without a crash. This says nothing about real radios. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [26, 29, 33, 36])
class SmokeTest {
    private val app: android.app.Application = RuntimeEnvironment.getApplication()
    private val loop = HandlerLoop(Handler(Looper.getMainLooper()))
    private val hub = StreamHub(loop, { object : PipeEvents { override fun onFrame(frame: ByteArray) {}; override fun onClosed() {} } })
    private fun all(): List<Carrier> = listOf(LanCarrier(app, loop, hub) {}, HotspotCarrier(app, loop, hub) {}, ClassicCarrier(app, loop, hub) {}, NfcCarrier(app, loop, hub) {}) +
        if (android.os.Build.VERSION.SDK_INT >= 29) listOf(WifiDirectCarrier(app, loop, hub) {}, WifiAwareCarrier(app, loop, hub) {}, LongRangeCarrier(app, loop, hub) {}) else emptyList()

    @Test fun `without permission or parts nothing starts and nothing breaks`() { all().forEach { it.start(); it.stop(); assertEquals(CarrierState.OFF, it.state) } }

    @Test fun `start, run for a while, stop, start again`() {
        val pm = shadowOf(app.packageManager)
        listOf("wifi", "wifi.direct", "wifi.aware", "bluetooth", "bluetooth_le", "nfc", "nfc.hce").forEach { pm.setSystemFeature("android.hardware.$it", true) }
        shadowOf(app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter).setEnabled(true)
        shadowOf(android.nfc.NfcAdapter.getDefaultAdapter(app)).setEnabled(true)
        val problems = ArrayList<String>()
        // Robolectric has no working Wi-Fi Direct or Wi-Fi Aware, so those two are not started here
        all().filter { it.via != Via.WIFI_DIRECT && it.via != Via.WIFI_AWARE }.forEach { c -> try {
            shadowOf(app).grantPermissions(*c.permissions().toTypedArray())
            repeat(2) {
                if (c is NfcCarrier) c.start(Robolectric.buildActivity(Activity::class.java).setup().get()) else c.start()
                shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(90))
                if (it == 0) println("Android ${android.os.Build.VERSION.SDK_INT} ${c.via}: ${c.state}")
                c.stop(); shadowOf(Looper.getMainLooper()).idleFor(Duration.ofSeconds(1))
                assertEquals(CarrierState.OFF, c.state)
            }
        } catch (e: Throwable) { problems += "${c.via}: $e at ${e.stackTrace.take(9).joinToString { "${it.fileName}:${it.lineNumber}" }}" } }
        assertTrue(problems.joinToString("\n"), problems.isEmpty())
    }

    @Test fun `Wi-Fi codes`() {
        val w = HotspotCarrier.Wifi("Android;Share \"1\"", "a:b\\c,d;12")
        val r = HotspotCarrier.Wifi.fromQr(w.qr())!!
        assertEquals(w.name, r.name); assertEquals(w.password, r.password)
        assertNull(HotspotCarrier.Wifi.fromQr("http://x"))
    }

    /** A data message to our port, as the phone's modem hands it over, reaches us only from the chosen number. */
    @Test @Config(sdk = [33, 36]) fun `data SMS arrives`() {
        val body = ByteArray(133) { it.toByte() }; val got = ArrayList<ByteArray>()
        fun arrives(number: String) {
            val n = number + "F"; val udh = byteArrayOf(6, 5, 4, 0x44, 0xF6.toByte(), 0, 0)
            val pdu = byteArrayOf(0, 0x44, number.length.toByte(), 0x91.toByte()) + ByteArray(n.length / 2) { i -> (n[2 * i].digitToInt(16) or (n[2 * i + 1].digitToInt(16) shl 4)).toByte() } +
                byteArrayOf(0, 4, 0x62, 0x21, 3, 0x81.toByte(), 0, 0, 0, 140.toByte()) + udh + body
            app.sendBroadcast(android.content.Intent("android.intent.action.DATA_SMS_RECEIVED", android.net.Uri.parse("sms://localhost:17654")).putExtra("pdus", arrayOf<Any>(pdu)).putExtra("format", "3gpp"), null)
            shadowOf(Looper.getMainLooper()).idle()
        }
        shadowOf(app).grantPermissions(android.Manifest.permission.BROADCAST_SMS)
        val r = SmsRadio(app, loop, "+15555215554") { got += it }
        r.start(); arrives("15555215556"); assertTrue(got.isEmpty()); arrives("15555215554"); assertArrayEquals(body, got.single())
        r.stop(); arrives("15555215554"); assertEquals(1, got.size)
    }
}
