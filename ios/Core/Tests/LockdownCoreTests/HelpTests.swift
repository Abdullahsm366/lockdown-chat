import XCTest
@testable import LockdownCore

/// Requests for help and rescue, offers, and what may ring.
final class HelpTests: XCTestCase {
    private typealias Net = MeshTests.Net

    private final class FromServer: Link {
        let label = "server", isServerLink = true
        func offer(_ c: Carried) {}
        func offerAck(_ a: Ack) {}
        func grantsChanged() {}
    }

    private func list(_ p: Net.Phone, _ net: Net) -> [Help] { p.store.helps(net.clock, me: p.me.id) }
    /// A state as another app would write it.
    private func state(_ x: Identity, _ r: String, _ v: Int, _ s: String, at: Int64, c: String = "rescue", text: String = "Rescue\nHouse 1\nStairs", more: JSON = [:]) throws -> Envelope {
        let q = (["r": r, "v": v, "c": c, "s": s] as JSON).merging(more) { $1 }
        return try .make(Envelope.room, from: x, to: nil, encode(["k": "text", "text": text, "req": q]), now: at, ttl: Engine.ttl)
    }
    private let r1 = "9f2c51aa07be4d13"

    func testStatesInEveryOrder() throws {
        let x = try Identity.generate(now: 1_800_000_000_000)
        func every<T>(_ a: [T]) -> [[T]] { a.count < 2 ? [a] : a.indices.flatMap { i in var b = a; let t = b.remove(at: i); return every(b).map { [t] + $0 } } }
        for order in every([0, 1, 2, 3]) {
            let net = Net(1), b = net.phones[0], t = net.clock
            // The end was written on another device of the same person, which had not seen the third state
            let all = try [state(x, r1, 1, "open", at: t), state(x, r1, 2, "helped", at: t + 1, more: ["e": 10]), state(x, r1, 3, "open", at: t + 2), state(x, r1, 2, "done", at: t + 3, text: "Rescue: finished")]
            for i in order + order { b.engine.receive(all[i].bytes, hops: 1, via: "server", from: nil) }
            XCTAssertEqual(list(b, net).map(\.state), [.done], "\(order)")
            XCTAssertEqual(list(b, net).first?.place, ""); XCTAssertEqual(list(b, net).first?.details, "")
            XCTAssertLessThanOrEqual(b.store.messages(Engine.roomChat).count, 1)
            XCTAssertEqual(b.store.carried().map(\.env.key), [all[3].key], "only the newest is passed on")
        }
        for order in every([0, 1, 2]) {
            let net = Net(1), b = net.phones[0], t = net.clock
            let all = try [state(x, r1, 1, "open", at: t), state(x, r1, 2, "helped", at: t + 1, more: ["e": 10]), state(x, r1, 3, "open", at: t + 2)]
            for i in order { b.engine.receive(all[i].bytes, hops: 1, via: "server", from: nil) }
            XCTAssertEqual(list(b, net).map(\.v), [3])
        }
    }

    func testOnlyTheOwnerEndsIt() throws {
        let net = Net(1), b = net.phones[0], x = try Identity.generate(now: net.clock), y = try Identity.generate(now: net.clock)
        b.engine.receive(try state(x, r1, 1, "open", at: net.clock).bytes, hops: 1, via: "server", from: nil)
        b.engine.receive(try state(y, r1, 9, "done", at: net.clock).bytes, hops: 1, via: "server", from: nil)
        XCTAssertEqual(b.store.help("\(Bytes.hex(x.signPub)):\(r1)")?.state, .open)
    }

