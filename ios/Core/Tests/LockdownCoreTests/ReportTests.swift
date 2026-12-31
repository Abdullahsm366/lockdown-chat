import Network
import XCTest
@testable import LockdownCore

final class ReportTests: XCTestCase {
    private let made = Report.Made(ver: "0.5.0", build: "12", os: "iOS 26.2")
    private var phone: Report.Phone { .init(made, model: "iPhone12,1", arch: "arm64") }
    private var file: URL!
    override func setUp() { file = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString).appending(path: "journal.json") }
    override func tearDown() { Journal.shared = nil; try? FileManager.default.removeItem(at: file.deletingLastPathComponent()) }

    private func examples(_ name: String) throws -> [JSON] {
        let d = try Data(contentsOf: XCTUnwrap(Bundle.module.url(forResource: name, withExtension: "json")))
        return try XCTUnwrap(JSONSerialization.jsonObject(with: d) as? [JSON])
    }
    private func fault(_ i: Int, _ kind: Fault.Kind = .error, day: String = Fault.day()) -> Fault { Fault(kind, "test", num: Int64(i), day: day) }

    func testAcceptsAndRefusesTheSharedExamples() throws {
        let good = try examples("reports-valid"), bad = try examples("reports-invalid")
        XCTAssertGreaterThan(good.count, 5); XCTAssertGreaterThan(bad.count, 40)
        for x in good { XCTAssertNotNil(Report(saved: encode(try XCTUnwrap(x["report"]))), x.str("name")) }
        for x in bad { XCTAssertNil(Report(saved: x["raw"] == nil ? encode(try XCTUnwrap(x["report"])) : Data(x.str("raw").utf8)), x.str("reason")) }
    }

    func testNothingOfAnErrorsTextIsKept() throws {
        let secrets = ["Sara Ali", "4f2a9c", "192.168.1.5", "HomeWifi", "come at nine", "/folder/of-sara/photo.jpg"]
        let j = Journal(file, made)
        Journal.shared = j
        struct Told: Error { let text: String }
        for s in secrets {
            LockdownCore.fault("store.open", CoreError.database(s, 14))
            LockdownCore.fault("file.save", CocoaError(.fileWriteOutOfSpace, userInfo: [NSFilePathErrorKey: s, NSLocalizedDescriptionKey: s]))
            LockdownCore.fault("call.audio", NSError(domain: s, code: 7, userInfo: [NSLocalizedFailureReasonErrorKey: s]))
            LockdownCore.fault("voice.play", Told(text: s))
        }
        j.flush()
        let report = try XCTUnwrap(Report(phone, j.entries))
        for text in [try String(contentsOf: file, encoding: .utf8), report.text] { for s in secrets { XCTAssertFalse(text.contains(s), s) } }
        XCTAssertEqual(Set(report.faults.map(\.type)), ["CoreError.database", NSCocoaErrorDomain, "NSError", "Told"])
        XCTAssertEqual(report.faults.first { $0.code == "store.open" }?.num, 14)
        XCTAssertEqual(report.faults.map(\.n), [6, 6, 6, 6], "equal errors are one entry")
        let frame = try XCTUnwrap(report.faults[0].stack.first)
        XCTAssertTrue(frame.hasPrefix("LockdownCoreTests.testNothingOfAnErrorsTextIsKept() ReportTests.swift:"), frame)
        XCTAssertEqual(Fault.about(NWError.posix(.ECONNREFUSED)).num, Int64(ECONNREFUSED))
    }

    func testTheJournalOutlivesARestartAndABrokenFile() throws {
        let j = Journal(file, made)
        for i in 0..<60 { j.add(fault(i)) }
        j.add(fault(1, day: "2020-01-01"))
        XCTAssertEqual(j.entries.count, Journal.most); XCTAssertEqual(j.entries.first?.fault.num, 59)
        j.flush()
        XCTAssertEqual(Journal(file, made).entries, j.entries)
        try Data("{\"entries\":[{".utf8).write(to: file)
        let new = Journal(file, made)
        XCTAssertEqual(new.entries, []); XCTAssertFalse(new.asks)
        new.add(fault(3)); new.flush()
        XCTAssertEqual(Journal(file, made).entries.count, 1)
        try encode(["entries": [["event": fault(4, day: "2020-01-01").json, "made": made.json]]]).write(to: file)
        let old = Journal(file, made); old.tidy(); old.flush()
        XCTAssertFalse(try String(contentsOf: file, encoding: .utf8).contains("2020-01-01"), "gone from the file")
        new.erase(); new.flush()
        XCTAssertEqual(Journal(file, made).entries, [])
    }

    func testErrorsNeverPushOutACrash() {
        let j = Journal(file, made)
        j.noticed([Entry(fault(500, .crash), made)])
        for i in 0..<70 { j.add(fault(i)) }
        XCTAssertEqual(j.entries.count, Journal.most); XCTAssertEqual(j.entries.last?.fault.kind, .crash)
    }

    func testAnAppThatStoppedInFrontIsAskedAboutOnce() {
        var j = Journal(file, made)
        j.front(true); j.front(false); j.flush()
        j = Journal(file, made); XCTAssertFalse(j.asks, "it left as usual")
        j.front(true); j.flush()
        let newer = Report.Made(ver: "0.5.1", build: "13", os: "iOS 26.2")
        j = Journal(file, newer)
        XCTAssertTrue(j.asks); XCTAssertEqual(j.entries.map(\.fault.kind), [.killed]); XCTAssertEqual(j.entries.first?.made, made, "the version that stopped")
        j.shown(); XCTAssertTrue(j.asks, "still on the screen")
        // The system tells what it was, and that is no second question
        j.told()
        j.noticed([Entry(fault(5, .crash), made)])
        XCTAssertFalse(j.asks); XCTAssertEqual(j.entries.map(\.fault.kind), [.crash])
        j.flush()
        XCTAssertFalse(Journal(file, made).asks)
    }

    func testOneReportHoldsOneVersionAndFits() throws {
        let long = (0..<30).map { "LockdownChat.\(String(repeating: "x", count: 120)) \($0)" }, old = Report.Made(ver: "0.4.7", build: "11", os: "iOS 26.1")
        let all = (0..<30).map { Entry(Fault(.error, "test", num: Int64($0), stack: long, day: Fault.day()), $0 % 2 == 0 ? made : old) }
        let r = try XCTUnwrap(Report(phone, all, note: String(repeating: "👨‍👩‍👧", count: 200)))
        XCTAssertLessThanOrEqual(encode(r.json).count, Report.mostBytes); XCTAssertEqual(r.json.str("ver"), "0.5.0")
        XCTAssertEqual(r.note.unicodeScalars.count, 500); XCTAssertEqual(r.faults.first?.stack.count, 15)
        XCTAssertTrue(r.faults.allSatisfy { $0.num % 2 == 0 }); XCTAssertEqual(r.taken(all).count, r.faults.count)
        XCTAssertEqual(Report.noted("a\u{202E}b\u{0}c\nd\u{200D}"), "abc\nd\u{200D}")
        let empty = try XCTUnwrap(Report(phone, [], note: "The map is empty"))
        XCTAssertEqual(empty.faults.map(\.code), ["person.report"]); XCTAssertEqual(empty.taken([]), [])
        XCTAssertNotEqual(empty.id, Report(phone, [])?.id)
    }

    func testACrashAsTheSystemTellsIt() {
        let tree = """
        {"callStackTree":{"callStackPerThread":true,"callStacks":[
          {"threadAttributed":false,"callStackRootFrames":[{"binaryName":"other","offsetIntoBinaryTextSegment":1,"address":2}]},
          {"threadAttributed":true,"callStackRootFrames":[{"binaryName":"libswiftCore.dylib","offsetIntoBinaryTextSegment":165304,"address":7170766264,"subFrames":[
            {"binaryName":"LockdownChat","offsetIntoBinaryTextSegment":4329963520,"address":4330147740,"subFrames":[{"binaryName":"a b@c","offsetIntoBinaryTextSegment":7}]}]}]}]}}
        """
        let f = Fault.crash(exception: 6, code: 1, signal: 5, tree: Data(tree.utf8), day: "2026-12-31")
        XCTAssertEqual(f.type, "EXC_BREAKPOINT"); XCTAssertEqual(f.num, 5)
        XCTAssertEqual(f.stack, ["libswiftCore.dylib+165304", "LockdownChat+184220", "unknown+7"])
        XCTAssertEqual(Fault.crash(exception: 1, code: 257, signal: 11, tree: Data(), day: "2026-12-31").type, "EXC_BAD_ACCESS/257")
        XCTAssertEqual(Fault.hang(seconds: 3.6, tree: Data("x".utf8), day: "2026-12-31").num, 4)
    }

    func testAReportGoesOnlyToTheServerItWasApprovedFor() throws {
        var now: Int64 = 1_798_757_000_000
        let home = ReportServer(id: "aa", name: "Home", site: true), other = ReportServer(id: "bb", name: "Next door", site: false)
        let store = try Store(path: nil), q = Reports(store, phone, now: { now }), j = Journal(file, made)
        Journal.shared = j
        j.add(fault(1))
        let r = try XCTUnwrap(Report(phone, j.entries))
        q.draft = "x"
        q.send(r, r.taken(j.entries), to: home, site: false)
        XCTAssertEqual(j.entries, [], "never told twice"); XCTAssertNil(q.draft)
        XCTAssertNil(q.next(other))
        let first = q.next(home)
        XCTAssertEqual(first?.report, r); XCTAssertEqual(first?.site, false); XCTAssertNil(q.next(home), "one after the other")
        q.lost(); XCTAssertEqual(q.next(home)?.report.id, r.id, "the same id again")
        q.answered(r.id, "slow_down"); XCTAssertNil(q.next(home))
        now += 3_600_000; XCTAssertNotNil(q.next(home)); q.answered(r.id, "slow_down")
        now += 3_600_000; XCTAssertNil(q.next(home), "the pause doubles")
        now += 3_600_000; XCTAssertNotNil(q.next(home)); q.answered("wrong", nil); XCTAssertEqual(q.waiting, [WaitingReport(server: "Home", later: true)])
        q.answered(r.id, nil); XCTAssertEqual(q.waiting, []); XCTAssertEqual(q.sent.map(\.id), [r.id]); XCTAssertEqual(q.sent, [SentReport(id: r.id, day: Fault.day(Date(timeIntervalSince1970: Double(now) / 1000)), server: "Home", refused: false)])
        now += 91 * 86_400_000; XCTAssertEqual(q.sent, []); XCTAssertNotNil(store["reports:sent"]); q.tidy(); XCTAssertNil(store["reports:sent"])

        for i in 0..<12 { q.send(try XCTUnwrap(Report(phone, [Entry(fault(i), made)])), [], to: home, site: true) }
        XCTAssertEqual(q.waiting.count, 10)
        let bad = try XCTUnwrap(q.next(home)); q.answered(bad.report.id, "bad_report")
        XCTAssertEqual(q.waiting.count, 9); XCTAssertEqual(q.sent.last?.id, bad.report.id); XCTAssertEqual(q.sent.last?.refused, true)
        now += 31 * 86_400_000; XCTAssertEqual(q.waiting, []); q.tidy(); XCTAssertNil(store["reports"])
    }

    func testReportsByThemselves() throws {
        var now = Int64(Date().timeIntervalSince1970 * 1000)
        let home = ReportServer(id: "aa", name: "Home", site: true), other = ReportServer(id: "bb", name: "Next door", site: true)
        let q = Reports(try Store(path: nil), phone, now: { now }), j = Journal(file, made)
        Journal.shared = j
        j.add(fault(1))
        XCTAssertEqual(q.mode, .ask); XCTAssertNil(q.next(home), "nothing without being told to")
        q.auto(home)
        XCTAssertNil(q.next(other), "only for the server it was turned on for")
        let r = try XCTUnwrap(q.next(home)); XCTAssertEqual(r.report.note, ""); q.answered(r.report.id, nil)
        XCTAssertNil(q.next(home), "nothing new")
        j.add(fault(2)); XCTAssertNil(q.next(home), "once a day")
        now += 86_400_000; XCTAssertNotNil(q.next(home))
        q.never(); XCTAssertEqual(q.mode, .off); XCTAssertEqual(q.waiting, []); XCTAssertNil(q.autoName)
        j.add(fault(3)); q.lost(); XCTAssertNil(q.next(home)); XCTAssertEqual(j.entries.count, 1, "still written down")
    }
}
