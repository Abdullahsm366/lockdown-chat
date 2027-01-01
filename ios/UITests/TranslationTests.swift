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
        for _ in 0..<6 where !app.buttons["devices"].isHittable { app.swipeDown() }
        app.buttons["devices"].tap(); XCTAssertTrue(app.buttons["devAdd"].waitForExistence(timeout: 10)); app.buttons["devAdd"].tap(); shot("\(language)-link")
        if app.buttons["linkShow"].exists { app.buttons["linkShow"].tap(); Thread.sleep(forTimeInterval: 2); shot("\(language)-link-code") }
        app.terminate(); app.launch()
        XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 60)); Thread.sleep(forTimeInterval: 3)
        tabs.element(boundBy: 1).tap(); app.buttons.matching(NSPredicate(format: "label CONTAINS 'Nora'")).firstMatch.tap()
        XCTAssertTrue(app.buttons["call"].waitForExistence(timeout: 10)); app.buttons["call"].tap(); Thread.sleep(forTimeInterval: 1); shot("\(language)-call")
        app.terminate()
    }

    func testArabic() { pages("ar", "SA") }
    func testFrench() { pages("fr", "FR") }

    /// A phone that knows only English, and a person who wants another language.
    func testChoosingALanguage() {
        func tabs() -> [String] { XCTAssertTrue(app.tabBars.firstMatch.waitForExistence(timeout: 60)); return (0..<app.tabBars.buttons.count).map { app.tabBars.buttons.element(boundBy: $0).label } }
        func choose(_ id: String) {
            app.tabBars.buttons.element(boundBy: app.tabBars.buttons.count - 1).tap()
            for _ in 0..<6 where !app.buttons["language"].isHittable { app.swipeUp() }
            app.buttons["language"].tap(); app.buttons[id].tap()
            XCTAssertTrue(app.buttons[id].isSelected); XCTAssertTrue(app.staticTexts["languageNext"].exists); shot("\(id)-chosen")
            Thread.sleep(forTimeInterval: 2); app.terminate(); app.launch()
        }
        app.launch(); XCTAssertTrue(tabs().contains("Settings"))
        choose("language.ar"); XCTAssertFalse(tabs().contains("Settings")); shot("language.ar-after")
        choose("language.fr"); XCTAssertTrue(tabs().contains("Radar")); XCTAssertFalse(tabs().contains("Settings"))
        choose("language.phone"); XCTAssertTrue(tabs().contains("Settings"))
    }
}

/// What a new person sees, before ServerFlowTests gives the phone a name.
final class FirstPagesTests: XCTestCase {
    func testWelcome() {
        let app = XCUIApplication()
        func shot(_ name: String) { Thread.sleep(forTimeInterval: 1); let a = XCTAttachment(screenshot: app.screenshot()); a.name = name; a.lifetime = .keepAlways; add(a) }
        for (language, region) in [("ar", "SA"), ("fr", "FR")] {
            app.launchArguments = ["-AppleLanguages", "(\(language))", "-AppleLocale", "\(language)_\(region)"]
            app.launch(); XCTAssertTrue(app.buttons["haveCode"].waitForExistence(timeout: 60)); shot("\(language)-welcome")
            app.buttons["haveCode"].tap(); shot("\(language)-have-code"); app.terminate()
            app.launch(); XCTAssertTrue(app.buttons["haveAccount"].waitForExistence(timeout: 60))
            app.buttons.element(boundBy: 0).tap(); shot("\(language)-name"); app.terminate()
        }
    }
}