    func testLimitsOfARequest() throws {
        let net = Net(1), b = net.phones[0]
        func gives(_ text: String = "Rescue\nHouse 1\nStairs", c: String = "rescue", v: Int = 1, _ more: JSON = [:]) throws -> Message.Kind? {
            let x = try Identity.generate(now: net.clock), e = try state(x, r1, v, "open", at: net.clock, c: c, text: text, more: more)
            b.engine.receive(e.bytes, hops: 1, via: "server", from: nil)
            return b.store.message(e.key)?.kind
        }
        XCTAssertEqual(try gives(), .help)
        XCTAssertEqual(try gives("a\nb\nc", ["n": 3, "g": "24.71362,46.67530,20"]), .help)
        for bad: JSON in [["n": 0], ["n": 1000], ["g": "91,0,1"], ["g": "1,2"], ["g": "nan,1,1"], ["g": "1.,2,3"], ["g": "1e1,2,3"], ["g": "+1,2,3"], ["n": 1.5], ["n": true], ["n": "1"], ["c": "123456789012345678901"], ["r": "xyz"], ["s": "gone"]] { XCTAssertEqual(try gives("a\nb\nc", bad), .text, "\(bad)") }
        XCTAssertEqual(try gives(v: 1001), .text)
        XCTAssertEqual(try gives("Rescue\n" + String(repeating: "x", count: 81) + "\n"), .text)
        XCTAssertEqual(try gives("Rescue\n\n" + String(repeating: "x", count: 241)), .text)
        XCTAssertEqual(try gives(String(repeating: "x", count: 500)), .text)
        XCTAssertEqual(try gives(c: "something new"), .help)
        XCTAssertEqual(list(b, net).last?.kind, .general)
        XCTAssertEqual(Help.clean("a\u{202E}b\u{0}c\u{2066}"), "a b c")
        XCTAssertEqual(Help.spot(latitude: 24.713621, longitude: 46.6753, metres: 19.2), "24.71362,46.67530,20")
        XCTAssertNil(Help.spot(latitude: .nan, longitude: 0, metres: 1))
    }

    func testAnOfferFromAStrangerToTheEnd() {
        let net = Net(3), a = net.phones[0], b = net.phones[1], c = net.phones[2]
        a.engine.who = .nobody; b.engine.who = .nobody; c.engine.who = .nobody
        var rang: [Alarm] = [], offers: [Alarm] = []
        b.engine.onHelp = { _, x in rang.append(x) }; a.engine.onOffer = { _, _, x in offers.append(x) }
        net.connect(a, b); net.connect(b, c)
        let h = a.engine.ask(.rescue, place: "House 14", details: "Stairs fell", people: 3, spot: "24.71362,46.67530,20")!; net.run()
        XCTAssertEqual(list(b, net).map(\.place), ["House 14"]); XCTAssertEqual(list(c, net).map(\.details), ["Stairs fell"], "through a phone between")
        XCTAssertEqual(list(b, net).first?.people, 3); XCTAssertEqual(rang, [.sound])
        XCTAssertTrue(a.store.help(h.id)!.sent)
        XCTAssertEqual(b.store.messages(Engine.roomChat).map(\.kind), [.help])

        b.engine.send(a.me.id, "let me in"); XCTAssertTrue(b.engine.offer(h.id, minutes: 10, "I have a ladder")); net.run()
        XCTAssertEqual(a.store.offers(h.id, net.clock).map(\.text), ["I have a ladder"]); XCTAssertEqual(offers, [.sound])
        XCTAssertTrue(a.texts(b.me.id).isEmpty, "only the offer is let through"); XCTAssertFalse(a.store.isAccepted(b.me.id))
        XCTAssertTrue(b.store.help(h.id)!.offerSent); XCTAssertEqual(b.store.help(h.id)?.offered, 10)
        XCTAssertFalse(b.store.carried().contains { $0.env.type == Envelope.privateType }, "it does not travel for ever")

        a.engine.helped(h.id, minutes: 10); net.run()
        XCTAssertEqual(list(c, net).first?.phase(net.clock), .helped)
        net.clock += 11 * 60_000
        XCTAssertEqual(list(c, net).first?.phase(net.clock), .unconfirmed)
        a.engine.reopen(h.id); net.run(); XCTAssertEqual(list(c, net).first?.phase(net.clock), .open)

        a.engine.send(b.me.id, "second floor"); net.run()
        b.engine.send(a.me.id, "coming"); net.run()
        XCTAssertEqual(a.texts(b.me.id), ["second floor", "coming"]); XCTAssertEqual(a.store.helpers(h.id), [b.me.id])
        a.engine.finish(h.id); net.run()
        XCTAssertEqual(list(c, net).map(\.state), [.done]); XCTAssertEqual(list(c, net).first?.place, ""); XCTAssertNil(list(c, net).first?.spot)
        a.engine.keep(h.id, [])
        XCTAssertFalse(a.store.isAccepted(b.me.id)); XCTAssertTrue(a.store.helpers(h.id).isEmpty)
        XCTAssertEqual(rang.filter { $0 == .sound }.count, 1, "one alarm for each request")
        b.engine.offer(h.id, minutes: 5); net.run()
        XCTAssertEqual(offers.filter { $0 == .sound }.count, 1, "silent after the end")
    }

