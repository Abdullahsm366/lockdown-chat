import XCTest
@testable import LockdownCore

/// Lists of devices, linking, merging and the recovery code, against values made by the computer program.
final class DeviceTests: XCTestCase {
    private func vector() throws -> JSON { try XCTUnwrap(decode(Data(contentsOf: XCTUnwrap(Bundle.module.url(forResource: "device-vectors", withExtension: "json"))))) }
    private func person(_ seedHex: String? = nil) throws -> Identity {
        guard let seedHex else { return try .generate(now: 1) }
        return try Identity(signSeed: XCTUnwrap(Bytes.unhex(seedHex)), boxKeys: [BoxKey(seed: Crypto.random(32), created: 1, retired: 0)])
    }

    func testTheRecoveryCode() throws {
        let v = try vector(), key = try XCTUnwrap(Bytes.unhex(v.str("recoverySeed"))), code = v.str("recoveryCode")
        XCTAssertEqual(Recovery.code(key), code); XCTAssertEqual(Recovery.key(code), key)
        XCTAssertEqual(Recovery.key(code.lowercased().replacingOccurrences(of: "-", with: " ")), key)
        XCTAssertNil(Recovery.key(code + "A")); XCTAssertNil(Recovery.key(String(code.dropLast()))); XCTAssertNil(Recovery.key("B" + code.dropFirst())); XCTAssertNil(Recovery.key(""))
        for _ in 0..<50 { let k = Crypto.random(32); XCTAssertEqual(Recovery.key(Recovery.code(k)), k) }
    }

    func testAnAccountComesBack() throws {
        let me = try Identity.generate(now: 1), code = Recovery.code(me.signSeed)
        XCTAssertEqual(try Recovery.identity(code.lowercased().replacingOccurrences(of: "-", with: " "), now: 5)?.id, me.id)
        XCTAssertNil(try Recovery.identity(String(code.dropLast()), now: 5))
    }

    func testTheList() throws {
        let v = try vector(), o = try XCTUnwrap(v["list"] as? JSON), l = try XCTUnwrap(DeviceList.from(o)), acct = try person(v.str("accountSeed")), dev = try person(v.str("deviceSeed"))
        XCTAssertEqual(l.text, v.str("listText")); XCTAssertEqual(DeviceList.Device.text(l.acct, l.devices[0].id, l.devices[0].ts), v.str("consentText"))
        XCTAssertTrue(l.has(dev.id)); XCTAssertTrue(l.has(acct.id)); XCTAssertEqual(DeviceList.from(l.json), l)
        let mine = DeviceList.signed(acct, n: 3, ts: l.ts, [.consent(dev, acct.id, 5)])
        XCTAssertNotNil(DeviceList.from(mine.json)); XCTAssertTrue(mine.isNewer(than: l)); XCTAssertFalse(l.isNewer(than: mine)); XCTAssertFalse(l.isNewer(than: l))
        // A stranger who never agreed, a device twice, the account as its own device, too many, a changed number
        let other = try person()
        XCTAssertNil(DeviceList.from(DeviceList.signed(acct, n: 3, ts: 5, [.consent(dev, other.id, 5)]).json))
        XCTAssertNil(DeviceList.from(DeviceList.signed(acct, n: 3, ts: 5, [.consent(dev, acct.id, 5), .consent(dev, acct.id, 6)]).json))
        XCTAssertNil(DeviceList.from(DeviceList.signed(acct, n: 3, ts: 5, [.consent(acct, acct.id, 5)]).json))
        XCTAssertNil(DeviceList.from(DeviceList.signed(acct, n: 3, ts: 5, try (0..<5).map { _ in .consent(try person(), acct.id, 5) }).json))
        var changed = o; changed["n"] = 9; XCTAssertNil(DeviceList.from(changed))
    }

