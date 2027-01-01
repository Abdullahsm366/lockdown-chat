import LockdownCore
import UIKit
import XCTest

/// The whole way on a simulated iPhone: first run, joining the real server by address, the room and a private chat
/// with a second person, who runs inside this test. The server must listen on 127.0.0.1:7443.
final class ServerFlowTests: XCTestCase {
    private final class Peer {
        let store = try! Store(path: nil), queue = DispatchQueue(label: "peer"), me: Identity, card: Card, engine: Engine
        var lan: PhoneLan!
        var client: ServerClient!, ready = false, online = Set<String>()
        var files: Transfers!, waiting: [FileNote] = [], to = ""
        var events = ServerClient.Events(), calls: Calls!, view: CallView?, ended: CallView?, heard = 0
        init(_ name: String) {
            let now = { Int64(Date().timeIntervalSince1970 * 1000) }
            me = try! .generate(now: now()); card = try! me.card(name, now()); engine = Engine(me, store, now: now); engine.who = .everyone
            var e = ServerClient.Events()
            e.ready = { [unowned self] _, _ in self.ready = true }
            // On a slow machine the server can give up on a connection that has only begun. The app tries again, and so does Badr.
            e.closed = { [unowned self] _, retry in
                self.ready = false
                if retry { self.queue.asyncAfter(deadline: .now() + 2) { [weak self] in if let self, !self.ready { self.client = self.make(); self.client.connect() } } }
            }
            e.presence = { [weak self] in self?.online = $0 }
            e.live = { [unowned self] in self.calls.onLive($0, $1) }
            e.path = { [unowned self] in self.calls.onPath($0, $1) }
            files = try! Transfers(FileManager.default.temporaryDirectory.appending(path: UUID().uuidString), store, queue: queue, now: now, host: .init(
                server: { [unowned self] in self.ready ? self.client : nil }, waiting: { [unowned self] in self.waiting },
                uploaded: { [unowned self] l, n in self.waiting.removeAll { $0.blob == l }; self.engine.sendFile(self.to, n) }, changed: {}))
            events = e
            client = make()
            let steady = { Int64(ProcessInfo.processInfo.systemUptime * 1000) }
            calls = Calls(engine, now: steady, later: { [queue] ms, b in queue.asyncAfter(deadline: .now() + .milliseconds(ms), execute: b) }, host: CallHost(
                live: { [unowned self] in self.client.live($0, $1, $2) }, askPath: { [unowned self] in self.client.askPath($0) }, videoBacklog: { 0 }, best: { .voice }, changed: { [unowned self] in self.view = $0 },
                audio: { [unowned self] _, _ in self.heard += 1 }, picture: { _ in }, wantWholePicture: {}, finished: { [unowned self] in self.ended = $0 }))
            lan = PhoneLan(queue, engine, label: "lan", host: .init(card: { [unowned self] in self.card }, now: now, mayJoin: { _ in false }, changed: { _ in }))
            queue.sync { client.connect() }
        }
        private func make() -> ServerClient { ServerClient(engine, ServerInfo(host: "127.0.0.1", port: 7443), queue: queue, card: { [unowned self] in self.card }, events: events) }
        func reconnect() { queue.sync { ready = false; client = make(); client.connect() } }
        func sync<T>(_ b: () -> T) -> T { queue.sync(execute: b) }
    }

    private let app = XCUIApplication()
    private var crashing = false
    override func setUp() { continueAfterFailure = false }

