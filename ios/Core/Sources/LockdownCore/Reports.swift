import Foundation
import Network

// Problem reports. Nothing here is made by cleaning a text: every field has a content that this program chose itself.
// The text of an error is never read, because it can hold names, addresses and folders.

/// One kind of error or crash, and how often it happened.
public struct Fault: Equatable {
    public enum Kind: String { case crash, error, hang, killed }
    public let kind: Kind, code: String, type: String, num: Int64, stack: [String]
    public internal(set) var day: String, n = 1

    static let mostFrames = 30, mostCount = 99_999, numbers: ClosedRange<Int64> = -2_147_483_648...4_294_967_295

    init(_ kind: Kind, _ code: String, type: String = "", num: Int64 = 0, stack: [String] = [], day: String) {
        self.kind = kind; self.code = code; self.day = day
        self.type = Rule.type(type) ? type : ""
        self.num = Self.numbers.contains(num) ? num : 0
        self.stack = Array(stack.filter(Rule.frame).prefix(Self.mostFrames))
    }

    /// Nil unless it is exactly as the protocol says, without anything more.
    init?(_ any: Any?) {
        guard let o = any as? JSON, Set(o.keys) == ["day", "kind", "code", "type", "num", "n", "stack"],
              let d = o["day"] as? String, Rule.day(d), let k = (o["kind"] as? String).flatMap(Kind.init),
              let c = o["code"] as? String, Rule.code(c), let t = o["type"] as? String, Rule.type(t),
              let num = Rule.whole(o["num"]), Self.numbers.contains(num), let n = Rule.whole(o["n"]), (1...Int64(Self.mostCount)).contains(n),
              let s = o["stack"] as? [String], s.count <= Self.mostFrames, s.allSatisfy(Rule.frame) else { return nil }
        kind = k; code = c; type = t; self.num = num; stack = s; day = d; self.n = Int(n)
    }

    var json: JSON { ["day": day, "kind": kind.rawValue, "code": code, "type": type, "num": num, "n": n, "stack": stack] }
    func same(_ o: Fault) -> Bool { kind == o.kind && code == o.code && type == o.type && num == o.num && stack.prefix(3) == o.stack.prefix(3) }
    func cut(_ frames: Int) -> Fault { var f = Fault(kind, code, type: type, num: num, stack: Array(stack.prefix(frames)), day: day); f.n = n; return f }

    public static func day(_ d: Date = Date()) -> String {
        var c = Calendar(identifier: .gregorian)
        c.timeZone = TimeZone(secondsFromGMT: 0)!
        let p = c.dateComponents([.year, .month, .day], from: d)
        return String(format: "%04d-%02d-%02d", p.year ?? 2000, p.month ?? 1, p.day ?? 1)
    }

    // MARK: An error of this program

    /// The class and the number of an error, and nothing else of it.
    static func about(_ e: Error?) -> (type: String, num: Int64) {
        guard let e else { return ("", 0) }
        switch e {
        case CoreError.keychain(let r): return ("CoreError.keychain", Int64(r))
        case CoreError.database(_, let r): return ("CoreError.database", Int64(r))
        case NWError.posix(let c): return ("NWError.posix", Int64(c.rawValue))
        case NWError.dns(let c): return ("NWError.dns", Int64(c))
        case NWError.tls(let c): return ("NWError.tls", Int64(c))
        default: break
        }
        let n = e as NSError
        // The domain is a text of whoever made the error, so only known ones are named
        let known = [NSCocoaErrorDomain, NSPOSIXErrorDomain, NSOSStatusErrorDomain, NSURLErrorDomain, "AVFoundationErrorDomain", "com.apple.coreaudio.avfaudio"]
        // The name of the class, never the error itself: its cases carry values
        return (known.contains(n.domain) ? n.domain : _typeName(Swift.type(of: e), qualified: false), Int64(n.code))
    }

    // MARK: What the system noticed about a crash

