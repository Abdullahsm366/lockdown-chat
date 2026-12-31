import XCTest
@testable import LockdownCore

/// Calls and files between two phones without a server, over real TCP connections on this computer.
final class DirectTests: XCTestCase {
    private final class Phone {
        let q = DispatchQueue(label: "phone"), net = MeshTests.Net(1), p: MeshTests.Net.Phone, lan: PhoneLan, files: Transfers, dir: URL
        var calls: Calls!, waiting: [FileNote] = [], to = "", busy = false, ended: CallView?
        var heard = 0, said: [(kind: UInt8, content: Data)] = []

        init() throws {
            let p = net.phones[0], net = net, q = q
            self.p = p
            dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
            var host = PhoneLan.Host(card: { p.card }, now: { net.clock }, mayJoin: { _ in true }, changed: { _ in })
            weak var me: Phone?
            host.live = { me?.calls.onLive($0, $1) }
            host.file = { me?.said.append(($1, $2)); me?.files.onDirect($0, $1, $2) }
            host.able = { if let me { me.files.reached(me.p.store.files($0)) } }
            host.inCall = { me?.calls.view?.peer == $0 }
            let lan = PhoneLan(q, p.engine, label: "lan", host: host)
            self.lan = lan
            files = try Transfers(dir, p.store, queue: q, now: { net.clock }, host: .init(
                server: { nil }, waiting: { me?.waiting ?? [] },
                uploaded: { l, n in me?.waiting.removeAll { $0.blob == l }; if let me { me.p.engine.sendFile(me.to, n) } }, changed: {}))
            me = self
            files.direct = .init(prefers: { [unowned self] _ in lan.canBlob(self.to) }, reaches: { lan.canBlob($0) }, send: { lan.file($0, $1, $2) }, backlog: { lan.fileBacklog($0) },
                                 busy: { [unowned self] in self.busy }, given: { p.store.given($0, $1) })
            let way = LiveWay(lan, server: { nil }, online: { _ in false })
            calls = Calls(p.engine, now: { Int64(ProcessInfo.processInfo.systemUptime * 1000) }, later: { ms, b in q.asyncAfter(deadline: .now() + .milliseconds(ms), execute: b) }, host: CallHost(
                live: { way.send($0, $1, $2) }, askPath: { _ in }, videoBacklog: { [unowned self] in way.videoBacklog(self.to) }, best: { .video }, changed: { _ in },
                audio: { [unowned self] _, _ in self.heard += 1 }, picture: { _ in }, wantWholePicture: {}, finished: { [unowned self] in self.ended = $0 }))
            q.sync { lan.start() }
        }
        func on<T>(_ b: () throws -> T) rethrows -> T { try q.sync(execute: b) }
        func stop() { on { lan.stop() } }
    }
    private func wait(_ what: String, _ ok: () -> Bool) {
        for _ in 0..<200 { if ok() { return }; Thread.sleep(forTimeInterval: 0.1) }
        XCTFail("did not happen: \(what)")
    }
    private func join(_ a: Phone, _ b: Phone) {
        wait("both listen") { a.on { a.lan.listening != nil } && b.on { b.lan.listening != nil } }
        let port = b.on { b.lan.listening! }
        a.on { a.to = b.p.me.id; a.lan.dial("127.0.0.1", port) }; b.on { b.to = a.p.me.id }
        wait("both can") { a.on { a.lan.canBlob(b.p.me.id) && a.lan.canLive(b.p.me.id) } && b.on { b.lan.canBlob(a.p.me.id) } }
    }

    func testAFileGoesStraightAndContinues() throws {
        let a = try Phone(), b = try Phone(); defer { a.stop(); b.stop() }
        join(a, b)
        let body = Crypto.random(2_000_000), n = FileNote(name: "plan.pdf", mime: "application/pdf", size: Int64(body.count))
        XCTAssertTrue(a.files.keep(n, body))
        a.on { a.waiting = [n]; a.files.next() }
        wait("the message about it") { b.on { b.p.store.files(a.p.me.id).count == 1 } }
        let got = b.on { b.p.store.files(a.p.me.id)[0] }
        XCTAssertEqual(got.owner, a.p.me.id); XCTAssertNotEqual(got.blob, n.blob); XCTAssertEqual(FileNote.from(text: got.text), got)
        XCTAssertNil(got.json["owner"], "what goes out never names an owner")
        // The link ends in the middle. What came stays, and the rest follows on the next link
        var parts = 0
        b.on { b.files.brake = { parts += 1; if parts == 20 { b.lan.drop(a.p.me.id) } }; b.files.fetch(got) }
        wait("it broke") { b.on { parts >= 20 && b.files.all[got.blob]?.state == .waiting } || b.on { b.files.has(got) } }
        if !b.on({ b.files.has(got) }) { join(a, b) }
        wait("the file") { b.on { b.files.has(got) } }
        XCTAssertEqual(b.files.open(got), body)
        b.on { XCTAssertLessThan(parts, 135, "it continued and did not start over"); XCTAssertNil(b.p.store["want:\(got.blob)"]) }
        // My own copy is still there, and was not sealed again
        XCTAssertEqual(a.files.open(n), body)
    }