    /// A slow simulator sometimes gives no picture in time. That says nothing about the app, so only the picture is lost.
    override func record(_ issue: XCTIssue) {
        if issue.compactDescription.contains("Failed to get screenshot") { print("no picture: \(issue.compactDescription)"); return }
        // One test makes it crash, and that is told only at the end. A crash that nobody wanted breaks the steps that follow it.
        if issue.compactDescription.contains("crashed"), crashing { print("as it should: \(issue.compactDescription)"); return }
        super.record(issue)
    }
    private func shot(_ name: String) {
        continueAfterFailure = true; defer { continueAfterFailure = false }
        let a = XCTAttachment(screenshot: app.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a)
    }
    private func wait(_ what: String, seconds: Int = 90, _ ok: () -> Bool) {
        for _ in 0..<(seconds * 5) { if ok() { return }; Thread.sleep(forTimeInterval: 0.2) }
        if app.state != .notRunning { shot("failure") }; XCTFail("did not happen: \(what)")
    }
    private func tap(_ e: XCUIElement, _ what: String) {
        if !e.waitForExistence(timeout: 20) { shot("failure"); XCTFail("missing: \(what)\n\(app.debugDescription)") }
        e.tap()
    }
    /// The first tap may only stop a page that is still moving.
    private func write(_ text: String, in e: XCUIElement, _ what: String) {
        tap(e, what)
        for _ in 0..<3 where !app.keyboards.firstMatch.waitForExistence(timeout: 3) { e.tap() }
        e.typeText(text)
    }
    private func allowAlerts() {
        let board = XCUIApplication(bundleIdentifier: "com.apple.springboard")
        for _ in 0..<4 {
            let b = board.alerts.buttons.matching(NSPredicate(format: "label IN {'Allow', 'OK'}")).firstMatch
            if b.waitForExistence(timeout: 4) { b.tap() } else { return }
        }
    }

