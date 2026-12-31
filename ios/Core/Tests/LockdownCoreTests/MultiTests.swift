import XCTest
@testable import LockdownCore

/// One person on several devices, and what others see of it. The phones talk over simulated Bluetooth, without a server.
final class MultiTests: XCTestCase {
    private typealias Net = MeshTests.Net
    private typealias Phone = MeshTests.Net.Phone

    /// What a server that has no list of this person answers.
    private func began(_ p: Phone) { p.engine.devices.handle(["t": "devs", "id": p.me.id, "list": [JSON]()]) }
    private func connectAll(_ net: Net) {
        for i in net.phones.indices { for j in net.phones.indices where j > i { net.connect(net.phones[i], net.phones[j]) } }
    }
    private func link(_ net: Net, _ main: Phone, _ new: Phone, _ use: LinkEnd.Use = .link) throws {
        var wire: [(Linking, JSON)] = []
        let id = String(repeating: "0a", count: 32), now = { net.clock }
        let p = Linking(use, isNew: false, server: id, typed: nil, main.me, main.engine.devices.host("Computer"), now: now)
        let n = Linking(use, isNew: true, server: id, typed: LinkCode.from(p.qr), new.me, new.engine.devices.host("iPhone"), now: now)
        func run() { while !wire.isEmpty { let (to, f) = wire.removeFirst(); to.handle(f) } }
        p.begin { wire.append((n, $0)) }; n.begin { wire.append((p, $0)) }
        wire = []
        [n, p].forEach { $0.handle(["t": "link.open", "r": p.code.code, "met": true]) }; run()
        XCTAssertTrue(p.type(try XCTUnwrap(n.digits))); run()
        n.agree(); run()
        XCTAssertEqual(n.step, .done, n.why); XCTAssertEqual(p.step, .done, p.why)
        net.run()
    }

    func testOneConversationOnBoth() throws {
        let net = Net(3), main = net.phones[0], comp = net.phones[1], friend = net.phones[2]
        [main, friend].forEach(began)
        connectAll(net)
        main.engine.accept(friend.me.id)
        try link(net, main, comp)
        XCTAssertEqual(comp.engine.devices.account, main.me.id); XCTAssertTrue(comp.engine.devices.isLinked)
        XCTAssertTrue(comp.store.isAccepted(friend.me.id), "what was decided comes along")
        XCTAssertEqual(comp.engine.devices.rows.map(\.name), ["Computer", nil]); XCTAssertEqual(main.engine.devices.rows.map(\.name), [nil, "iPhone"])

        let a = main.engine.send(friend.me.id, "one")!; net.run()
        XCTAssertEqual(friend.texts(main.me.id), ["one"]); XCTAssertEqual(comp.texts(friend.me.id), ["one"])
        XCTAssertEqual(main.store.message(a.key)?.status, .delivered)
        XCTAssertEqual(comp.store.messages(friend.me.id).map(\.mine), [true]); XCTAssertEqual(comp.store.messages(friend.me.id).first?.status, .delivered)

        let b = friend.engine.send(main.me.id, "two")!; net.run()
        XCTAssertEqual(main.texts(friend.me.id), ["one", "two"]); XCTAssertEqual(comp.texts(friend.me.id), ["one", "two"], "once on each")
        XCTAssertEqual(friend.store.message(b.key)?.status, .delivered)

        let c = comp.engine.send(friend.me.id, "three")!; net.run()
        XCTAssertEqual(friend.texts(main.me.id), ["one", "two", "three"], "one person, whichever device wrote")
        XCTAssertTrue(friend.texts(comp.me.id).isEmpty); XCTAssertEqual(friend.store.chats().count, 1)
        XCTAssertEqual(main.texts(friend.me.id), ["one", "two", "three"]); XCTAssertEqual(comp.texts(friend.me.id), ["one", "two", "three"])
        XCTAssertEqual(comp.store.message(c.key)?.status, .delivered)

        // Blocked on one is blocked on both, and for every device of that person
        comp.engine.block(friend.me.id, true); net.run()
        XCTAssertTrue(main.store.isBlocked(friend.me.id))
    }

    func testAFriendWithAnOlderApp() throws {
        let net = Net(3), main = net.phones[0], comp = net.phones[1], friend = net.phones[2]
        began(main); connectAll(net)
        try link(net, main, comp)
        // Without a list of theirs, the first device writes for the other
        let m = comp.engine.send(friend.me.id, "through the first")!; net.run()
        XCTAssertEqual(friend.texts(main.me.id), ["through the first"]); XCTAssertTrue(friend.texts(comp.me.id).isEmpty)
        XCTAssertEqual(main.texts(friend.me.id), ["through the first"])
        XCTAssertEqual(comp.store.message(m.key)?.status, .delivered); XCTAssertEqual(comp.store.messages(friend.me.id).count, 1)
        // An answer to the first device only is passed on
        let old = try Envelope.make(Envelope.privateType, from: friend.me, to: main.card, encode(["k": "text", "text": "only to one"]), now: net.clock, ttl: 1000)
        main.engine.receive(old.bytes, hops: 1, via: "ble", from: nil); net.run()
        XCTAssertEqual(comp.texts(friend.me.id), ["through the first", "only to one"])
    }

