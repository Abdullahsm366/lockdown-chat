#if os(macOS)
import XCTest
@testable import LockdownCore

/// Against the real server program. Runs only when LOCKDOWN_SERVER is set to its path.
final class RealServerTests: XCTestCase {
    private static let port = 17443
    private var proc: Process?
    private let queue = DispatchQueue(label: "engine")

    override func setUpWithError() throws {
        guard let bin = ProcessInfo.processInfo.environment["LOCKDOWN_SERVER"] else { throw XCTSkip("no server") }
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let p = Process()
        p.executableURL = URL(filePath: bin)
        p.arguments = ["-no-browser", "-data", dir.path, "-tls-port", "\(Self.port)", "-port", "17480", "-port80=false", "-discovery=false"]
        try p.run()
        proc = p
        Thread.sleep(forTimeInterval: 2)
        XCTAssertTrue(p.isRunning)
    }
    override func tearDown() { proc?.terminate(); proc?.waitUntilExit() }

    private final class P {
        let store = try! Store(path: nil), me: Identity, card: Card, engine: Engine, queue: DispatchQueue
        var client: ServerClient?
        var ready: ServerInfo?, closed: String?, online = Set<String>(), notices: [String] = []
        init(_ name: String, _ q: DispatchQueue) {
            queue = q
            let now = { Int64(Date().timeIntervalSince1970 * 1000) }
            me = try! .generate(now: now()); card = try! me.card(name, now()); engine = Engine(me, store, now: now)
        }
        func connect(_ i: ServerInfo = ServerInfo(host: "127.0.0.1", port: RealServerTests.port)) {
            queue.sync {
                ready = nil; closed = nil
                var e = ServerClient.Events()
                e.ready = { s, _ in self.ready = s }
                e.presence = { self.online = $0 }
                e.notice = { self.notices.append($0) }
                e.closed = { c, _ in self.closed = c; self.ready = nil }
                client = ServerClient(engine, i, queue: queue, card: { self.card }, events: e)
                client!.connect()
            }
        }
        func theirs(_ chat: String) -> [String] { store.messages(chat).filter { !$0.mine }.map(\.text) }
    }

    private func wait(_ what: String, _ ok: @escaping () -> Bool) throws {
        for _ in 0..<200 { if queue.sync(execute: ok) { return }; Thread.sleep(forTimeInterval: 0.1) }
        XCTFail("did not happen: \(what)"); throw CancellationError()
    }

    func testMessagesRoomOfflineAndPinning() throws {
        let a = P("Sara", queue), b = P("Badr", queue)
        a.connect(); b.connect()
        try wait("both connected") { a.ready != nil && b.ready != nil }
        XCTAssertEqual(queue.sync { a.ready?.fp?.count }, 64)
        try wait("cards") { a.store.card(b.me.id) != nil && b.store.card(a.me.id) != nil }
        try wait("presence") { a.online.contains(b.me.id) && !a.online.contains(a.me.id) }
        let m = queue.sync { a.engine.send(b.me.id, "hello")! }
        try wait("private message") { b.theirs(a.me.id) == ["hello"] }
        try wait("receipt") { a.store.message(m.key)?.status == .delivered }
        _ = queue.sync { b.engine.send(Engine.roomChat, "good morning") }
        try wait("room") { a.theirs(Engine.roomChat) == ["good morning"] }

        queue.sync { b.client!.close() }
        let later = queue.sync { a.engine.send(b.me.id, "while away")! }
        try wait("stored on the server") { a.store.message(later.key)?.status == .onWay }
        b.connect()
        try wait("after return") { b.theirs(a.me.id) == ["hello", "while away"] && a.store.message(later.key)?.status == .delivered }

        // A server whose certificate differs from the saved one
        queue.sync { b.client!.close() }
        b.connect(ServerInfo(host: "127.0.0.1", port: Self.port, fp: String(repeating: "0", count: 64)))
        try wait("certificate refused") { b.closed == "fingerprint_changed" }
        // The same server by its address alone, when another certificate was saved for it
        let known = try XCTUnwrap(b.store.servers().first ?? queue.sync { a.ready })
        queue.sync { var x = known; x.fp = String(repeating: "1", count: 64); b.store.putServer(x, 1) }
        b.connect()
        try wait("certificate compared with the saved one") { b.closed == "fingerprint_changed" }
        queue.sync { b.store.dropServer(known.id!) }
        // What was uploaded before is not uploaded again
        queue.sync { a.client!.close() }
        a.connect(); try wait("reconnected") { a.ready != nil }
        Thread.sleep(forTimeInterval: 0.5)
        queue.sync { XCTAssertEqual(a.theirs(Engine.roomChat).count, 1); XCTAssertEqual(a.notices, []) }
        // The server disappears
        proc?.terminate()
        try wait("loss is noticed") { a.ready == nil }
    }