    func testFirstRunJoinAndChat() {
        let badr = Peer("Badr")
        wait("the second person is on the server", seconds: 120) { badr.sync { badr.ready } }

        app.launch()
        XCTAssertTrue(app.buttons["Get started"].waitForExistence(timeout: 30)); shot("01-welcome")
        app.buttons["Get started"].tap()
        write("Sara", in: app.textFields["name"], "name field")
        shot("02-name")
        app.swipeUp()
        tap(app.buttons["Next"], "next"); shot("03-permissions")
        tap(app.buttons["Continue"], "continue")
        allowAlerts()
        XCTAssertTrue(app.staticTexts["Around you"].waitForExistence(timeout: 10)); shot("04-radar-empty")

        tap(app.tabBars.buttons["Network"], "network tab")
        let address = app.textFields["address"]
        app.swipeUp()
        // A busy test computer can miss the first answer, and then the app asks for the address again
        for _ in 0..<3 where !badr.sync({ badr.store.names().values.contains("Sara") }) {
            write("127.0.0.1", in: address, "address")
            app.swipeUp()
            tap(app.buttons["connect"], "connect")
            allowAlerts()
            for _ in 0..<40 where !badr.sync({ badr.store.names().values.contains("Sara") }) { Thread.sleep(forTimeInterval: 1) }
        }
        wait("the server knows Sara") { badr.sync { badr.store.names().values.contains("Sara") } }
        wait("the keyboard leaves when joining") { !app.keyboards.firstMatch.exists }
        // Along the edge: a slow test computer can turn a swipe over the address into a tap on it
        for _ in 0..<2 { app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.3)).press(forDuration: 0.05, thenDragTo: app.coordinate(withNormalizedOffset: CGVector(dx: 0.02, dy: 0.8))) }
        wait("connected is shown") { app.staticTexts["phase"].label.hasPrefix("Connected to") }
        shot("05-network")

        let sara = badr.sync { badr.store.names().first { $0.value == "Sara" }!.key }
        _ = badr.sync { badr.engine.send(Engine.roomChat, "Good evening, neighbors") }
        XCTAssertFalse(app.keyboards.firstMatch.exists, "the keyboard is gone after joining")
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        tap(app.buttons["room"], "room")
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'Good evening'")).firstMatch.waitForExistence(timeout: 10))
        write("Hello everyone")
        wait("the room message arrives") { badr.sync { badr.store.messages(Engine.roomChat).contains { !$0.mine && $0.text == "Hello everyone" } } }
        shot("06-room")
        back()

        tap(app.buttons.containing(NSPredicate(format: "label CONTAINS 'Badr'")).firstMatch, "Badr")
        write("Are you home?")
        wait("the private message arrives") { badr.sync { badr.store.messages(sara).map(\.text) == ["Are you home?"] } }
        XCTAssertTrue(app.buttons.containing(NSPredicate(format: "label CONTAINS 'Received'")).firstMatch.waitForExistence(timeout: 15), "the receipt is shown")
        _ = badr.sync { badr.engine.send(sara, "Yes, come over") }
        XCTAssertTrue(app.staticTexts["Yes, come over"].waitForExistence(timeout: 10)); shot("07-private")
        voiceAndFiles(badr, sara)
        aCall(badr, sara)
        app.buttons.containing(NSPredicate(format: "label CONTAINS 'Received'")).firstMatch.tap()
        XCTAssertTrue(app.staticTexts["Saved on your phone"].waitForExistence(timeout: 5)); shot("08-where")
        back()
        tap(app.buttons["Safety number"], "safety"); 
        let number = Crypto.safetyNumber(Bytes.unhex(sara)!, badr.me.signPub).split(separator: " ").map(String.init)
        XCTAssertTrue(app.staticTexts[number[0]].waitForExistence(timeout: 5), "both sides compute the same number"); shot("09-safety")

        // Everything is still there after a restart, and the phone reconnects by itself
        app.terminate(); app.launch()
        XCTAssertTrue(app.staticTexts["Around you"].waitForExistence(timeout: 20))
        _ = badr.sync { badr.engine.send(sara, "Bring tea") }
        Thread.sleep(forTimeInterval: 3); shot("10-radar")
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        XCTAssertTrue(app.staticTexts["Bring tea"].waitForExistence(timeout: 20)); shot("11-chats")
        tap(app.tabBars.buttons["Settings"], "settings"); shot("12-settings")
        reporting()
        newPeople(sara)
        back()
        askingForHelp(badr, sara)
        stopping(badr, sara)
        locking(badr, sara)
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        tap(app.buttons.containing(NSPredicate(format: "label CONTAINS 'Badr'")).firstMatch, "Badr")
        ownPicture(badr, sara)
    }

    /// The pages about several devices. The server of this test knows only one device for each person, and the app says so.
    private func severalDevices(_ prove: () -> Void) {
        tap(app.tabBars.buttons["Settings"], "settings")
        for _ in 0..<5 where !app.buttons["devices"].isHittable { app.swipeUp() }
        tap(app.buttons["devices"], "my devices")
        tap(app.buttons["recovery"], "recovery code")
        XCTAssertFalse(app.staticTexts["recoveryCode"].exists, "asked first"); prove()
        XCTAssertTrue(app.staticTexts["recoveryCode"].waitForExistence(timeout: 20)); shot("43-recovery"); back()
        XCTAssertTrue(app.buttons["devAdd"].waitForExistence(timeout: 10)); shot("44-devices")
        tap(app.buttons["devAdd"], "link a device"); prove()
        tap(app.buttons["linkShow"], "show a code")
        XCTAssertTrue(app.staticTexts["linkCodeShown"].waitForExistence(timeout: 20)); XCTAssertFalse(app.staticTexts["linkProblem"].exists); shot("45-link-code"); back()
        tap(app.buttons["merge"], "join two accounts"); prove()
        tap(app.buttons["mergeGoes"], "the other stays"); shot("46-merge"); back(); back()
        app.swipeDown()
    }

    /// The app crashes, asks about it once, and shows what a report would hold. The server of this test takes no reports.
    private func reporting() {
        crashing = true
        app.terminate(); app.launchArguments = ["-crash"]; app.launch()
        // The test hears of a crash late, and asking about the app before that is an error
        Thread.sleep(forTimeInterval: 20)
        app.launchArguments = []; app.launch()
        XCTAssertTrue(app.buttons["problemSee"].waitForExistence(timeout: 30), "it asks after a crash"); shot("47-asked")
        app.buttons["problemSee"].tap()
        let text = app.staticTexts["reportText"]
        XCTAssertTrue(text.waitForExistence(timeout: 10))
        for part in ["\"kind\" : \"killed\"", "\"app\" : \"ios\"", "\"os\" : \"iOS "] { XCTAssertTrue(text.label.contains(part), text.label) }
        for secret in ["Sara", "Badr", "127.0.0.1", "Bring tea"] { XCTAssertFalse(text.label.contains(secret), secret) }
        wait("the server takes reports") { app.staticTexts["reportServer"].label.contains("goes to the home computer") }
        shot("48-report")
        let a = XCTAttachment(string: text.label); a.name = "report"; a.lifetime = .keepAlways; add(a)
        for _ in 0..<5 where !app.buttons["reportSend"].isHittable { app.swipeUp() }
        tap(app.buttons["reportSend"], "send the report")
        XCTAssertTrue(app.staticTexts["reportDone"].waitForExistence(timeout: 20)); wait("the server has it") { app.staticTexts["reportDone"].label.contains("has your report") }
        shot("49-report-sent"); back()
        XCTAssertFalse(app.buttons["problemSee"].waitForExistence(timeout: 3), "asked once")
        tap(app.tabBars.buttons["Settings"], "settings")
        for _ in 0..<6 where !app.buttons["reports"].isHittable { app.swipeUp() }
        tap(app.buttons["reports"], "problem reports"); Thread.sleep(forTimeInterval: 1); shot("50-choices")
        XCTAssertTrue(app.buttons["reports.ask"].isSelected); XCTAssertTrue(app.buttons["reports.auto"].isEnabled)
        app.swipeUp(); shot("51-choices-end"); back()
        for _ in 0..<3 { app.swipeDown() }
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        tap(app.tabBars.buttons["Settings"], "settings")
    }

    /// Somebody new writes, the history shows the calls, and hidden mode keeps the way out of the room.
    private func newPeople(_ sara: String) {
        let nora = Peer("Nora")
        wait("Nora sees Sara") { nora.sync { nora.ready && nora.store.card(sara) != nil } }
        let first = nora.sync { nora.engine.send(sara, "Hello, I live next door")! }
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        tap(app.buttons["requests"], "requests")
        XCTAssertTrue(app.staticTexts["Hello, I live next door"].waitForExistence(timeout: 10)); shot("13-request")
        XCTAssertFalse(nora.sync { nora.store.message(first.key)?.status == .delivered }, "no receipt before the answer")
        tap(app.buttons["acceptRequest"], "accept")
        XCTAssertTrue(app.staticTexts["Hello, I live next door"].waitForExistence(timeout: 10)); shot("14-accepted")
        wait("the receipt reaches Nora") { nora.sync { nora.store.message(first.key)?.status == .delivered } }
        back()
        tap(app.buttons["calls"], "calls")
        XCTAssertTrue(app.staticTexts.containing(NSPredicate(format: "label CONTAINS 'Answered'")).firstMatch.waitForExistence(timeout: 10)); shot("15-calls"); back()
        tap(app.tabBars.buttons["Settings"], "settings")
        tap(app.switches["stealth"].firstMatch, "hidden mode")
        if app.buttons["Turn on"].waitForExistence(timeout: 5) { shot("16-hidden-ask"); app.buttons["Turn on"].tap() } else { shot("failure"); XCTFail("asked first") }
        Thread.sleep(forTimeInterval: 3); shot("17-hidden")
        // A server too old to hide anyone is left, and joined again when the mode ends
        if app.alerts.buttons["Stay away"].exists { app.alerts.buttons["Stay away"].tap(); Thread.sleep(forTimeInterval: 1) }
        app.switches["stealth"].firstMatch.tap()
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        tap(app.buttons.containing(NSPredicate(format: "label CONTAINS 'Badr'")).firstMatch, "Badr")
        XCTAssertTrue(app.staticTexts["On the neighborhood network"].waitForExistence(timeout: 40), "connected again after hidden mode")
    }

    /// Badr needs water. Then Sara calls for rescue, he offers to come, and she ends it.
    private func askingForHelp(_ badr: Peer, _ sara: String) {
        _ = badr.sync { badr.engine.ask(.water, place: "House 31", details: "Drinking water for a family", people: 6) }
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Requests'")).firstMatch, "requests tab")
        tap(app.buttons["help.water"], "the water request"); Thread.sleep(forTimeInterval: 1); shot("21-help-other")
        XCTAssertTrue(app.buttons["offerHelp"].isEnabled); back()

        tap(app.buttons["askHelp"], "ask"); XCTAssertTrue(app.buttons["pick.rescue"].waitForExistence(timeout: 10)); shot("22-help-pick")
        app.buttons["pick.rescue"].tap()
        tap(app.buttons["Trapped inside"], "a few words"); tap(app.textFields["helpPlace"], "place"); app.textFields["helpPlace"].typeText("House 14")
        shot("23-help-form"); tap(app.buttons["publishHelp"], "publish")
        let mine = { badr.store.helps(Int64(Date().timeIntervalSince1970 * 1000), me: badr.me.id).first { $0.owner == sara } }
        wait("the call reaches Badr") { badr.sync { mine()?.place == "House 14" && mine()?.kind == .rescue } }
        Thread.sleep(forTimeInterval: 1); shot("24-help-mine")
        _ = badr.sync { badr.engine.offer(mine()!.id, minutes: 10, "I have a ladder") }
        tap(app.buttons["theyCome"], "the offer"); wait("everyone sees it") { badr.sync { mine()?.state == .helped && mine()?.minutes == 10 } }
        Thread.sleep(forTimeInterval: 1); shot("25-help-coming")
        tap(app.buttons["finishHelp"], "finish"); wait("the end reaches Badr") { badr.sync { mine()?.isFinal == true && mine()?.place == "" } }
        back(); Thread.sleep(forTimeInterval: 1); shot("26-help-list")
        XCTAssertTrue(app.buttons["help.rescue"].exists); XCTAssertFalse(app.buttons["help.rescue"].label.contains("House 14"), "the place is gone from the list too")
        tap(app.buttons["helpSounds"], "sounds"); Thread.sleep(forTimeInterval: 1); shot("27-help-sounds"); back()
    }

    /// One button stops everything, also after a restart. What was written meanwhile goes out when it is turned on.
    private func stopping(_ badr: Peer, _ sara: String) {
        tap(app.tabBars.buttons["Radar"], "radar"); tap(app.buttons["stopAll"], "stop")
        XCTAssertTrue(app.alerts.buttons["Stop"].waitForExistence(timeout: 10)); shot("28-stop-ask"); app.alerts.buttons["Stop"].tap()
        XCTAssertTrue(app.buttons["turnOn"].waitForExistence(timeout: 10))
        wait("Sara is gone for Badr") { badr.sync { !badr.online.contains(sara) } }
        Thread.sleep(forTimeInterval: 1); shot("29-stopped")
        _ = badr.sync { badr.engine.send(sara, "Can you hear me?") }
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        tap(app.buttons.containing(NSPredicate(format: "label CONTAINS 'Badr'")).firstMatch, "Badr"); write("Written while stopped")
        Thread.sleep(forTimeInterval: 1); shot("30-stopped-chat")
        app.terminate(); app.launch()
        XCTAssertTrue(app.buttons["turnOn"].waitForExistence(timeout: 30), "it stays stopped after a restart")
        Thread.sleep(forTimeInterval: 8)
        badr.sync { XCTAssertFalse(badr.online.contains(sara)); XCTAssertFalse(badr.store.messages(sara).contains { $0.text == "Written while stopped" }) }
        tap(app.tabBars.buttons["Network"], "network"); Thread.sleep(forTimeInterval: 1); shot("31-stopped-network")
        XCTAssertFalse(app.textFields["address"].exists)
        app.buttons["turnOn"].tap()
        wait("what waited arrives") { badr.sync { badr.store.messages(sara).contains { $0.text == "Written while stopped" } } }
        XCTAssertFalse(app.buttons["turnOn"].exists)
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        // The list shows the newest line, which is hers
        tap(app.buttons.containing(NSPredicate(format: "label CONTAINS 'Badr'")).firstMatch, "Badr")
        XCTAssertTrue(app.staticTexts["Can you hear me?"].waitForExistence(timeout: 20), "and what others wrote comes"); back()
        // One way alone
        tap(app.tabBars.buttons["Settings"], "settings")
        for _ in 0..<5 where !app.buttons["Your phone’s technologies"].isHittable { app.swipeUp() }
        app.buttons["Your phone’s technologies"].tap()
        XCTAssertTrue(app.switches["way.server"].firstMatch.waitForExistence(timeout: 10)); shot("32-ways")
        app.buttons["only.bluetooth"].tap()
        wait("Sara left the server") { badr.sync { !badr.online.contains(sara) } }
        Thread.sleep(forTimeInterval: 1); shot("33-only-bluetooth")
        // Two phones on one router, with no server between them
        badr.sync { badr.lan.start() }
        app.swipeDown(); tap(app.buttons["only.wifi"], "only Wi-Fi without a computer")
        wait("they meet without a server") { badr.sync { badr.lan.people.contains { $0.id == sara } } }
        Thread.sleep(forTimeInterval: 1); shot("34b-same-wifi")
        let direct = badr.sync { badr.engine.send(sara, "No computer between us") }!
        wait("it arrives directly") { badr.sync { badr.store.message(direct.key)?.status == .delivered } }
        badr.sync { badr.lan.stop() }
        tap(app.switches["way.wifi"].firstMatch, "Wi-Fi without a computer"); XCTAssertTrue(app.buttons["noWay"].waitForExistence(timeout: 10)); shot("34-no-way")
        for _ in 0..<3 where !app.buttons["way.usual"].isHittable { app.swipeUp() }
        app.buttons["way.usual"].tap()
        wait("Sara is back") { badr.sync { badr.online.contains(sara) } }
        back()
    }

    /// While the app is locked everything arrives and nothing shows, and a rescue request still goes out.
    private func locking(_ badr: Peer, _ sara: String) {
        func leaveAndReturn() { XCUIDevice.shared.press(.home); Thread.sleep(forTimeInterval: 2); app.activate() }
        func settings() {
            tap(app.tabBars.buttons["Settings"], "settings")
            for _ in 0..<5 where !app.buttons["lock"].isHittable { app.swipeUp() }
            tap(app.buttons["lock"], "app lock")
        }
        func enter(_ n: String) { write(n, in: app.secureTextFields["lockNumber"], "number"); tap(app.buttons["lockOpen"], "open") }
        settings(); XCTAssertTrue(app.secureTextFields["lockNew"].waitForExistence(timeout: 10)); shot("35-lock-off")
        write("482913", in: app.secureTextFields["lockNew"], "new number"); write("482913", in: app.secureTextFields["lockAgain"], "again")
        for _ in 0..<3 where !app.buttons["lockSave"].isHittable { app.swipeUp() }
        app.buttons["lockSave"].tap()
        XCTAssertTrue(app.buttons["lockOff"].waitForExistence(timeout: 20)); shot("36-lock-on"); back()
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        leaveAndReturn()
        XCTAssertTrue(app.staticTexts["lockPage"].waitForExistence(timeout: 20)); shot("37-locked")
        XCTAssertFalse(app.tabBars.firstMatch.exists, "nothing under the lock can be read")
        let sent = badr.sync { badr.engine.send(sara, "Behind the lock") }!
        wait("it arrives while locked") { badr.sync { badr.store.message(sent.key)?.status == .delivered } }
        XCTAssertFalse(app.staticTexts["Behind the lock"].exists)
        enter("111111"); XCTAssertTrue(app.staticTexts["lockWrong"].waitForExistence(timeout: 20)); shot("38-wrong")
        app.terminate(); app.launch()
        XCTAssertTrue(app.staticTexts["lockPage"].waitForExistence(timeout: 30), "every start is locked")
        tap(app.buttons["lockHelp"], "ask for rescue"); tap(app.buttons["lock.rescue"], "rescue")
        write("Third floor", in: app.textFields["helpPlace"], "place"); shot("39-lock-rescue")
        tap(app.buttons["publishHelp"], "publish")
        XCTAssertTrue(app.staticTexts["lockSent"].waitForExistence(timeout: 20)); shot("40-lock-sent")
        wait("the request reaches Badr") { badr.sync { badr.store.helpOf(sara).contains { $0.place == "Third floor" && $0.kind == .rescue } } }
        tap(app.buttons["Back"].firstMatch, "back")
        enter("482913")
        XCTAssertTrue(app.buttons["Show requests"].waitForExistence(timeout: 20), "the owner is told"); shot("41-asked"); app.alerts.buttons["OK"].tap()
        XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 20))
        tap(app.tabBars.buttons.matching(NSPredicate(format: "label CONTAINS 'Chats'")).firstMatch, "chats tab")
        XCTAssertTrue(app.staticTexts["Behind the lock"].waitForExistence(timeout: 20))
        severalDevices { enter("482913") }
        settings(); XCTAssertTrue(app.secureTextFields["lockNumber"].waitForExistence(timeout: 10)); XCTAssertFalse(app.buttons["lockOff"].exists)
        enter("482913"); tap(app.buttons["lockOff"], "turn off")
        XCTAssertTrue(app.secureTextFields["lockNew"].waitForExistence(timeout: 10)); back()
        leaveAndReturn(); XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 20)); XCTAssertFalse(app.staticTexts["lockPage"].exists)
    }

    private func voiceAndFiles(_ badr: Peer, _ sara: String) {
        // A tone of three seconds and a drawn picture come from Badr
        let e = OpusEncoder()!, tone = (0..<144_000).map { (i: Int) -> Int16 in let a: Double = Double(i) * 0.0576; return Int16(8000.0 * sin(a)) }
        let packets = stride(from: 0, to: tone.count, by: 960).flatMap { (i: Int) -> [Data] in e.encode(Array(tone[i..<(i + 960)])) }
        _ = badr.sync { badr.engine.sendVoice(sara, ms: packets.count * 20, VoiceClip.pack(packets)) }
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 10)); XCTAssertTrue(app.staticTexts["Not heard"].exists)
        app.swipeDown()
        app.buttons["Play"].tap()
        XCTAssertTrue(app.buttons["Stop"].waitForExistence(timeout: 5), "it plays")
        XCTAssertTrue(app.buttons["Play"].waitForExistence(timeout: 10), "it ends by itself"); XCTAssertFalse(app.staticTexts["Not heard"].exists)

        let jpeg = UIGraphicsImageRenderer(size: CGSize(width: 900, height: 600)).image { c in
            UIColor.systemTeal.setFill(); c.fill(CGRect(x: 0, y: 0, width: 900, height: 600)); UIColor.orange.setFill(); c.cgContext.fillEllipse(in: CGRect(x: 300, y: 150, width: 300, height: 300))
        }.jpegData(compressionQuality: 0.8)!
        let note = FileNote(name: "photo.jpg", mime: "image/jpeg", size: Int64(jpeg.count), w: 900, h: 600)
        badr.sync { badr.files.keep(note, jpeg); badr.to = sara; badr.waiting = [note]; badr.files.next() }
        let picture = app.buttons["file"].firstMatch
        XCTAssertTrue(picture.waitForExistence(timeout: 15))
        wait("the picture came by itself") { picture.isEnabled }
        Thread.sleep(forTimeInterval: 1); shot("07b-voice-and-photo")
        picture.tap()
        XCTAssertTrue(app.images["picture"].waitForExistence(timeout: 10)); shot("07c-photo"); back()

        // The simulator may have no microphone, so only the look of it is checked
        tap(app.descendants(matching: .any)["talk"].firstMatch, "talk"); allowAlerts()
        tap(app.descendants(matching: .any)["talk"].firstMatch, "talk"); Thread.sleep(forTimeInterval: 2); shot("07f-recording")
        if app.buttons["Discard"].exists { app.buttons["Discard"].tap() }
        Thread.sleep(forTimeInterval: 1); shot("07g-after")
    }

    /// One of the simulator's own pictures goes to Badr. The system's picker is slow and belongs to another process, so this comes last.
    private func ownPicture(_ badr: Peer, _ sara: String) {
        let before = badr.sync { badr.store.files(sara).count }
        tap(app.buttons["attach"], "attach"); tap(app.buttons["Photos and videos"], "library")
        let first = app.images.matching(NSPredicate(format: "identifier == 'PXGGridLayout-Info' OR label BEGINSWITH 'Photo,'")).firstMatch
        if !first.waitForExistence(timeout: 60) { shot("failure"); XCTFail("the picker shows pictures\n\(app.debugDescription)") }
        Thread.sleep(forTimeInterval: 3); shot("18-picker"); first.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap()
        let send = app.buttons["sendFile"]
        // The picker shows its pictures before it listens
        for _ in 0..<4 where !send.waitForExistence(timeout: 10) && first.exists { first.coordinate(withNormalizedOffset: CGVector(dx: 0.5, dy: 0.5)).tap() }
        XCTAssertTrue(send.waitForExistence(timeout: 30)); shot("19-preview"); send.tap()
        wait("the picture reaches Badr", seconds: 60) { badr.sync { badr.store.files(sara).count > before && badr.store.files(sara).contains { $0.thumb != "" && $0.isPicture } } }
        Thread.sleep(forTimeInterval: 1); shot("20-sent")
    }

    /// Badr calls, they talk and write, and Sara ends it. Then nobody answers her.
    private func aCall(_ badr: Peer, _ sara: String) {
        badr.sync { badr.calls.dial(sara, video: false) }
        XCTAssertTrue(app.buttons["Accept"].waitForExistence(timeout: 15), "it rings")
        wait("Badr knows that it rings") { badr.sync { badr.view?.phase == .ringing } }
        shot("07h-incoming"); app.buttons["Accept"].tap(); allowAlerts()
        wait("the call begins") { badr.sync { badr.view?.phase == .active } }
        let e = OpusEncoder(bitrate: 24_000)!, tone = (0..<9600).map { (i: Int) -> Int16 in let a: Double = Double(i) * 0.0576; return Int16(8000.0 * sin(a)) }
        for _ in 0..<30 {
            for i in stride(from: 0, to: 9600, by: 960) { for p in e.encode(Array(tone[i..<(i + 960)])) { badr.sync { badr.calls.sendAudio(p) } } }
            Thread.sleep(forTimeInterval: 0.2)
        }
        shot("07i-call")
        let level = badr.sync { "\(String(describing: badr.view)) heard \(badr.heard)" }
        let a = XCTAttachment(string: level); a.name = "call"; a.lifetime = .keepAlways; add(a)
        XCTAssertTrue(app.buttons["Mute"].exists)
        if app.buttons["Message"].exists { app.buttons["Message"].tap() }
        Thread.sleep(forTimeInterval: 1); shot("07j-call-chat")
        app.buttons["Back"].firstMatch.tap()
        tap(app.buttons["Return to the call"], "bar"); shot("07k-returned")
        tap(app.buttons["End call"], "end")
        wait("it ends for both") { badr.sync { badr.ended != nil } }

        badr.sync { badr.client.close() }
        Thread.sleep(forTimeInterval: 2)
        tap(app.buttons["call"], "call menu"); shot("07l-menu"); tap(app.buttons["Voice call"], "voice call")
        XCTAssertTrue(app.buttons["Call again"].waitForExistence(timeout: 20), "he is not connected"); shot("07m-offline")
        app.buttons["Back"].firstMatch.tap()
        badr.reconnect()
        wait("Badr is back") { badr.sync { badr.ready } }
        wait("the missed call reaches him") { badr.sync { badr.store.messages(sara).contains { $0.kind == .missed } } }
    }

    private func write(_ t: String) {
        let c = app.descendants(matching: .any)["composer"].firstMatch
        tap(c, "composer"); c.typeText(t)
        tap(app.buttons["send"], "send")
    }
    private func back() {
        // A notification lies over the button for a few seconds and would take the tap
        let note = XCUIApplication(bundleIdentifier: "com.apple.springboard").otherElements["NotificationShortLookView"]
        for _ in 0..<40 where note.exists { Thread.sleep(forTimeInterval: 0.3) }
        tap(app.navigationBars.buttons.element(boundBy: 0), "back")
        // A tip of the system's keyboard can cover the composer
        let tip = app.buttons["Continue"]
        if tip.waitForExistence(timeout: 3) { tip.tap() }
    }
}
