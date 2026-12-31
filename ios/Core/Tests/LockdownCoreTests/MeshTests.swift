import XCTest
@testable import LockdownCore

/// Simulated phones whose data goes through the real Bluetooth fragmenter.
final class MeshTests: XCTestCase {
    final class Net {
        var clock: Int64 = 1_800_000_000_000
        var queue: [() -> Void] = []
        final class Phone {
            let store = try! Store(path: nil), me: Identity, card: Card
            var engine: Engine!
            var sessions: [String: PeerSession] = [:]
            init(_ n: String, _ net: Net) {
                me = try! .generate(now: net.clock); card = try! me.card(n, net.clock)
                engine = Engine(me, store) { net.clock }; engine.who = .everyone; engine.myCard = card
            }
            func texts(_ chat: String) -> [String] { store.messages(chat).map(\.text) }
        }
        var phones: [Phone] = []
        init(_ n: Int) { phones = (0..<n).map { Phone("phone \($0)", self) } }

        func connect(_ a: Phone, _ b: Phone) {
            func make(_ x: Phone, _ y: Phone, _ hosting: Bool) -> PeerSession {
                let r = Reassembler()
                return PeerSession(x.engine, label: "ble", hosting: hosting, host: .init(myCard: { x.card }, now: { self.clock }, send: { f, done in
                    self.queue.append {
                        guard let to = y.sessions[x.me.id], x.sessions[y.me.id] != nil else { return done(false) }
                        Fragmenter.split(f, 182).forEach { if let whole = r.accept($0) { to.onFrame(whole) } }
                        done(true)
                    }
                }))
            }
            a.sessions[b.me.id] = make(a, b, false); b.sessions[a.me.id] = make(b, a, true)
            a.sessions[b.me.id]!.start(); b.sessions[a.me.id]!.start(); run()
        }
        func cut(_ a: Phone, _ b: Phone) { a.sessions.removeValue(forKey: b.me.id)?.stop(); b.sessions.removeValue(forKey: a.me.id)?.stop(); run() }
        func run() { var n = 0; while !queue.isEmpty { queue.removeFirst()(); n += 1; precondition(n < 200_000, "loop") } }
    }

    func testAWrongServerClockCannotEraseKeys() throws {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        net.connect(a, b)
        XCTAssertFalse(a.engine.serverTime(net.clock + 400 * Engine.day)); XCTAssertFalse(a.engine.serverTime(.min))
        let m = a.engine.send(b.me.id, "still today")!; net.run()
        XCTAssertEqual(m.time, net.clock); XCTAssertEqual(b.texts(a.me.id), ["still today"])
        XCTAssertTrue(a.engine.serverTime(net.clock + 3_600_000))
        XCTAssertEqual(a.engine.send(b.me.id, "an hour later")!.time, net.clock + 3_600_000)
        // A key made while the clock was years ahead is replaced once the clock is right
        let me = try Identity.generate(now: net.clock + 900 * Engine.day)
        XCTAssertTrue(me.rotate(net.clock)); XCTAssertFalse(me.rotate(net.clock + 1000)); XCTAssertEqual(me.keyCount, 2)
        XCTAssertFalse(try me.card("x", (1 << 53) + 1).isValid)
    }

    func testInventedPeopleCannotFillThePhone() throws {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        net.connect(a, b)
        let session = b.sessions[a.me.id]!
        b.store.putCard(try Identity.generate(now: net.clock).card("from the server", net.clock))
        let friend = a.engine.send(b.me.id, "hello")!; net.run()
        for minute in 0..<3 {
            net.clock += 61_000
            for i in 0..<12 {
                let l = try (0..<50).map { try Identity.generate(now: net.clock).card("invented \(minute) \(i) \($0)", net.clock).json }
                session.onFrame(Data([PeerSession.Frame.cards]) + encode(l))
            }
        }
        let names = b.store.names().values
        XCTAssertLessThanOrEqual(names.count, 502)
        XCTAssertTrue(names.contains("from the server")); XCTAssertNotNil(b.store.card(a.me.id), "someone with messages stays")
        XCTAssertEqual(a.store.message(friend.key)?.status, .delivered)
        var kept = 0
        for _ in 0..<520 {
            let x = try Identity.generate(now: net.clock)
            let e = try Envelope.make(Envelope.privateType, from: x, to: b.card, encode(["k": "text", "text": "spam"]), now: net.clock, ttl: 1000)
            if b.engine.receive(e.bytes, hops: 1, via: "ble", from: session) == .new { kept += 1 }
        }
        XCTAssertEqual(kept, 500, "one link takes half")
        var shown = 0
        for _ in 0..<520 {
            let x = try Identity.generate(now: net.clock)
            let e = try Envelope.make(Envelope.room, from: x, to: nil, encode(["k": "text", "text": "hello"]), now: net.clock, ttl: 1000)
            if b.engine.receive(e.bytes, hops: 1, via: "ble", from: session) == .new { shown += 1 }
        }
        XCTAssertEqual(shown, 500, "counted apart from the private ones")
        var x = Budget(), n = 0
        let other = a.sessions[b.me.id]!
        for _ in 0..<600 where x.take(session, 0) { n += 1 }
        XCTAssertEqual(n, 500); XCTAssertTrue(x.take(other, 0), "others still have room")
        XCTAssertFalse(x.take(session, 1000)); XCTAssertTrue(x.take(session, 3_600_000))
        _ = a.engine.send(Engine.roomChat, "a neighbor"); net.run()
    }

