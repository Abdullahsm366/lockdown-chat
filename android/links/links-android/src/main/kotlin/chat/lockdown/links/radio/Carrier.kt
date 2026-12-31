package chat.lockdown.links.radio

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.SystemClock
import chat.lockdown.links.Loop

enum class CarrierState { OFF, NO_HARDWARE, NO_PERMISSION, /** Wi-Fi, Bluetooth or NFC is switched off in the phone. */ RADIO_OFF, STARTING, ON, FAILED }

/** One technology. Start it after its permissions were granted. Everything runs on one Handler. */
abstract class Carrier(protected val ctx: Context, protected val loop: HandlerLoop, private val changed: () -> Unit) {
    abstract val via: String
    var state = CarrierState.OFF
        protected set(v) { if (field != v) { field = v; changed() } }
    /** The phone has the parts for it. */
    abstract fun supported(): Boolean
    abstract fun permissions(): List<String>
    protected abstract fun begin()
    protected abstract fun end()

    fun start() {
        if (state == CarrierState.ON || state == CarrierState.STARTING) return
        if (!supported()) { state = CarrierState.NO_HARDWARE; return }
        if (!permissions().all(::granted)) { state = CarrierState.NO_PERMISSION; return }
        state = CarrierState.STARTING
        try { begin() } catch (_: SecurityException) { end(); state = CarrierState.NO_PERMISSION } catch (_: IllegalStateException) { end(); state = CarrierState.FAILED }
    }
    fun stop() { if (state == CarrierState.ON || state == CarrierState.STARTING) end(); state = CarrierState.OFF }
    protected val running get() = state == CarrierState.ON || state == CarrierState.STARTING

    protected fun granted(p: String) = ctx.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    protected fun has(feature: String) = ctx.packageManager.hasSystemFeature(feature)

    companion object {
        fun wifiPermissions() = when {
            Build.VERSION.SDK_INT >= 37 -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES, "android.permission.ACCESS_LOCAL_NETWORK")
            Build.VERSION.SDK_INT >= 33 -> listOf(Manifest.permission.NEARBY_WIFI_DEVICES)
            else -> listOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }
        fun bluetoothPermissions() = if (Build.VERSION.SDK_INT >= 31) listOf(Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_ADVERTISE)
            else listOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

class HandlerLoop(val handler: Handler) : Loop {
    override fun now() = SystemClock.elapsedRealtime()
    override fun post(block: () -> Unit) { handler.post(block) }
    override fun later(ms: Long, block: () -> Unit) { handler.postDelayed(block, ms) }
}