    func testARemovedDevice() throws {
        let net = Net(3), main = net.phones[0], comp = net.phones[1], friend = net.phones[2]
        [main, friend].forEach(began); connectAll(net)
        try link(net, main, comp)
        main.engine.send(friend.me.id, "before"); net.run()
        main.engine.devices.remove(comp.me.id); net.run()
        XCTAssertTrue(comp.engine.devices.isRemoved); XCTAssertTrue(comp.engine.devices.wasTold)
        main.engine.send(friend.me.id, "after"); net.run()
        friend.engine.send(main.me.id, "answer"); net.run()
        XCTAssertEqual(comp.texts(friend.me.id), ["before"]); XCTAssertEqual(main.texts(friend.me.id), ["before", "after", "answer"])
        // It goes on writing in the name of the account
        let list = try XCTUnwrap(comp.engine.devices.own.list)
        let e = try Envelope.make(Envelope.privateType, from: comp.me, to: friend.card, encode(["k": "text", "text": "still me", "as": ["acct": main.me.id, "n": list.n], "devs": list.json] as JSON), now: net.clock, ttl: 1000)
        friend.engine.receive(e.bytes, hops: 1, via: "ble", from: nil)
        XCTAssertFalse(friend.texts(main.me.id).contains("still me"))
    }

    func testWhatADeviceMayNotSay() throws {
        let net = Net(4), main = net.phones[0], comp = net.phones[1], friend = net.phones[2], stranger = net.phones[3]
        [main, friend].forEach(began); connectAll(net)
        try link(net, main, comp)
        func say(_ from: Phone, _ to: Phone, _ o: JSON) throws {
            let e = try Envelope.make(Envelope.privateType, from: from.me, to: to.card, encode(o.merging(["k": "self"]) { a, _ in a }), now: net.clock, ttl: 1000)
            to.engine.receive(e.bytes, hops: 1, via: "ble", from: nil)
        }
        let words: JSON = ["op": "in", "from": friend.me.id, "m": String(repeating: "ab", count: 16), "ts": net.clock, "body": ["k": "text", "text": "never said"]]
        try say(comp, main, words)
        XCTAssertTrue(main.texts(friend.me.id).isEmpty, "nobody asked for it")
        for to in [main, comp] { try say(stranger, to, words); try say(stranger, to, ["op": "out"]); XCTAssertTrue(to.texts(friend.me.id).isEmpty) }
        try say(main, comp, words)
        XCTAssertEqual(comp.texts(friend.me.id), ["never said"])
        // A time far ahead counts as now, so a later answer still holds
        try say(comp, main, ["op": "people", "list": [["id": friend.me.id, "bar": "blocked", "ts": net.clock + 90 * Engine.day] as JSON]])
        XCTAssertTrue(main.store.isBlocked(friend.me.id))
        net.clock += 1000
        try say(comp, main, ["op": "people", "list": [["id": friend.me.id, "ok": true, "ts": net.clock] as JSON]])
        XCTAssertFalse(main.store.isBlocked(friend.me.id))
        // The claim of an account without its list waits, and shows nothing
        let e = try Envelope.make(Envelope.privateType, from: stranger.me, to: friend.card, encode(["k": "text", "text": "I am the first", "as": ["acct": main.me.id, "n": 9]] as JSON), now: net.clock, ttl: 1000)
        friend.engine.receive(e.bytes, hops: 1, via: "ble", from: nil)
        XCTAssertTrue(friend.texts(main.me.id).isEmpty); XCTAssertTrue(friend.texts(stranger.me.id).isEmpty)
    }

