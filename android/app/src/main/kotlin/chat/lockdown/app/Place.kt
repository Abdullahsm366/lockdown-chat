package chat.lockdown.app

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import chat.lockdown.core.Need

/** Asks the phone where it is, for one request whose owner pressed the button. Nothing is kept here. */
object Place {
    private const val WAIT_MS = 90_000L
    private var stop: () -> Unit = {}
    /** The person left the form, so nobody waits for an answer. */
    fun stop() = stop.invoke()

    /** Without internet the first answer of the satellites can take over a minute. */
    fun find(c: Context, done: (String?) -> Unit) {
        stop()
        val m = c.getSystemService(LocationManager::class.java)
        val exact = c.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
        if (!exact && c.checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) != PackageManager.PERMISSION_GRANTED) return done(null)
        val ways = m.getProviders(true).filter { it != LocationManager.PASSIVE_PROVIDER && (exact || it != LocationManager.GPS_PROVIDER) }
        fun text(l: Location) = Need.position(l.latitude, l.longitude, if (l.hasAccuracy()) l.accuracy.toDouble() else 1000.0)
        // A minute old at most, and good enough to find a house
        ways.mapNotNull { m.getLastKnownLocation(it) }.filter { SystemClock.elapsedRealtimeNanos() - it.elapsedRealtimeNanos < 60_000_000_000 && it.hasAccuracy() && it.accuracy <= 30 }.minByOrNull { it.accuracy }?.let { return done(text(it)) }
        if (ways.isEmpty()) return done(null)
        val h = Handler(Looper.getMainLooper()); var best: Location? = null; var over = false
        lateinit var l: LocationListener
        fun end() { if (!over) { over = true; m.removeUpdates(l); done(best?.let(::text)) } }
        l = object : LocationListener {
            override fun onLocationChanged(x: Location) {
                if (over) return
                if (best == null) h.postDelayed(::end, 8_000) // a little longer often gives a better one
                if (best.let { it == null || x.accuracy < it.accuracy }) best = x
                if (x.hasAccuracy() && x.accuracy <= 15) end()
            }
            override fun onProviderDisabled(p: String) {}
            override fun onProviderEnabled(p: String) {}
            @Deprecated("Called by old versions of Android") override fun onStatusChanged(p: String?, s: Int, e: Bundle?) {}
        }
        stop = { if (!over) { over = true; m.removeUpdates(l) } }
        ways.forEach { m.requestLocationUpdates(it, 1000L, 0f, l, Looper.getMainLooper()) }
        h.postDelayed(::end, WAIT_MS)
    }
}
