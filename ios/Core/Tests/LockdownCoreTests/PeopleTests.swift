import XCTest
@testable import LockdownCore

/// Who may write to me, the call history, hidden mode, and what lies on the phone.
final class PeopleTests: XCTestCase {
    private typealias Net = MeshTests.Net

    private func requests(_ p: Net.Phone) -> [[String]] { p.store.requests().map { $0.messages.map(\.text) } }

    func testARequestWaitsForTheAnswer() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        b.engine.who = .ask
        var asked: [Bool] = [], shown = 0
        b.engine.onRequest = { _, first in asked.append(first) }; b.engine.onMessage = { _ in shown += 1 }
        net.connect(a, b)
        let sent = (1...7).map { a.engine.send(b.me.id, "m\($0)")! }; net.run()
        XCTAssertEqual(requests(b), [["m1", "m2", "m3", "m4", "m5"]]); XCTAssertEqual(asked, [true, false, false, false, false])
        XCTAssertEqual(shown, 0); XCTAssertTrue(b.store.chats().isEmpty); XCTAssertTrue(b.texts(a.me.id).isEmpty)
        XCTAssertTrue(sent.allSatisfy { a.store.message($0.key)?.status != .delivered }, "no receipt yet")

        b.engine.accept(a.me.id); net.run()
        XCTAssertEqual(b.texts(a.me.id), ["m1", "m2", "m3", "m4", "m5"]); XCTAssertTrue(b.store.requests().isEmpty)
        XCTAssertEqual(sent.map { a.store.message($0.key)?.status == .delivered }, [true, true, true, true, true, false, false], "what was dropped is not called received")
        let more = a.engine.send(b.me.id, "thanks")!; net.run()
        XCTAssertEqual(a.store.message(more.key)?.status, .delivered); XCTAssertEqual(shown, 1)
        // Without its messages the person is still accepted
        b.store.deleteChat(a.me.id)
        a.engine.send(b.me.id, "again"); net.run()
        XCTAssertEqual(b.texts(a.me.id), ["again"])
    }

    /// Whoever waits, was refused or blocked, or met "nobody new" sees the same.
    func testTheSenderCannotTellTheAnswers() {
        var seen: [String] = []
        for way in ["ask", "refused", "blocked", "nobody"] {
            let net = Net(2), a = net.phones[0], b = net.phones[1]
            b.engine.who = way == "nobody" ? .nobody : .ask
            net.connect(a, b)
            if way == "refused" { b.engine.refuse(a.me.id) }
            if way == "blocked" { b.engine.block(a.me.id, true) }
            let m = a.engine.send(b.me.id, "hello")!; net.run()
            XCTAssertFalse(a.store.carried().contains { $0.env.key == m.key }, "it is not sent again")
            seen.append("\(a.store.message(m.key)!.status) \(a.store.acks().count) \(b.store.acks().count) \(b.store.carried().count)")
            XCTAssertEqual(b.store.requests().count, way == "ask" ? 1 : 0); XCTAssertTrue(b.store.chats().isEmpty)
            XCTAssertNil(b.engine.opened(a.me.id, a.engine.signal(b.me.id, ["k": "call"])!))
        }
        XCTAssertEqual(Set(seen).count, 1, "\(seen)")
    }

    func testRefusingWritingBackAndBlocking() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        b.engine.who = .ask
        net.connect(a, b)
        a.engine.send(b.me.id, "one"); net.run()
        b.engine.refuse(a.me.id); XCTAssertTrue(b.store.requests().isEmpty)
        a.engine.send(b.me.id, "two"); net.run()
        XCTAssertTrue(b.store.requests().isEmpty); XCTAssertEqual(b.store.refused(), [a.me.id])
        // Writing to them lifts it
        b.engine.send(a.me.id, "sorry"); net.run()
        XCTAssertTrue(b.store.refused().isEmpty)
        a.engine.send(b.me.id, "three"); net.run()
        XCTAssertEqual(b.texts(a.me.id), ["sorry", "three"])
        a.engine.send(Engine.roomChat, "to all"); net.run(); XCTAssertEqual(b.texts(Engine.roomChat), ["to all"])
        b.engine.block(a.me.id, true)
        XCTAssertTrue(b.texts(Engine.roomChat).isEmpty); XCTAssertNil(b.store.lastMessage(Engine.roomChat))
        a.engine.send(b.me.id, "four"); a.engine.send(Engine.roomChat, "five"); net.run()
        XCTAssertEqual(b.texts(a.me.id), ["sorry", "three"])
        b.engine.block(a.me.id, false)
        a.engine.send(b.me.id, "six"); net.run()
        XCTAssertEqual(b.texts(a.me.id), ["sorry", "three", "six"], "still accepted from before")
    }

    /// Invented people push out each other, never somebody this phone has known for a day.
    func testManyStrangers() throws {
        let net = Net(1), b = net.phones[0]
        b.engine.who = .ask
        func stranger(_ text: String, known: Bool = false) throws -> String {
            let x = try Identity.generate(now: net.clock), e = try Envelope.make(1, from: x, to: b.card, encode(["k": "text", "text": text]), now: net.clock, ttl: 1000)
            let id = Bytes.hex(x.signPub)
            if known { b.store.meet(id, net.clock - 2 * Engine.day) }
            XCTAssertEqual(b.engine.receive(e.bytes, hops: 7, via: "ble", from: nil), .new)
            return id
        }
        let old = try (0..<10).map { try stranger("old \($0)", known: true) }
        let new = try (0..<60).map { try stranger("new \($0)") }
        var now = Set(b.store.requests().map(\.id))
        XCTAssertEqual(now.count, 45); XCTAssertTrue(now.isSuperset(of: old)); XCTAssertTrue(now.isSuperset(of: new.suffix(35))); XCTAssertEqual(b.store.dropped, 25)
        // What shows nothing takes no place and pushes nobody out
        for _ in 0..<40 {
            let x = try Identity.generate(now: net.clock), e = try Envelope.make(1, from: x, to: b.card, encode(["k": "call", "op": "offer"]), now: net.clock, ttl: 1000)
            XCTAssertEqual(b.engine.receive(e.bytes, hops: 7, via: "ble", from: nil), .new)
        }
        XCTAssertEqual(Set(b.store.requests().map(\.id)), now); XCTAssertEqual(b.store.dropped, 25)
        let late = try (0..<20).map { try stranger("late \($0)", known: true) }
        now = Set(b.store.requests().map(\.id))
        XCTAssertEqual(now.count, 50); XCTAssertTrue(now.isSuperset(of: old + late))
        b.store.cleanup(net.clock + 31 * Engine.day)
        XCTAssertTrue(b.store.requests().isEmpty)
    }

    func testAMissedCallInARequestReachesTheHistory() {
        let net = Net(2), a = net.phones[0], b = net.phones[1], call = String(repeating: "ab", count: 16)
        b.engine.who = .ask
        net.connect(a, b)
        a.engine.sendMissed(b.me.id, call); net.run()
        XCTAssertEqual(b.store.requests().first?.messages.map(\.kind), [.missed]); XCTAssertTrue(b.store.callLog().isEmpty)
        b.engine.accept(a.me.id)
        XCTAssertEqual(b.store.callLog().map { "\($0.id == call) \($0.outgoing) \($0.result)" }, ["true false missed"])
        b.store.deleteCall(call); XCTAssertTrue(b.store.callLog().isEmpty)
    }

    /// "Everyone" lets people in and does not accept them for good.
    func testEveryoneIsNotForGood() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        net.connect(a, b)
        a.engine.send(b.me.id, "one"); net.run()
        XCTAssertEqual(b.texts(a.me.id), ["one"]); XCTAssertFalse(b.store.isAccepted(a.me.id))
        b.engine.who = .ask
        a.engine.send(b.me.id, "two"); net.run()
        XCTAssertEqual(requests(b), [["two"]]); XCTAssertEqual(b.texts(a.me.id), ["one"])
        b.engine.accept(a.me.id); XCTAssertEqual(b.texts(a.me.id), ["one", "two"])
    }

    /// Nobody handed out this person's card, so it comes inside the message, and an answer finds its way.
    func testAHiddenPersonBringsTheirCard() throws {
        let net = Net(3), a = net.phones[0], b = net.phones[1], c = net.phones[2]
        a.engine.hidden = true; a.store.putCard(b.card)
        func pass(_ from: Net.Phone, _ to: Net.Phone) { for x in from.store.carried() { to.engine.receive(x.env.bytes, hops: 7, via: "server", from: nil) } }
        let m = a.engine.send(b.me.id, "it is me")!
        pass(a, b)
        XCTAssertEqual(b.store.card(a.me.id)?.name, a.card.name); XCTAssertEqual(b.texts(a.me.id), ["it is me"])
        b.engine.send(a.me.id, "welcome"); pass(b, a)
        XCTAssertEqual(a.texts(b.me.id), ["it is me", "welcome"]); XCTAssertEqual(a.store.message(m.key)?.status, .delivered)
        XCTAssertNil(a.engine.send(Engine.roomChat, "oops"), "the room would show the identity")
        // Somebody else's card proves nothing
        let e = try Envelope.make(1, from: a.me, to: b.card, encode(["k": "text", "text": "x", "card": c.card.json]), now: net.clock, ttl: 1000)
        b.engine.receive(e.bytes, hops: 7, via: "server", from: nil)
        XCTAssertNil(b.store.card(c.me.id))
    }

    // MARK: On the phone's disk

    func testTheDatabaseIsEncryptedAndAnOldOneIsConverted() throws {
        let path = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).path, key = Crypto.random(32)
        func everything() throws -> Data { try ["", "-wal", "-shm"].reduce(into: Data()) { d, end in if FileManager.default.fileExists(atPath: path + end) { d += try Data(contentsOf: URL(filePath: path + end)) } } }
        let friend = String(repeating: "a1", count: 32), known = String(repeating: "b2", count: 32), secret = "meet at the old well"
        do {
            // As version 0.2.0 left it
            let old = try Store(path: path)
            old.add(Message(key: "k1", chat: friend, sender: friend, mine: false, kind: .text, text: secret, time: 5, status: .delivered, via: "ble"))
            old.add(Message(key: "k2", chat: Engine.roomChat, sender: known, mine: false, kind: .text, text: "hi", time: 6, status: .delivered, via: "ble"))
            old.putMedia("k1", Data("sound of a voice".utf8), heard: false); old["name"] = "Sara"
            old.forgetVersion()
        }
        XCTAssertTrue(Store.isPlain(path)); XCTAssertNotNil(try everything().range(of: Data(secret.utf8)))
        // One that was cut short lies beside it
        try Data("half".utf8).write(to: URL(filePath: path + ".new"))

        for _ in 0..<2 {
            let s = try Store(path: path, key: key)
            XCTAssertEqual(s.messages(friend).map(\.text), [secret]); XCTAssertEqual(s.media("k1"), Data("sound of a voice".utf8)); XCTAssertEqual(s["name"], "Sara")
            XCTAssertTrue(s.isAccepted(friend), "conversations stay conversations"); XCTAssertFalse(s.isAccepted(known))
            XCTAssertEqual(s.cipher?.hasPrefix("4.22.0"), true, s.cipher ?? "no encryption")
            XCTAssertFalse(Store.isPlain(path)); XCTAssertFalse(FileManager.default.fileExists(atPath: path + ".new"))
            s["later"] = secret
            for word in [secret, "sound of a voice", "Sara", friend, "SQLite format"] { XCTAssertNil(try everything().range(of: Data(word.utf8)), "readable: \(word)") }
        }
        XCTAssertThrowsError(try Store(path: path, key: Crypto.random(32)), "another key opens nothing"); XCTAssertThrowsError(try Store(path: path))
        XCTAssertEqual(try Store(path: path, key: key)["name"], "Sara", "and nothing was harmed")
    }

    func testOldFilesBecomeEncrypted() throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString), q = DispatchQueue(label: "f"), body = Crypto.random(50_000)
        let t = try Transfers(dir, Store(path: nil), queue: q, now: { 0 }, host: .init(server: { nil }, waiting: { [] }, uploaded: { _, _ in }, changed: {}))
        let n = FileNote(name: "photo.jpg", mime: "image/jpeg", size: Int64(body.count)), short = FileNote(name: "x", mime: "image/jpeg", size: 100)
        try body.write(to: dir.appending(path: n.blob)); try Data(count: 5).write(to: dir.appending(path: short.blob))
        t.adopt([n, short])
        XCTAssertEqual(t.open(n), body); XCTAssertFalse(FileManager.default.fileExists(atPath: dir.appending(path: n.blob).path))
        XCTAssertFalse(t.has(short)); XCTAssertFalse(t.isGone(short), "one that does not fit is not thrown away")
        t.delete(n.blob); XCTAssertTrue(t.isGone(n))
    }

    /// A record that holds more than this app explains is not agreed to by mistake.
    func testAnUnknownRecord() {
        for ok: Any? in [nil, NSNull(), ["v": 1, "days": 30] as JSON] { XCTAssertFalse(RecordRule.isStrange(ok)) }
        for bad: Any? in [["v": 2, "days": 30] as JSON, ["v": 1] as JSON, "yes"] { XCTAssertTrue(RecordRule.isStrange(bad)) }
    }
}
