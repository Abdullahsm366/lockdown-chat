package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONException
import org.json.JSONObject

/** Words that came from outside, read only if they are exactly JSON and nested no deeper than [DEPTH]. The reader of the system has no limit of its own. */
object Outside {
    private const val DEPTH = 16
    private val NUMBER = Regex("-?(0|[1-9][0-9]*)(\\.[0-9]+)?([eE][+-]?[0-9]+)?")

    @Throws(JSONException::class) fun obj(s: String): JSONObject = JSONObject(checked(s))
    @Throws(JSONException::class) fun list(s: String): JSONArray = JSONArray(checked(s))
    private fun checked(s: String) = if (sound(s)) s else throw JSONException("not JSON, or nested too deep")

    /** Goes through [s] without recursion. */
    fun sound(s: String): Boolean {
        var i = 0
        fun space() { while (i < s.length && s[i] in " \t\r\n") i++ }
        fun string(): Boolean {
            if (s.getOrNull(i) != '"') return false
            i++
            while (i < s.length) { val c = s[i++]
                if (c == '"') return true
                if (c < ' ') return false
                if (c == '\\') { val e = s.getOrNull(i++) ?: return false
                    if (e == 'u') { if (i + 4 > s.length || !(i until i + 4).all { s[it] in '0'..'9' || s[it] in 'a'..'f' || s[it] in 'A'..'F' }) return false; i += 4 } else if (e !in "\"\\/bfnrt") return false } }
            return false
        }
        fun name(): Boolean { space(); if (!string()) return false; space(); return s.getOrNull(i++) == ':' }
        val open = CharArray(DEPTH); var depth = 0
        while (true) {
            // One value
            space()
            when (val c = s.getOrNull(i) ?: return false) {
                '{', '[' -> { if (depth == DEPTH) return false
                    i++; space()
                    if (s.getOrNull(i) == (if (c == '{') '}' else ']')) i++ else { open[depth++] = c; if (c == '{' && !name()) return false; continue } }
                '"' -> if (!string()) return false
                't', 'f', 'n' -> { val w = if (c == 't') "true" else if (c == 'f') "false" else "null"; if (!s.startsWith(w, i)) return false; i += w.length }
                else -> i = (NUMBER.matchAt(s, i) ?: return false).range.last + 1
            }
            // What follows it
            while (true) {
                space(); if (depth == 0) return i == s.length
                val c = s.getOrNull(i++) ?: return false
                if (c == ',') { if (open[depth - 1] == '{' && !name()) return false; break }
                if (c != (if (open[depth - 1] == '{') '}' else ']')) return false
                depth--
            }
        }
    }
}
