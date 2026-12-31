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

    func testRequests() throws {
        let q = o("requests"), store = try Store(path: nil), engine = Engine(bob, store) { [now] in now + 60_000 }
        let id = q.str("key").replacingOccurrences(of: "|", with: ":")
        var names: [String: String] = [:]
        for s in q["states"] as! [JSON] {
            let e = try XCTUnwrap(Envelope.parse(Bytes.unhex(s.str("envelope"))!), s.str("name"))
            names[e.key] = s.str("name")
            engine.receive(e.bytes, hops: 1, via: "server", from: nil)
            XCTAssertEqual(store.help(id).flatMap { names[$0.key] }, s.str("current"), s.str("name"))
        }
        func kind(_ text: String) throws -> Message? {
            let e = try Envelope.make(Envelope.room, from: .generate(now: now), to: nil, text.data, now: now, ttl: ttl)
            engine.receive(e.bytes, hops: 1, via: "server", from: nil)
            return store.message(e.key)
        }
        for p in q["plainText"] as! [JSON] {
            // Without any text there is nothing to show
            XCTAssertEqual(try kind(p.str("plaintext"))?.kind, exact(p.str("plaintext").data)?.str("text").isEmpty == true ? nil : .text, p.str("why"))
        }
        for p in q["accepted"] as! [JSON] {
            let m = try XCTUnwrap(kind(p.str("plaintext")), p.str("why")), h = try XCTUnwrap(store.help(m.text), p.str("why"))
            XCTAssertEqual([h.kind.rawValue, h.state.rawValue, h.place, "\(h.v)"], [p.str("c"), p.str("s"), p.str("place"), "\(p.int("v") ?? 0)"], p.str("why"))
        }
        let u = q["unknownCategory"] as! JSON, m = try XCTUnwrap(kind(u.str("plaintext")))
        XCTAssertEqual(m.kind, .help); XCTAssertEqual(store.help(m.text)?.kind.rawValue, u.str("shownAs"))
        for k in ["offer", "offerOff"] {
            let e = try XCTUnwrap(Envelope.parse(Bytes.unhex(o(k).str("envelope"))!), k)
            XCTAssertEqual(text(e.plaintext(bob)), o(k).str("plaintext"))
        }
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

    func testFileNames() {
        XCTAssertEqual(FileNote.cleanName("../../etc/passwd"), "passwd"); XCTAssertEqual(FileNote.cleanName("C:\\a\\b.txt"), "b.txt")
        XCTAssertEqual(FileNote.cleanName("photo\u{202e}gpj.exe"), "photogpj.exe"); XCTAssertEqual(FileNote.cleanName(" .. "), "file")
        XCTAssertEqual(FileNote.cleanName(String(repeating: "a", count: 300) + ".pdf").count, 100)
        let n = FileNote(name: "a.jpg", mime: "image/jpeg", size: 5, ms: 0, w: 3, h: 4, thumb: "AAAA")
        XCTAssertEqual(FileNote.from(text: n.text), n)
        var bad = n.json; bad["size"] = -1; XCTAssertNil(FileNote.from(bad))
        bad = n.json; bad["blob"] = "../x"; XCTAssertNil(FileNote.from(bad))
        bad = n.json; bad["mime"] = "text/html; x"; bad["w"] = Int64.max; XCTAssertEqual(FileNote.from(bad)?.mime, "application/octet-stream"); XCTAssertEqual(FileNote.from(bad)?.w, 20_000)
    }

    func testVoice() throws {
        let clip = VoiceClip.pack([Data([1, 2, 3]), Data(repeating: 7, count: 300)])
        XCTAssertEqual(VoiceClip.unpack(clip)?.map(\.count), [3, 300])
        XCTAssertNil(VoiceClip.unpack(clip.dropLast())); XCTAssertNil(VoiceClip.unpack(clip + [0])); XCTAssertNil(VoiceClip.unpack(Data())); XCTAssertNil(VoiceClip.unpack(Data([0, 0])))
        // Two seconds of a 440 Hz tone through the system's Opus and back
        let e = try XCTUnwrap(OpusEncoder())
        let tone = (0..<96_000).map { (i: Int) -> Int16 in let a: Double = Double(i) * 2.0 * Double.pi * 440.0 / 48_000.0; return Int16(12_000.0 * sin(a)) }
        let packets = stride(from: 0, to: tone.count, by: 960).flatMap { (i: Int) -> [Data] in e.encode(Array(tone[i..<(i + 960)])) }
        XCTAssertGreaterThan(packets.count, 95); XCTAssertLessThanOrEqual(packets.count, 100)
        XCTAssertLessThan(packets.reduce(0) { $0 + $1.count }, 6000, "about 16 kbit/s")
        XCTAssertTrue(packets.allSatisfy { $0[0] & 3 == 0 }, "one frame in each packet")
        let wav = try XCTUnwrap(VoiceClip.wav(VoiceClip.pack(packets)))
        let pcm = wav.dropFirst(44).withUnsafeBytes { Array($0.bindMemory(to: Int16.self)) }
        XCTAssertGreaterThan(pcm.count, 90_000)
        let middle: [Int16] = Array(pcm[24_000..<72_000])
        var crossings = 0
        for i in 1..<middle.count where (middle[i] < 0) != (middle[i - 1] < 0) { crossings += 1 }
        XCTAssertEqual(Double(crossings) / 2, 440, accuracy: 15, "the same tone")
        XCTAssertNil(VoiceClip.wav(Data([9])))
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

    func testTheLastKeySurvivesAClockThatWasWrong() throws {
        for wrong in [-60, 400] as [Int64] {
            let me = try Identity.generate(now: now)
            let e = try Envelope.make(1, from: alice, to: me.card("a", 1), "late".data, now: now, ttl: ttl)
            _ = me.rotate(now + wrong * Engine.day)
            XCTAssertEqual(text(e.plaintext(me)), "late")
            if wrong < 0 { _ = me.rotate(now + Engine.day); XCTAssertEqual(text(e.plaintext(me)), "late") }
        }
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