    /// Whoever is a stranger, refused or blocked sees the same after an offer.
    func testAnOfferTellsNothing() {
        var seen: [String] = []
        for way in ["ask", "nobody", "refused", "blocked"] {
            let net = Net(2), a = net.phones[0], b = net.phones[1]
            a.engine.who = way == "nobody" ? .nobody : .ask
            net.connect(a, b)
            let h = a.engine.ask(.medical)!; net.run()
            if way == "refused" { a.engine.refuse(b.me.id) }
            if way == "blocked" { a.engine.block(b.me.id, true) }
            b.engine.offer(h.id, minutes: nil, "on my way"); net.run()
            seen.append("\(b.store.acks().count) \(b.store.carried().count) \(b.store.help(h.id)!.offerSent)")
            XCTAssertEqual(a.store.offers(h.id, net.clock).count, ["ask", "nobody"].contains(way) ? 1 : 0, way)
            XCTAssertTrue(a.store.requests().isEmpty)
        }
        XCTAssertEqual(Set(seen).count, 1, "\(seen)")
    }

    func testManyOffers() throws {
        let net = Net(1), a = net.phones[0], h = a.engine.ask(.rescue)!
        var rang = 0
        a.engine.onOffer = { if $2 == .sound { rang += 1 } }
        func offer(_ known: Bool) throws -> String {
            let x = try Identity.generate(now: net.clock), id = Bytes.hex(x.signPub)
            if known { a.store.meet(id, net.clock - 2 * Engine.day) }
            net.clock += 1
            a.engine.receive(try Envelope.make(Envelope.privateType, from: x, to: a.card, encode(["k": "offer", "r": h.r, "s": "on", "text": "me"]), now: net.clock, ttl: 1000).bytes, hops: 1, via: "server", from: nil)
            return id
        }
        for _ in 0..<203 { _ = try offer(false) }
        XCTAssertEqual(rang, 3); XCTAssertEqual(a.store.offers(h.id, net.clock).count, 200)
        XCTAssertEqual(a.store.offers(h.id, net.clock).filter { !$0.text.isEmpty }.count, 30)
        let friend = try offer(true), all = a.store.offers(h.id, net.clock)
        XCTAssertEqual(all.count, 200); XCTAssertEqual(all.first?.sender, friend); XCTAssertEqual(all.first?.text, "me"); XCTAssertEqual(rang, 4)
    }

    func testBlockedPeopleAndTheirCalls() {
        let net = Net(3), a = net.phones[0], b = net.phones[1], c = net.phones[2]
        b.engine.block(a.me.id, true)
        var rang: [Alarm] = []
        b.engine.onHelp = { rang.append($1) }
        net.connect(a, b); net.connect(b, c)
        a.engine.ask(.water, place: "House 1"); a.engine.ask(.rescue, place: "House 2"); a.engine.send(Engine.roomChat, "hello"); net.run()
        XCTAssertEqual(list(b, net).map(\.place), ["House 2"]); XCTAssertEqual(rang, [.none])
        XCTAssertTrue(b.store.messages(Engine.roomChat).isEmpty); XCTAssertEqual(b.store.unread(Engine.roomChat), 0)
        XCTAssertEqual(list(c, net).map(\.place), ["House 2"], "it is carried on for the others")
    }

    func testHiddenPeopleAndThreeAtOnce() {
        let net = Net(1), a = net.phones[0]
        a.engine.hidden = true; XCTAssertNil(a.engine.ask(.rescue)); a.engine.hidden = false
        let all = (0..<3).compactMap { _ in a.engine.ask(.food) }
        XCTAssertEqual(all.count, 3); XCTAssertNil(a.engine.ask(.rescue))
        a.engine.hidden = true; a.engine.finish(all[0].id); XCTAssertEqual(a.store.help(all[0].id)?.state, .done, "the end can always be told")
        a.engine.hidden = false; XCTAssertNotNil(a.engine.ask(.rescue))
    }