    private static let exceptions = [1: "EXC_BAD_ACCESS", 2: "EXC_BAD_INSTRUCTION", 3: "EXC_ARITHMETIC", 4: "EXC_EMULATION", 5: "EXC_SOFTWARE", 6: "EXC_BREAKPOINT", 7: "EXC_SYSCALL", 8: "EXC_MACH_SYSCALL", 9: "EXC_RPC_ALERT", 10: "EXC_CRASH", 11: "EXC_RESOURCE", 12: "EXC_GUARD", 13: "EXC_CORPSE_NOTIFY"]

    public static func crash(exception: Int?, code: Int?, signal: Int?, tree: Data, day: String) -> Fault {
        var t = exception.map { exceptions[$0] ?? "EXC_\($0)" } ?? ""
        // A code can also be an address, and those are left out
        if !t.isEmpty, let code, (2...9999).contains(code) { t += "/\(code)" }
        return Fault(.crash, "app", type: t, num: Int64(signal ?? 0), stack: frames(tree), day: day)
    }
    public static func hang(seconds: Double, tree: Data, day: String) -> Fault {
        Fault(.hang, "app", num: Int64(max(0, min(seconds.isFinite ? seconds : 0, 86_400)).rounded()), stack: frames(tree), day: day)
    }
    /// The thread at fault, from where it stopped to where it began, each step as the name of a binary and a place in it.
    static func frames(_ tree: Data) -> [String] {
        var out: [String] = []
        // From the system, and nested as deep as the calls were, so the limit for other people's JSON does not fit
        guard let all = (try? JSONSerialization.jsonObject(with: tree)) as? JSON else { return out }
        let stacks = ((all["callStackTree"] as? JSON) ?? all)["callStacks"] as? [JSON] ?? []
        var at = ((stacks.first { $0.bool("threadAttributed") } ?? stacks.first)?["callStackRootFrames"] as? [JSON])?.first
        while let f = at, out.count < mostFrames {
            var place = f.int("offsetIntoBinaryTextSegment") ?? 0
            // Some systems give here where the binary was loaded
            if place >= 1 << 32, let a = f.int("address"), a >= place { place = a - place }
            let step = "\(f["binaryName"] as? String ?? "unknown")+\(place)"
            out.append(Rule.frame(step) ? step : "unknown+\(place)")
            at = (f["subFrames"] as? [JSON])?.first
        }
        return out
    }
}

/// What each field may hold.
enum Rule {
    private static func ascii(_ s: String, _ range: ClosedRange<Int>, _ more: String) -> Bool {
        let u = s.unicodeScalars
        return range.contains(u.count) && u.allSatisfy { ("a"..."z").contains($0) || ("A"..."Z").contains($0) || ("0"..."9").contains($0) || more.unicodeScalars.contains($0) }
    }
    private static func only(_ s: Substring, _ range: ClosedRange<Int>, _ ok: (Unicode.Scalar) -> Bool) -> Bool { range.contains(s.unicodeScalars.count) && s.unicodeScalars.allSatisfy(ok) }
    private static func digit(_ c: Unicode.Scalar) -> Bool { ("0"..."9").contains(c) }
    private static func small(_ c: Unicode.Scalar) -> Bool { digit(c) || ("a"..."z").contains(c) }

