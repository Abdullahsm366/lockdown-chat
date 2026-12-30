import XCTest
@testable import LockdownCore

/// Byte for byte equality with what the server's code generates.
final class VectorsTests: XCTestCase {
    private var v: JSON = [:]
    private var alice: Identity!, bob: Identity!
    private var now: Int64 = 0, ttl: Int64 = 0
    private func h(_ k: String) -> Data { Bytes.unhex(v.str(k))! }
    private func o(_ k: String) -> JSON { v[k] as! JSON }
    private func text(_ d: Data?) -> String? { d.map { String(decoding: $0, as: UTF8.self) } }

    override func setUpWithError() throws {
        let url = try XCTUnwrap(Bundle.module.url(forResource: "test-vectors", withExtension: "json"))
        v = try XCTUnwrap(decode(Data(contentsOf: url)))
        alice = try Identity(signSeed: h("aliceSignSeed"), boxKeys: [BoxKey(seed: h("aliceBoxSeed"), created: 0, retired: 0)])
        bob = try Identity(signSeed: h("bobSignSeed"), boxKeys: [BoxKey(seed: h("bobBoxSeed"), created: 0, retired: 0)])
        now = v.int("createdMs")!; ttl = v.int("ttlSeconds")!
    }

    func testKeys() throws {
        XCTAssertEqual(alice.id, v.str("aliceSignPub"))
        XCTAssertEqual(try Bytes.hex(Crypto.boxPublic(alice.boxKeys[0].seed)), v.str("aliceBoxPub"))
        XCTAssertEqual(try Bytes.hex(Crypto.boxPublic(bob.boxKeys[0].seed)), v.str("bobBoxPub"))
    }

    func testCard() throws {
        let c = try XCTUnwrap(Card.from(o("card")), "the server's card is accepted")
        // CryptoKit signs with added randomness, so compare what is signed and not the signature
        let mine = try alice.card(c.name, c.ts)
        XCTAssertEqual(mine.signKey, c.signKey); XCTAssertEqual(mine.boxKey, c.boxKey); XCTAssertTrue(mine.isValid)
        XCTAssertFalse(Card(signKey: c.signKey, boxKey: c.boxKey, name: "other", ts: c.ts, sig: c.sig).isValid)
        for bad in ["", " Ahmad", "a\u{200f}b", "a\nb", String(repeating: "x", count: 41)] { XCTAssertFalse(Card.validName(bad), bad) }
        XCTAssertTrue(Card.validName(String(repeating: "x", count: 40)))
    }

    func testAuth() {
        let a = o("auth"), signed = "LDC1-auth\n\(a.str("serverId"))\n\(a.str("nonce"))".data
        XCTAssertTrue(Crypto.verify(alice.signPub, signed, a.str("sig").unb64!))
        XCTAssertTrue(Crypto.verify(alice.signPub, signed, alice.authSignature(a.str("serverId"), a.str("nonce")).unb64!))
        let id = a.str("serverId"), nonce = a.str("nonce"), fp = String(repeating: "ab", count: 32)
        XCTAssertTrue(Crypto.verify(alice.signPub, "LDC1-auth-tls\n\(id)\n\(nonce)\n\(fp)".data, alice.authSignature(id, nonce, fp: fp).unb64!))
        XCTAssertEqual(alice.joinProof("abcd-efgh-jkmn", a.str("nonce")), a.str("joinProof"))
    }

    func testSafetyNumber() {
        XCTAssertEqual(Crypto.safetyNumber(alice.signPub, bob.signPub), v.str("safetyNumber"))
        XCTAssertEqual(Crypto.safetyNumber(bob.signPub, alice.signPub), v.str("safetyNumber"))
    }

    func testFile() throws {
        let f = o("file"), key = Bytes.unhex(f.str("key"))!, plain = Bytes.unhex(f.str("plaintext"))!
        let sealed = try Crypto.sealFile(key, plain)
        XCTAssertEqual(Bytes.hex(sealed), f.str("blob"))
        XCTAssertEqual(Crypto.openFile(key, sealed), plain)
    }

    func testOpensWhatTheServerSealed() throws {
        for (name, type) in [("private", 1), ("receipt", 2), ("room", 3)] {
            let x = o(name)
            let e = try XCTUnwrap(Envelope.parse(Bytes.unhex(x.str("envelope"))!), name)
            XCTAssertEqual(text(e.plaintext(bob)), x.str("plaintext"), name)
            XCTAssertEqual(e.type, type); XCTAssertEqual(e.createdMs, now); XCTAssertEqual(e.ttlSeconds, ttl); XCTAssertEqual(e.senderId, alice.id)
        }
        let room = o("room")
        let mine = try Envelope.make(Envelope.room, from: alice, to: nil, room.str("plaintext").data, now: now, ttl: ttl, id: Data(repeating: 0x33, count: 16))
        let theirs = Bytes.unhex(room.str("envelope"))!
        XCTAssertEqual(mine.bytes.dropLast(64), theirs.dropLast(64))
    }