    func testFilesAndVoice() throws {
        let a = P("Sara", queue), b = P("Badr", queue)
        let root = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        var waiting: [FileNote] = []
        func make(_ p: P, _ name: String) throws -> Transfers {
            try Transfers(root.appending(path: name), p.store, queue: queue, now: { Int64(Date().timeIntervalSince1970 * 1000) }, host: .init(
                server: { p.ready == nil ? nil : p.client }, waiting: { p === a ? waiting : [] },
                uploaded: { local, n in waiting.removeAll { $0.blob == local }; p.engine.sendFile(b.me.id, n) }, changed: {}))
        }
        let up = try make(a, "a"), down = try make(b, "b")
        a.connect(); b.connect()
        try wait("cards") { a.store.card(b.me.id) != nil && b.store.card(a.me.id) != nil }

        let body = Crypto.random(3_000_000), note = FileNote(name: "plan.pdf", mime: "application/pdf", size: Int64(body.count))
        try body.write(to: up.file(note.blob))
        // The link breaks in the middle, both ways, and the rest follows by itself
        var parts = 0, reached: Int64 = 0
        queue.sync {
            up.brake = { parts += 1; if parts == 20 { reached = up.all[note.blob]?.done ?? 0; up.dropped() } }
            waiting = [note]; up.next()
        }
        try wait("the message about the file") { b.store.files(a.me.id).count == 1 }
        queue.sync { XCTAssertGreaterThan(reached, 500_000); XCTAssertLessThan(parts, 60, "it continued and did not start over"); XCTAssertTrue(up.all.isEmpty) }
        let got = queue.sync { b.store.files(a.me.id)[0] }
        XCTAssertEqual(got.name, "plan.pdf"); XCTAssertNotEqual(got.blob, note.blob)
        XCTAssertEqual(try Data(contentsOf: up.file(got.blob)), body, "mine is kept under the new name")
        parts = 0
        queue.sync { down.brake = { parts += 1; if parts == 20 { down.dropped() } }; down.fetch(got) }
        try wait("the file") { Transfers.size(down.file(got.blob)) != nil && down.all.isEmpty }
        XCTAssertEqual(try Data(contentsOf: down.file(got.blob)), body)

        // A file nobody has, and one that is too large
        queue.sync { down.fetch(note) }
        try wait("not available") { down.all[note.blob]?.state == .gone }
        let big = FileNote(name: "big", mime: "video/mp4", size: 26 << 20)
        try Data(count: 26 << 20).write(to: up.file(big.blob))
        queue.sync { waiting = [big]; up.next() }
        try wait("too large") { up.all[big.blob]?.state == .tooBig }

        let clip = VoiceClip.pack((0..<50).map { _ in Crypto.random(40) })
        let v = queue.sync { a.engine.sendVoice(b.me.id, ms: 1000, clip)! }
        try wait("voice message") { b.store.media(v.key) == clip && a.store.message(v.key)?.status == .delivered }
        queue.sync {
            XCTAssertEqual(b.store.unheard(a.me.id), [v.key]); XCTAssertEqual(b.store.message(v.key)?.voiceMs, 1000); XCTAssertTrue(a.store.unheard(b.me.id).isEmpty)
            b.store.setHeard(v.key); XCTAssertTrue(b.store.unheard(a.me.id).isEmpty)
            b.store.deleteChat(a.me.id); XCTAssertNil(b.store.media(v.key))
            XCTAssertNil(a.engine.sendVoice(Engine.roomChat, ms: 1000, clip), "the room takes no recordings")
        }
        try? FileManager.default.removeItem(at: root)
    }

    func testCourierServesAPersonOutsideWiFi() throws {
        let inside = P("inside", queue), courier = P("courier", queue), outside = P("outside", queue)
        inside.connect(); courier.connect()
        try wait("connected") { inside.ready != nil && courier.ready != nil }
        // A channel standing in for Bluetooth between the courier and someone out of range
        var s1: PeerSession!, s2: PeerSession!
        let now = { Int64(Date().timeIntervalSince1970 * 1000) }
        queue.sync {
            s1 = PeerSession(courier.engine, label: "ble", hosting: false, host: .init(myCard: { courier.card }, now: now, send: { f, d in self.queue.async { s2.onFrame(f); d(true) } }))
            s2 = PeerSession(outside.engine, label: "ble", hosting: true, host: .init(myCard: { outside.card }, now: now, send: { f, d in self.queue.async { s1.onFrame(f); d(true) } }))
            s1.start(); s2.start()
        }
        try wait("the outside person's card arrives inside") { inside.store.card(outside.me.id) != nil }
        queue.sync { outside.engine.learn(inside.card) }
        let up = queue.sync { outside.engine.send(inside.me.id, "I am outside")! }
        try wait("up") { inside.theirs(outside.me.id) == ["I am outside"] }
        try wait("receipt comes back") { outside.store.message(up.key)?.status == .delivered }
        let down = queue.sync { inside.engine.send(outside.me.id, "got it")! }
        try wait("down") { outside.theirs(inside.me.id) == ["got it"] }
        try wait("receipt down") { inside.store.message(down.key)?.status == .delivered }
        queue.sync { XCTAssertTrue(courier.store.chats().isEmpty, "the courier cannot read private messages"); XCTAssertEqual(courier.notices, []) }
    }
}
#endif