    /// A flood of invented people does not push out a real call, on this phone or in what it carries.
    func testAFlood() throws {
        let net = Net(1), b = net.phones[0], friend = try Identity.generate(now: net.clock), id = Bytes.hex(friend.signPub)
        b.store.meet(id, net.clock - 2 * Engine.day)
        var rang = 0
        let server = FromServer()
        b.engine.onHelp = { if $1 == .sound { rang += 1 } }
        let early = try state(try Identity.generate(now: net.clock), r1, 1, "open", at: net.clock)
        b.engine.receive(early.bytes, hops: 5, via: "server", from: server)
        for _ in 0..<1000 { b.engine.receive(try state(try Identity.generate(now: net.clock), r1, 1, "open", at: net.clock).bytes, hops: 5, via: "server", from: server) }
        XCTAssertEqual(rang, 5)
        let last = b.store.messages(Engine.roomChat).last { $0.kind == .text }
        XCTAssertEqual(last?.text, "Rescue\nHouse 1\nStairs", "without a place in the list it is still shown and passed on")
        XCTAssertNotNil(last.flatMap { b.store.carried($0.key) })
        let real = try state(friend, r1, 1, "open", at: net.clock)
        b.engine.receive(real.bytes, hops: 5, via: "server", from: server)
        XCTAssertEqual(rang, 6, "somebody known still rings")
        for i in 0..<2100 { b.engine.receive(try Envelope.make(Envelope.room, from: friend, to: nil, encode(["k": "text", "text": "\(i)"]), now: net.clock, ttl: 1000).bytes, hops: 5, via: "server", from: server) }
        XCTAssertEqual(list(b, net).count, 500); XCTAssertEqual(list(b, net).first?.owner, id)
        XCTAssertTrue(list(b, net).contains { $0.key == early.key })
        XCTAssertTrue(b.store.carried().contains { $0.env.key == real.key }); XCTAssertEqual(b.engine.live().first?.env.key, real.key)
    }

    func testWhatMayRing() throws {
        let net = Net(1), b = net.phones[0], x = try Identity.generate(now: net.clock), id = Bytes.hex(x.signPub)
        var rang: [Alarm] = []
        b.engine.onHelp = { rang.append($1) }
        func come(_ c: String, _ n: Int, v: Int = 1, s: String = "open") throws { net.clock += 1; b.engine.receive(try state(x, "00000000000000\(10 + n)", v, s, at: net.clock, c: c).bytes, hops: 1, via: "server", from: nil) }
        try come("general", 1); try come("food", 2); try come("food", 2, v: 2); try come("medical", 2, v: 3); try come("rescue", 2, v: 4)
        XCTAssertEqual(rang, [.none, .silent, .none, .sound, .none])
        try come("rescue", 3); XCTAssertEqual(rang.last, .silent, "one an hour from somebody new")
        b.store.meet(id, 0); b.engine.accept(id)
        for n in 4..<12 { try come("rescue", n); XCTAssertEqual(rang.last, .sound, "accepted people always ring") }
        b.engine.helpSounds = [.water]
        try come("rescue", 20); XCTAssertEqual(rang.last, .silent)
        let count = rang.count; try come("water", 21); XCTAssertEqual(rang.count, count, "a fourth one does not push out what is urgent")
        let y = try Identity.generate(now: net.clock)
        b.engine.receive(try state(y, r1, 1, "open", at: net.clock, c: "water").bytes, hops: 1, via: "server", from: nil); XCTAssertEqual(rang.last, .sound)
    }

    func testOldRequests() throws {
        let net = Net(1), b = net.phones[0], x = try Identity.generate(now: net.clock), old = net.clock - 2 * Engine.day
        var rang: [Alarm] = []
        b.engine.onHelp = { rang.append($1) }
        b.engine.receive(try state(x, r1, 1, "open", at: old).bytes, hops: 1, via: "server", from: nil)
        b.engine.receive(try state(x, "00000000000000aa", 1, "open", at: old, c: "food").bytes, hops: 1, via: "server", from: nil)
        XCTAssertEqual(list(b, net).map { $0.phase(net.clock) }, [.noNews]); XCTAssertEqual(rang, [.none, .none])
        net.clock += 6 * Engine.day; XCTAssertTrue(list(b, net).isEmpty)
        net.clock += 3 * Engine.day; b.store.cleanup(net.clock); XCTAssertTrue(b.store.helpOf(Bytes.hex(x.signPub)).isEmpty)
    }

