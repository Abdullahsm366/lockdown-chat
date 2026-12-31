package chat.lockdown.links.radio

import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.util.Log
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import chat.lockdown.links.*
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.random.Random

/**
 * One technology on two phones or emulators at the same time. tools/two-phones.sh runs it on both.
 * Arguments: way, seconds, and for the hotspot the role (open, or a network name and password to join), for SMS the number.
 */
@RunWith(AndroidJUnit4::class)
class TwoPhonesTest {
    private val app = InstrumentationRegistry.getInstrumentation().targetContext
    private val args = InstrumentationRegistry.getArguments()
    private val loop = HandlerLoop(Handler(HandlerThread("links").apply { start() }.looper))
    private val got = CopyOnWriteArrayList<ByteArray>(); private val sent = CopyOnWriteArrayList<Boolean>()
    private fun say(s: String) { Log.i("LINKS", s); println(s) }
    private val big = Random(7).nextBytes(100_000)
    private fun wrong(f: ByteArray): String { val i = big.indices.firstOrNull { it >= f.size || f[it] != big[it] } ?: return ""
        val at = (0..big.size - 16).firstOrNull { j -> (0 until 16).all { i + it < f.size && f[i + it] == big[j + it] } }
        return ", WRONG from $i, there is what belongs at $at, ${big.indices.count { it < f.size && f[it] != big[it] }} differ" }
    private val hub = StreamHub(loop, { p ->
        say("connected over ${p.via}, ${if (p.weCalled) "we called" else "they called"}")
        p.send(big) { ok -> say("sent: $ok"); sent += ok }
        object : PipeEvents { override fun onFrame(frame: ByteArray) { say("received ${frame.size} bytes${wrong(frame)}"); got += frame }; override fun onClosed() { say("closed") } }
    })

    @Test fun meet() {
        val way = args.getString("way"); assumeTrue(way != null)
        val seconds = args.getString("seconds")?.toInt() ?: 180
        var last = CarrierState.OFF
        lateinit var c: Carrier
        val changed = { if (c.state != last) { last = c.state; say("$way: $last") }; Unit }
        c = when (way) {
            Via.LAN -> LanCarrier(app, loop, hub, changed)
            Via.HOTSPOT -> HotspotCarrier(app, loop, hub) { changed(); (c as HotspotCarrier).opened?.let { say("network ${it.name} ${it.password}") } }
            Via.WIFI_DIRECT -> WifiDirectCarrier(app, loop, hub, changed)
            Via.WIFI_AWARE -> WifiAwareCarrier(app, loop, hub, changed)
            Via.BT_CLASSIC -> ClassicCarrier(app, loop, hub, changed)
            Via.BT_LONG_RANGE -> LongRangeCarrier(app, loop, hub, if (args.getString("phy") == "1m") android.bluetooth.BluetoothDevice.PHY_LE_1M else android.bluetooth.BluetoothDevice.PHY_LE_CODED, changed)
            else -> throw IllegalArgumentException(way)
        }
        say("Android ${Build.VERSION.SDK_INT}, $way supported: ${c.supported()}")
        loop.post { val n = args.getString("network"); if (c is HotspotCarrier && n != null) c.join(HotspotCarrier.Wifi(n, args.getString("password")!!)) else c.start(); changed() }
        val end = System.currentTimeMillis() + seconds * 1000
        (c as? ClassicCarrier)?.let(::visible)
        var next = 0L
        while (System.currentTimeMillis() < end && (got.isEmpty() || sent.isEmpty())) {
            Thread.sleep(200)
            // The person starts this search and taps a name. Only one side does it here.
            if (c is ClassicCarrier && args.getString("search") != null && System.currentTimeMillis() > next) { next = System.currentTimeMillis() + 20_000; loop.post { if (hub.connected(way) == 0) { say("seen: ${c.seen}"); c.seen.keys.toList().forEach(c::call); if (c.seen.isEmpty()) c.search() } } }
        }
        Thread.sleep(4000) // the other side may still wait for its confirmation
        loop.post { c.stop() }; Thread.sleep(1500); say("$way after stop: ${c.state}")
        assertTrue("nothing arrived over $way, state $last", got.any { it.contentEquals(big) } && true in sent)
    }

    /** What the person allows in Android's own question, without the question. Needs am instrument --no-hidden-api-checks. */
    private fun visible(c: ClassicCarrier) {
        val ui = InstrumentationRegistry.getInstrumentation().uiAutomation
        ui.adoptShellPermissionIdentity()
        val a = app.getSystemService(android.bluetooth.BluetoothManager::class.java).adapter
        say("visible: " + try { android.bluetooth.BluetoothAdapter::class.java.getMethod("setScanMode", Int::class.java).invoke(a, 23) } catch (e: Exception) { e.cause ?: e })
        ui.dropShellPermissionIdentity()
    }

    @Test fun sms() {
        val number = args.getString("number"); assumeTrue(number != null)
        val packets = CopyOnWriteArrayList<ByteArray>(); val done = CopyOnWriteArrayList<Boolean>()
        val r = SmsRadio(app, loop, number!!) { say("SMS with ${it.size} bytes"); packets += it }
        val mine = Random(9).nextBytes(r.mtu)
        loop.post { r.start() }; Thread.sleep(5000)
        val end = System.currentTimeMillis() + 120_000
        while (System.currentTimeMillis() < end && (packets.isEmpty() || true !in done)) { loop.post { r.send(mine) { say("SMS sent: $it"); done += it } }; Thread.sleep(15_000) }
        loop.post { r.stop() }
        assertTrue("sent $done, received ${packets.size}", true in done && packets.any { it.contentEquals(mine) })
    }

    /** What this phone's microphone and speaker do with the sound modem. On an emulator only that nothing breaks. */
    @Test fun sound() {
        assumeTrue(args.getString("sound") != null)
        val done = CopyOnWriteArrayList<Boolean>(); var failed = false
        val r = SoundRadio(loop, SoundModem(SoundModem.Profile.AUDIBLE), Via.SOUND) { failed = true }
        say("sound started: ${r.start()}")
        loop.post { r.send(ByteArray(60) { it.toByte() }) { done += it } }
        repeat(150) { if (done.isEmpty()) Thread.sleep(200) }
        r.stop(); say("sound sent: $done, failed: $failed"); assertTrue(true in done && !failed)
    }
}
