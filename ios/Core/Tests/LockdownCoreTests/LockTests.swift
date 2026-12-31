import XCTest
@testable import LockdownCore

final class LockTests: XCTestCase {
    private func on(_ n: String = "482913") -> AppLock { var l = AppLock(nil, now: 0); l.turnOn(AppLock.secret(n, rounds: 2)); return l }
    private func enter(_ l: inout AppLock, _ n: String, _ now: Double, face: Data? = nil) -> Bool {
        guard let s = l.attempt(now) else { return false }
        return l.answer(AppLock.secret(n, salt: s.salt, rounds: s.rounds)) { face }
    }

    func testTheNumber() {
        XCTAssertEqual(AppLock.digits("\u{0664}\u{0668}\u{0662}\u{0669}\u{0661}\u{0663}"), "482913"); XCTAssertNil(AppLock.digits("12345")); XCTAssertNil(AppLock.digits("12345a")); XCTAssertNil(AppLock.digits("½½½½½½"))
        for n in ["000000", "121212", "123123", "123456", "789012", "987654", "109876"] { XCTAssertTrue(AppLock.isEasy(n), n) }
        for n in ["482913", "123457", "112233", "121213"] { XCTAssertFalse(AppLock.isEasy(n), n) }
        // Computed with Python's hashlib
        XCTAssertEqual(Bytes.hex(AppLock.secret("482913", salt: Data("salt".utf8), rounds: 1000).hash), "398c1ecc21c2b1b8082ff77d427bac83f3164a984cf1cdcb0565273d44e38eb1")
        XCTAssertNil(AppLock(nil, now: 0).text); XCTAssertFalse(AppLock(nil, now: 0).locked)
        var l = on()
        XCTAssertFalse(l.locked); XCTAssertFalse(l.text!.contains("482913"))
        l = AppLock(l.text, now: 0); XCTAssertTrue(l.locked)
        XCTAssertFalse(enter(&l, "482914", 0)); XCTAssertTrue(l.locked)
        XCTAssertTrue(enter(&l, "\u{0664}\u{0668}\u{0662}\u{0669}\u{0661}\u{0663}", 0)); XCTAssertFalse(l.locked)
        l.turnOff(); XCTAssertNil(l.text)
    }

    func testDamagedStaysLocked() {
        var l = AppLock("{", now: 0)
        XCTAssertTrue(l.isOn); XCTAssertTrue(l.locked)
        XCTAssertFalse(enter(&l, "", 0)); XCTAssertFalse(enter(&l, "482913", 0)); XCTAssertTrue(l.locked)
    }

    func testWrongNumbersMakeWaits() {
        var l = AppLock(on().text, now: 0), now = 0.0
        for _ in 0..<5 { XCTAssertNotNil(l.attempt(now)) }
        XCTAssertNil(l.attempt(now + 29.9)); XCTAssertEqual(l.waitUntil, 30)
        // Starting again neither forgets the tries nor shortens the wait
        l = AppLock(l.text, now: 1000); XCTAssertNil(l.attempt(1029)); now = 1030
        for w in [60.0, 300, 900, 3600, 3600] { XCTAssertNotNil(l.attempt(now)); XCTAssertEqual(l.waitUntil, now + w); XCTAssertNil(l.attempt(now + w - 1)); now += w }
        XCTAssertTrue(enter(&l, "482913", now)); XCTAssertEqual(l.waitUntil, 0)
        for _ in 0..<4 { _ = l.attempt(now) }
        XCTAssertEqual(l.waitUntil, now, "the count began again")
    }

    func testLeaving() {
        var l = on()
        l.leave(10); XCTAssertTrue(l.locked, "at once")
        XCTAssertTrue(enter(&l, "482913", 10))
        l.delay = 5; l.back(11)
        l.leave(100); l.leave(200); l.back(399); XCTAssertFalse(l.locked)
        l.leave(400); l.back(700); XCTAssertTrue(l.locked)
        l.delay = 7; XCTAssertEqual(l.delay, 0)
    }

    func testANewFaceNeedsTheNumberOnce() {
        let old = Data([1]), new = Data([2])
        var l = on(); XCTAssertFalse(l.open(face: nil)); XCTAssertFalse(l.open(face: old), "the face was never allowed")
        l.setFace(old); l.leave(0)
        XCTAssertFalse(l.open(face: new)); XCTAssertFalse(l.open(face: nil)); XCTAssertTrue(l.locked)
        XCTAssertTrue(enter(&l, "482913", 0, face: new)); l.leave(0)
        XCTAssertFalse(l.open(face: old)); XCTAssertTrue(l.open(face: new)); XCTAssertFalse(l.locked)
    }
}
