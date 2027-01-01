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
        let now = { Int64(Date().timeIntervalSince1970 * 1000) }
        let store = try! Store(path: nil), me: Identity, card: Card, engine: Engine, queue: DispatchQueue
        var client: ServerClient?
        var ready: ServerInfo?, closed: String?, online = Set<String>(), notices: [String] = [], record: (ServerInfo, RecordRule)?, reports: Reports?, answers: [String] = []
        init(_ name: String, _ q: DispatchQueue) {
            queue = q
            let now = self.now
            me = try! .generate(now: now()); card = try! me.card(name, now()); engine = Engine(me, store, now: now); engine.who = .everyone; engine.myCard = card
        }
        func connect(_ i: ServerInfo = ServerInfo(host: "127.0.0.1", port: RealServerTests.port)) {
            queue.sync {
                ready = nil; closed = nil
                var e = ServerClient.Events()
                e.ready = { s, _ in self.ready = s }
                e.presence = { self.online = $0 }
                e.record = { self.record = ($0, $1) }
                e.notice = { self.notices.append($0) }
                e.closed = { c, _ in self.closed = c; self.ready = nil }
                e.live = { from, d in if self.ptt?.onLive(from, d) == false { self.calls.onLive(from, d) } }
                e.notOnline = { self.calls?.onNotOnline($0); self.ptt?.onNotOnline($0) }
                e.report = { self.reports?.answered($0, $1); self.answers.append($1 ?? "ok") }
                e.path = { self.calls?.onPath($0, $1) }
                client = ServerClient(engine, i, queue: queue, card: { self.card }, events: e)
                client!.connect()
            }
        }
        // Live traffic
        var calls: Calls!, ptt: Ptt!, view: CallView?, ended: CallView?, heard = 0, pictures = 0, said = 0, most: Int64 = 0
        func live(_ able: Level) {
            let steady = { Int64(ProcessInfo.processInfo.systemUptime * 1000) }
            let later = { [queue] (ms: Int, b: @escaping () -> Void) in queue.asyncAfter(deadline: .now() + .milliseconds(ms), execute: b) }
            let send = { [unowned self] (to: String, p: Int, d: Data) in self.client?.live(to, p, d) ?? false }
            calls = Calls(engine, now: steady, later: later, host: CallHost(live: send, askPath: { [unowned self] in self.client?.askPath($0) },
                videoBacklog: { [unowned self] in let n = self.client?.videoBacklog ?? 0; self.most = max(self.most, n); return n }, best: { able }, changed: { [unowned self] in self.view = $0 },
                audio: { [unowned self] _, _ in self.heard += 1 }, picture: { [unowned self] _ in self.pictures += 1 }, wantWholePicture: {}, finished: { [unowned self] in self.ended = $0 }))
            ptt = Ptt(engine, now: steady, later: later, host: PttHost(live: send, inCall: { [unowned self] in self.calls.view != nil }, allowed: { _ in true }, soundBusy: { false },
                play: { [unowned self] in self.play($0) }, stopPlaying: {}, changed: {}))
        }
        private func play(_ q: PttQueue) {
            queue.asyncAfter(deadline: .now() + 0.02) { [weak self] in
                switch q.take() {
                case .play: self?.said += 1; self?.play(q)
                case .end: self?.ptt.played(q, true)
                default: self?.play(q)
                }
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

    private func admin(_ action: String, _ body: JSON, _ part: String = "api") throws -> (Int, String) {
        var r = URLRequest(url: URL(string: "http://127.0.0.1:17480/admin/\(part)/\(action)")!)
        r.httpMethod = "POST"; r.setValue("1", forHTTPHeaderField: "X-LDC-Admin"); r.httpBody = encode(body)
        var out = (0, "")
        let wait = DispatchSemaphore(value: 0)
        URLSession.shared.dataTask(with: r) { d, a, _ in out = ((a as? HTTPURLResponse)?.statusCode ?? 0, String(decoding: d ?? Data(), as: UTF8.self)); wait.signal() }.resume()
        wait.wait()
        return out
    }

    /// A server that records its members connects only those who agreed to exactly that, and hidden people are seen by nobody.
    func testTheServersRecordAndHiddenMode() throws {
        guard try admin("record", ["on": true]).0 == 200 else { throw XCTSkip("server before 0.7.0") }
        let a = P("Sara", queue), b = P("Badr", queue)
        a.connect()
        try wait("asked before joining") { a.closed == "record" }
        let (server, rule) = try XCTUnwrap(queue.sync { a.record })
        XCTAssertEqual(rule.v, 1); XCTAssertGreaterThan(rule.days, 0)
        queue.sync { ServerClient.agree(a.store, server.id!, RecordRule(v: rule.v, days: rule.days - 1)) }
        a.connect(); try wait("fewer days are not enough") { a.closed == "record" }
        queue.sync { ServerClient.agree(a.store, server.id!, rule); ServerClient.agree(b.store, server.id!, rule) }
        a.connect(); try wait("joined") { a.ready != nil }
        XCTAssertEqual(queue.sync { a.client?.recording }, rule)
        XCTAssertEqual(try admin("record", ["on": false]).0, 200)
        try wait("the sign goes away") { a.client?.recording == nil }

        b.engine.hidden = true
        b.connect(); try wait("hidden and connected") { b.ready != nil && b.store.card(a.me.id) != nil }
        Thread.sleep(forTimeInterval: 1)
        queue.sync { XCTAssertNil(a.store.card(b.me.id)); XCTAssertFalse(a.online.contains(b.me.id)) }
        let m = queue.sync { b.engine.send(a.me.id, "it is me")! }
        try wait("it brings the card") { a.theirs(b.me.id) == ["it is me"] && a.store.card(b.me.id)?.name == "Badr" }
        try wait("the receipt comes back") { b.store.message(m.key)?.status == .delivered }
        _ = queue.sync { a.engine.send(b.me.id, "welcome") }
        try wait("the answer finds the way") { b.theirs(a.me.id) == ["welcome"] }
        queue.sync { XCTAssertFalse(a.online.contains(b.me.id)); b.engine.hidden = false; XCTAssertTrue(b.client!.hide(false)) }
        try wait("seen again") { a.online.contains(b.me.id) }
    }

    func testHelpThroughTheServer() throws {
        let a = P("Sara", queue), b = P("Badr", queue), c = P("Noura", queue)
        a.connect(); b.connect()
        try wait("both connected") { a.ready != nil && b.ready != nil && b.store.card(a.me.id) != nil }
        _ = queue.sync { a.engine.send(Engine.roomChat, "written before") }
        try wait("the room") { b.theirs(Engine.roomChat) == ["written before"] }
        let id = queue.sync { a.engine.ask(.rescue, place: "House 14", details: "Stairs fell", people: 3)!.id }
        try wait("the request") { b.store.help(id)?.place == "House 14" }
        try wait("the server says that it has it") { a.store.help(id)?.computers == 1 }
        c.connect()
        try wait("somebody who comes later") { c.store.help(id) != nil && c.theirs(Engine.roomChat).contains("written before") }
        queue.sync { XCTAssertEqual(c.store.carried().first?.env.key, c.store.help(id)?.key, "the call comes before the rest of the room") }

        queue.sync { XCTAssertTrue(b.engine.offer(id, minutes: 10, "I have a ladder")) }
        try wait("the offer") { a.store.offers(id, a.engine.now()).map(\.text) == ["I have a ladder"] }
        queue.sync { a.engine.helped(id, minutes: 10) }
        try wait("somebody is coming") { c.store.help(id)?.state == .helped }
        queue.sync { a.engine.finish(id) }
        try wait("the end") { b.store.help(id)?.state == .done && c.store.help(id)?.state == .done && c.store.help(id)?.place == "" }
        queue.sync { XCTAssertFalse(b.store.isAccepted(a.me.id)); XCTAssertEqual(a.notices, []) }
    }

    func testCallAndPushToTalk() throws {
        let a = P("Sara", queue), b = P("Badr", queue)
        queue.sync { a.live(.video); b.live(.video) }
        a.connect(); b.connect()
        try wait("cards") { a.store.card(b.me.id) != nil && b.store.card(a.me.id) != nil && b.online.contains(a.me.id) }
        queue.sync { a.calls.dial(b.me.id, video: true) }
        try wait("it rings") { a.view?.phase == .ringing && b.view?.phase == .incoming }
        queue.sync { b.calls.accept(voiceOnly: false) }
        try wait("both talk") { a.view?.phase == .active && b.view?.phase == .active }
        let whole = Data([0, 0, 0, 1, 0x65]) + Crypto.random(20_000), next = Data([0, 0, 0, 1, 0x41]) + Crypto.random(2500)
        for i in 0..<150 {
            queue.sync {
                for p in [a, b] { p.calls.sendAudio(Crypto.random(120)); if i % 2 == 0 { p.calls.sendPicture(i % 20 == 0 ? whole : next, whole: i % 20 == 0) } }
            }
            Thread.sleep(forTimeInterval: 0.04)
        }
        try wait("the path") { a.view?.route?.isEmpty == false }
        queue.sync {
            XCTAssertEqual(a.view?.level, .video); XCTAssertGreaterThan(a.heard, 130); XCTAssertGreaterThan(b.heard, 130)
            XCTAssertGreaterThan(b.pictures, 60); XCTAssertLessThan(a.most, 100_000, "the server confirms what it takes")
            b.calls.hangUp()
        }
        try wait("it ends for both") { a.ended?.end == .hungUp && b.view == nil }

        var id = "", heard: Ptt.Heard?
        queue.sync { a.ptt.hold(); id = a.ptt.begin(b.me.id) ?? "" }
        for _ in 0..<40 { queue.sync { a.ptt.frame(Data([0x79]) + Crypto.random(60)) }; Thread.sleep(forTimeInterval: 0.04) }
        queue.sync { a.ptt.release(); b.engine.onVoice = { m, i in XCTAssertEqual(i, id); b.ptt.onClip(m.sender, i, 1600) { heard = $0 } } }
        queue.sync { _ = a.engine.sendVoice(b.me.id, ms: 1600, VoiceClip.pack([Data([0x79, 1])]), id: id) }
        try wait("heard as it was said") { heard == .all && b.said == 40 }

        queue.sync { b.client!.close() }
        try wait("gone") { !a.online.contains(b.me.id) }
        queue.sync { a.calls.dial(b.me.id, video: false) }
        try wait("not connected") { a.ended?.end == .offline }
    }

    /// Links `new` to `main` through the server, as two people with both screens before them would.
    private func link(_ main: P, _ new: P, _ use: LinkEnd.Use, scan: Bool) throws {
        try wait("the server knows the devices") { main.engine.devices.own.list != nil }
        let info = try XCTUnwrap(queue.sync { main.ready }), id = try XCTUnwrap(info.id)
        let l = try queue.sync { try main.engine.devices.link(use, isNew: false, server: id, typed: nil, label: "First") }
        queue.sync { main.client!.link(l) }
        let typed = try XCTUnwrap(LinkCode.from(scan ? l.qr : l.code.spoken))
        let n = try queue.sync { try new.engine.devices.link(use, isNew: true, server: id, typed: typed, label: "Second") }
        let only = queue.sync { () -> ServerClient in
            let c = ServerClient(new.engine, info, queue: queue, card: { new.card }, linking: n, events: .init())
            c.connect()
            return c
        }
        defer { queue.sync { only.close() } }
        try wait("the digits") { l.asksDigits && n.digits != nil }
        try wait("they are right") { l.type(n.digits!) }
        if !scan {
            try wait("digits the other way") { n.asksDigits && l.step == .reply && l.digits != nil }
            XCTAssertTrue(queue.sync { n.type(l.digits!) })
        }
        try wait("it asks") { n.step == .confirm }
        XCTAssertEqual(queue.sync { n.name }, "Sara")
        queue.sync { n.agree() }
        try wait("both are done") { l.step == .done && n.step == .done }
    }

    func testTwoDevicesOfOnePerson() throws {
        let main = P("Sara", queue), new = P("Tablet", queue), friend = P("Badr", queue)
        main.connect(); friend.connect()
        try wait("connected") { main.ready != nil && friend.ready != nil }
        try link(main, new, .link, scan: false)
        new.connect()
        try wait("the new device is in") { new.ready != nil && new.engine.devices.account == main.me.id && new.store.card(friend.me.id) != nil }
        try wait("the friend knows both") { friend.store.list(main.me.id)?.has(new.me.id) == true }

        _ = queue.sync { friend.engine.send(main.me.id, "to both") }
        try wait("it reaches both") { main.theirs(friend.me.id) == ["to both"] && new.theirs(friend.me.id) == ["to both"] }
        _ = queue.sync { new.engine.send(friend.me.id, "from the second") }
        try wait("it comes from the person") { friend.theirs(main.me.id) == ["from the second"] }
        try wait("the first shows it as mine") { main.store.messages(friend.me.id).contains { $0.mine && $0.text == "from the second" } }

        queue.sync { main.engine.devices.remove(new.me.id) }
        try wait("removed") { new.engine.devices.isRemoved && friend.store.list(main.me.id)?.has(new.me.id) == false }
        _ = queue.sync { friend.engine.send(main.me.id, "to the first") }
        try wait("only the first gets it") { main.theirs(friend.me.id) == ["to both", "to the first"] }
        Thread.sleep(forTimeInterval: 1)
        queue.sync { XCTAssertEqual(new.theirs(friend.me.id).filter { $0 == "to the first" }, []); XCTAssertEqual(friend.notices + main.notices, []) }
    }

    func testTwoAccountsBeginToBecomeOne() throws {
        let stays = P("Sara", queue), goes = P("Old", queue)
        stays.connect(); goes.connect()
        try wait("connected") { stays.ready != nil && goes.ready != nil && goes.engine.devices.own.list != nil }
        try link(stays, goes, .merge, scan: true)
        try wait("both wait") { stays.engine.devices.waiting.count == 1 && goes.engine.devices.waiting.count == 1 }
        XCTAssertFalse(queue.sync { goes.engine.devices.isLinked }, "nothing changes yet")
        // The account that would go can stop it, and the other hears it from the server
        queue.sync { goes.engine.devices.stopMerge(goes.me.id) }
        try wait("stopped for both") { stays.engine.devices.waiting.isEmpty && goes.engine.devices.waiting.isEmpty && stays.engine.devices.own.list?.devices.isEmpty == true }
        queue.sync { XCTAssertEqual(stays.notices + goes.notices, []) }
    }

    func testProblemReports() throws {
        let a = P("Sara", queue)
        let phone = Report.Phone(.init(ver: "0.5.0", build: "12", os: "iOS 26.2"), model: "iPhone12,1", arch: "arm64")
        a.reports = Reports(a.store, phone, now: a.now)
        a.connect()
        try wait("connected") { a.ready != nil }
        XCTAssertEqual(queue.sync { a.client!.reports }, false, "its owner has not allowed the website")
        let here = ReportServer(id: try XCTUnwrap(queue.sync { a.ready?.id }), name: "Home", site: false)
        func next() -> Bool { queue.sync { a.reports!.next(here).map { a.client!.send($0.report, site: $0.site) } ?? false } }

        let r = try XCTUnwrap(Report(phone, [], note: "The screen stays white"))
        queue.sync { a.reports!.send(r, [], to: here, site: false) }
        XCTAssertTrue(next())
        try wait("the server has it") { a.answers == ["ok"] }
        queue.sync { XCTAssertEqual(a.reports!.sent.map(\.id), [r.id]); XCTAssertEqual(a.reports!.sent.first?.refused, false); XCTAssertTrue(a.reports!.waiting.isEmpty) }
        let owner = try admin("list", [:], "reports")
        XCTAssertEqual(owner.0, 200); XCTAssertTrue(owner.1.contains(r.id)); XCTAssertFalse(owner.1.contains(a.me.id))
        XCTAssertTrue(try admin("get", ["id": r.id], "reports").1.contains("The screen stays white"))

        // The answer was lost, and the same report goes again
        queue.sync { a.reports!.send(r, [], to: here, site: false) }
        XCTAssertTrue(next())
        try wait("taken again") { a.answers == ["ok", "ok"] }
        // Somebody who joined today may send one
        let second = try XCTUnwrap(Report(phone, []))
        queue.sync { a.reports!.send(second, [], to: here, site: false) }
        XCTAssertTrue(next())
        try wait("later") { a.answers.last == "slow_down" }
        queue.sync { XCTAssertEqual(a.reports!.waiting.map(\.later), [true]) }
        XCTAssertFalse(next(), "not at once")
        // What the server cannot read is not tried for ever
        queue.sync { var j = second.json; j["app"] = "other"; a.client!.tell(["t": "report", "site": false, "report": j]) }
        try wait("refused") { a.answers.last == "bad_report" }
        queue.sync { XCTAssertEqual(a.notices, []) }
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
        XCTAssertTrue(up.keep(note, body))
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
        XCTAssertEqual(up.open(got), body, "mine is kept under the new name")
        parts = 0
        queue.sync { down.brake = { parts += 1; if parts == 20 { down.dropped() } }; down.fetch(got) }
        try wait("the file") { down.has(got) && down.all.isEmpty }
        XCTAssertEqual(down.open(got), body)
        for name in ["a", "b"] {
            for u in try FileManager.default.contentsOfDirectory(at: root.appending(path: name), includingPropertiesForKeys: nil) { XCTAssertNil(try Data(contentsOf: u).range(of: body.prefix(64)), "readable on the disk: \(u.lastPathComponent)") }
        }

        // A file nobody has, and one that is too large
        queue.sync { down.fetch(note) }
        try wait("not available") { down.all[note.blob]?.state == .gone }
        let big = FileNote(name: "big", mime: "video/mp4", size: 26 << 20)
        XCTAssertTrue(up.keep(big, Data(count: 26 << 20)))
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
