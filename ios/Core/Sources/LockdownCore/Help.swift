import Foundation

/// A public call for help. Only its owner changes it, and each state is a complete copy that replaces the ones before.
public struct Help: Identifiable, Equatable {
    /// In order of urgency.
    public enum Kind: String, CaseIterable {
        case rescue, medical, water, food, help, general
        public var isUrgent: Bool { self == .rescue || self == .medical }
        /// How long a state counts as current.
        public var window: Int64 { (isUrgent ? 24 : self == .general ? 72 : 48) * 3_600_000 }
        var order: Int { Self.allCases.firstIndex(of: self)! }
    }
    public enum State: String { case open, helped, done, cancelled }
    /// What to show. `helped` means that somebody said they are coming, and `unconfirmed` that nobody confirmed it in time.
    public enum Phase { case open, helped, unconfirmed, noNews, ended, gone }

    public let owner: String, r: String
    public internal(set) var v = 1, kind: Kind, state = State.open
    public internal(set) var people: Int?, minutes: Int?
    /// Latitude, longitude and accuracy in metres.
    public internal(set) var spot: String?
    public internal(set) var place = "", details = ""
    /// When this state was made, by its owner's clock.
    public internal(set) var created: Int64 = 0
    var key = ""

    // Known on this phone only
    public internal(set) var hidden = false, changed: Int64 = 0
    var rung = false
    /// Of my own: whether it left this phone, and how many computers have it.
    public internal(set) var sent = false, computers = 0
    /// Of others: the minutes I offered, 0 if I did not say when, or nil if I offered nothing.
    public internal(set) var offered: Int?
    public internal(set) var offerSent = false
    public internal(set) var isNew = false

    public var id: String { "\(owner):\(r)" }
    public var isFinal: Bool { state == .done || state == .cancelled }

    public static let maxPlace = 80, maxDetails = 240, maxBody = 500, maxOpen = 3

    /// Its date, but never later than it came, so that a clock ahead of ours brings nobody to the top.
    var at: Int64 { changed > 0 ? min(created, changed) : created }

    public func phase(_ now: Int64) -> Phase {
        if isFinal { return .ended }
        if at + kind.window <= now { return kind.isUrgent && at + 7 * Engine.day > now ? .noNews : .gone }
        guard state == .helped else { return .open }
        return at + Int64(minutes ?? 30) * 60_000 > now ? .helped : .unconfirmed
    }
    func isCurrent(_ now: Int64) -> Bool { [.open, .helped, .unconfirmed].contains(phase(now)) }
    /// When its owner is asked whether it is still needed.
    public var askAgainAt: Int64 { created + kind.window / 4 * 3 }
    public var arrivalAt: Int64? { state == .helped ? created + Int64(minutes ?? 30) * 60_000 : nil }

    init(owner: String, r: String, kind: Kind) { self.owner = owner; self.r = r; self.kind = kind }

    // MARK: On the wire

    /// The heading is for apps that do not know requests. New ones draw their own.
    func body(_ heading: String) -> Data {
        var q: JSON = ["r": r, "v": v, "c": kind.rawValue, "s": state.rawValue]
        if let people { q["n"] = people }
        if let minutes, state == .helped { q["e"] = minutes }
        if let spot { q["g"] = spot }
        return encode(["k": "text", "text": isFinal ? heading : "\(heading)\n\(place)\n\(details)", "req": q])
    }

    /// Nil if it is no request or breaks a limit. Then it is shown as the plain text it also is.
    static func read(_ o: JSON, _ env: Envelope, size: Int) -> Help? {
        guard size <= maxBody, o.str("k") == "text", let text = o["text"] as? String, let q = o["req"] as? JSON,
              Bytes.isHex(q.str("r"), 16), let v = q.whole("v"), (1...1000).contains(v),
              (1...20).contains(q.str("c").utf8.count), let state = State(rawValue: q.str("s")) else { return nil }
        var h = Help(owner: env.senderId, r: q.str("r"), kind: Kind(rawValue: q.str("c")) ?? .general)
        h.v = v; h.state = state; h.created = env.createdMs; h.key = env.key
        if !q.lacks("n") { guard let n = q.whole("n"), (1...999).contains(n) else { return nil }; h.people = n }
        if !q.lacks("e") { guard state == .helped, let e = q.whole("e"), (1...240).contains(e) else { return nil }; h.minutes = e }
        if !q.lacks("g") {
            guard let g = q["g"] as? String, g.isEmpty || spot(g) != nil && !h.isFinal else { return nil }
            h.spot = g.isEmpty ? nil : g
        }
        let lines = text.components(separatedBy: "\n")
        guard lines.count <= (h.isFinal ? 1 : 3), lines.dropFirst().first?.utf8.count ?? 0 <= maxPlace, lines.dropFirst(2).first?.utf8.count ?? 0 <= maxDetails else { return nil }
        h.place = lines.count > 1 ? clean(lines[1]) : ""; h.details = lines.count > 2 ? clean(lines[2]) : ""
        return h
    }