    func testTwoAccountsBecomeOne() throws {
        let net = Net(3), stays = net.phones[0], goes = net.phones[1], friend = net.phones[2]
        net.phones.forEach(began); connectAll(net)
        friend.engine.send(goes.me.id, "to the old one"); friend.engine.send(stays.me.id, "to the other"); net.run()
        try link(net, stays, goes, .merge)
        XCTAssertFalse(goes.engine.devices.isLinked, "nothing changes yet"); XCTAssertEqual(goes.engine.devices.waiting.count, 1); XCTAssertEqual(stays.engine.devices.waiting.count, 1)
        // The friend hears both parts from a server
        let list = try XCTUnwrap(stays.engine.devices.own.list), m = try XCTUnwrap(stays.engine.devices.merges[goes.me.id]?.open.first?.merge)
        friend.engine.devices.handle(["t": "devs", "list": [["list": list.json, "cards": [stays.card.json, goes.card.json], "merges": [["merge": m.json]]] as JSON]])
        friend.engine.send(goes.me.id, "still two"); net.run()
        XCTAssertEqual(goes.texts(friend.me.id), ["to the old one", "still two"]); XCTAssertEqual(stays.texts(friend.me.id), ["to the other"])

        net.clock += MergeRecord.wait + 1
        net.phones.forEach { $0.engine.devices.tidy() }; net.run()
        XCTAssertTrue(goes.engine.devices.isLinked); XCTAssertEqual(goes.engine.devices.account, stays.me.id)
        XCTAssertEqual(friend.store.chats().map(\.id), [stays.me.id])
        XCTAssertEqual(Set(friend.texts(stays.me.id)), ["to the old one", "to the other", "still two", ""], "with the line that says so")
        friend.engine.send(stays.me.id, "to both"); net.run()
        XCTAssertEqual(goes.texts(friend.me.id).last, "to both"); XCTAssertEqual(stays.texts(friend.me.id).last, "to both")
    }

    func testAStoppedMerge() throws {
        let net = Net(2), stays = net.phones[0], goes = net.phones[1]
        net.phones.forEach(began); connectAll(net)
        try link(net, stays, goes, .merge)
        stays.engine.devices.stopMerge(goes.me.id)
        XCTAssertTrue(stays.engine.devices.waiting.isEmpty); XCTAssertEqual(stays.engine.devices.own.list?.devices.count, 0, "it leaves the list")
        let stop = try XCTUnwrap(stays.engine.devices.merges[goes.me.id]?.list.last?.stop)
        goes.engine.devices.handle(["t": "devs", "list": [["merges": [["stop": stop.json]]] as JSON]])
        XCTAssertTrue(goes.engine.devices.waiting.isEmpty)
        net.clock += MergeRecord.wait + 1
        net.phones.forEach { $0.engine.devices.tidy() }
        XCTAssertFalse(goes.engine.devices.isLinked)
    }

    /// The private name of a message may be chosen, so it can be that of a line in the room.
    func testNothingReplacesAMessage() throws {
        let net = Net(2), a = net.phones[0], b = net.phones[1], id = Crypto.random(16), name = Bytes.hex(id)
        let one = try Envelope.make(Envelope.privateType, from: a.me, to: b.card, encode(["k": "text", "text": "private", "as": ["acct": a.me.id, "n": 0, "m": name] as JSON]), now: net.clock, ttl: 1000)
        b.engine.receive(one.bytes, hops: 1, via: "ble", from: nil)
        XCTAssertEqual(b.texts(a.me.id), ["private"])
        let two = try Envelope.make(Envelope.room, from: a.me, to: nil, encode(["k": "text", "text": "room"]), now: net.clock, ttl: 1000, id: id)
        XCTAssertEqual(b.engine.receive(two.bytes, hops: 5, via: "ble", from: nil), .new)
        XCTAssertEqual(b.texts(a.me.id), ["private"]); XCTAssertTrue(b.texts(Engine.roomChat).isEmpty)
        XCTAssertNotNil(b.store.carried(two.key), "others still get it")
    }

    func testAnOldListAndWhatWasMissed() throws {
        let net = Net(3), main = net.phones[0], comp = net.phones[1], friend = net.phones[2]
        [main, friend].forEach(began); connectAll(net)
        try link(net, main, comp)
        main.engine.send(friend.me.id, "hello"); net.run()
        net.cut(comp, main); net.cut(comp, friend)
        net.clock += 1000
        friend.engine.send(main.me.id, "while away"); net.run()
        // Eight days later the envelope is gone everywhere, and the device asks
        net.clock += 8 * Engine.day
        net.phones.forEach { $0.store.cleanup(net.clock) }
        net.connect(comp, main)
        XCTAssertFalse(comp.texts(friend.me.id).contains("while away"))
        comp.engine.devices.askGap(net.clock - 20 * Engine.day); net.run()
        XCTAssertTrue(comp.texts(friend.me.id).contains("while away"))
        // After 35 days without a new list only the first device gets messages
        XCTAssertEqual(friend.engine.devices.reach(main.me.id).devices, [comp.me.id])
        net.clock += 36 * Engine.day
        XCTAssertEqual(friend.engine.devices.reach(main.me.id).devices, [])
    }
}