    func testTheReceiptWaitsForTheCard() throws {
        let net = Net(1), b = net.phones[0], x = try Identity.generate(now: net.clock)
        for i in 0..<3 {
            let e = try Envelope.make(Envelope.privateType, from: x, to: b.card, encode(["k": "text", "text": "\(i)"]), now: net.clock, ttl: 1000)
            XCTAssertEqual(b.engine.receive(e.bytes, hops: 1, via: "server", from: nil), .new)
        }
        XCTAssertFalse(b.store.carried().contains { $0.env.type == Envelope.receipt })
        b.engine.learn(try x.card("X", net.clock))
        let r = b.store.carried().filter { $0.env.type == Envelope.receipt }
        XCTAssertEqual(r.count, 1); XCTAssertEqual((decode(r[0].env.plaintext(x))?["ids"] as? [String])?.count, 3)
        b.engine.learn(try x.card("Y", net.clock + 1))
        XCTAssertEqual(b.store.carried().filter { $0.env.type == Envelope.receipt }.count, 1)
    }

    func testDirectMessageAndReceipt() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        net.connect(a, b)
        let m = a.engine.send(b.me.id, "hello")!; net.run()
        XCTAssertEqual(b.texts(a.me.id), ["hello"])
        XCTAssertEqual(a.store.message(m.key)?.status, .delivered)
        XCTAssertFalse(a.store.carried().contains { $0.env.key == m.key })
    }

    func testChainOfPhonesRelays() {
        let net = Net(5), p = net.phones, a = p[0], e = p[4]
        for i in 0..<4 { net.connect(p[i], p[i + 1]) }
        a.store.putCard(e.card); e.store.putCard(a.card)
        let m = a.engine.send(e.me.id, "through four")!; net.run()
        XCTAssertEqual(e.texts(a.me.id), ["through four"])
        XCTAssertEqual(a.store.message(m.key)?.status, .delivered)
        p.forEach { x in XCTAssertFalse(x.store.carried().contains { $0.env.key == m.key }, "carrying stops after arrival") }
        p[1...3].forEach { XCTAssertTrue($0.store.chats().isEmpty, "the middle cannot read") }
    }

    func testCarriedByAWalkingPhone() {
        let net = Net(3), a = net.phones[0], mule = net.phones[1], c = net.phones[2]
        a.store.putCard(c.card)
        let m = a.engine.send(c.me.id, "later")!
        net.connect(a, mule); XCTAssertEqual(a.store.message(m.key)?.status, .onWay); net.cut(a, mule)
        net.clock += 3_600_000
        net.connect(mule, c); XCTAssertEqual(c.texts(a.me.id), ["later"]); net.cut(mule, c)
        net.connect(a, mule); XCTAssertEqual(a.store.message(m.key)?.status, .delivered)
    }

    func testOnlyTheRecipientEndsTheJourney() throws {
        let net = Net(4), a = net.phones[0], mule = net.phones[1], c = net.phones[2], other = net.phones[3]
        a.store.putCard(c.card)
        let m = a.engine.send(c.me.id, "hello")!, r = a.engine.send(Engine.roomChat, "to all")!
        net.connect(a, mule)
        func holds(_ p: Net.Phone, _ k: String) -> Bool { p.store.carried(k) != nil }
        for key in [m.key, r.key] {
            let e = try XCTUnwrap(a.store.carried(key)), wrong = Ack.of(other.me, e)
            XCTAssertTrue(wrong.isValid)
            for p in [a, mule] { XCTAssertFalse(p.engine.receiveAck(wrong, from: nil)); XCTAssertTrue(holds(p, key)); XCTAssertTrue(p.store.acks().isEmpty) }
        }
        let right = Ack.of(c.me, try XCTUnwrap(a.store.carried(m.key)))
        for p in [a, mule] { p.engine.receiveAck(right, from: nil); XCTAssertFalse(holds(p, m.key)) }
        XCTAssertNotEqual(a.store.message(m.key)?.status, .delivered, "only the receipt says so")
    }

    func testRoomBlockingAndRelayOff() {
        let net = Net(3), a = net.phones[0], b = net.phones[1], c = net.phones[2]
        net.connect(a, b); net.connect(b, c)
        a.engine.send(Engine.roomChat, "hi all"); net.run()
        XCTAssertEqual(c.texts(Engine.roomChat), ["hi all"])
        b.engine.relay = false
        a.engine.send(Engine.roomChat, "two"); net.run()
        XCTAssertEqual(b.texts(Engine.roomChat), ["hi all", "two"]); XCTAssertEqual(c.texts(Engine.roomChat), ["hi all"])
        b.store.setBlocked(a.me.id, true)
        a.engine.send(b.me.id, "are you there"); net.run()
        XCTAssertTrue(b.store.chats().isEmpty)
    }

    func testExpiryUnknownKindsAndRestart() throws {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        a.store.putCard(b.card)
        let m = a.engine.send(b.me.id, "too late")!
        net.clock += 8 * Engine.day
        a.store.cleanup(net.clock)
        XCTAssertEqual(a.store.message(m.key)?.status, .expired); XCTAssertTrue(a.store.carried().isEmpty)
        let odd = try Envelope.make(1, from: a.me, to: b.card, encode(["k": "hologram"]), now: net.clock, ttl: 100)
        XCTAssertEqual(b.engine.receive(odd.bytes, hops: 7, via: "ble", from: nil), .new)
        XCTAssertEqual(b.engine.receive(odd.bytes, hops: 7, via: "ble", from: nil), .duplicate)
        XCTAssertEqual(b.store.messages(a.me.id).map(\.kind), [.unsupported])
        XCTAssertEqual(b.store.unread(a.me.id), 1); XCTAssertEqual(b.store.chats().map(\.unread), [1])

        let path = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).path
        try Store(path: path)["name"] = "Sara"
        XCTAssertEqual(try Store(path: path)["name"], "Sara")
    }
}
