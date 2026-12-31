package chat.lockdown.core

import org.json.JSONObject
import kotlin.test.*

/** The same bytes as the computer program (Go) makes, and what an attacker could try. */
class DevicesTest {
    private val v = JSONObject(javaClass.getResource("/device-vectors.json")!!.readText())
    private fun who(k: String) = Identity(Bytes.unhex(v.getString(k)), ByteArray(32) { 9 })
    private val account = who("accountSeed"); private val device = who("deviceSeed")
    private val list = DeviceList.from(v.getJSONObject("list"))!!

    @Test fun listAsInGo() {
        assertTrue(list.isValid()); assertEquals(v.getString("listText"), list.text())
        val d = DeviceEntry.consent(account.id, device, list.devices[0].ts)
        assertEquals(list.devices[0], d); assertEquals(v.getString("consentText"), DeviceEntry.consentText(account.id, device.id, d.ts))
        assertEquals(list, DeviceList.sign(account, 2, list.ts, "", listOf(d)))
        assertEquals(list, DeviceList.from(JSONObject(list.toJson().toString())))
    }

    @Test fun falseLists() {
        val other = Identity.generate(); val d = list.devices[0]
        fun sign(vararg l: DeviceEntry, n: Long = 3) = DeviceList.sign(account, n, list.ts, "", l.toList())
        assertFalse(sign(DeviceEntry(other.id, 5, d.sig)).isValid(), "a stranger who never agreed")
        assertFalse(sign(DeviceEntry.consent(other.id, device, 5)).isValid(), "consent for another account")
        assertFalse(sign(d, d).isValid()); assertFalse(sign(DeviceEntry.consent(account.id, account, 5)).isValid())
        assertFalse(sign(*Array(5) { DeviceEntry.consent(account.id, Identity.generate(), 5) }).isValid()); assertFalse(sign(d, n = 0).isValid())
        assertFalse(list.copy(n = 9).isValid()); assertFalse(list.copy(devices = emptyList()).isValid()); assertTrue(sign().isValid())
        for (bad in listOf("{}", """{"devs":[1]}""", """{"devs":[{},{},{},{},{}]}""")) assertNull(DeviceList.from(JSONObject(bad)))
        assertFalse(DeviceList.from(JSONObject(list.toJson().toString()).put("n", 2.5))!!.isValid())
    }

    @Test fun whichListIsNewer() {
        val next = DeviceList.sign(account, 3, 1, "", emptyList())
        assertTrue(next.newerThan(list)); assertFalse(list.newerThan(next)); assertTrue(list.newerThan(null)); assertFalse(list.newerThan(list))
        val same = DeviceList.sign(account, 2, list.ts, "", emptyList())
        assertNotEquals(same.newerThan(list), list.newerThan(same))
        val withKey = DeviceList.sign(account, 4, 1, "ab".repeat(32), emptyList())
        assertFalse(DeviceList.sign(account, 5, 1, "", emptyList()).newerThan(withKey))
        assertFalse(DeviceList.sign(device, 9, 1, "", emptyList()).newerThan(list))
    }

    @Test fun mergeAsInGo() {
        val m = Merge.from(v.getJSONObject("merge"))!!; val s = MergeStop.from(v.getJSONObject("stop"))!!
        assertTrue(m.isValid()); assertTrue(s.isValid()); assertTrue(s.stops(m))
        val half = Merge.propose(device, account.id, m.ts)
        assertFalse(half.isValid()); assertEquals(m, half.agree(account)); assertEquals(s, m.stop(device)); assertTrue(m.stop(account).isValid())
        assertNull(half.agree(device)); assertNull(half.copy(ts = 5).agree(account)); assertFalse(m.stop(Identity.generate()).isValid()); assertFalse(m.copy(from = m.to, to = m.from).isValid())
    }

    @Test fun recoveryAsInGo() {
        val code = v.getString("recoveryCode"); val seed = Bytes.unhex(v.getString("recoverySeed"))
        assertEquals(code, Recovery.code(seed)); assertContentEquals(seed, Recovery.read(code)); assertContentEquals(seed, Recovery.read(code.lowercase().replace("-", " ")))
        repeat(50) { val s = Crypto.randomBytes(32); assertContentEquals(s, Recovery.read(Recovery.code(s).replace('0', 'o').replace('1', 'l'))) }
        assertNull(Recovery.read(code.replaceFirst('A', 'B'))); assertNull(Recovery.read(code.dropLast(1))); assertNull(Recovery.read(""))
    }

