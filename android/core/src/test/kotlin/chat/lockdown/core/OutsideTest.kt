package chat.lockdown.core

import org.json.JSONArray
import org.json.JSONObject
import kotlin.random.Random
import kotlin.test.*

class OutsideTest {
    @Test fun readsJsonOnly() {
        for (s in listOf("{}", "[]", " { } ", "1", "-0.5e+3", "\"x\"", "null", """{"a":[1,2,{"b":null}],"c":"\u0041\"\\\n"}""", "[[],[{}],true,false]", "{\"\":0}", "[1 , 2 ]\n")) assertTrue(Outside.sound(s), s)
        for (s in listOf("", " ", "{", "[", "]", "{]", "[}", "[1,]", "{,}", "{\"a\":1,}", "{\"a\"}", "{\"a\":}", "{a:1}", "{'a':1}", "['[']", "[1 2]", "01", "+1", "1.", ".5", "NaN", "nul", "\"", "\"\\", "\"\\x\"", "\"\\u12g4\"", "\"\n\"", "{} {}", "[]]", "//\n[]", "#\n[]", "{\"a\"=1}", "{\"a\":1;\"b\":2}", "[1;2]", ",", "[,1]")) assertFalse(Outside.sound(s), s)
    }
    @Test fun nestedNoDeeperThanSixteen() {
        for ((a, b) in listOf("[" to "]", "{\"a\":" to "}")) for (n in listOf(1, 16, 17, 500, 100_000)) assertEquals(n <= 16, Outside.sound(a.repeat(n) + (if (a == "[") "" else "1") + b.repeat(n)), "$n $a")
        assertFalse(Outside.sound("[".repeat(100_000)))
        // Many side by side are no depth at all
        assertTrue(Outside.sound("[" + "[],".repeat(50_000) + "{}]"))
    }
    /** All that this app and its server write must be read. */
    @Test fun readsWhatOthersWrite() {
        val r = Random(7)
        fun text() = String(CharArray(r.nextInt(12)) { if (r.nextInt(3) == 0) r.nextInt(0x3000).toChar() else "ab\"\\/\u2028\u0007{}[]:, "[r.nextInt(14)] })
        fun value(d: Int): Any = when (r.nextInt(if (d < 8) 8 else 6)) { 0 -> text(); 1 -> r.nextLong(); 2 -> r.nextDouble() * 1e-9; 3 -> r.nextBoolean(); 4 -> JSONObject.NULL; 5 -> r.nextInt()
            6 -> JSONArray(List(r.nextInt(5)) { value(d + 1) }); else -> JSONObject().apply { repeat(r.nextInt(5)) { put(text(), value(d + 1)) } } }
        repeat(20_000) { val s = JSONObject().put("v", value(0)).toString(if (it % 2 == 0) 0 else 2); assertTrue(Outside.sound(s), s) }
    }
}