    func testTheMerge() throws {
        let v = try vector(), m = try XCTUnwrap(Merge.from(v["merge"] as? JSON)), s = try XCTUnwrap(Merge.Stop.from(v["stop"] as? JSON))
        XCTAssertEqual(Merge.text(m.from, m.to, m.ts), v.str("mergeText")); XCTAssertEqual(Merge.Stop.text(s.from, s.to, s.ts), v.str("stopText"))
        XCTAssertTrue(s.stops(m)); XCTAssertEqual(try m.stopped(by: person(v.str("deviceSeed"))).by, m.from)
        var half = m.json; half["sigTo"] = half["sigFrom"]; XCTAssertNil(Merge.from(half))
        XCTAssertNil(Merge.Stop.from(m.stopped(by: try person()).json), "only the two may stop it")
    }

    func testTheExchangeMatches() throws {
        let v = try vector(), acct = try person(v.str("accountSeed")), dev = try person(v.str("deviceSeed"))
        func b(_ k: String) throws -> Data { try XCTUnwrap(v.str(k).unb64) }
        let use = try XCTUnwrap(LinkEnd.Use(rawValue: v.str("use")))
        let n = LinkEnd(use, server: v.str("srv"), isNew: true, dev), p = LinkEnd(use, server: v.str("srv"), isNew: false, acct)
        let c = try n.start(scanned: nil, seed: XCTUnwrap(Bytes.unhex(v.str("eSeed"))), r: b("rN"))
        XCTAssertEqual(c, try b("commit"))
        let second = try p.choose(c, r: b("rP"))
        try p.check(n.show(second.id, second.r))
        XCTAssertEqual(n.transcript, try b("T")); XCTAssertEqual(p.transcript, n.transcript)
        XCTAssertNil(p.digits, "not before its own check")
        XCTAssertTrue(try p.typed(XCTUnwrap(n.digits))); XCTAssertTrue(try n.typed(XCTUnwrap(p.digits)))
        XCTAssertEqual(Set([p.digits, n.digits ?? p.digits]).count, 1)
        try n.take(b("keysToOpen"))
        XCTAssertEqual(try n.open(b("firstToOpen")), v.str("firstText").data)
        XCTAssertThrowsError(try n.open(b("firstToOpen")), "repeated")
    }

    private func pair(_ use: LinkEnd.Use = .link, _ other: LinkEnd.Use = .link, scanned: Bool = false) throws -> (n: LinkEnd, p: LinkEnd) {
        let acct = try person(), s = String(repeating: "08", count: 32), n = LinkEnd(use, server: s, isNew: true, try person()), p = LinkEnd(other, server: s, isNew: false, acct)
        let two = try p.choose(n.start(scanned: scanned ? acct.signPub : nil))
        try p.check(n.show(two.id, two.r))
        return (n, p)
    }
    func testWhatEndsAnExchange() throws {
        let (n, p) = try pair(scanned: true)
        XCTAssertFalse(n.needsDigits); XCTAssertTrue(p.needsDigits)
        XCTAssertFalse(try p.typed("12")); XCTAssertTrue(try p.typed(XCTUnwrap(n.digits)))
        try n.take(p.keys())
        XCTAssertEqual(try p.open(n.seal(Data("yes".utf8))), Data("yes".utf8)); XCTAssertEqual(try n.open(p.seal(Data())), Data())
        XCTAssertThrowsError(try pair(.link, .merge), "each side thinks of something else")
        let (_, q) = try pair()
        XCTAssertFalse(try q.typed("1")); XCTAssertFalse(try q.typed("2")); XCTAssertThrowsError(try q.typed("3")); XCTAssertEqual(q.step, .dead)
        let (a, r) = try pair(); XCTAssertTrue(try r.typed(XCTUnwrap(a.digits)))
        XCTAssertThrowsError(try a.take(r.keys()), "N has not checked P yet")
        // Somebody else answers instead of the account in the code
        let x = LinkEnd(.link, server: "s", isNew: true, try person()); _ = try x.start(scanned: Crypto.random(32))
        XCTAssertThrowsError(try x.show(Crypto.random(32), Crypto.random(32)))
    }
}