    func testAWrongClock() {
        let net = Net(1), a = net.phones[0], right = net.clock + 5 * Engine.day
        a.engine.built = net.clock
        XCTAssertEqual(a.engine.clock(), .fine)
        net.clock -= 30 * Engine.day
        XCTAssertEqual(a.engine.clock(), .unknown)
        XCTAssertFalse(a.engine.serverTime(right)); XCTAssertEqual(a.engine.clock(), .other(right))
        var told: Int64 = 0
        a.engine.onHelpClock = { told = $0 }
        // Sent with the phone's own date, refused, and sent again with the server's
        let h = a.engine.ask(.rescue)!, first = a.engine.live()[0].env
        XCTAssertEqual(first.createdMs, net.clock)
        guard case .again = a.engine.redate(first.key) else { return XCTFail("sent again") }
        XCTAssertEqual(told, right); XCTAssertEqual(a.engine.live().map(\.env.createdMs), [right]); XCTAssertEqual(a.store.help(h.id)?.v, 2)
        guard case .keep = a.engine.redate(a.engine.live()[0].env.key) else { return XCTFail("nothing better is known") }
    }

    /// A server that lost its clock gets a copy of its own. Everybody else still hears the call.
    func testAServerWithoutAClock() throws {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        a.engine.built = net.clock - Engine.day
        a.engine.serverTime(1000)
        let h = a.engine.ask(.rescue, place: "House 14")!, first = a.engine.live()[0].env
        guard case .only(let copy) = a.engine.redate(first.key) else { return XCTFail("one copy") }
        XCTAssertEqual(copy.createdMs, 1000); XCTAssertEqual(try Help.read(XCTUnwrap(decode(copy.plaintext(b.me))), copy, size: 10)?.place, "House 14")
        XCTAssertEqual(a.engine.live().map(\.env.key), [first.key]); XCTAssertEqual(a.store.help(h.id)?.v, 1)
        net.connect(a, b)
        XCTAssertEqual(list(b, net).map(\.place), ["House 14"])
        a.engine.helped(h.id, minutes: 5); net.run()
        XCTAssertEqual(list(b, net).first?.phase(net.clock), .helped, "the next states keep the right time")
    }

    /// Many finished calls of new people do not take the place of an open one.
    func testManyEndings() throws {
        let net = Net(1), b = net.phones[0], real = try state(try Identity.generate(now: net.clock), r1, 1, "open", at: net.clock)
        b.engine.receive(real.bytes, hops: 5, via: "server", from: nil)
        for _ in 0..<12 {
            let x = try Identity.generate(now: net.clock)
            for n in 0..<20 { net.clock += 1; b.engine.receive(try state(x, "00000000000000\(10 + n)", 1, "done", at: net.clock, text: "Rescue: finished").bytes, hops: 5, via: "server", from: nil) }
        }
        // The end of something that never opened here has no priority
        XCTAssertEqual(b.store.urgentKeys(net.clock), [real.key]); XCTAssertEqual(b.engine.live().first?.env.key, real.key)
        let x = try Identity.generate(now: net.clock), end = try state(x, r1, 2, "done", at: net.clock, text: "Rescue: finished")
        b.engine.receive(try state(x, r1, 1, "open", at: net.clock).bytes, hops: 5, via: "server", from: nil)
        b.engine.receive(end.bytes, hops: 5, via: "server", from: nil)
        XCTAssertEqual(b.store.urgentKeys(net.clock), [real.key, end.key])
    }

    func testMalformedInput() {
        let lists = String(repeating: "[", count: 90_000), objects = String(repeating: "{\"a\":", count: 18_000), done = expectation(description: "read")
        // As small as the threads of the system's queues
        let t = Thread {
            for x in ["{\"k\":" + lists, objects, "{\"k\":" + lists + String(repeating: "]", count: 90_000) + "}", objects + "1" + String(repeating: "}", count: 18_000)] {
                XCTAssertNil(decode(x.data)); XCTAssertNil(exact(x.data)); XCTAssertTrue(decodeList(x.data).isEmpty)
            }
            XCTAssertTrue(decodeList(lists.data).isEmpty); XCTAssertTrue(decodeList((lists + String(repeating: "]", count: 90_000)).data).isEmpty)
            for e in [String.Encoding.utf16LittleEndian, .utf16BigEndian, .utf16, .utf32, .utf32LittleEndian] {
                XCTAssertNil(decode(("{\"\u{2200}\":" + String(repeating: "[", count: 40_000)).data(using: e))); XCTAssertNil(decode("{\"a\":1}".data(using: e)))
            }
            let text = String(repeating: "[{\\\"", count: 200)
            XCTAssertNotNil(decode("{\"k\":\"\(text)\",\"l\":[{\"m\":[1]}]}".data), "brackets in a text are only text")
            done.fulfill()
        }
        t.stackSize = 512 * 1024
        t.start()
        wait(for: [done], timeout: 30)
    }

