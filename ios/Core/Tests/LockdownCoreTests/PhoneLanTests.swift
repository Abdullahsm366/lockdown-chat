import Network
import XCTest
@testable import LockdownCore

/// Phones on one network, over real TCP connections on this computer.
final class PhoneLanTests: XCTestCase {
    private final class Phone {
        let q = DispatchQueue(label: "phone"), net = MeshTests.Net(1), p: MeshTests.Net.Phone, lan: PhoneLan
        init() {
            let p = net.phones[0], net = net
            self.p = p
            lan = PhoneLan(q, p.engine, label: "lan", host: .init(card: { p.card }, now: { net.clock }, mayJoin: { _ in true }, changed: { _ in }))
            q.sync { lan.start() }
        }
        func on<T>(_ b: () -> T) -> T { q.sync(execute: b) }
        var port: UInt16 { on { lan.listening ?? 0 } }
    }
    private func wait(_ what: String, _ ok: () -> Bool) {
        for _ in 0..<150 { if ok() { return }; Thread.sleep(forTimeInterval: 0.1) }
        XCTFail("did not happen: \(what)")
    }

    func testTwoPhonesTalkWithoutAServer() {
        let a = Phone(), b = Phone()
        wait("both listen") { a.port != 0 && b.port != 0 }
        // Bonjour may find the other first. Whoever calls, one link stays
        let port = b.port
        a.on { a.lan.dial("127.0.0.1", port) }
        wait("they know each other") { a.on { a.lan.people.map(\.id) } == [b.p.me.id] && b.on { b.lan.people.map(\.id) } == [a.p.me.id] }
        let m = a.on { a.p.engine.send(b.p.me.id, "no computer here")! }
        wait("it arrives") { b.on { b.p.texts(a.p.me.id) } == ["no computer here"] }
        wait("the receipt comes back") { a.on { a.p.store.message(m.key)?.status } == .delivered }
        XCTAssertEqual(b.on { b.p.store.messages(a.p.me.id).first?.via }, "lan")
        // The longest voice clip is one frame
        _ = b.on { b.p.engine.sendVoice(a.p.me.id, ms: 30_000, VoiceClip.pack((0..<600).map { _ in Crypto.random(100) })) }
        wait("the clip arrives") { a.on { a.p.store.messages(b.p.me.id).contains { $0.kind == .voice } } }
        b.on { b.lan.stop() }
        wait("the end is noticed") { a.on { a.lan.people.isEmpty } }
        a.on { a.lan.stop() }
    }

    /// Bytes as the document describes them, without this code on the other side.
    func testTheFormat() {
        XCTAssertEqual(Bytes.hex(PhoneLan.record(1, PhoneLan.bytes(258))), "010000000400000102"); XCTAssertEqual(Bytes.hex(PhoneLan.record(2)), "0200000000")
        XCTAssertEqual(PhoneLan.token(of: "ld-00112233aabbccdd"), "00112233aabbccdd"); XCTAssertNil(PhoneLan.token(of: "ld-0011")); XCTAssertNil(PhoneLan.token(of: "xx-00112233aabbccdd"))
        let a = Phone(); defer { a.on { a.lan.stop() } }
        wait("it listens") { a.port != 0 }
        let q = DispatchQueue(label: "raw"), c = NWConnection(host: "127.0.0.1", port: .init(rawValue: a.port)!, using: .tcp)
        var got = Data(), closed = false
        func read() { c.receive(minimumIncompleteLength: 1, maximumLength: 9999) { d, _, end, e in got += d ?? Data(); if end || e != nil { closed = true } else { read() } } }
        c.start(queue: q)
        c.send(content: Data("LDS1".utf8) + Data(repeating: 0, count: 8), completion: .contentProcessed { _ in })
        q.sync { read() }
        // Hello, then a frame with the first word of the session: type 1 and 32 bytes
        wait("hello and the first frame") { q.sync { got.count >= 12 + 5 + 33 } }
        let mine = a.on { a.lan.token }
        q.sync { XCTAssertEqual(got.prefix(12), Data("LDS1".utf8) + mine); XCTAssertEqual(Bytes.hex(got.part(12, 18)), "000000002101") }
        // A record that is too long ends the link
        c.send(content: Data([0, 0, 4, 0, 1]), completion: .contentProcessed { _ in })
        wait("it hangs up") { q.sync { closed } }
        c.cancel()
    }

    func testOnlyNearAddresses() {
        func near(_ h: String) -> Bool { PhoneLan.isNear(.hostPort(host: .init(h), port: 1)) }
        for h in ["10.0.0.1", "192.168.8.125", "172.16.3.4", "172.31.0.1", "169.254.1.1", "127.0.0.1", "fe80::1", "fd00::5", "::1"] { XCTAssertTrue(near(h), h) }
        for h in ["8.8.8.8", "172.32.0.1", "192.169.0.1", "2001:db8::1", "example.org"] { XCTAssertFalse(near(h), h) }
    }
}