    static func type(_ s: String) -> Bool { ascii(s, 0...100, "_.$*/-") && !leaks(s) }
    static func frame(_ s: String) -> Bool { ascii(s, 1...160, "_.$<>()*:/+,[] -") && !leaks(s) }
    /// A second net: an IPv4 address, a MAC address or a long key has no place in the name of a class or a function.
    private static let leak = ["(?<![0-9])[0-9]{1,3}(\\.[0-9]{1,3}){3}(?![0-9])", "(?<![0-9A-Fa-f])[0-9A-Fa-f]{2}([:-][0-9A-Fa-f]{2}){5}(?![0-9A-Fa-f])", "(?<!r8-map-id-)(?<![0-9A-Fa-f])[0-9A-Fa-f]{32,}"]
    private static func leaks(_ s: String) -> Bool { leak.contains { s.range(of: $0, options: .regularExpression) != nil } }
    static func build(_ s: String) -> Bool { ascii(s, 1...20, ".") }
    static func id(_ s: String) -> Bool { Bytes.isHex(s, 32) }
    static func code(_ s: String) -> Bool {
        let p = s.split(separator: ".", omittingEmptySubsequences: false)
        return s.unicodeScalars.count <= 40 && p.count <= 4 && p.allSatisfy { only($0, 1...40, small) } && !digit(s.unicodeScalars.first!)
    }
    static func version(_ s: String) -> Bool {
        let p = s.split(separator: ".", omittingEmptySubsequences: false)
        return (2...4).contains(p.count) && p.allSatisfy { only($0, 1...4, digit) }
    }
    static func day(_ s: String) -> Bool {
        let p = s.split(separator: "-", omittingEmptySubsequences: false)
        guard p.count == 3, p[0].hasPrefix("20"), only(p[0], 4...4, digit), only(p[1], 2...2, digit), only(p[2], 2...2, digit) else { return false }
        return (1...12).contains(Int(p[1])!) && (1...31).contains(Int(p[2])!)
    }
    static func isPlain(_ c: Unicode.Scalar) -> Bool { ![.control, .format, .surrogate, .lineSeparator, .paragraphSeparator].contains(c.properties.generalCategory) }
    static func plain(_ s: String, _ most: Int) -> Bool { (1...most).contains(s.unicodeScalars.count) && s.unicodeScalars.allSatisfy(isPlain) }
    /// Of the invisible characters a note may have the line break and the two joiners that some scripts and emoji need.
    static func written(_ c: Unicode.Scalar) -> Bool { ["\n", "\u{200C}", "\u{200D}"].contains(c) || ![.control, .format, .surrogate].contains(c.properties.generalCategory) }
    /// True, "5" and 1.5 are no whole numbers.
    static func whole(_ any: Any?) -> Int64? {
        guard let n = any as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(), n.doubleValue.rounded() == n.doubleValue, abs(n.doubleValue) <= 9_007_199_254_740_991 else { return nil }
        return n.int64Value
    }
}

/// What goes to the server, and what the person sees before that: the same.
public struct Report: Equatable {
    /// The version and the system at the moment something happened.
    public struct Made: Equatable {
        let ver: String, build: String, os: String
        public init(ver: String, build: String, os: String) {
            self.ver = Rule.version(ver) ? ver : "0.0"; self.build = Rule.build(build) ? build : ""; self.os = os.isEmpty ? "iOS" : Report.clean(os, 40)
        }
        init?(_ o: JSON) {
            self.init(ver: o.str("ver"), build: o.str("build"), os: o.str("os"))
            guard ver == o.str("ver"), build == o.str("build"), os == o.str("os") else { return nil }
        }
        var json: JSON { ["ver": ver, "build": build, "os": os] }
    }
    /// `iPhone12,1` names a model, never one phone.
    public struct Phone {
        let made: Made, model: String, arch: String
        public init(_ made: Made, model: String, arch: String) { self.made = made; self.model = Report.clean(model, 60); self.arch = arch }
    }
    fileprivate static func clean(_ s: String, _ most: Int) -> String { String(String.UnicodeScalarView(s.unicodeScalars.filter(Rule.isPlain).prefix(most))) }
    public static let mostNote = 500
    static let mostFaults = 20, mostBytes = 12_288
    public let id: String, faults: [Fault], note: String
    private let head: JSON