    func testReadingExactly() throws {
        func read(_ s: String) -> JSON? { exact(Data(s.utf8)) }
        let o = try XCTUnwrap(read(#" {"a":[1,-2.5,1e2,true,false,null,{}],"b":"x\n\"\\\/\u0041\u0633\ud83d\ude00\ud83d","c":{"d":{}},"a2":[],"e":1e999,"n":1.0} "#))
        XCTAssertEqual((o["a"] as? [Any])?.count, 7); XCTAssertEqual(o.str("b"), "x\n\"\\/A\u{633}\u{1F600}\u{FFFD}")
        XCTAssertEqual(o.whole("n"), 1); XCTAssertNil(o.whole("e")); XCTAssertNil(o.whole("b")); XCTAssertNil(o.whole("missing"))
        let t = try XCTUnwrap(read(#"{"v":true,"w":0,"x":null,"y":1,"y":2}"#))
        XCTAssertNil(t.whole("v")); XCTAssertEqual(t.whole("w"), 0); XCTAssertTrue(t.lacks("x")); XCTAssertEqual(t.whole("y"), 2)
        for bad in ["", "[1]", "{", "{}x", "{\"a\"}", "{\"a\":}", "{\"a\":01}", "{\"a\":1.}", "{\"a\":+1}", "{\"a\":.5}", "{\"a\":1,}", "{\"a\":[1,]}", "{\"a\":\"\n\"}", "{\"a\":\"\\x\"}", "{\"a\":\"\\u12\"}", "{a:1}", "{\"a\":tru}", "{\"a\":\"b",
                    "{\"a\":" + String(repeating: "[", count: 5000)] { XCTAssertNil(read(bad), String(bad.prefix(20))) }
        XCTAssertNil(exact(Data([0x7B, 0x22, 0xFF, 0x22, 0x3A, 0x31, 0x7D])))
    }

    func testADateAheadBringsNobodyToTheTop() throws {
        let net = Net(1), b = net.phones[0], x = try Identity.generate(now: net.clock), y = try Identity.generate(now: net.clock)
        b.engine.receive(try state(x, r1, 1, "open", at: net.clock + Engine.day / 2).bytes, hops: 1, via: "server", from: nil)
        net.clock += 1000
        b.engine.receive(try state(y, r1, 1, "open", at: net.clock).bytes, hops: 1, via: "server", from: nil)
        XCTAssertEqual(list(b, net).map(\.owner), [Bytes.hex(y.signPub), Bytes.hex(x.signPub)])
    }

    /// Without an answer to who may stay, nobody does.
    func testHelpersDoNotStayByThemselves() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        net.connect(a, b)
        let h = a.engine.ask(.medical)!; net.run(); b.engine.offer(h.id, minutes: nil); net.run()
        a.engine.send(b.me.id, "thanks"); a.engine.finish(h.id); XCTAssertTrue(a.store.isAccepted(b.me.id))
        net.clock += 9 * Engine.day; a.store.cleanup(net.clock)
        XCTAssertFalse(a.store.isAccepted(b.me.id))
    }

    /// Whoever I offered help to can write to me until their request ends.
    func testTheOwnerDoesNotStayByThemselves() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        b.engine.who = .nobody
        net.connect(a, b)
        let h = a.engine.ask(.water)!, other = a.engine.ask(.food)!; net.run()
        b.engine.offer(h.id, minutes: 5); XCTAssertTrue(b.store.isAccepted(a.me.id))
        b.engine.offer(h.id, minutes: nil, on: false); XCTAssertFalse(b.store.isAccepted(a.me.id), "taken back")
        b.engine.offer(h.id, minutes: 5); b.engine.offer(other.id, minutes: 5); net.run()
        a.engine.send(b.me.id, "thanks"); net.run(); XCTAssertEqual(b.texts(a.me.id), ["thanks"])
        a.engine.finish(h.id); net.run(); XCTAssertTrue(b.store.isAccepted(a.me.id), "the other request is still open")
        a.engine.finish(other.id); net.run(); XCTAssertFalse(b.store.isAccepted(a.me.id))
        b.engine.send(a.me.id, "are you well?"); XCTAssertTrue(b.store.isAccepted(a.me.id))
        // Somebody accepted before stays
        let last = a.engine.ask(.help)!; net.run(); b.engine.offer(last.id, minutes: 5); net.run(); a.engine.finish(last.id); net.run()
        XCTAssertTrue(b.store.isAccepted(a.me.id))
        let more = a.engine.ask(.rescue)!; net.run(); b.store.setBlocked(a.me.id, true)
        XCTAssertFalse(b.engine.offer(more.id, minutes: 5)); XCTAssertTrue(b.store.isBlocked(a.me.id))
    }

    func testTheOwnerIsWhatTheyWereBefore() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        b.engine.who = .ask
        net.connect(a, b)
        let h = a.engine.ask(.water)!; net.run()
        b.store.setRefused(a.me.id, true); b.engine.offer(h.id, minutes: 5); net.run()
        XCTAssertTrue(b.store.isAccepted(a.me.id)); XCTAssertFalse(b.store.isRefused(a.me.id))
        net.clock += 49 * 3_600_000; b.store.cleanup(net.clock)
        XCTAssertFalse(b.store.isAccepted(a.me.id), "it ran out"); XCTAssertTrue(b.store.isRefused(a.me.id))
        let more = a.engine.ask(.food)!; net.run(); b.engine.offer(more.id, minutes: 5); net.run()
        net.clock += 49 * 3_600_000; b.engine.send(a.me.id, "do you have enough?"); b.store.cleanup(net.clock)
        XCTAssertTrue(b.store.isAccepted(a.me.id), "written to after the end"); XCTAssertFalse(b.store.isRefused(a.me.id))
    }

    /// Two people who help each other: the end of one request does not end the other.
    func testHelpInBothDirections() {
        let net = Net(2), a = net.phones[0], b = net.phones[1]
        net.connect(a, b)
        let mine = b.engine.ask(.water)!, theirs = a.engine.ask(.food)!; net.run()
        a.engine.offer(mine.id, minutes: 5); net.run(); b.engine.send(a.me.id, "thanks")
        b.engine.offer(theirs.id, minutes: 5); net.run()
        XCTAssertEqual(b.store.helpers(mine.id), [a.me.id]); XCTAssertEqual(b.store.helpers(theirs.id), [a.me.id])
        b.engine.finish(mine.id); b.engine.keep(mine.id, []); net.run(); XCTAssertTrue(b.store.isAccepted(a.me.id))
        a.engine.finish(theirs.id); net.run(); XCTAssertFalse(b.store.isAccepted(a.me.id))
        // Accepted once, and refused later
        _ = b.store.accept(a.me.id); b.store.setRefused(a.me.id, true)
        let next = a.engine.ask(.help)!; net.run(); b.engine.offer(next.id, minutes: 5); net.run()
        XCTAssertFalse(b.store.isRefused(a.me.id), "they can answer")
        a.engine.finish(next.id); net.run(); XCTAssertTrue(b.store.isRefused(a.me.id))
    }

    func testTheLongestRequestIsShort() {
        let net = Net(1), a = net.phones[0]
        a.engine.helpHeading = { "Rescue, \($0.people ?? 1) people" }
        let place = String(repeating: "é", count: 40), details = String(repeating: "é", count: 100)
        XCTAssertTrue(a.engine.fits(.rescue, place: place, details: details, people: 999, spot: true))
        XCTAssertFalse(a.engine.fits(.rescue, place: place + "é", details: "", people: nil, spot: false))
        a.engine.ask(.rescue, place: place, details: details, people: 999, spot: "-24.71362,-146.67530,100000")
        XCTAssertLessThanOrEqual(a.engine.live()[0].env.bytes.count, 665)
    }
}