    @Test fun exchangeAsInGo() {
        val n = Linking("link", v.getString("srv"), true, device); val p = Linking("link", v.getString("srv"), false, account)
        val c = n.commitWith("", Bytes.unhex(v.getString("eSeed")), v.getString("rN").unb64()!!)
        assertEquals(v.getString("commit"), c.b64())
        val (id, r) = p.chooseWith(c, v.getString("rP").unb64()!!)
        p.check(n.reveal(id, r))
        assertEquals("", p.digits, "the main device shows nothing before its own check")
        // digitsForP are typed on P, so N shows them
        val shown = n.digits
        assertTrue(p.typed(shown)); assertTrue(n.typed(p.digits))
        assertEquals(setOf(v.getString("digitsForN"), v.getString("digitsForP")), setOf(shown, p.digits)); assertEquals(v.getString("digitsForP"), shown)
        n.takeKeys(v.getString("keysToOpen").unb64()!!)
        assertEquals(v.getString("firstText"), String(n.open(v.getString("firstToOpen").unb64()!!)))
    }

    private val srv = "ab".repeat(32)
    private fun meet(use: String = "link", usedByP: String = use, srvOfP: String = srv, scanned: String = ""): Pair<Linking, Linking> {
        val n = Linking(use, srv, true, device); val p = Linking(usedByP, srvOfP, false, account)
        val (id, r) = p.choose(n.commit(scanned)); p.check(n.reveal(id, r)); return n to p
    }

    @Test fun bothWaysAndCounters() {
        val (n, p) = meet()
        assertTrue(p.typed(n.digits.map { '\u0660' + (it - '0') }.joinToString("")), "Arabic digits count too")
        val k = p.keys(); assertFails { Linking("link", srv, true, device).takeKeys(k) }
        assertTrue(n.typed(p.digits)); n.takeKeys(k)
        assertEquals("a", String(n.open(p.seal("a".toByteArray())))); assertEquals("b", String(p.open(n.seal("b".toByteArray()))))
        val x = p.seal("c".toByteArray()); assertEquals("c", String(n.open(x)))
        assertFailsWith<LinkFault> { n.open(x) }; assertTrue(n.dead); assertFailsWith<LinkFault> { n.seal(ByteArray(1)) }
    }

    @Test fun scannedCodeNamesTheAccount() {
        val (n, p) = meet(scanned = account.id)
        assertFalse(n.needsDigits); p.typed(n.digits); n.takeKeys(p.keys()); assertEquals(account.id, n.other); assertEquals(device.id, p.other)
        assertFailsWith<LinkFault> { meet(scanned = Identity.generate().id) }
    }

    @Test fun attacks() {
        // Another purpose or another server on one side
        assertFailsWith<LinkFault> { meet("link", "merge") }; assertFailsWith<LinkFault> { meet(srvOfP = "cd".repeat(32)) }
        // Someone in the middle who changes the key after the commitment
        val n = Linking("link", srv, true, device); val p = Linking("link", srv, false, account)
        val (id, r) = p.choose(n.commit("")); val v = n.reveal(id, r)
        assertFailsWith<LinkFault> { p.check(Linking.Reveal(Crypto.boxPublic(Crypto.randomBytes(32)), v.id, v.r)) }
        // Three wrong entries
        val (n2, p2) = meet(); val wrong = if (n2.digits == "000000") "000001" else "000000"
        assertFalse(p2.typed(wrong)); assertFalse(p2.typed("")); assertFailsWith<LinkFault> { p2.typed(wrong) }; assertFailsWith<LinkFault> { p2.typed(n2.digits) }
        // Keys before the digits
        val (n3, p3) = meet(); assertFailsWith<LinkFault> { p3.keys() }
        val (n4, p4) = meet(); p4.typed(n4.digits); val k = p4.keys(); assertFailsWith<LinkFault> { n4.takeKeys(k) }; assertFalse(n3.dead)
        // The same identity on both sides
        val q = Linking("link", srv, false, device); val m = Linking("link", srv, true, device); val (a, b) = q.choose(m.commit("")); assertFailsWith<LinkFault> { m.reveal(a, b) }
    }

    @Test fun codes() {
        repeat(20) { val c = LinkCode(LinkCode.fresh(), "link", srv, account.id)
            assertEquals(c, LinkCode.read(c.toText(false))); assertEquals(c.copy(account = ""), LinkCode.read(c.toText(true))); assertEquals(c.code, LinkCode.read(c.typed.lowercase())!!.code) }
        for (bad in listOf("", "ABCD", "ABCD-EFG0", "ldc-link:1?r=ABCDEFGH", "ldc-link:1?r=ABCDEFGH&s=$srv&u=other&w=new", "ldc-link:1?r=ABCDEFGH&s=$srv&u=link&w=has")) assertNull(LinkCode.read(bad), bad)
    }
}