    public static func newId() -> String { Bytes.hex(Crypto.random(16)) }
    /// The newest entry and all others of its version and system. Without any entry only that the person reports something.
    public init?(_ p: Phone, _ journal: [Entry], note: String = "", id: String = newId(), day: String = Fault.day()) {
        let made = journal.first?.made ?? p.made, all = journal.isEmpty ? [Fault(.error, "person.report", day: day)] : journal.filter { $0.made == made }.map(\.fault)
        var h: JSON = ["v": 1, "id": id, "app": "ios", "ver": made.ver, "os": made.os]
        if !made.build.isEmpty { h["build"] = made.build }
        if !p.model.isEmpty { h["model"] = p.model }
        if ["arm64", "arm", "x64", "x86"].contains(p.arch) { h["arch"] = p.arch }
        self.id = id; head = h
        let words = Self.noted(note)
        self.note = words
        let head = h
        func size(_ f: [Fault]) -> Int { encode(Self.json(head, words, f)).count }
        var some = Array(all.prefix(Self.mostFaults))
        // Some room is left, because another program may write the same content a little longer
        if size(some) > Self.mostBytes - 1000 { some = some.map { $0.cut(15) } }
        while some.count > 1, size(some) > Self.mostBytes - 1000 { some.removeLast() }
        faults = some
        guard Self.check(json) else { return nil }
    }
    /// What of a typed note is sent.
    public static func noted(_ s: String) -> String { String(String.UnicodeScalarView(s.unicodeScalars.filter(Rule.written).prefix(mostNote))) }
    /// One that waited on this phone.
    init?(saved d: Data) {
        guard d.count <= Self.mostBytes, let o = decode(d), Self.keys(o) == Self.colons(d), Self.check(o) else { return nil }
        id = o.str("id"); note = o.str("note"); faults = (o["events"] as? [Any] ?? []).compactMap { Fault($0) }
        head = o.filter { !["note", "events"].contains($0.key) }
    }
    private static func json(_ head: JSON, _ note: String, _ f: [Fault]) -> JSON {
        var o = head
        if !note.isEmpty { o["note"] = note }
        o["events"] = f.map(\.json)
        return o
    }
    /// A repeated key is lost while reading, but its colon was there.
    private static func keys(_ any: Any) -> Int { (any as? JSON).map { $0.count + $0.values.reduce(0) { $0 + keys($1) } } ?? (any as? [Any])?.reduce(0) { $0 + keys($1) } ?? 0 }
    private static func colons(_ d: Data) -> Int {
        var n = 0, inText = false, skip = false
        for c in d {
            if skip { skip = false } else if inText { if c == 92 { skip = true } else if c == 34 { inText = false } } else if c == 34 { inText = true } else if c == 58 { n += 1 }
        }
        return n
    }
    var json: JSON { Self.json(head, note, faults) }
    /// The entries that this report tells about.
    public func taken(_ journal: [Entry]) -> [Entry] { journal.filter { e in e.made == journal.first?.made && faults.contains(where: e.fault.same) } }
    public static func == (a: Report, b: Report) -> Bool { a.id == b.id && a.note == b.note && a.faults == b.faults }
    /// Exactly what is sent, in lines.
    public var text: String { (try? JSONSerialization.data(withJSONObject: json, options: [.prettyPrinted, .sortedKeys, .withoutEscapingSlashes])).map { String(decoding: $0, as: UTF8.self) } ?? "" }

    /// The whole rule, for what is sent and for what was saved.
    static func check(_ any: Any?) -> Bool {
        guard let o = any as? JSON, Set(o.keys).isSubset(of: ["v", "id", "app", "ver", "build", "os", "model", "arch", "note", "events"]), encode(o).count <= mostBytes,
              Rule.whole(o["v"]) == 1, let id = o["id"] as? String, Rule.id(id), let app = o["app"] as? String, ["android", "ios", "windows", "server"].contains(app),
              let ver = o["ver"] as? String, Rule.version(ver), let os = o["os"] as? String, Rule.plain(os, 40), let events = o["events"] as? [Any], (1...mostFaults).contains(events.count) else { return false }
        func may(_ k: String, _ ok: (String) -> Bool) -> Bool { o[k] == nil || (o[k] as? String).map(ok) == true }
        return may("build", Rule.build) && may("model") { Rule.plain($0, 60) } && may("arch") { ["arm64", "arm", "x64", "x86"].contains($0) }
            && may("note") { $0.unicodeScalars.count <= mostNote && $0.unicodeScalars.allSatisfy(Rule.written) } && events.allSatisfy { Fault($0) != nil }
    }
}

// MARK: The journal

