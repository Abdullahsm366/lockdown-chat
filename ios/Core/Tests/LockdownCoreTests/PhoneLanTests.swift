import Network
import XCTest
@testable import LockdownCore

/// Phones on one network, over real TCP connections on this computer.
final class PhoneLanTests: XCTestCase {
    private final class Phone {
        let q = DispatchQueue(label: "phone"), net = MeshTests.Net(1), p: MeshTests.Net.Phone, lan: PhoneLan
        init(seals: Bool = true) {
            let p = net.phones[0], net = net
            self.p = p
            lan = PhoneLan(q, p.engine, label: "lan", host: .init(card: { p.card }, now: { net.clock }, mayJoin: { _ in true }, changed: { _ in }))
            lan.seals = seals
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
        XCTAssertTrue(a.on { a.lan.isSealed(b.p.me.id) } && b.on { b.lan.isSealed(a.p.me.id) })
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
        // A called phone waits for the first word, which here is that of an older app
        c.send(content: PhoneLan.record(0, Data([1]) + Data(count: 32)), completion: .contentProcessed { _ in })
        // Hello, then a frame with the first word of the session: type 1 and 32 bytes
        wait("hello and the first frame") { q.sync { got.count >= 12 + 5 + 33 } }
        let mine = a.on { a.lan.token }
        q.sync { XCTAssertEqual(got.prefix(12), Data("LDS1".utf8) + mine); XCTAssertEqual(Bytes.hex(got.part(12, 18)), "000000002101") }
        // A record that is too long ends the link
        c.send(content: Data([0, 0, 4, 0, 1]), completion: .contentProcessed { _ in })
        wait("it hangs up") { q.sync { closed } }
        c.cancel()
    }

    /// The first version of this link knows nothing of sealing. Both ways round, messages still go.
    func testAnOlderAppStaysReachable() {
        for olderCalls in [true, false] {
            let a = Phone(seals: !olderCalls), b = Phone(seals: olderCalls)
            wait("both listen") { a.port != 0 && b.port != 0 }
            let port = b.port
            a.on { a.lan.dial("127.0.0.1", port) }
            wait("they know each other") { a.on { a.lan.people.map(\.id) } == [b.p.me.id] && b.on { b.lan.people.map(\.id) } == [a.p.me.id] }
            XCTAssertFalse(a.on { a.lan.isSealed(b.p.me.id) } || b.on { b.lan.isSealed(a.p.me.id) })
            _ = a.on { a.p.engine.send(b.p.me.id, "still here")! }
            wait("it arrives") { b.on { b.p.texts(a.p.me.id) } == ["still here"] }
            a.on { a.lan.stop() }; b.on { b.lan.stop() }
        }
    }

    /// Made by the Android app.
    func testTheSealMatchesTheVector() throws {
        let v = try XCTUnwrap(decode(Data(contentsOf: XCTUnwrap(Bundle.module.url(forResource: "direct-vector", withExtension: "json")))))
        func hex(_ k: String) -> Data { Bytes.unhex(v.str(k))! }
        let seed = hex("callerSeed")
        XCTAssertEqual(try Crypto.boxPublic(seed), hex("callerKey"))
        let s = try LinkSeal.opened(seed, hex("answer"), callerHello: hex("callerHello"), hostHello: hex("hostHello"))
        XCTAssertEqual(s.channel, hex("channel")); XCTAssertEqual(s.writes, hex("callerWrites")); XCTAssertEqual(s.reads, hex("hostWrites"))
        XCTAssertEqual(PeerSession.proof(Data(repeating: 0x33, count: 32), s.channel), v.str("authText"))
        var w = s
        for r in try XCTUnwrap(v["records"] as? [JSON]) { XCTAssertEqual(try w.seal(UInt8(r.int("kind")!), XCTUnwrap(Bytes.unhex(r.str("content")))), Bytes.unhex(r.str("sealed"))) }
    }
    func testTheSealRefusesWhatWasChanged() throws {
        let seed = Crypto.random(32), one = Crypto.random(12), two = Crypto.random(12), key = try Crypto.boxPublic(seed)
        let (h, answer) = try LinkSeal.answer(key, callerHello: one, hostHello: two)
        let c = try LinkSeal.opened(seed, answer, callerHello: one, hostHello: two)
        XCTAssertEqual(c.channel, h.channel); XCTAssertEqual(c.writes, h.reads); XCTAssertNotEqual(c.writes, c.reads)
        var from = c, to = h
        let first = try from.seal(0, Data("one".utf8)), second = try from.seal(2, Data())
        func body(_ r: Data) -> Data { r.part(5, r.count) }
        var early = to; XCTAssertNil(early.open(body(second)), "out of order")
        var bad = body(first); bad[bad.startIndex] ^= 1; XCTAssertNil(to.open(bad))
        let got = to.open(body(first)); XCTAssertEqual(got?.0, 0); XCTAssertEqual(got?.1, Data("one".utf8))
        XCTAssertNil(to.open(body(first)), "repeated")
        let empty = to.open(body(second)); XCTAssertEqual(empty?.0, 2); XCTAssertEqual(empty?.1.count, 0)
        // Another greeting gives another channel, and then nothing opens
        var other = try LinkSeal.opened(seed, answer, callerHello: two, hostHello: two)
        XCTAssertNotEqual(other.channel, h.channel); XCTAssertNil(other.open(body(first)))
        XCTAssertFalse(PhoneLan.fits(8, 1215)); XCTAssertFalse(PhoneLan.fits(1, 5)); XCTAssertFalse(PhoneLan.fits(10, 262_145)); XCTAssertTrue(PhoneLan.fits(10, 262_144))
    }

    func testOnlyNearAddresses() {
        func near(_ h: String) -> Bool { PhoneLan.isNear(.hostPort(host: .init(h), port: 1)) }
        for h in ["10.0.0.1", "192.168.8.125", "172.16.3.4", "172.31.0.1", "169.254.1.1", "127.0.0.1", "fe80::1", "fd00::5", "::1"] { XCTAssertTrue(near(h), h) }
        for h in ["8.8.8.8", "172.32.0.1", "192.169.0.1", "2001:db8::1", "example.org"] { XCTAssertFalse(near(h), h) }
    }
}
