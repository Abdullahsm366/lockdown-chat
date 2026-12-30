import LockdownCore
import UIKit
import XCTest

/// The whole way on a simulated iPhone: first run, joining the real server by address, the room and a private chat
/// with a second person, who runs inside this test. The server must listen on 127.0.0.1:7443.
final class ServerFlowTests: XCTestCase {
    private final class Peer {
        let store = try! Store(path: nil), queue = DispatchQueue(label: "peer"), me: Identity, card: Card, engine: Engine
        var client: ServerClient!, ready = false
        var files: Transfers!, waiting: [FileNote] = [], to = ""
        init(_ name: String) {
            let now = { Int64(Date().timeIntervalSince1970 * 1000) }
            me = try! .generate(now: now()); card = try! me.card(name, now()); engine = Engine(me, store, now: now)
            var e = ServerClient.Events()
            e.ready = { [unowned self] _, _ in self.ready = true }
            files = try! Transfers(FileManager.default.temporaryDirectory.appending(path: UUID().uuidString), store, queue: queue, now: now, host: .init(
                server: { [unowned self] in self.ready ? self.client : nil }, waiting: { [unowned self] in self.waiting },
                uploaded: { [unowned self] l, n in self.waiting.removeAll { $0.blob == l }; self.engine.sendFile(self.to, n) }, changed: {}))
            client = ServerClient(engine, ServerInfo(host: "127.0.0.1", port: 7443), queue: queue, card: { [unowned self] in self.card }, events: e)
            queue.sync { client.connect() }
        }
        func sync<T>(_ b: () -> T) -> T { queue.sync(execute: b) }
    }

    private let app = XCUIApplication()
    override func setUp() { continueAfterFailure = false }

    private func shot(_ name: String) {
        let a = XCTAttachment(screenshot: app.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a)
    }
    private func wait(_ what: String, _ ok: () -> Bool) {
        for _ in 0..<150 { if ok() { return }; Thread.sleep(forTimeInterval: 0.2) }
        shot("failure"); XCTFail("did not happen: \(what)")
    }
    private func tap(_ e: XCUIElement, _ what: String) {
        if !e.waitForExistence(timeout: 20) { shot("failure"); XCTFail("missing: \(what)\n\(app.debugDescription)") }
        e.tap()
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
        wait("the second person is on the server") { badr.sync { badr.ready } }

        app.launch()
        XCTAssertTrue(app.buttons["Get started"].waitForExistence(timeout: 30)); shot("01-welcome")
        app.buttons["Get started"].tap()
        tap(app.textFields["name"], "name field"); app.textFields["name"].typeText("Sara")
        shot("02-name")
        app.swipeUp()
        tap(app.buttons["Next"], "next"); shot("03-permissions")
        tap(app.buttons["Continue"], "continue")
        allowAlerts()
        XCTAssertTrue(app.staticTexts["Around you"].waitForExistence(timeout: 10)); shot("04-radar-empty")

        tap(app.tabBars.buttons["Network"], "network tab")
        let address = app.textFields["address"]
        app.swipeUp()
        tap(address, "address"); address.typeText("127.0.0.1")
        app.swipeUp()
        tap(app.buttons["connect"], "connect")
        allowAlerts()
        wait("the server knows Sara") { badr.sync { badr.store.names().values.contains("Sara") } }
        app.swipeDown(); app.swipeDown()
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
        badr.sync { try! jpeg.write(to: badr.files.file(note.blob)); badr.to = sara; badr.waiting = [note]; badr.files.next() }
        let picture = app.buttons["file"].firstMatch
        XCTAssertTrue(picture.waitForExistence(timeout: 15))
        wait("the picture came by itself") { picture.isEnabled }
        Thread.sleep(forTimeInterval: 1); shot("07b-voice-and-photo")
        picture.tap()
        XCTAssertTrue(app.images["picture"].waitForExistence(timeout: 10)); shot("07c-photo"); back()

        // One of the simulator's own pictures goes to Badr
        tap(app.buttons["attach"], "attach"); tap(app.buttons["Photos and videos"], "library")
        let first = app.scrollViews.images.firstMatch
        if !first.waitForExistence(timeout: 20) { shot("failure"); XCTFail("the picker shows pictures\n\(app.debugDescription)") }
        Thread.sleep(forTimeInterval: 2); shot("07d-picker"); first.tap()
        let send = app.buttons["sendFile"]
        XCTAssertTrue(send.waitForExistence(timeout: 20)); shot("07e-preview"); send.tap()
        wait("the picture reaches Badr") { badr.sync { badr.store.files(sara).contains { $0.blob != note.blob && $0.thumb != "" && $0.isPicture } } }

        // The simulator may have no microphone, so only the look of it is checked
        tap(app.descendants(matching: .any)["talk"].firstMatch, "talk"); allowAlerts()
        tap(app.descendants(matching: .any)["talk"].firstMatch, "talk"); Thread.sleep(forTimeInterval: 2); shot("07f-recording")
        if app.buttons["Discard"].exists { app.buttons["Discard"].tap() }
        Thread.sleep(forTimeInterval: 1); shot("07g-after")
    }

    private func write(_ t: String) {
        let c = app.descendants(matching: .any)["composer"].firstMatch
        tap(c, "composer"); c.typeText(t)
        tap(app.buttons["send"], "send")
    }
    private func back() { tap(app.navigationBars.buttons.element(boundBy: 0), "back") }
}