/// Writes down an error that is a fault of this app or this phone. The code is a constant, so it can never hold anything about the person.
public func fault(_ code: StaticString, _ error: Error? = nil, num: Int64? = nil, file: StaticString = #fileID, line: Int = #line, function: StaticString = #function) {
    guard let j = Journal.shared else { return }
    let e = Fault.about(error), f = "\(file)".split(separator: "/")
    j.add(Fault(.error, "\(code)", type: e.type, num: num ?? e.num, stack: ["\(f.first ?? "").\(function) \(f.last ?? ""):\(line)"], day: j.today()))
}

/// An error or crash with the version and the system it happened in.
public struct Entry: Equatable {
    public internal(set) var fault: Fault
    public let made: Report.Made
    public init(_ f: Fault, _ made: Report.Made) { fault = f; self.made = made }
    func same(_ o: Entry) -> Bool { made == o.made && fault.same(o.fault) }
}

/// The errors and crashes of this phone. It lies beside the database, because the database can be what does not open.
/// Whatever happens to its file never disturbs the app.
public final class Journal: @unchecked Sendable {
    nonisolated(unsafe) public static var shared: Journal?
    static let most = 50, days = 30.0

    private let file: URL, made: Report.Made, lock = NSLock(), disk = DispatchQueue(label: "chat.lockdown.journal", qos: .utility)
    let today: () -> String
    private var all: [Entry] = [], loaded = false, inFront = false, waiting = false
    /// The app closed by itself. The person is asked about it once: `owed` until the question was on the screen, `asking` until it was answered.
    private var owed = false, asking = false
    /// The entry of this start about the last end of the app, until the system tells more about it.
    private var guess: Entry?
    public var changed: () -> Void = {}

    public init(_ file: URL, _ made: Report.Made, today: @escaping () -> String = { Fault.day() }) {
        self.file = file; self.made = made; self.today = today
        lock.withLock(load)
    }

    private var first: String { Fault.day(Date().addingTimeInterval(-Self.days * 86_400)) }
    public var entries: [Entry] { lock.withLock { all.filter { $0.fault.day >= first } } }
    public var asks: Bool { lock.withLock { asking } }

    /// A file that cannot be read yet, because the phone is locked, stays as it is. A broken one is thrown away.
    private func load() {
        guard !loaded else { return }
        var saved: JSON?
        if FileManager.default.fileExists(atPath: file.path) {
            guard let d = try? Data(contentsOf: file) else { return }
            saved = decode(d)
        }
        loaded = true
        let new = all
        all = (saved?["entries"] as? [Any] ?? []).compactMap { any in
            guard let o = any as? JSON, let f = Fault(o["event"]), let m = (o["made"] as? JSON).flatMap(Report.Made.init) else { return nil }
            return Entry(f, m)
        }
        if saved?.bool("owed") == true { owed = true; asking = true }
        new.reversed().forEach(put)
        // The app was in front and never came to say that it left. It may have been updated since, so the version is the one that was in front.
        if saved?.bool("front") == true {
            let e = Entry(Fault(.killed, "app", day: today()), (saved?["made"] as? JSON).flatMap(Report.Made.init) ?? made)
            guess = e; owed = true; asking = true; put(e)
        }
        if !new.isEmpty || guess != nil { save() }
    }
    private func put(_ e: Entry) {
        var e = e
        if let i = all.firstIndex(where: e.same) { let old = all.remove(at: i); e.fault.n = min(old.fault.n + e.fault.n, Fault.mostCount) }
        all.insert(e, at: 0)
        all.removeAll { $0.fault.day < first }
        // An error never pushes out a crash
        while all.count > Self.most { all.remove(at: all.lastIndex { $0.fault.kind == .error } ?? all.count - 1) }
    }
    private func drop(_ e: Entry) {
        guard let i = all.firstIndex(where: e.same) else { return }
        if all[i].fault.n > e.fault.n { all[i].fault.n -= e.fault.n } else { all.remove(at: i) }
    }
    private func save() {
        guard loaded, !waiting else { return }
        waiting = true
        disk.async { [self] in
            let d = lock.withLock { waiting = false; return encode(["entries": all.map { ["event": $0.fault.json, "made": $0.made.json] }, "front": inFront, "made": made.json, "owed": owed] as JSON) }
            var dir = file.deletingLastPathComponent(), v = URLResourceValues()
            try? FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
            v.isExcludedFromBackup = true
            try? dir.setResourceValues(v)
            #if os(iOS)
            try? d.write(to: file, options: [.atomic, .completeFileProtectionUntilFirstUserAuthentication])
            #else
            try? d.write(to: file, options: .atomic)
            #endif
        }
    }
    /// For tests.
    func flush() { disk.sync {} }

