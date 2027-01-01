package chat.lockdown.core

import org.json.JSONObject
import java.io.File
import java.net.*
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.test.*

class BeaconTest {
    private val NAME = "Caf\u00e9 Zo\u00eb House 14"
    private val v = JSONObject(javaClass.getResource("/beacon-vector.json")!!.readText())
    private val b = Beacon.fromJson(v.getJSONObject("beacon").toString().toByteArray())!!
    private val home = MyNet("192.168.137.20", 24)

    @Test fun readsWhatTheServerSigns() {
        assertEquals(NAME, b.name); assertEquals(listOf("192.168.8.125", "192.168.137.1"), b.ips)
        assertEquals(v.getString("check"), Beacon.checkNumber(b.id, b.fp))
        for (x in listOf(b.copy(name = "x"), b.copy(ips = listOf("192.168.8.1")), b.copy(fp = "cd".repeat(32)), b.copy(nonce = ""), b.copy(join = "open"), b.copy(tls = 1), b.copy(host = "")))
            assertFalse(x.valid())
        for (junk in listOf("", "{", "[]", """{"app":"lockdownchat"}""", """{"app":"other"}""")) assertNull(Beacon.fromJson(junk.toByteArray()))
    }

    @Test fun bluetoothPartsInAnyOrder() {
        val f = v.getJSONArray("ble").let { a -> List(a.length()) { Bytes.unhex(a.getString(it)) } }
        val r = BleBeacons(); var h: BleHint? = null
        f.reversed().forEach { h = r.accept(it, 0) }
        assertEquals(NAME, h!!.name); assertEquals(setOf("192.168.8.125", "192.168.137.1"), h!!.ips.toSet()); assertEquals(7443, h!!.tls); assertEquals("code", h!!.join)
        // Cut, foreign and nonsense packets
        f.forEach { p -> for (n in p.indices) BleBeacons().accept(p.copyOf(n), 0) }
        assertNull(r.accept(ByteArray(20), 0)); assertNull(r.accept(byteArrayOf(0x4c, 0x44, 0x4e, 1, 2, 3, 4, 0x55, 65), 0))
        // A new name replaces the old one instead of mixing with it
        val one = f[2].copyOf(8).also { it[7] = 1 } + "Home".toByteArray()
        assertEquals("Home", r.accept(one, 0)!!.name)
    }

    @Test fun picksTheAddressOnMyNetwork() {
        val book = ServerBook(); book.signed(b, true, 0)
        assertEquals("192.168.137.1", book.list(emptyList(), listOf(home), 1).single().hosts.first())
        assertEquals("192.168.8.125", book.list(emptyList(), listOf(MyNet("192.168.8.50", 24)), 1).single().hosts.first())
        assertEquals(listOf("192.168.8.125", "192.168.137.1", "192.168.8.125"), book.list(emptyList(), emptyList(), 1).single().let { s -> (0..2).map { s.info(it)!!.host } })
        assertTrue(book.list(emptyList(), emptyList(), ServerBook.KEEP + 1).isEmpty())
    }

    @Test fun warnsAboutCopies() {
        val book = ServerBook(); val real = ServerInfo("192.168.8.125", 7443, b.id, b.fp, NAME)
        book.signed(b, true, 0)
        assertEquals(Trust.SAVED, book.list(listOf(real), emptyList(), 1).single().let { assertFalse(it.twin); it.trust })
        // Someone else announces nearly the same name, spelled with other letters
        val fake = "ee".repeat(32)
        book.unsigned("x", ServerInfo("192.168.8.66", 7443, fake, "aa".repeat(32), "cafe zoe  House l4"))
        val list = book.list(listOf(real), emptyList(), 1).associateBy { it.id }
        assertTrue(list[fake]!!.twin); assertFalse(list[b.id]!!.twin); assertNotEquals(list[fake]!!.check, list[b.id]!!.check)
        // Neither was saved: both are marked, because the phone cannot know which is real
        assertTrue(book.list(emptyList(), emptyList(), 1).all { it.twin })
        // The saved identity with another certificate is not called saved
        book.newNetwork(); book.unsigned("y", real.copy(fp = "aa".repeat(32)))
        book.list(listOf(real), emptyList(), 1).single().let { assertTrue(it.changed); assertEquals(Trust.UNSIGNED, it.trust) }
        // A hint over Bluetooth with that name and another identity
        book.newNetwork(); book.bluetooth(BleHint("ffffffff", real.name, listOf("10.0.0.5"), 7443, "open"), -60, 0)
        book.list(listOf(real), emptyList(), 1).single().let { assertTrue(it.twin); assertEquals(Trust.HINT, it.trust); assertNull(it.info()) }
        assertEquals(Beacon.nameKey("House 10"), Beacon.nameKey("house  1O")); assertNotEquals(Beacon.nameKey("House 14"), Beacon.nameKey("House 15"))
        // Arabic: hamza, a stretched letter, final forms and Arabic digits
        assertEquals(Beacon.nameKey("\u0623\u0628\u0648 \u0641\u0647\u062F 14"), Beacon.nameKey("\u0627\u0628\u0648 \u0641\u0647\u0640\u062F \u0661\u0664"))
    }

