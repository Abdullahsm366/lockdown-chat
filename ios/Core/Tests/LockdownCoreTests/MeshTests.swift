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
                engine = Engine(me, store) { net.clock }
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