    /// Without control and direction characters, on one line.
    public static func clean(_ s: String) -> String {
        let marks: Set<UInt32> = [0x061C, 0x200E, 0x200F, 0x2028, 0x2029, 0xFEFF]
        let ok = s.unicodeScalars.map { (u: Unicode.Scalar) -> Character in
            u.properties.generalCategory == .control || marks.contains(u.value) || (0x202A...0x202E).contains(u.value) || (0x2066...0x2069).contains(u.value) ? " " : Character(u)
        }
        return ok.reduce(into: "") { $0.unicodeScalars.append(contentsOf: $1.unicodeScalars) }.trimmingCharacters(in: .whitespaces)
    }

    /// The text for apps that do not know requests, cleaned line by line.
    static func plain(_ s: String) -> String { s.components(separatedBy: "\n").prefix(3).map(clean).filter { !$0.isEmpty }.joined(separator: "\n") }

    /// Three plain decimal numbers. No exponent, no plus sign.
    static func spot(_ s: String) -> String? {
        let p = s.split(separator: ",", omittingEmptySubsequences: false)
        guard p.count == 3, p.allSatisfy({ $0.wholeMatch(of: #/-?[0-9]+(\.[0-9]+)?/#) != nil }),
              let a = Double(p[0]), let b = Double(p[1]), let m = Double(p[2]), abs(a) <= 90, abs(b) <= 180, (0...1_000_000).contains(m) else { return nil }
        return s
    }
    public static func spot(latitude: Double, longitude: Double, metres: Double) -> String? {
        let en = Locale(identifier: "en_US_POSIX")
        guard latitude.isFinite, longitude.isFinite, metres.isFinite, metres >= 0 else { return nil }
        return spot(String(format: "%.5f,%.5f,%.0f", locale: en, latitude, longitude, min(metres.rounded(.up), 100_000)))
    }

    /// Whether this state replaces that one. An end wins over everything, and nothing comes after it.
    func replaces(_ old: Help) -> Bool {
        if old.isFinal { return false }
        if isFinal { return true }
        return (v, created) != (old.v, old.created) ? (v, created) > (old.v, old.created) : key < old.key
    }
    /// The most urgent first. Then those nobody is coming to, then people known for longer, then the latest.
    static func before(_ a: Help, _ b: Help, _ now: Int64) -> Bool {
        func rank(_ h: Help) -> [Int64] { [Int64(h.kind.order), h.phase(now) == .helped ? 1 : 0, h.isNew ? 1 : 0, -h.at] }
        return rank(a).lexicographicallyPrecedes(rank(b))
    }
}

/// Somebody who offers to help me. Only I see it.
public struct Offer: Identifiable, Equatable {
    public let sender: String, name: String?, minutes: Int?, text: String, time: Int64, isNew: Bool
    public var id: String { sender }
}

public enum Alarm { case none, silent, sound }

/// How often requests may ring. People I accepted always may. Of the others each has a share, and so has each group,
/// so that false calls from new people do not silence somebody known.
struct Bell {
    private var people: [String: [Int64]] = [:], groups: [Bool: [Int64]] = [:]
    mutating func ring(_ who: String, isNew: Bool, _ now: Int64) -> Bool {
        let mine = (people[who] ?? []).filter { $0 > now - 3_600_000 }, all = (groups[isNew] ?? []).filter { $0 > now - 600_000 }
        guard mine.count < (isNew ? 1 : 3), all.count < 5 else { return false }
        people = people.filter { ($0.value.last ?? 0) > now - 3_600_000 }
        people[who] = mine + [now]; groups[isNew] = all + [now]
        return true
    }
}

// MARK: - On the phone

extension Store {
    static let helpTables = """
    CREATE TABLE IF NOT EXISTS help(id TEXT PRIMARY KEY, owner TEXT, r TEXT, v INTEGER, kind TEXT, urgent INTEGER, state TEXT, people INTEGER, minutes INTEGER, spot TEXT, place TEXT, details TEXT,
        created INTEGER, k TEXT, changed INTEGER, hidden INTEGER DEFAULT 0, rung INTEGER DEFAULT 0, sent INTEGER DEFAULT 0, computers INTEGER DEFAULT 0, offered INTEGER, offerKey TEXT, offerSent INTEGER DEFAULT 0, opened INTEGER DEFAULT 0);
    CREATE INDEX IF NOT EXISTS help_owner ON help(owner);
    CREATE INDEX IF NOT EXISTS help_key ON help(k);
    CREATE TABLE IF NOT EXISTS offers(help TEXT, sender TEXT, minutes INTEGER, text TEXT, time INTEGER, off INTEGER, PRIMARY KEY(help, sender));
    CREATE TABLE IF NOT EXISTS helping(help TEXT, id TEXT, PRIMARY KEY(help, id));
    CREATE TABLE IF NOT EXISTS helpers(help TEXT, id TEXT PRIMARY KEY);
    INSERT OR IGNORE INTO helping SELECT help, id FROM helpers;
    DELETE FROM helpers;
    CREATE TABLE IF NOT EXISTS refusedBefore(id TEXT PRIMARY KEY);
    """
    private static let fields = "help.id,owner,r,v,kind,state,people,minutes,spot,place,details,created,k,changed,hidden,rung,sent,computers,offered,offerSent"
    static let helpMost = 500, helpEnded = 20, helpCarried = 200, offerMost = 200, offerTexts = 30

    private func help(_ r: Row) -> Help {
        func some(_ i: Int32) -> Int? { r.text(i) == nil ? nil : Int(r.int(i)) }
        var h = Help(owner: r.str(1), r: r.str(2), kind: .init(rawValue: r.str(4)) ?? .general)
        h.v = Int(r.int(3)); h.state = .init(rawValue: r.str(5)) ?? .done; h.people = some(6); h.minutes = some(7); h.spot = r.text(8)
        h.place = r.str(9); h.details = r.str(10); h.created = r.int(11); h.key = r.str(12); h.changed = r.int(13); h.hidden = r.int(14) == 1; h.rung = r.int(15) == 1
        h.sent = r.int(16) == 1; h.computers = Int(r.int(17)); h.offered = some(18); h.offerSent = r.int(19) == 1
        return h
    }
    public func help(_ id: String) -> Help? { q("SELECT \(Self.fields) FROM help WHERE id=?", id, map: help).first }
    func help(key: String) -> Help? { q("SELECT \(Self.fields) FROM help WHERE k=?", key, map: help).first }
    public func helpOf(_ owner: String) -> [Help] { q("SELECT \(Self.fields) FROM help WHERE owner=?", owner, map: help) }

    /// All that is known, in the order to show. Of someone I blocked only what is urgent.
    public func helps(_ now: Int64, me: String) -> [Help] {
        let new = newPeople(now), out = blocked()
        return q("SELECT \(Self.fields) FROM help", map: help).filter { !$0.hidden && $0.phase(now) != .gone && ($0.kind.isUrgent || !out.contains($0.owner)) }
            .map { var h = $0; h.isNew = h.owner != me && new(h.owner); return h }
            .sorted { Help.before($0, $1, now) }
    }
    /// Known for less than a day, and not accepted by me.
    func newPeople(_ now: Int64) -> (String) -> Bool {
        let known = Set(q("SELECT id FROM met WHERE at<=? UNION SELECT id FROM accepted", now - Engine.day) { $0.str(0) })
        return { !known.contains($0) }
    }
    func isNewcomer(_ id: String, _ now: Int64) -> Bool { newPeople(now)(id) }

    enum HelpChange { case first, newer(old: Help), stale, full }
    /// Stores a state if it is the newest. `full` means that there is no place for one more request.
    func putHelp(_ h: Help, _ now: Int64, me: String) -> HelpChange {
        let old = help(h.id)
        if let old, !h.replaces(old) { return .stale }
        q("""
        INSERT INTO help(id,owner,r,v,kind,urgent,state,people,minutes,spot,place,details,created,k,changed,opened) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)
        ON CONFLICT(id) DO UPDATE SET v=excluded.v, kind=excluded.kind, urgent=excluded.urgent, state=excluded.state, people=excluded.people, minutes=excluded.minutes, spot=excluded.spot,
        place=excluded.place, details=excluded.details, created=excluded.created, k=excluded.k, changed=excluded.changed, sent=0, computers=0, opened=MAX(opened,excluded.opened)
        """, h.id, h.owner, h.r, h.v, h.kind.rawValue, h.kind.isUrgent, h.state.rawValue, h.people, h.minutes, h.spot, h.isFinal ? "" : h.place, h.isFinal ? "" : h.details, h.created, h.key, now, !h.isFinal) { _ in }
        if h.owner != me, trimHelp(h.owner, now, me).contains(h.id) { return .full }
        guard help(h.id) != nil else { return .stale }
        return old.map { .newer(old: $0) } ?? .first
    }
    func dropHelp(_ id: String) {
        // Whoever was accepted only for this, and was not chosen to stay, has to ask again
        for p in helpers(id) { release(id, p) }
        for t in ["help WHERE id", "offers WHERE help"] { q("DELETE FROM \(t)=?", id) { _ in } }
    }

    /// Returns what gave way because too many people ask.
    private func trimHelp(_ owner: String, _ now: Int64, _ me: String) -> Set<String> {
        let own = helpOf(owner)
        // The newest of one person, and nothing urgent gives way to something that is not
        let open = own.filter { !$0.isFinal }.sorted { $0.kind.isUrgent != $1.kind.isUrgent ? $0.kind.isUrgent : $0.at > $1.at }
        let ended = own.filter(\.isFinal).sorted { $0.changed > $1.changed }
        for h in open.dropFirst(Help.maxOpen) + ended.dropFirst(Self.helpEnded) { dropHelp(h.id) }
        guard (q("SELECT COUNT(*) FROM help") { $0.int(0) }.first ?? 0) > Self.helpMost else { return [] }
        // New people give way first, and among them the latest, so a flood pushes out only itself
        let new = newPeople(now), others = q("SELECT \(Self.fields) FROM help WHERE owner<>?", me, map: help)
        func worth(_ h: Help) -> [Int64] { let n = new(h.owner); return [n ? 0 : 1, h.isFinal ? 0 : 1, h.kind.isUrgent ? 1 : 0, n ? -h.changed : h.changed] }
        let sorted = others.enumerated().sorted { a, b in let x = worth(a.element), y = worth(b.element); return x == y ? a.offset > b.offset : x.lexicographicallyPrecedes(y) }
        let out = sorted.prefix(max(0, others.count - Self.helpMost)).map(\.element.id)
        out.forEach(dropHelp)
        return Set(out)
    }

    func setHelp(_ id: String, _ field: String, _ value: Any?) { q("UPDATE help SET \(field)=? WHERE id=?", value, id) { _ in } }
    func helpSent(_ key: String) { q("UPDATE help SET sent=1 WHERE k=?", key) { _ in }; q("UPDATE help SET offerSent=1 WHERE offerKey=?", key) { _ in } }
    func helpReached(_ key: String, _ computers: Int) { q("UPDATE help SET computers=?, sent=1 WHERE k=?", computers, key) { _ in } }
    func setOffered(_ id: String, _ minutes: Int?, _ key: String) -> String? {
        let old = q("SELECT offerKey FROM help WHERE id=?", id) { $0.text(0) }.first ?? nil
        q("UPDATE help SET offered=?, offerKey=?, offerSent=0 WHERE id=?", minutes, key, id) { _ in }
        return old
    }
    /// Urgent states that go first on every link and stay when space runs out. Known people come before new ones.
    func urgentKeys(_ now: Int64) -> [String] {
        let new = newPeople(now)
        let all = q("SELECT owner,k,state IN ('done','cancelled') FROM help WHERE urgent=1 AND opened=1 ORDER BY rowid") { (new: new($0.str(0)), key: $0.str(1), ended: $0.int(2) == 1) }
        // An end never takes the place of an open call, and one whose call never came here has no priority at all. And among new people the first to come stays
        return [(false, false), (true, false), (false, true), (true, true)].flatMap { w in all.filter { $0.new == w.0 && $0.ended == w.1 } }.prefix(Self.helpCarried).map(\.key)
    }
    func cleanHelp(_ now: Int64) {
        leaveOldHelp(nil, now)
        // Eight days, until the last envelope of it has expired. An old copy cannot bring it back.
        for id in q("SELECT id FROM help WHERE created<?1 AND changed<?1", now - 8 * Engine.day, map: { $0.str(0) }) { dropHelp(id) }
    }

    // MARK: Offers

    /// The ones I accepted first, then people known for longer, then the earliest.
    public func offers(_ help: String, _ now: Int64) -> [Offer] {
        let new = newPeople(now)
        return q("SELECT sender,minutes,text,time FROM offers WHERE help=? AND off=0 ORDER BY time", help) { r in
            Offer(sender: r.str(0), name: self.card(r.str(0))?.name, minutes: r.text(1) == nil ? nil : Int(r.int(1)), text: r.str(2), time: r.int(3), isNew: new(r.str(0)))
        }.enumerated().sorted { (rank($1.element.sender, new), $0.offset) < (rank($0.element.sender, new), $1.offset) }.map(\.element)
    }
    private func rank(_ id: String, _ new: (String) -> Bool) -> Int { isAccepted(id) ? 2 : new(id) ? 0 : 1 }

    enum OfferChange { case first, again, lost }
    func putOffer(_ help: String, _ sender: String, _ minutes: Int?, _ text: String, _ time: Int64, off: Bool, _ now: Int64) -> OfferChange {
        let old = q("SELECT time FROM offers WHERE help=? AND sender=?", help, sender) { $0.int(0) }.first
        if let old, old >= time { return .lost }
        var text = text
        if old == nil {
            let new = newPeople(now), all = q("SELECT sender FROM offers WHERE help=? ORDER BY time DESC", help) { $0.str(0) }
            if all.count >= Self.offerMost {
                guard let least = all.map({ ($0, rank($0, new)) }).min(by: { $0.1 < $1.1 }), least.1 < rank(sender, new) else { return .lost }
                q("DELETE FROM offers WHERE help=? AND sender=?", help, least.0) { _ in }
            }
            if all.count >= Self.offerTexts, rank(sender, new) == 0 { text = "" }
        }
        q("REPLACE INTO offers VALUES(?,?,?,?,?,?)", help, sender, minutes, text, time, off) { _ in }
        return old == nil && !off ? .first : .again
    }
    /// The open request of mine that this person offered to help with.
    func offeredTo(_ sender: String) -> String? { q("SELECT help FROM offers WHERE sender=? AND off=0 ORDER BY time DESC LIMIT 1", sender) { $0.str(0) }.first }

    /// People who are accepted only because of a request, theirs or mine. Each request is a reason of its own.
    func addHelper(_ help: String, _ id: String, refused: Bool = false) {
        q("INSERT OR IGNORE INTO helping VALUES(?,?)", help, id) { _ in }
        if refused { q("REPLACE INTO refusedBefore VALUES(?)", id) { _ in } }
    }
    public func isHelper(_ id: String) -> Bool { !q("SELECT 1 FROM helping WHERE id=?", id) { _ in 1 }.isEmpty }
    /// One reason is gone. With the last one they are again what they were before.
    func release(_ help: String, _ id: String) {
        guard helpers(help).contains(id) else { return }
        q("DELETE FROM helping WHERE help=? AND id=?", help, id) { _ in }
        if isHelper(id) { return }
        let refused = !q("SELECT 1 FROM refusedBefore WHERE id=?", id) { _ in 1 }.isEmpty
        dropHelper(id)
        unaccept(id)
        if refused { setRefused(id, true) }
    }
    /// Of one person, or of everybody.
    func leaveOldHelp(_ owner: String?, _ now: Int64) {
        for h in q("SELECT \(Self.fields) FROM help JOIN helping ON helping.help=help.id AND helping.id=help.owner", map: help) where (owner == nil || h.owner == owner) && !h.isCurrent(now) { release(h.id, h.owner) }
    }
    /// They stay, whatever happens to the requests.
    func dropHelper(_ id: String) { for t in ["helping", "refusedBefore"] { q("DELETE FROM \(t) WHERE id=?", id) { _ in } } }
    public func helpers(_ help: String) -> [String] { q("SELECT id FROM helping WHERE help=? ORDER BY rowid", help) { $0.str(0) } }
    func unaccept(_ id: String) { q("DELETE FROM accepted WHERE id=?", id) { _ in } }
}

// MARK: - What I do

extension Engine {
    static let offerMax = 200, offerAfter: Int64 = 2 * 3_600_000

    /// Whether there is a doubt about the date of this phone. Its own clock counts as long as it is later than the day the app was built.
    public enum Clock: Equatable { case fine, other(Int64), unknown }
    public func clock() -> Clock {
        if now() >= built { return .fine }
        if let g = serverGap, now() + g >= built { return .other(now() + g) }
        return .unknown
    }

    /// Not with three open ones.
    public var mayAsk: Bool { store.helpOf(me.id).filter { [.open, .helped, .unconfirmed, .noNews].contains($0.phase(now())) }.count < Help.maxOpen }
    /// Publishes a request to everyone. `at` is the right time, if this phone's own is wrong. Nil in hidden mode, with three open ones, or if it is too long.
    @discardableResult
    public func ask(_ kind: Help.Kind, place: String = "", details: String = "", people: Int? = nil, spot: String? = nil, at: Int64? = nil) -> Help? {
        guard mayAsk else { return nil }
        helpGap = at.map { $0 - now() } ?? 0
        var h = Help(owner: me.id, r: Bytes.hex(Crypto.random(8)), kind: kind)
        h.place = Help.clean(place); h.details = Help.clean(details); h.people = people; h.spot = spot
        return publish(h)
    }
    /// Whether it would fit into one short envelope, with what the next states add.
    public func fits(_ kind: Help.Kind, place: String, details: String, people: Int?, spot: Bool) -> Bool {
        var h = Help(owner: me.id, r: String(repeating: "0", count: 16), kind: kind)
        h.v = 1000; h.state = .helped; h.minutes = 240; h.place = Help.clean(place); h.details = Help.clean(details); h.people = people; h.spot = spot ? "-24.71362,-146.67530,100000" : nil
        return h.place.utf8.count <= Help.maxPlace && h.details.utf8.count <= Help.maxDetails && h.body(helpHeading(h)).count <= Help.maxBody
    }

    /// Somebody said they are coming, and in how many minutes.
    public func helped(_ id: String, minutes: Int?) { change(id) { $0.state = .helped; $0.minutes = min(max(minutes ?? 30, 1), 240) } }
    /// Nobody came, or it is still needed.
    public func reopen(_ id: String) { change(id) { $0.state = .open; $0.minutes = nil } }
    public func finish(_ id: String, cancelled: Bool = false) { change(id) { $0.state = cancelled ? .cancelled : .done; $0.place = ""; $0.details = ""; $0.spot = nil; $0.minutes = nil; $0.people = nil } }

    private func change(_ id: String, _ edit: (inout Help) -> Void) {
        guard var h = store.help(id), h.owner == me.id, !h.isFinal else { return }
        h.v = min(h.v + 1, 1000)
        edit(&h)
        publish(h)
    }

    /// Taken for a request alone, so that a wrong clock on this phone does not make servers refuse it.
    @discardableResult
    private func publish(_ new: Help) -> Help? {
        // The end of a request can always be told
        guard !hidden || new.isFinal else { return nil }
        var h = new
        let body = h.body(helpHeading(h)), t = now()
        guard body.count <= Help.maxBody, let env = try? Envelope.make(Envelope.room, from: me, to: nil, body, now: t + helpGap, ttl: Self.ttl) else { return nil }
        h.created = t; h.key = env.key
        store.atomically {
            switch store.putHelp(h, t, me: me.id) {
            case .first: store.add(Message(key: env.key, chat: Self.roomChat, sender: me.id, mine: true, kind: .help, text: h.id, time: t, status: .saved, via: ""))
            case .newer(let old): store.dropCarried(old.key)
            case .stale, .full: break
            }
        }
        launch(env, expires: t + Self.ttl * 1000)
        return h
    }

    func isMyRequest(_ key: String) -> Bool { store.help(key: key)?.owner == me.id }
    /// What to do when a server refuses an envelope for its date.
    enum Redated {
        /// It is no request of mine.
        case no
        /// It stays as it is, for others whose clock is right.
        case keep
        /// It went out again to everyone with a better time.
        case again
        /// A copy for this one server, whose clock is wrong.
        case only(Envelope)
    }
    /// The clock of a server counts for everyone only if this phone's own cannot be right.
    func redate(_ key: String) -> Redated {
        guard let h = store.help(key: key), h.owner == me.id else { return .no }
        guard let g = serverGap, (g - helpGap).magnitude > 60_000 else { return .keep }
        if now() >= built {
            guard let e = try? Envelope.make(Envelope.room, from: me, to: nil, h.body(helpHeading(h)), now: max(0, now() + g), ttl: Self.ttl) else { return .keep }
            return .only(e)
        }
        guard now() + g >= built else { return .keep }
        helpGap = g
        onHelpClock(now() + g)
        if h.isFinal { publish(h) } else { change(h.id) { _ in } }
        return .again
    }

    /// Offers help to the owner of a request, or takes it back. False if their card is not known yet.
    @discardableResult
    public func offer(_ id: String, minutes: Int?, _ text: String = "", on: Bool = true) -> Bool {
        guard let h = store.help(id), h.owner != me.id, !store.isBlocked(h.owner), let card = store.card(h.owner) else { return false }
        var o: JSON = ["k": "offer", "r": h.r, "s": on ? "on" : "off"]
        if on, let minutes { o["eta"] = min(max(minutes, 1), 240) }
        if on, !text.isEmpty { o["text"] = String(Help.clean(text).prefix(Self.offerMax)) }
        guard let env = try? Envelope.make(Envelope.privateType, from: me, to: card, encode(withCard(o)), now: serverTimeNow, ttl: Self.ttl) else { return false }
        store.leaveOldHelp(h.owner, now())
        let refused = store.isRefused(h.owner)
        if on, h.isCurrent(now()), !store.isAccepted(h.owner) || refused || store.isHelper(h.owner) {
            // They can answer until their request ends
            accept(h.owner)
            store.addHelper(h.id, h.owner, refused: refused)
        }
        if !on { store.release(h.id, h.owner) }
        store.atomically { if let old = store.setOffered(id, on ? minutes ?? 0 : nil, env.key) { store.dropCarried(old) } }
        launch(env)
        return true
    }
    public func hideHelp(_ id: String) { store.setHelp(id, "hidden", 1) }

    /// After a request ended: these stay in my chats. The others need to ask before they write again.
    public func keep(_ id: String, _ chosen: Set<String>) {
        store.atomically { for p in store.helpers(id) { if chosen.contains(p) { store.dropHelper(p) } else { store.release(id, p) } } }
    }

    // MARK: What comes

    /// Decides once for each request whether it rings: at its first urgent state, or when it first comes.
    func alarm(for h: Help, first: Bool) -> Alarm {
        guard !devices.isMe(h.owner), !store.isBlocked(h.owner), [.open, .helped, .unconfirmed].contains(h.phase(now())) else { return .none }
        if h.kind.isUrgent { if store.help(h.id)?.rung == true { return .none }; store.setHelp(h.id, "rung", 1) } else if !first { return .none }
        guard helpSounds.contains(h.kind) else { return h.kind == .general ? .none : .silent }
        if store.isAccepted(h.owner) || bell.ring(h.owner, isNew: store.isNewcomer(h.owner, now()), now()) { return .sound }
        return .silent
    }

    /// The request of mine that an offer names, while it can still take one.
    func offered(_ o: JSON) -> Help? {
        guard Bytes.isHex(o.str("r"), 16), let h = store.help("\(me.id):\(o.str("r"))") else { return nil }
        return h.isFinal && h.changed + Self.offerAfter < now() ? nil : h
    }

    /// Nothing tells the sender whether I saw it: a receipt goes only to people I accepted.
    func take(offer o: JSON, for h: Help, _ env: Envelope) {
        let from = env.senderId, minutes = o.int("eta").flatMap { (1...240).contains($0) ? Int($0) : nil }
        let change = store.putOffer(h.id, from, minutes, String(Help.clean(o.str("text")).prefix(Self.offerMax)), env.createdMs, off: o.str("s") == "off", now())
        guard case .first = change else { return onOffer(h, from, .none) }
        guard h.kind.isUrgent, !h.isFinal else { return onOffer(h, from, h.isFinal ? .none : .silent) }
        if store.isNewcomer(from, now()) {
            offerRings[h.id, default: 0] += 1
            if offerRings[h.id]! > 3 { return onOffer(h, from, .silent) }
        }
        onOffer(h, from, .sound)
    }
}
