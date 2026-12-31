package chat.lockdown.links.radio

import android.app.Activity
import android.content.Context
import android.content.pm.PackageManager
import android.nfc.NfcAdapter
import android.nfc.Tag
import android.nfc.cardemulation.HostApduService
import android.nfc.tech.IsoDep
import android.os.Bundle
import chat.lockdown.links.*
import java.io.Closeable
import java.io.IOException
import kotlin.random.Random

/**
 * Two phones held back to back exchange cards and waiting messages. Neither person chooses a role: each phone changes
 * between reader and card at random moments until they meet. An iPhone does not let other apps act as such a card.
 */
class NfcCarrier(ctx: Context, loop: HandlerLoop, private val hub: StreamHub, changed: () -> Unit) : Carrier(ctx, loop, changed) {
    override val via = Via.NFC
    private val adapter: NfcAdapter? = NfcAdapter.getDefaultAdapter(ctx)
    private var activity: Activity? = null
    private var round = 0
    private var reading = false

    override fun supported() = adapter != null && has(PackageManager.FEATURE_NFC_HOST_CARD_EMULATION)
    override fun permissions() = emptyList<String>()

    /** Call from the visible screen, and [stop] when it goes to the background. */
    fun start(a: Activity) { activity = a; start() }

    override fun begin() {
        if (adapter?.isEnabled != true) { state = CarrierState.RADIO_OFF; return }
        if (activity == null) { state = CarrierState.OFF; return }
        host = this
        state = CarrierState.ON
        turn(++round, false)
    }

    private fun turn(r: Int, reader: Boolean) {
        val a = activity ?: return
        if (r != round || state != CarrierState.ON) return
        if (!reading && hub.connected(via) == 0) a.runOnUiThread {
            if (a.isDestroyed) return@runOnUiThread
            try {
                if (reader) adapter?.enableReaderMode(a, ::met, NfcAdapter.FLAG_READER_NFC_A or NfcAdapter.FLAG_READER_NFC_B or NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK or NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS, Bundle().apply { putInt(NfcAdapter.EXTRA_READER_PRESENCE_CHECK_DELAY, 2000) })
                else adapter?.disableReaderMode(a)
            } catch (_: IllegalStateException) {} catch (_: UnsupportedOperationException) {}
        }
        loop.later(700 + Random.nextLong(900)) { turn(r, !reader) }
    }

    /** On a thread of the NFC system, one for each card. */
    private fun met(tag: Tag) {
        val iso = IsoDep.get(tag) ?: return
        val end = NfcEnd()
        reading = true
        try {
            iso.connect(); iso.timeout = 2000
            if (!iso.transceive(NfcEnd.SELECT).contentEquals(NfcEnd.OK)) return
            loop.post { if (state == CarrierState.ON) hub.adopt(via, end.input, end.output, Closeable { end.close(); try { iso.close() } catch (_: IOException) {} }, true) else end.close() }
            while (true) if (!end.round(iso::transceive)) Thread.sleep(20)
        } catch (_: IOException) {} catch (_: SecurityException) {} finally { reading = false; end.close(); try { iso.close() } catch (_: IOException) {} }
    }

    internal fun selected(end: NfcEnd) { loop.post { if (state == CarrierState.ON) hub.adopt(via, end.input, end.output, Closeable { end.close() }, false) else end.close() } }

    override fun end() {
        round++
        val a = activity; activity = null
        if (host === this) host = null
        a?.runOnUiThread { try { if (!a.isDestroyed) adapter?.disableReaderMode(a) } catch (_: IllegalStateException) {} }
        hub.closeAll(via)
    }

    internal companion object { @Volatile var host: NfcCarrier? = null }
}

/** The card side. Android starts it when a reader asks for our application id. */
class NfcCardService : HostApduService() {
    private var end: NfcEnd? = null
    override fun processCommandApdu(c: ByteArray, extras: Bundle?): ByteArray {
        if (NfcEnd.isSelect(c)) {
            end?.close(); end = null
            val h = NfcCarrier.host ?: return NfcEnd.NO
            end = NfcEnd().also(h::selected)
            return NfcEnd.OK
        }
        return try { end?.answer(c) ?: NfcEnd.NO } catch (_: IOException) { NfcEnd.NO }
    }
    override fun onDeactivated(reason: Int) { end?.close(); end = null }
}
