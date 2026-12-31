import XCTest
@testable import LockdownCore

/// The whole conversation of two devices that are being linked, with a server between them that only passes frames on.
final class LinkingTests: XCTestCase {
    private let server = String(repeating: "0a", count: 32)
    private var wire: [(Linking, JSON)] = []

    private struct Pair { let new: Linking, main: Linking, dev: Identity, acct: Identity }
    private var joined: Linking.Given?, added = 0

    private func pair(_ use: LinkEnd.Use = .link, scan: Bool = false, mainUse: LinkEnd.Use? = nil) throws -> Pair {
        let acct = try Identity.generate(now: 1), dev = try Identity.generate(now: 1)
        let mine = try acct.card("Sara", 1), its = try dev.card("Phone", 1)
        let host = Linking.Host(name: "Sara", label: "Windows\u{7} home", devices: 1, chats: 12, card: { mine }, add: { [unowned self] d, c, m, _ in
            added += 1
            return .init(list: .signed(acct, n: 2, ts: 5, [d]), cards: [mine, c], names: [acct.id: "Windows home"], merge: m)
        }, join: { _, _, _ in XCTFail("the wrong side") })
        let guest = Linking.Host(name: "Phone", label: "iPhone", card: { its }, add: { _, _, _, _ in throw LinkEnd.Fault() }, join: { [unowned self] g, _, _ in joined = g })
        let main = Linking(mainUse ?? use, isNew: false, server: server, typed: nil, acct, host, now: { 9 })
        let typed = try XCTUnwrap(LinkCode.from(scan ? main.qr : main.code.spoken.lowercased()))
        let new = Linking(use, isNew: true, server: server, typed: typed, dev, guest, now: { 9 })
        main.begin { [unowned self] in wire.append((new, $0)) }
        new.begin { [unowned self] in wire.append((main, $0)) }
        wire = []
        [new, main].forEach { $0.handle(["t": "link.open", "r": main.code.code, "met": true]) }
        pass()
        return Pair(new: new, main: main, dev: dev, acct: acct)
    }
    private func pass() { while !wire.isEmpty { let (to, f) = wire.removeFirst(); to.handle(f) } }

    func testTypedOnBothSides() throws {
        let p = try pair()
        XCTAssertTrue(p.new.asksDigits); XCTAssertTrue(p.main.asksDigits); XCTAssertNil(p.main.digits)
        XCTAssertTrue(p.main.type(try XCTUnwrap(p.new.digits))); pass()
        XCTAssertEqual(p.main.step, .reply); XCTAssertEqual(p.new.name, "", "not before the check here")
        XCTAssertFalse(p.new.type("1")); XCTAssertEqual(p.new.wrong, 1)
        XCTAssertTrue(p.new.type(try XCTUnwrap(p.main.digits)))
        XCTAssertEqual(p.new.step, .confirm); XCTAssertEqual(p.new.name, "Sara"); XCTAssertEqual(p.new.label, "Windows home"); XCTAssertEqual(p.new.chats, 12)
        XCTAssertEqual(added, 0)
        p.new.agree(); pass()
        XCTAssertEqual(p.new.step, .done); XCTAssertEqual(p.main.step, .done); XCTAssertEqual(added, 1)
        XCTAssertEqual(joined?.list.has(p.dev.id), true); XCTAssertEqual(joined?.names[p.acct.id], "Windows home"); XCTAssertNil(joined?.merge)
    }

    func testAScannedCodeAsksOnce() throws {
        let p = try pair(.merge, scan: true)
        XCTAssertFalse(p.new.asksDigits)
        XCTAssertTrue(p.main.type(try XCTUnwrap(p.new.digits))); pass()
        XCTAssertEqual(p.new.step, .confirm)
        p.new.agree(); pass()
        XCTAssertEqual(p.main.step, .done)
        XCTAssertEqual(joined?.merge?.from, p.dev.id); XCTAssertEqual(joined?.merge?.ts, joined?.list.devices.first?.ts, "one time in both")
    }

    func testWhatEndsIt() throws {
        let q = try pair(.link, mainUse: .merge)
        XCTAssertEqual(q.main.step, .failed); XCTAssertEqual(q.new.step, .failed)
        let p = try pair()
        var proved = false
        p.main.ended = { proved = $0 }
        for _ in 0..<3 { p.main.type("x") }
        XCTAssertEqual(p.main.why, "digits"); XCTAssertTrue(proved); pass(); XCTAssertEqual(p.new.step, .failed)
        let s = try pair(); s.new.stop(); pass()
        XCTAssertEqual(s.main.why, "stopped"); XCTAssertEqual(added, 0)
    }

    func testCodesAndThePause() throws {
        XCTAssertNil(LinkCode.from("ABCD-EFG")); XCTAssertNil(LinkCode.from("ABCD-EFG0")); XCTAssertNil(LinkCode.from("ldc-link:1?r=ABCDEFGH&s=1&u=link&w=new"))
        let c = LinkCode(code: "ABCDEFGH"), a = String(repeating: "0b", count: 32), q = try XCTUnwrap(LinkCode.from(c.text(.move, server: server, account: a)))
        XCTAssertEqual(q.account, Bytes.unhex(a)); XCTAssertEqual(Linking.problem(q, .link, server: server), "link_other_use"); XCTAssertEqual(Linking.problem(q, .move, server: a), "link_other_server")
        let pause = LinkPause(store: try Store(path: nil))
        pause.failed(0); pause.failed(0); XCTAssertEqual(pause.until(), 0)
        pause.failed(0); XCTAssertEqual(pause.until(), 600_000); pause.failed(0); XCTAssertEqual(pause.until(), 1_200_000)
        pause.worked(); XCTAssertEqual(pause.until(), 0)
    }
}
