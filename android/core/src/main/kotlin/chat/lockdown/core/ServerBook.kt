package chat.lockdown.core

/** How much is known about a server that was found by itself. */
enum class Trust {
    /** Joined before: same identity and same certificate. */ SAVED,
    /** Signed by its own identity. New to this phone. */ SIGNED,
    /** An older server that does not sign, seen on this network. */ UNSIGNED,
    /** Heard over Bluetooth only. Nothing is proved. */ HINT,
}

data class NearServer(
    val idStart: String, val id: String?, val name: String, val hosts: List<String>, val tls: Int, val fp: String?, val join: String,
    val trust: Trust, val rssi: Int? = null,
    /** Another server with a name that looks the same is saved here or visible now. */
    val twin: Boolean = false,
    /** Uses the identity of a saved server with another certificate. */
    val changed: Boolean = false,
) {
    val key get() = "s:" + (id ?: idStart)
    val check get() = if (id != null && fp != null) Beacon.checkNumber(id, fp) else null
    fun info(attempt: Int = 0) = if (id == null || hosts.isEmpty()) null else ServerInfo(hosts[attempt % hosts.size], tls, id, fp, name)
}

/** An address of this phone and how many of its bits name the network. */
data class MyNet(val ip: String, val prefix: Int) {
    fun has(other: String): Boolean = Beacon.isIpv4(other) && (bits(ip) xor bits(other)) ushr (32 - prefix.coerceIn(1, 32)) == 0
    companion object {
        fun bits(s: String) = s.split('.').fold(0) { a, p -> a shl 8 or p.toInt() }
        fun text(v: Int) = listOf(24, 16, 8, 0).joinToString(".") { "${v ushr it and 255}" }
    }
}

/** Every server heard of, from all ways of finding one. Use it on one thread. */
class ServerBook {
    private class Signed(val b: Beacon, val at: Long, val live: Boolean)
    private class Heard(val h: BleHint, val rssi: Int, val at: Long)
    private val signed = LinkedHashMap<String, Signed>()
    private val mdns = LinkedHashMap<String, Beacon>()
    private val old = LinkedHashMap<String, ServerInfo>()
    private val ble = LinkedHashMap<String, Heard>()
    /** Servers saved on this phone always find a place, however many others are announced. */
    private var mine = emptySet<String>()

    /** [live] means it answered this phone's own question, so it is not a recording. True if this is news. */
    fun signed(b: Beacon, live: Boolean, now: Long): Boolean {
        val was = signed[b.id]
        if (!live && was != null && was.live && now - was.at < 30_000) return false
        if (was == null && signed.size >= MAX && b.id !in mine) return false
        signed[b.id] = Signed(b, now, live)
        return was == null || now - was.at > KEEP || was.b.copy(nonce = "", sig = "") != b.copy(nonce = "", sig = "")
    }
    fun mdns(service: String, b: Beacon) { if (mdns.size < MAX || service in mdns || b.id in mine) mdns[service] = b }
    fun unsigned(service: String, s: ServerInfo) { if (old.size < MAX || service in old || s.serverId in mine) old[service] = s }
    fun mdnsLost(service: String): Boolean = (mdns.remove(service) != null) or (old.remove(service) != null)
    fun bluetooth(h: BleHint, rssi: Int, now: Long) {
        if (h.idStart !in ble && ble.size >= MAX && mine.none { it.startsWith(h.idStart) }) return
        // Moving average, so the blip does not jump on the radar
        ble[h.idStart] = Heard(h, ble[h.idStart]?.let { (it.rssi * 3 + rssi) / 4 } ?: rssi, now)
    }
    /** The phone moved to another network. What Bluetooth heard stays true. */
    fun newNetwork() { signed.clear(); mdns.clear(); old.clear() }
    fun hintedAddresses() = ble.values.flatMap { it.h.ips }.distinct()

    fun list(saved: List<ServerInfo>, nets: List<MyNet>, now: Long): List<NearServer> {
        if (saved.isNotEmpty()) mine = saved.mapNotNull { it.serverId }.toSet()
        signed.values.removeAll { now - it.at > KEEP }
        ble.values.removeAll { now - it.at > KEEP_BLE }
        val out = LinkedHashMap<String, NearServer>()
        fun order(ips: List<String>) = ips.sortedByDescending { ip -> nets.filter { it.has(ip) }.maxOfOrNull { it.prefix } ?: 0 }
        fun near(id: String, name: String, ips: List<String>, tls: Int, fp: String?, join: String, trust: Trust) {
            if (id in out) return
            val mine = saved.firstOrNull { it.serverId == id }
            val changed = mine?.fp != null && fp != mine.fp
            val rssi = ble[id.take(8)]?.rssi
            out[id] = NearServer(id.take(8), id, name.ifEmpty { mine?.name.orEmpty() }, order(ips), tls, fp, join, if (mine != null && !changed) Trust.SAVED else trust, rssi, changed = changed)
        }
        (signed.values.map { it.b } + mdns.values).forEach { near(it.id, it.name, it.ips, it.tls, it.fp, it.join, Trust.SIGNED) }
        old.values.forEach { near(it.serverId!!, it.name, listOf(it.host), it.tlsPort, it.fp, "", Trust.UNSIGNED) }
        val shown = out.values.map { it.idStart }.toSet()
        ble.values.filter { it.h.idStart !in shown }.forEach { x -> out["b" + x.h.idStart] = NearServer(x.h.idStart, null, x.h.name, order(x.h.ips), x.h.tls, null, x.h.join, Trust.HINT, x.rssi) }
        // The impostor and the real one look alike from here, so every new one of a pair is marked. Saved ones are known by identity.
        val names = saved.map { it.serverId!!.take(8) to Beacon.nameKey(it.name) } + out.values.map { it.idStart to Beacon.nameKey(it.name) }
        return out.values.map { s ->
            val k = Beacon.nameKey(s.name)
            s.copy(twin = s.trust != Trust.SAVED && k.isNotEmpty() && names.any { it.second == k && it.first != s.idStart })
        }
    }

    companion object {
        private const val MAX = 200
        /** Servers repeat every 10 seconds alone and every minute in a crowd of 50. */
        const val KEEP = 150_000L
        const val KEEP_BLE = 40_000L
    }
}
