package chat.lockdown.core

import org.json.JSONException
import org.json.JSONObject

/** A Wi-Fi network its owner chose to share. Goes to one person at a time, never to the public room. */
data class WifiShare(val ssid: String, val pass: String, val sec: String) {
    val isValid get() = ssid.isNotEmpty() && ssid.toByteArray().size <= 32 && sec in KINDS && (if (sec == OPEN) pass.isEmpty() else pass.length in 8..63 || (sec == WPA && HEX.matches(pass)))

    /** The form that phone cameras understand. */
    fun toQr() = "WIFI:T:${when (sec) { OPEN -> "nopass"; SAE -> "SAE"; else -> "WPA" }};S:${escape(ssid)};${if (sec == OPEN) "" else "P:${escape(pass)};"};"
    fun toJson(): JSONObject = JSONObject().put("ssid", ssid).put("pass", pass).put("sec", sec)

    companion object {
        const val WPA = "wpa"; const val SAE = "sae"; const val OPEN = "open"
        private val KINDS = setOf(WPA, SAE, OPEN)
        private val HEX = Regex("[0-9a-fA-F]{64}")
        private fun escape(s: String) = s.replace(Regex("([\\\\;,:\"])"), "\\\\$1")

        fun fromJson(o: JSONObject) = WifiShare(o.optString("ssid"), o.optString("pass"), o.optString("sec")).takeIf { it.isValid }
        fun fromText(text: String) = if (!text.startsWith(Engine.WIFI)) null else try { fromJson(Outside.obj(text.removePrefix(Engine.WIFI))) } catch (_: JSONException) { null }

        /** Reads a code made by this app, by Android's Wi-Fi settings or by a router's label. */
        fun fromQr(text: String): WifiShare? {
            if (!text.startsWith("WIFI:", true)) return null
            val f = HashMap<String, String>(); val part = StringBuilder(); var key: String? = null; var i = 5
            while (i < text.length) {
                val c = text[i]
                when {
                    c == '\\' && i + 1 < text.length -> part.append(text[++i])
                    c == ':' && key == null -> { key = part.toString().uppercase(); part.clear() }
                    c == ';' -> { key?.let { f[it] = part.toString() }; key = null; part.clear() }
                    else -> part.append(c)
                }
                i++
            }
            val type = f["T"].orEmpty().uppercase()
            val sec = when { type == "NOPASS" || type.isEmpty() && f["P"].isNullOrEmpty() -> OPEN; type == "SAE" -> SAE; type.isEmpty() || type.startsWith("WPA") -> WPA; else -> return null }
            return WifiShare(f["S"].orEmpty(), if (sec == OPEN) "" else f["P"].orEmpty(), sec).takeIf { it.isValid }
        }
    }
}