    func add(_ f: Fault) { lock.withLock { load(); put(Entry(f, made)); save() } }
    /// What is too old goes from the file too.
    public func tidy() { lock.withLock { load(); let n = all.count; all.removeAll { $0.fault.day < first }; if all.count != n { save() } } }
    /// What the system says about earlier crashes and hangs.
    public func noticed(_ list: [Entry]) {
        lock.withLock {
            load()
            for e in list {
                put(e)
                guard e.fault.kind == .crash else { continue }
                // This is what the guess was about, and the person was asked about that already
                if let g = guess { drop(g); guess = nil } else { owed = true; asking = true }
            }
            save()
        }
        changed()
    }
    /// The app came to the front or left it.
    public func front(_ on: Bool) { lock.withLock { load(); guard inFront != on else { return }; inFront = on; save() } }
    /// The question is on the screen.
    public func shown() { lock.withLock { guard owed else { return }; owed = false; save() } }
    /// It was answered.
    public func told() { lock.withLock { owed = false; asking = false; save() }; changed() }
    /// These went into a report, or the person deleted them.
    public func take(_ list: [Entry]) { lock.withLock { list.forEach(drop); owed = false; asking = false; save() }; changed() }
    public func erase() {
        lock.withLock { all = []; owed = false; asking = false; guess = nil; loaded = true }
        disk.sync { try? FileManager.default.removeItem(at: file) }
        lock.withLock(save)
    }
}

// MARK: On the way

/// What the person wants to happen with problem reports.
public enum ReportMode: String, CaseIterable { case ask, auto, off }

/// A home computer that the person was shown by its name.
public struct ReportServer: Equatable {
    public let id: String, name: String, site: Bool
    /// - Parameter site: its owner passes reports on to the project's website now.
    public init(id: String, name: String, site: Bool) { self.id = id; self.name = name; self.site = site }
}
/// What became of a report. A server that did not accept it has not kept it, and neither has this phone.
public struct SentReport: Equatable, Identifiable { public let id: String, day: String, server: String, refused: Bool }
/// A report that waits for a server. `later` means that the server takes only a few each day.
public struct WaitingReport: Equatable { public let server: String, later: Bool }

/// Everything about reports except the journal: what the person chose, what is on its way and what was sent. Runs on the engine's queue.
/// It lies in the encrypted database, because a note can hold anything.
public final class Reports {
    static let most = 10, keepWaiting: Int64 = 30 * 86_400_000, keepSent: Int64 = 90 * 86_400_000, firstWait: Int64 = 3_600_000, lastWait: Int64 = 86_400_000
    /// It goes to the server that the person approved, and to no other.
    struct Item { let report: Report, site: Bool, server: String, name: String, at: Int64; var next: Int64 = 0, wait = firstWait }

    private let store: Store, now: () -> Int64
    public let phone: Report.Phone
    /// Sent, and not answered yet.
    private var asked: Item?
    public init(_ store: Store, _ phone: Report.Phone, now: @escaping () -> Int64) { self.store = store; self.phone = phone; self.now = now }
    private var today: String { Fault.day(Date(timeIntervalSince1970: Double(now()) / 1000)) }

    // MARK: Choices

    public var mode: ReportMode { store["reports:mode"].flatMap(ReportMode.init) ?? .ask }
    /// The name of the server that gets reports by themselves.
    public var autoName: String? { mode == .auto ? store["reports:name"] : nil }
    public func ask() { store["reports:mode"] = nil; store["reports:server"] = nil; store["reports:name"] = nil }
    public func never() { ask(); store["reports:mode"] = ReportMode.off.rawValue; clear() }
    public func auto(_ s: ReportServer) { store["reports:mode"] = ReportMode.auto.rawValue; store["reports:server"] = s.id; store["reports:name"] = s.name }
    /// Reports may also go on to the project's website.
    public var site: Bool { get { store["reports:site"] != "0" } set { store["reports:site"] = newValue ? "1" : "0" } }