    func testProxyAndAck() {
        let p = o("proxy"), a = o("ackFor")
        let signed = "LDC1-proxy\n\(p.str("courier"))\n\(p.int("until")!)".data
        XCTAssertTrue([alice!, bob!].contains { Crypto.verify($0.signPub, signed, p.str("sig").unb64!) })
        XCTAssertTrue(Ack(key: a.str("key"), sig: a.str("sig")).isValid)
        XCTAssertFalse(Ack(key: String(a.str("key").dropLast()) + "2", sig: a.str("sig")).isValid)
        XCTAssertFalse(Ack(key: "||", sig: a.str("sig")).isValid)
    }

    func testRotationKeepsOldMailReadableThenErasesTheKey() throws {
        let me = try Identity.generate(now: now)
        let e = try Envelope.make(1, from: alice, to: me.card("a", 1), "old".data, now: now, ttl: ttl)
        XCTAssertFalse(me.rotate(now + Engine.day)); XCTAssertTrue(me.rotate(now + 7 * Engine.day))
        XCTAssertEqual(text(e.plaintext(me)), "old")
        let back = try Identity(exported: me.export())
        XCTAssertEqual(back.id, me.id); XCTAssertEqual(text(e.plaintext(back)), "old")
        _ = me.rotate(now + 20 * Engine.day); _ = me.rotate(now + 37 * Engine.day)
        XCTAssertNil(e.plaintext(me))
    }

    func testEveryFlippedByteIsRejected() {
        let good = Bytes.unhex(o("private").str("envelope"))!
        XCTAssertNotNil(Envelope.parse(good))
        for i in good.indices { var b = good; b[i] ^= 1; XCTAssertNil(Envelope.parse(b), "byte \(i)") }
        XCTAssertNil(Envelope.parse(good.dropLast()))
        for n in 0..<400 { _ = Envelope.parse(Crypto.random(n)) }
    }

    func testStrangerCannotRead() throws {
        let card = try bob.card("Badr", 1)
        let a = try Envelope.make(1, from: alice, to: card, "x".data, now: now, ttl: ttl), b = try Envelope.make(1, from: alice, to: card, "x".data, now: now, ttl: ttl)
        XCTAssertNil(a.plaintext(try Identity.generate(now: now)))
        XCTAssertEqual(text(a.plaintext(bob)), "x")
        XCTAssertNotEqual(a.bytes.part(101, 1221), b.bytes.part(101, 1221))
    }

    func testFragments() {
        XCTAssertEqual(Fragmenter.crc32("123456789".data), 0xCBF4_3926)
        for size in [1, 170, 171, 5000, 98305] {
            let frame = Crypto.random(size), r = Reassembler(), parts = Fragmenter.split(frame, 182)
            XCTAssertTrue(parts.allSatisfy { $0.count <= 182 })
            XCTAssertEqual(parts.compactMap(r.accept), [frame])
            if parts.count > 2 { XCTAssertEqual(parts.enumerated().filter { $0.offset != 1 }.compactMap { r.accept($0.element) }, []) }
        }
    }

    func testServerCodesAndAddresses() {
        let id = String(repeating: "a", count: 64), fp = String(repeating: "b", count: 64)
        let s = ServerInfo.fromQR("http://192.168.8.125:7480/#id=\(id)&tls=7443&fp=\(fp)&c=ABCD&w=My+home%2B&p=a%26b")
        XCTAssertEqual(s, ServerInfo(host: "192.168.8.125", port: 7443, id: id, fp: fp, code: "ABCD", ssid: "My home+", pass: "a&b"))
        for bad in ["", "hello", "http://1.2.3.4/", "http://1.2.3.4/#id=\(id)&tls=0&fp=\(fp)", "WIFI:S:x;;"] { XCTAssertNil(ServerInfo.fromQR(bad), bad) }
        XCTAssertEqual(ServerInfo.fromAddress("192.168.1.10"), ServerInfo(host: "192.168.1.10", port: 7443))
        XCTAssertEqual(ServerInfo.fromAddress("http://192.168.1.10:7480/")?.port, 7443)
        XCTAssertEqual(ServerInfo.fromAddress("192.168.1.10:9000")?.port, 9000)
        XCTAssertNil(ServerInfo.fromAddress("1.2.3.4:99999"))
    }
}