    @Test fun aCrowdCannotHideMyServer() {
        val book = ServerBook(); val mine = listOf(ServerInfo("192.168.8.125", 7443, b.id, b.fp, NAME)); book.list(mine, emptyList(), 0); book.list(emptyList(), emptyList(), 0)
        repeat(300) { val id = "%064x".format(it); book.signed(b.copy(id = id), false, 0); book.unsigned("u$it", ServerInfo("192.168.8.9", 1, id, id)); book.mdns("m$it", b.copy(id = id)); book.bluetooth(BleHint("%08x".format(it), "x", emptyList(), 1, "open"), -60, 0) }
        book.signed(b, true, 0); book.bluetooth(BleHint(b.id.take(8), "x", emptyList(), 1, "open"), -50, 0)
        assertEquals(-50, book.list(mine, emptyList(), 1).single { it.id == b.id }.rssi)
    }

    @Test fun bluetoothAndWifiAreOneServer() {
        val book = ServerBook(); book.bluetooth(BleHint(b.id.take(8), "x", listOf("192.168.8.125"), 7443, "open"), -61, 0)
        assertEquals(listOf("192.168.8.125"), book.hintedAddresses())
        book.signed(b, true, 0); book.list(emptyList(), emptyList(), 1).single().let { assertEquals(Trust.SIGNED, it.trust); assertEquals(-61, it.rssi); assertEquals(b.name, it.name) }
        assertNull(book.list(emptyList(), emptyList(), ServerBook.KEEP_BLE + 1).single().rssi)
    }

    @Test fun whereToAsk() {
        assertEquals(listOf("255.255.255.255", "192.168.137.255", "192.168.137.1"), ServerFinder.first(listOf(home), listOf("192.168.137.1"), listOf("192.168.137.1", "home.example")))
        // Anyone can claim addresses over Bluetooth: none outside this network, and not many
        val claims = (1..150).map { "8.8.4.$it" } + (2..150).map { "192.168.137.$it" }
        assertEquals(16, ServerFinder.first(listOf(home), emptyList(), claims).drop(2).onEach { assertTrue(home.has(it)) }.size); assertEquals(1, ServerFinder.first(emptyList(), emptyList(), claims).size)
        assertEquals("10.1.255.255", ServerFinder.first(listOf(MyNet("10.1.2.3", 16)), emptyList(), emptyList())[1])
        ServerFinder.sweep(listOf(home)).let { assertEquals(253, it.size); assertEquals("192.168.137.1", it.first()); assertEquals("192.168.137.254", it.last()); assertFalse(home.ip in it) }
        assertEquals(253, ServerFinder.sweep(listOf(MyNet("10.1.2.3", 16))).count { it.startsWith("10.1.2.") })
        assertTrue(home.has("192.168.137.255")); assertFalse(home.has("192.168.136.1")); assertFalse(home.has("nonsense"))
    }

    @Test fun askingARealServer() {
        val bin = System.getenv("LOCKDOWN_SERVER") ?: return println("skipped: no server")
        val dir = File.createTempFile("ldb", "").apply { delete(); mkdirs() }
        val p = ProcessBuilder(bin, "-no-browser", "-data", dir.path, "-tls-port", "18443", "-port", "18480", "-port80=false").redirectErrorStream(true).redirectOutput(File(dir, "log.txt")).start()
        val got = CopyOnWriteArrayList<Pair<Beacon, Boolean>>()
        // On one computer the two share a port, so the server takes it first
        for (i in 0..100) try { java.net.Socket("127.0.0.1", 18443).close(); break } catch (_: java.io.IOException) { Thread.sleep(100) }
        Thread.sleep(500)
        // Another test may run a server on this computer at the same time
        val f = ServerFinder({}) { x, live -> if (x.tls == 18443) got += x to live }.start()
        try {
            repeat(60) { if (got.none { it.second }) { f.ask(listOf("127.0.0.1")); Thread.sleep(250) } }
            val x = assertNotNull(got.firstOrNull { it.second }, File(dir, "log.txt").readText()).first
            assertEquals(18443, x.tls); assertTrue(x.name.isNotEmpty())
        } finally { f.close(); p.destroy() }
    }

    @Test fun `losing the network while asking many addresses ends nothing but the asking`() {
        val died = java.util.concurrent.CopyOnWriteArrayList<Throwable>(); val before = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> died += e }
        try { repeat(5) { val f = ServerFinder({}, 0) { _, _ -> }; f.ask(List(200) { "127.0.0.1" }); Thread.sleep(80); f.close(); Thread.sleep(80) } } finally { Thread.setDefaultUncaughtExceptionHandler(before) }
        assertTrue(died.isEmpty(), "$died")
    }
}