    func testWhoMayHaveIt() throws {
        let a = try Phone(), b = try Phone(), c = try Phone(); defer { a.stop(); b.stop(); c.stop() }
        join(a, b); join(c, a)
        a.on { a.to = b.p.me.id }
        let body = Crypto.random(100_000), n = FileNote(name: "x", mime: "image/jpeg", size: Int64(body.count)), name = Bytes.unhex(n.blob)!
        XCTAssertTrue(a.files.keep(n, body))
        a.on { a.waiting = [n]; a.files.next(); a.busy = true }
        wait("sent") { b.on { b.p.store.files(a.p.me.id).count == 1 } }
        func ask(_ who: Phone, _ from: Int64, _ size: UInt32) -> [UInt8] {
            // The rest of an answer before this one
            Thread.sleep(forTimeInterval: 0.3)
            who.on { who.said = []; _ = who.lan.file(a.p.me.id, 5, name + Bytes.u64(from) + PhoneLan.bytes(size)) }
            wait("an answer") { who.on { !who.said.isEmpty } }
            return who.on { [who.said[0].kind] + who.said[0].content.suffix(who.said[0].kind == 7 ? 1 : 0) }
        }
        // While a call is on, only the one who may have the file learns of it
        XCTAssertEqual(ask(c, 0, 1000), [7, 1]); XCTAssertEqual(ask(b, 0, 1000), [7, 2])
        a.on { a.busy = false }
        XCTAssertEqual(ask(c, 0, 1000), [7, 1]); XCTAssertEqual(ask(b, 0, 1000), [6])
        for (from, size) in [(Int64(0), UInt32(0)), (0, 65_537), (100_016, 1), (-1, 1), (.max, 65_536)] { XCTAssertEqual(ask(b, from, size), [7, 1], "\(from) \(size)") }
        // Three times over in a day, and no more
        for _ in 0..<4 { _ = ask(b, 0, 65_536) }
        XCTAssertEqual(ask(b, 0, 65_536), [7, 1])
        // Two people may use the same name, and neither touches the file of the other
        XCTAssertNotEqual(n.fromThisPhone().held(by: a.p.me.id).blob, n.fromThisPhone().held(by: c.p.me.id).blob)
    }

    func testACallWithoutAServer() throws {
        let a = try Phone(), b = try Phone(); defer { a.stop(); b.stop() }
        join(a, b)
        a.on { a.calls.dial(b.p.me.id, video: false) }
        wait("it rings") { b.on { b.calls.view?.phase == .incoming } && a.on { a.calls.view?.phase == .ringing } }
        b.on { b.calls.accept(voiceOnly: false) }
        wait("they talk") { a.on { a.calls.view?.phase == .active } && b.on { b.calls.view?.phase == .active } }
        for _ in 0..<50 { a.on { a.calls.sendAudio(Crypto.random(60)) }; Thread.sleep(forTimeInterval: 0.02) }
        wait("sound arrives") { b.on { b.heard == 50 } }
        a.on { a.calls.hangUp() }
        wait("it ends for both") { a.on { a.ended?.end == .hungUp } && b.on { b.calls.view == nil } }
        // Video is confirmed only during a call with this person
        a.on { _ = a.lan.live(b.p.me.id, 2, Data([2]) + Data(count: 999)); XCTAssertEqual(a.lan.videoBacklog(b.p.me.id), 1000) }
    }

    func testTheWay() {
        var until: Double?
        XCTAssertFalse(LiveWay.prefersServer(silence: 1, online: true, until: &until, 100))
        XCTAssertTrue(LiveWay.prefersServer(silence: 3.1, online: true, until: &until, 100))
        XCTAssertTrue(LiveWay.prefersServer(silence: 0, online: true, until: &until, 109)); XCTAssertFalse(LiveWay.prefersServer(silence: 0, online: true, until: &until, 111))
        XCTAssertFalse(LiveWay.prefersServer(silence: 99, online: false, until: &until, 100), "the server does not reach them either")
    }

    func testWhatComesByItselfHasALimit() throws {
        let a = try Phone(); defer { a.stop() }
        func note(_ who: Character, _ mb: Int64) -> FileNote { FileNote(name: "x", mime: "image/jpeg", size: mb << 20).fromThisPhone().held(by: String(repeating: who, count: 64)) }
        XCTAssertFalse(a.files.allows(note("a", 25)), "with its tag it is over the limit")
        for _ in 0..<5 { XCTAssertTrue(a.files.allows(note("a", 20))) }
        XCTAssertFalse(a.files.allows(note("a", 1)))
        for who in "bcde" { for _ in 0..<5 { XCTAssertTrue(a.files.allows(note(who, 20))) } }
        XCTAssertFalse(a.files.allows(note("f", 1)))
        a.net.clock += Engine.day
        XCTAssertTrue(a.files.allows(note("a", 20)))
    }
}
