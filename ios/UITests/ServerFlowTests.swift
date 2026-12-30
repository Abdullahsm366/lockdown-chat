import LockdownCore
import XCTest

/// The whole way on a simulated iPhone: first run, joining the real server by address, the room and a private chat
/// with a second person, who runs inside this test. The server must listen on 127.0.0.1:7443.
final class ServerFlowTests: XCTestCase {
    private final class Peer {
        let store = try! Store(path: nil), queue = DispatchQueue(label: "peer"), me: Identity, card: Card, engine: Engine
        var client: ServerClient!, ready = false
        init(_ name: String) {
            let now = { Int64(Date().timeIntervalSince1970 * 1000) }
            me = try! .generate(now: now()); card = try! me.card(name, now()); engine = Engine(me, store, now: now)
            var e = ServerClient.Events()
            e.ready = { [unowned self] _, _ in self.ready = true }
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

    private func write(_ t: String) {
        let c = app.descendants(matching: .any)["composer"].firstMatch
        tap(c, "composer"); c.typeText(t)
        tap(app.buttons["send"], "send")
    }
    private func back() { tap(app.navigationBars.buttons.element(boundBy: 0), "back") }
}