    /// A note written while no server could be named. It is sent only after the person approves it for one.
    public var draft: String? { get { store["reports:draft"] } set { store["reports:draft"] = newValue } }

    // MARK: Waiting and sent

    private func list(_ key: String) -> [JSON] { decodeList(Data((store[key] ?? "[]").utf8)).compactMap { $0 as? JSON } }
    private func put(_ key: String, _ all: [JSON]) { store[key] = all.isEmpty ? nil : String(decoding: encode(all), as: UTF8.self) }

    var items: [Item] {
        get {
            list("reports").compactMap { o in
                guard let r = Report(saved: Data(o.str("report").utf8)), let at = o.int("at"), abs(now() - at) < Self.keepWaiting else { return nil }
                return Item(report: r, site: o.bool("site"), server: o.str("server"), name: o.str("name"), at: at, next: o.int("next") ?? 0, wait: o.int("wait") ?? Self.firstWait)
            }
        }
        set { put("reports", newValue.suffix(Self.most).map { ["report": String(decoding: encode($0.report.json), as: UTF8.self), "site": $0.site, "server": $0.server, "name": $0.name, "at": $0.at, "next": $0.next, "wait": $0.wait] }) }
    }
    public var waiting: [WaitingReport] { items.map { WaitingReport(server: $0.name, later: $0.next > 0) } }
    public var sent: [SentReport] {
        let first = Fault.day(Date(timeIntervalSince1970: Double(now() - Self.keepSent) / 1000))
        return list("reports:sent").map { SentReport(id: $0.str("id"), day: $0.str("day"), server: $0.str("server"), refused: $0.bool("refused")) }.filter { $0.day >= first }
    }
    /// What is too old goes from the database too.
    public func tidy() {
        let i = items, s = sent
        if i.count != list("reports").count { items = i }
        if s.count != list("reports:sent").count { keep(s) }
    }
    private func keep(_ all: [SentReport]) { put("reports:sent", all.map { ["id": $0.id, "day": $0.day, "server": $0.server, "refused": $0.refused] }) }
    public func clear() { items = []; draft = nil }

    /// The person approved it for this server. What it tells is not told again.
    public func send(_ r: Report, _ taken: [Entry], to s: ReportServer, site: Bool) {
        items = items.filter { $0.report.id != r.id } + [Item(report: r, site: site, server: s.id, name: s.name, at: now())]
        Journal.shared?.take(taken)
        draft = nil
    }

    /// The next one for this server, one after the other.
    public func next(_ s: ReportServer) -> (report: Report, site: Bool)? {
        guard asked == nil else { return nil }
        if mode == .auto, store["reports:server"] == s.id, store["reports:day"] != today, let all = Journal.shared?.entries, !all.isEmpty, let r = Report(phone, all, day: today) {
            store["reports:day"] = today
            let note = draft
            send(r, r.taken(all), to: s, site: site)
            draft = note
        }
        // A clock that was set back must not hold a report for longer than the longest pause
        guard let i = items.first(where: { $0.server == s.id && ($0.next <= now() || $0.next > now() + Self.lastWait) }) else { return nil }
        asked = i
        return (i.report, i.site)
    }
    /// Without a code it was taken.
    public func answered(_ id: String, _ code: String?) {
        guard let i = asked, i.report.id == id else { return }
        asked = nil
        switch code {
        case nil, "bad_report":
            items.removeAll { $0.report.id == id }
            keep(sent.filter { $0.id != id } + [SentReport(id: id, day: today, server: i.name, refused: code != nil)])
        default: items = items.map { var x = $0; if x.report.id == id { x.next = now() + x.wait; x.wait = min(x.wait * 2, Self.lastWait) }; return x }
        }
    }
    /// The connection ended, so an answer will not come any more. The same report goes again next time, with the same id.
    public func lost() { asked = nil }
}
