import XCTest

/// The pages once more in every other language of the app, after ServerFlowTests has filled them. Pictures show what does not fit.
final class TranslationTests: XCTestCase {
    private let app = XCUIApplication()
    override func setUp() { continueAfterFailure = true }

    private func shot(_ name: String) {
        Thread.sleep(forTimeInterval: 1)
        let a = XCTAttachment(screenshot: app.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a)
    }

    private func pages(_ language: String, _ region: String) {
        app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", "\(language)_\(region)"]
        app.launch()
        let tabs = app.tabBars.buttons
        XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 60))
        let names = (0..<tabs.count).map { tabs.element(boundBy: $0).label }
        for english in ["Chats", "Requests", "Settings"] { XCTAssertFalse(names.contains { $0.hasPrefix(english) }, "\(language): \(names)") }
        func back() { app.navigationBars.buttons.firstMatch.tap() }
        for i in 0..<tabs.count { tabs.element(boundBy: i).tap(); shot("\(language)-tab\(i + 1)") }
        tabs.element(boundBy: 1).tap(); app.buttons.matching(NSPredicate(format: "label CONTAINS 'Nora'")).firstMatch.tap(); shot("\(language)-chat"); back()
        tabs.element(boundBy: 2).tap(); app.buttons["askHelp"].tap(); shot("\(language)-help-pick")
        app.buttons["pick.rescue"].tap(); shot("\(language)-help-form"); back()
        if app.buttons["pick.rescue"].exists { back() }
        tabs.element(boundBy: tabs.count - 1).tap()
        // The settings are open now
        app.swipeUp(); shot("\(language)-settings-2"); app.swipeUp(); shot("\(language)-settings-3")
        for _ in 0..<4 where !app.buttons["language"].isHittable { app.swipeDown() }
        XCTAssertTrue(app.buttons["language"].exists)
        for (id, name) in [("devices", "devices"), ("lock", "lock"), ("tech", "tech"), ("privacy", "privacy"), ("reports", "reports")] {
            for _ in 0..<6 where !app.buttons[id].isHittable { app.swipeUp() }
            for _ in 0..<6 where !app.buttons[id].isHittable { app.swipeDown() }
            guard app.buttons[id].isHittable else { XCTFail("\(language): \(id)"); continue }
            app.buttons[id].tap(); shot("\(language)-\(name)")
            app.navigationBars.buttons.firstMatch.exists ? app.navigationBars.buttons.firstMatch.tap() : app.buttons.firstMatch.tap()
        }
        app.terminate()
    }

    func testArabic() { pages("ar", "SA") }
    func testFrench() { pages("fr", "FR") }

    /// Whether the phone offers the choice while it knows only one language. The picture and the log tell.
    func testLanguagePage() {
        app.launch()
        tapSettings()
        for _ in 0..<6 where !app.buttons["language"].isHittable { app.swipeUp() }
        app.buttons["language"].tap()
        let page = XCUIApplication(bundleIdentifier: "com.apple.Preferences")
        XCTAssertTrue(page.wait(for: .runningForeground, timeout: 30))
        Thread.sleep(forTimeInterval: 3)
        for n in 1...2 { let a = XCTAttachment(screenshot: page.screenshot()); a.name = "phone-settings-\(n)"; a.lifetime = .keepAlways; add(a); page.swipeUp() }
        print("LANGUAGE ROW: \(page.descendants(matching: .any).matching(NSPredicate(format: "label CONTAINS 'Language'")).count)")
        page.terminate()
    }
    private func tapSettings() {
        XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 60))
        app.tabBars.buttons["Settings"].tap()
    }
}
