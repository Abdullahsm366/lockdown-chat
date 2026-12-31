package chat.lockdown.core

import org.json.JSONException
import org.json.JSONObject
import java.text.Normalizer

/** What a home server announces about itself: name, addresses and certificate, signed with its identity. See the server's docs/BEACON.md. */
data class Beacon(
    val id: String, val name: String, val ips: List<String>, val tls: Int, val http: Int, val fp: String,
    val join: String, val host: String, val nonce: String, val sig: String,
) {
    /** True only if the holder of [id] wrote every field. It says nothing about who that is. */
    fun valid(): Boolean = ServerInfo.isHex64(id) && ServerInfo.isHex64(fp) && tls in 1..65535 && ips.size <= 8 && ips.all(::isIpv4) &&
        (name.isEmpty() || Card.validName(name)) &&
        sig.unb64()?.let { it.size == 64 && Crypto.verify(Bytes.unhex(id), payload().toByteArray(), it) } == true

    private fun payload() = "LDC1-beacon\n" + listOf(id, fp, tls, http, join, ips.joinToString(","), host, nonce, name).joinToString("\n")

    companion object {
        const val PORT = 47655
        private val IP = Regex("(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})")
        fun isIpv4(s: String) = IP.matchEntire(s)?.groupValues?.drop(1)?.all { it.toInt() <= 255 } == true

        fun fromJson(raw: ByteArray): Beacon? = try {
            val o = Outside.obj(String(raw)); val a = o.getJSONArray("ips")
            if (o.optString("app") != "lockdownchat") null
            else Beacon(o.getString("id"), o.optString("name"), List(minOf(a.length(), 9)) { a.getString(it) }, o.getInt("tls"), o.optInt("http"), o.getString("fp"), o.optString("join"), o.optString("host"), o.optString("n"), o.getString("sig")).takeIf { it.valid() }
        } catch (_: JSONException) { null }

        /** From mDNS records. Null for servers older than 0.5, which do not sign them. */
        fun fromTxt(port: Int, txt: (String) -> String?): Beacon? =
            Beacon(txt("id") ?: "", txt("name").orEmpty(), txt("ip").orEmpty().split(',').filter { it.isNotEmpty() }, port, txt("http")?.toIntOrNull() ?: 0, txt("fp") ?: "", txt("join").orEmpty(), txt("host").orEmpty(), "", txt("sig").orEmpty()).takeIf { it.valid() }

        /** Four groups to compare by eye with the server's control page. A name can be copied, this cannot. */
        fun checkNumber(id: String, fp: String): String {
            val h = Crypto.sha256("LDC1-server\n$id\n$fp".toByteArray())
            return (0 until 4).joinToString(" ") { i -> (Bytes.readU32(h, i * 4) % 100000).toString().padStart(5, '0') }
        }

        /** Names that look the same to a hurried reader give the same key. */
        fun nameKey(s: String): String = Normalizer.normalize(s, Normalizer.Form.NFKD).lowercase().filter(Char::isLetterOrDigit).map {
            when (it) { '\u0622', '\u0623', '\u0625', '\u0671' -> '\u0627'; '\u0649', '\u06CC' -> '\u064A'; '\u0629' -> '\u0647'; '\u0640' -> ' '; '\u06A9' -> '\u0643'; '0' -> 'o'; '1', 'i' -> 'l'
                in '\u0660'..'\u0669' -> digit(it - '\u0660'); in '\u06F0'..'\u06F9' -> digit(it - '\u06F0'); else -> it }
        }.joinToString("").replace(" ", "")
        private fun digit(n: Int) = when (n) { 0 -> 'o'; 1 -> 'l'; else -> '0' + n }
    }
}

/** The short Bluetooth form. It has no room for a signature, so it is only a hint about where to look. */
class BleBeacons {
    private class Part(var ips: LinkedHashMap<String, Long> = LinkedHashMap(), var tls: Int = 0, var join: String = "open", val name: HashMap<Int, ByteArray> = HashMap(), var parts: Int = 0)
    private val by = HashMap<String, Part>()

    /** [data] is the manufacturer data of company 0xFFFF. Returns what is known so far, or null if it is not ours. */
    fun accept(data: ByteArray, now: Long): BleHint? {
        if (data.size < 8 || data[0] != 'L'.code.toByte() || data[1] != 'D'.code.toByte()) return null
        val id = Bytes.hex(data.copyOfRange(3, 7))
        when (data[2].toInt().toChar()) {
            'A' -> { if (data.size < 14) return null
                val p = part(id); val ip = (7..10).joinToString(".") { "${data[it].toInt() and 255}" }
                p.ips.remove(ip); p.ips[ip] = now; p.ips.values.removeAll { now - it > 60_000 }
                while (p.ips.size > 2) p.ips.remove(p.ips.keys.first())
                p.tls = (data[11].toInt() and 255 shl 8) or (data[12].toInt() and 255)
                p.join = when (data[13].toInt()) { 1 -> "code"; 2 -> "closed"; else -> "open" } }
            'N' -> { val n = data[7].toInt() and 15; val i = data[7].toInt() shr 4 and 15; if (n !in 1..3 || i >= n) return null
                val p = part(id); val bytes = data.copyOfRange(8, data.size)
                if (n != p.parts || p.name[i]?.contentEquals(bytes) == false) p.name.clear() // the name changed
                p.parts = n; p.name[i] = bytes }
            else -> return null
        }
        val p = by[id]!!
        val whole = p.parts > 0 && p.name.size == p.parts
        val name = if (whole) String((0 until p.parts).map { p.name[it]!! }.fold(ByteArray(0)) { a, b -> a + b }).takeIf(Card::validName).orEmpty() else ""
        return BleHint(id, name, p.ips.keys.toList().asReversed(), p.tls, p.join)
    }
    private fun part(id: String): Part { if (by.size > 200) by.clear(); return by.getOrPut(id) { Part() } }
}
data class BleHint(val idStart: String, val name: String, val ips: List<String>, val tls: Int, val join: String)
