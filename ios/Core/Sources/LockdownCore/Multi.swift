import Foundation

/// What this device knows about the other devices of its own account.
struct OwnDevices {
    var list: DeviceList?, cards: [String: Card] = [:]
    /// When the first device added each one, by its own clock. When each last asked for what it missed. Which are new, until the person has seen it.
    var since: [String: Int64] = [:], asked: [String: Int64] = [:], new: [String: Int64] = [:]
    var names: [String: String] = [:]
    /// Removed from the account, and whether the first device itself said so.
    var gone = false, out = false
    /// The number of the last list of this account that a server took.
    var told: Int64 = 0

    var json: JSON {
        var o: JSON = ["cards": cards.mapValues(\.json), "since": since, "asked": asked, "new": new, "names": names, "gone": gone, "out": out, "told": told]
        if let list { o["list"] = list.json }
        return o
    }
    static func from(_ o: JSON) -> OwnDevices {
        func times(_ k: String) -> [String: Int64] { (o[k] as? JSON ?? [:]).compactMapValues { ($0 as? NSNumber)?.int64Value } }
        var d = OwnDevices()
        d.list = DeviceList.from(o["list"] as? JSON)
        d.cards = (o["cards"] as? JSON ?? [:]).compactMapValues { Card.from($0 as? JSON) }
        d.since = times("since"); d.asked = times("asked"); d.new = times("new")
        d.names = (o["names"] as? JSON ?? [:]).compactMapValues { $0 as? String }
        d.gone = o.bool("gone"); d.out = o.bool("out"); d.told = o.int("told") ?? 0
        return d
    }
}

/// Everything about one statement to join `from` into another account.
struct MergeRecord {
    struct Seen { let merge: Merge?, stop: Merge.Stop?, first: Int64 }
    var list: [Seen] = [], done = ""
    /// About as long as a server waits. It does not matter who is first.
    static let wait: Int64 = 72 * 3_600_000 + 65 * 60_000

    /// The statements that nobody stopped.
    var open: [Seen] { list.filter { s in s.merge.map { m in !list.contains { $0.stop?.stops(m) == true } } ?? false } }
    func has(_ m: Merge?, _ s: Merge.Stop?) -> Bool {
        list.contains { x in
            if let m { return x.merge.map { $0.to == m.to && $0.ts == m.ts } ?? false }
            return s.map { s in x.stop.map { $0.to == s.to && $0.ts == s.ts } ?? false } ?? false
        }
    }
    func isDue(_ now: Int64) -> Bool { done.isEmpty && open.count == 1 && now - open[0].first >= Self.wait }
    var json: JSON {
        ["done": done, "list": list.map { s -> JSON in
            var o: JSON = ["first": s.first]
            if let m = s.merge { o["merge"] = m.json }
            if let t = s.stop { o["stop"] = t.json }
            return o
        }]
    }
    static func from(_ o: JSON) -> MergeRecord {
        MergeRecord(list: (o["list"] as? [JSON] ?? []).map { Seen(merge: Merge.from($0["merge"] as? JSON), stop: Merge.Stop.from($0["stop"] as? JSON), first: $0.int("first") ?? 0) }, done: o.str("done"))
    }
}

extension Store {
    static let deviceTables = """
        CREATE TABLE IF NOT EXISTS lists(acct TEXT PRIMARY KEY, list TEXT, cards TEXT);
        CREATE TABLE IF NOT EXISTS deviceof(id TEXT PRIMARY KEY, acct TEXT);
        CREATE TABLE IF NOT EXISTS copies(k TEXT PRIMARY KEY, message TEXT, until INTEGER);
        CREATE TABLE IF NOT EXISTS held(k TEXT PRIMARY KEY, env BLOB, sender TEXT, acct TEXT, at INTEGER);
        CREATE TABLE IF NOT EXISTS merges(id TEXT PRIMARY KEY, record TEXT);
        CREATE TABLE IF NOT EXISTS decided(id TEXT PRIMARY KEY, at INTEGER);
        """
    /// The person behind a device. Anyone else is a person of their own.
    public func person(_ id: String) -> String { q("SELECT acct FROM deviceof WHERE id=?", id) { $0.str(0) }.first ?? id }
    func isListed(_ id: String) -> Bool { person(id) != id }
    func bind(_ id: String, _ acct: String?) {
        if let acct { q("REPLACE INTO deviceof VALUES(?,?)", id, acct) { _ in } } else { q("DELETE FROM deviceof WHERE id=?", id) { _ in } }
    }
    func bound(_ acct: String) -> [String] { q("SELECT id FROM deviceof WHERE acct=?", acct) { $0.str(0) } }

    func list(_ acct: String) -> DeviceList? { q("SELECT list FROM lists WHERE acct=?", acct) { DeviceList.kept(decode($0.str(0).data)) }.first ?? nil }
    func listCards(_ acct: String) -> [String: Card] { (q("SELECT cards FROM lists WHERE acct=?", acct) { decode($0.str(0).data) ?? [:] }.first ?? [:]).compactMapValues { Card.kept($0 as? JSON) } }
    func putList(_ l: DeviceList, _ cards: [String: Card]) {
        q("REPLACE INTO lists VALUES(?,?,?)", l.acct, String(decoding: encode(l.json), as: UTF8.self), String(decoding: encode(cards.mapValues(\.json)), as: UTF8.self)) { _ in }
    }
    func dropList(_ acct: String) { q("DELETE FROM lists WHERE acct=?", acct) { _ in }; q("DELETE FROM deviceof WHERE acct=?", acct) { _ in } }
    func oldLists(_ n: Int64) -> [String] { q("SELECT acct FROM lists ORDER BY rowid LIMIT ?", n) { $0.str(0) } }
    var listCount: Int64 { q("SELECT COUNT(*) FROM lists") { $0.int(0) }.first ?? 0 }

    /// An envelope that carries the same message to a further device.
    func putCopy(_ key: String, of message: String, _ until: Int64) { q("REPLACE INTO copies VALUES(?,?,?)", key, message, until) { _ in } }
    func original(_ key: String) -> String { q("SELECT message FROM copies WHERE k=?", key) { $0.str(0) }.first ?? key }

    func hold(_ e: Envelope, _ acct: String, _ now: Int64) { q("REPLACE INTO held VALUES(?,?,?,?,?)", e.key, e.bytes, e.senderId, acct, now) { _ in } }
    func heldCount(_ sender: String) -> (all: Int64, one: Int64) {
        (q("SELECT COUNT(*) FROM held") { $0.int(0) }.first ?? 0, q("SELECT COUNT(*) FROM held WHERE sender=?", sender) { $0.int(0) }.first ?? 0)
    }
    func takeHeld(_ acct: String) -> [Data] {
        let all = q("SELECT env FROM held WHERE acct=? ORDER BY at, rowid", acct) { $0.blob(0) }
        if !all.isEmpty { q("DELETE FROM held WHERE acct=?", acct) { _ in } }
        return all
    }

    func merges() -> [String: MergeRecord] { Dictionary(q("SELECT id,record FROM merges") { ($0.str(0), MergeRecord.from(decode($0.str(1).data) ?? [:])) }, uniquingKeysWith: { a, _ in a }) }
    func putMerge(_ from: String, _ r: MergeRecord) { q("REPLACE INTO merges VALUES(?,?)", from, String(decoding: encode(r.json), as: UTF8.self)) { _ in } }

    /// When I last decided about a person, on whichever device.
    func decidedAt(_ id: String) -> Int64 { q("SELECT at FROM decided WHERE id=?", id) { $0.int(0) }.first ?? 0 }
    func decide(_ id: String, _ at: Int64) { q("REPLACE INTO decided VALUES(?,?)", id, at) { _ in } }
    func acceptedIds() -> [String] { q("SELECT id FROM accepted") { $0.str(0) } }

    /// Whether an identity is somebody here. A list alone does not turn such a person into a device.
    func isPersonal(_ id: String) -> Bool {
        isAccepted(id) || isRefused(id) || isBlocked(id) || !q("SELECT 1 FROM messages WHERE chat=? LIMIT 1", id) { _ in 1 }.isEmpty
    }
    /// The private messages since then, oldest first.
    func since(_ at: Int64) -> [Message] {
        q("SELECT k FROM messages WHERE time>=? AND chat<>? AND chat NOT LIKE 'req:%' ORDER BY time, rowid", at, Engine.roomChat) { $0.str(0) }.compactMap(message)
    }
    func cleanDevices(_ now: Int64) {
        q("DELETE FROM copies WHERE until<?", now) { _ in }
        q("DELETE FROM held WHERE at<?", now - 7 * Engine.day) { _ in }
    }
    /// One conversation of two.
    func moveChat(_ from: String, _ to: String) {
        q("UPDATE messages SET sender=? WHERE sender=? AND chat=?", to, from, from) { _ in }
        q("UPDATE messages SET chat=? WHERE chat=?", to, from) { _ in }
        q("UPDATE messages SET chat=? WHERE chat=?", Self.request + to, Self.request + from) { _ in }
        q("UPDATE calls SET peer=? WHERE peer=?", to, from) { _ in }
        for t in ["accepted", "refused", "heard", "met", "cards"] { q("DELETE FROM \(t) WHERE id=?", from) { _ in } }
    }
}

extension DeviceList {
    /// From our own database, where it was checked before.
    static func kept(_ o: JSON?) -> DeviceList? {
        guard let o, let d = o["devs"] as? [Any], let n = o.int("n"), let ts = o.int("ts") else { return nil }
        return DeviceList(acct: o.str("acct"), n: n, ts: ts, rk: o.str("rk"), devices: d.compactMap { ($0 as? JSON).map(Device.from) }, sig: o.str("sig"))
    }
}
extension Card {
    static func kept(_ o: JSON?) -> Card? {
        guard let o, let ts = o.int("ts") else { return nil }
        return Card(signKey: o.str("signKey"), boxKey: o.str("boxKey"), name: o.str("name"), ts: ts, sig: o.str("sig"))
    }
}

/// One person on several devices, on the side of the person. `engine.me` is this device, and `account` the identity that others
/// know. On the first device, and without a list, both are the same.
public final class Devices {
    private unowned let engine: Engine
    private var store: Store { engine.store }
    private var me: Identity { engine.me }
    private func now() -> Int64 { engine.now() }

    private(set) var own: OwnDevices
    private(set) var merges: [String: MergeRecord]
    /// The connection to a server that knows devices.
    weak var server: ServerClient?

    /// Something to show has changed.
    public var changed: () -> Void = {}
    /// A device was added to my account.
    public var added: (_ name: String?) -> Void = { _ in }
    /// Another device of mine changed my name, who may write to me, or turned on hidden mode.
    public var set: (_ name: String, _ who: Engine.Who, _ hidden: Bool) -> Void = { _, _, _ in }
    /// The account this device belongs to has changed, so it has to log in again under this name.
    public var joined: (_ name: String) -> Void = { _ in }
    /// The sound of a voice message lies on the server under this name.
    public var voiceFile: (_ key: String, FileNote) -> Void = { _, _ in }

    private static let old = 35 * Engine.day, renew = 30 * Engine.day, ahead: Int64 = 600_000, gapMost = 30 * Engine.day, most: Int64 = 5000
    private static let mergesAll = 20, mergesOpen = 5, mergesMost = 2000

    /// Which list of mine a device has already, so that it does not travel with every message.
    private var knows: [String: Int64] = [:], asks: [String: Int64] = [:], gaps: [String: (since: Int64, until: Int64)] = [:]

    init(_ e: Engine) {
        engine = e
        own = .from(e.store["own"].flatMap { decode($0.data) } ?? [:])
        merges = e.store.merges()
    }
    private func save() { store["own"] = String(decoding: encode(own.json), as: UTF8.self) }

    // MARK: Who is who

    public var account: String { own.list?.acct ?? me.id }
    /// The key of the account is on another device.
    public var isLinked: Bool { account != me.id }
    public var isRemoved: Bool { own.gone }
    public var wasTold: Bool { own.out }
    public func isMe(_ id: String) -> Bool { id == me.id || (own.list.map { $0.has(id) && counts($0.acct, id) } ?? false) }
    var others: [String] {
        guard let l = own.list, !own.gone else { return [] }
        return ([l.acct] + active(l)).filter { $0 != me.id }
    }

    /// Whether a device in the list of `acct` speaks for it already. An account that is about to be joined does not.
    private func counts(_ acct: String, _ id: String) -> Bool {
        if id == acct || (acct == account && id == me.id) { return true }
        if let r = merges[id] { return r.done == acct }
        return acct == account || !store.isPersonal(id)
    }
    private func active(_ l: DeviceList) -> [String] { l.devices.map(\.id).filter { counts(l.acct, $0) } }

    func card(_ id: String) -> Card? { own.cards[id] ?? store.card(id) ?? store.listCards(store.person(id))[id] }

    /// A card of somebody who is a device goes to the list, and not among the people.
    func takes(_ c: Card) -> Bool {
        if c.id == me.id { return true }
        if own.list?.has(c.id) == true, counts(account, c.id) {
            if (own.cards[c.id]?.ts ?? 0) < c.ts { own.cards[c.id] = c; save() }
            return true
        }
        let a = store.person(c.id)
        guard a != c.id, let l = store.list(a) else { return false }
        var cards = store.listCards(a)
        if (cards[c.id]?.ts ?? 0) < c.ts { cards[c.id] = c; store.putList(l, cards) }
        return true
    }

    /// Notes whose each device is. If two accounts name one, its later consent counts.
    private func nameDevices(_ l: DeviceList) {
        for id in store.bound(l.acct) where !l.has(id) { store.bind(id, nil) }
        for d in l.devices where counts(l.acct, d.id) {
            let a = store.person(d.id)
            if a != d.id, a != l.acct, let other = store.list(a)?.devices.first(where: { $0.id == d.id }), other.ts >= d.ts { continue }
            store.bind(d.id, l.acct)
        }
    }

    /// Takes a list that came from anywhere, with cards of those in it.
    @discardableResult
    func learn(_ l: DeviceList?, _ cards: [Card]) -> Bool {
        guard let l else { return false }
        let mine = l.acct == account, have = mine ? own.list : store.list(l.acct), fresh = l.isNewer(than: have)
        guard fresh || have?.n == l.n else { return false }
        let list = fresh ? l : have!
        if !mine, let c = cards.first(where: { $0.id == l.acct }) { engine.learn(c) }
        if mine {
            if l.acct == me.id, fresh, have != nil { own.told = l.n }
            if fresh { noteNew(list) }
            own.list = list
            merge(cards, list, into: &own.cards)
            if !list.has(me.id) { own.gone = true }
            save()
            changed()
            return true
        }
        if have == nil, store.listCount >= Self.most, !store.isPersonal(l.acct) { return false }
        var kept = store.listCards(l.acct)
        // Nothing here belongs to a list that this phone does not know: it may have met a device as a person
        for d in list.devices where !store.isPersonal(d.id) { if let c = store.card(d.id) { merge([c], list, into: &kept) } }
        merge(cards, list, into: &kept)
        store.atomically {
            store.putList(list, kept)
            nameDevices(list)
            for d in list.devices where store.person(d.id) == l.acct && !store.isPersonal(d.id) { store.forgetCard(d.id) }
        }
        release(l.acct)
        return true
    }
    private func merge(_ cards: [Card], _ l: DeviceList, into have: inout [String: Card]) {
        have = have.filter { l.has($0.key) }
        for c in cards.prefix(DeviceList.most + 1) where l.has(c.id) && (have[c.id]?.ts ?? 0) < c.ts { have[c.id] = c }
    }

    // MARK: Sending

    private func list(for person: String) -> DeviceList? { store.list(person) }
    /// Their app would take this device for a stranger, so the first device sends in its place.
    /// Their app knows no lists, so only the first device of this account can speak to them.
    public func needsFirst(_ person: String) -> Bool { isLinked && list(for: person) == nil }

    /// A body in the name of my account, with my list for somebody who may not have it.
    func signed(_ body: JSON, for device: String, m: String = "", to: Int64 = 0) -> JSON {
        guard own.list != nil || to > 0 || !m.isEmpty else { return body }
        var out = body, a: JSON = ["acct": own.list?.acct ?? me.id, "n": own.list?.n ?? 0]
        if to > 0 { a["to"] = to }
        if !m.isEmpty { a["m"] = m }
        out["as"] = a
        if let l = own.list, device != Engine.roomChat, (knows[device] ?? 0) < l.n {
            out["devs"] = l.json
            if let c = engine.myCard { out["card"] = c.json }
        }
        return out
    }
    /// The number of the list by which I write to all devices of this person. Zero if only the first one can be reached.
    func reach(_ person: String) -> (n: Int64, devices: [String]) {
        guard let l = list(for: person), now() - l.ts < Self.old else { return (0, []) }
        let all = active(l), known = all.filter { card($0) != nil }
        return (known.count == all.count ? l.n : 0, known)
    }

    func toMine(_ to: [String], _ body: JSON) {
        var o = body
        o["k"] = "self"
        for d in to { if let c = card(d) { engine.deliver(Envelope.privateType, c, o) } }
    }
    func tellMine(_ body: JSON) { toMine(others, body) }

    /// Tells my devices what I decided about a person.
    func share(_ id: String) {
        guard own.list != nil else { return }
        let t = now()
        store.decide(id, t)
        tellMine(["op": "people", "list": [state(id, t)]])
    }
    private func state(_ id: String, _ t: Int64) -> JSON {
        var o: JSON = ["id": id, "ts": max(t, 1)]
        if store.isBlocked(id) { o["bar"] = "blocked" } else if store.isRefused(id) { o["bar"] = "refused" } else if store.isAccepted(id) { o["ok"] = true }
        return o
    }
    /// Name, who may write to me and hidden mode are the same everywhere.
    public func shareSettings() {
        guard own.list != nil else { return }
        store["setAt"] = String(now())
        tellMine(settings)
    }
    private var settings: JSON { ["op": "set", "ts": max(store["setAt"].flatMap(Int64.init) ?? 0, 1), "name": engine.myCard?.name ?? "", "who": engine.who.rawValue, "hidden": engine.hidden] }
    public func shareRead(_ chat: String) { tellMine(["op": "read", "to": chat]) }

    // MARK: Receiving

    /// Who wrote in the public room. The name of an account counts only with a list that names the device.
    func author(_ from: String, _ c: JSON?) -> String {
        guard let a = (c?["as"] as? JSON)?.str("acct"), Bytes.isHex(a, 64) else { return store.person(from) }
        return (a == account ? isMe(from) : store.person(from) == a) ? a : from
    }

    enum Speaker { case person(String), wait(String), nobody }

    /// Whom a private message comes from. The name it claims counts only with a list that names the sender.
    func speaker(_ from: String, _ c: JSON) -> Speaker {
        guard let a = c["as"] as? JSON, a["acct"] != nil else { return .person(store.person(from)) }
        let acct = a.str("acct"), n = a.int("n") ?? 0, m = a.str("m")
        guard Bytes.isHex(acct, 64), m.isEmpty || Bytes.isHex(m, 32), (0...1 << 53).contains(n), n > 0 || acct == from else { return .nobody }
        takeLists(from, c, acct)
        if n == 0 { return .person(from) }
        guard let l = acct == account ? own.list : store.list(acct), l.n >= n else {
            askList(acct)
            return acct == from ? .person(from) : .wait(acct)
        }
        // It may count the days ahead of me. Until then it is who it was.
        if l.has(from), !counts(acct, from) { return .person(from) }
        return l.has(from) && (from == acct || acct == account || store.person(from) == acct) ? .person(acct) : .nobody
    }
    /// The list that came inside a message or a receipt, only of the one who sent it.
    func takeLists(_ from: String, _ c: JSON, _ acct: String? = nil) {
        guard let o = c["devs"] as? JSON, acct == nil || o.str("acct") == acct, let l = DeviceList.from(o), l.has(from) else { return }
        var cards = (c["cards"] as? [Any] ?? []).prefix(DeviceList.most + 1).compactMap { Card.from($0 as? JSON) }
        if let own = Card.from(c["card"] as? JSON), own.id == from { cards.append(own) }
        learn(l, cards)
    }
    func noteKnown(_ device: String, _ c: JSON) {
        guard let l = own.list, let n = (c["as"] as? JSON)?.int("to"), n <= l.n, n > knows[device] ?? 0 else { return }
        knows[device] = n
    }
    /// The number of my list that a message was sent by.
    func used(_ c: JSON) -> Int64 { (c["as"] as? JSON)?.int("to") ?? 0 }
    /// What a receipt adds: my newer list, and which of theirs I have.
    func receipt(_ body: JSON, person: String, used: Int64) -> JSON {
        var o = body
        if let l = own.list, used < l.n { o["devs"] = l.json; if let c = engine.myCard { o["card"] = c.json } }
        if let l = store.list(person) { o["as"] = ["to": l.n] as JSON }
        return o
    }

    private func askList(_ acct: String) {
        guard let server, now() - (asks[acct] ?? 0) >= 60_000 else { return }
        if asks.count > 1000 { asks = [:] }
        asks[acct] = now()
        server.tell(["t": "devs.get", "id": acct])
    }
    /// Keeps a message until the list of its account comes. Nothing of it is shown. False if there is no room.
    func hold(_ e: Envelope, _ acct: String) -> Bool {
        let n = store.heldCount(e.senderId)
        guard n.all < 200, n.one < 20 else { return false }
        store.hold(e, acct, now())
        return true
    }
    private func release(_ acct: String) { for b in store.takeHeld(acct) { engine.receive(b, hops: 0, via: "", from: nil, again: true) } }

    /// Gives a message that only this device got to the others.
    func passOn(_ m: Message, _ content: JSON) {
        guard !others.isEmpty else { return }
        tellMine(["op": "in", "from": m.chat, "m": Self.name(m.key), "ts": m.time, "body": Self.bare(content)])
    }
    func needsPassing(_ content: JSON) -> Bool {
        guard let l = own.list else { return false }
        return isLinked ? merges[me.id] != nil && used(content) == 0 : used(content) != l.n
    }
    static func name(_ key: String) -> String { key.split(separator: ":").last.map(String.init) ?? "" }
    static func bare(_ c: JSON) -> JSON { c.filter { !["as", "devs", "card", "cards"].contains($0.key) } }

    /// A stored message as it was said.
    private func body(_ m: Message) -> JSON? {
        switch m.kind {
        case .text: return m.text.isEmpty || m.status == .unreadable ? nil : ["k": "text", "text": m.text]
        case .voice:
            guard let d = store.media(m.key) else { return store["voice:\(m.key)"].flatMap { decode($0.data) } }
            return ["k": "voice", "id": Self.name(m.key), "ms": m.voiceMs, "data": d.b64]
        case .file: return m.key.hasPrefix(Store.out) || m.file?.owner != nil ? nil : m.file?.json
        default: return nil
        }
    }

    /// My message with this name, from whichever of my devices.
    private func mine(_ m: String) -> Message? { store.message("\(account):\(m)") ?? store.message("\(me.id):\(m)") }

    /// Carries out what one of my devices says. Being mine is not enough: a stolen one must not put words into the mouth of others.
    func heard(_ from: String, _ s: JSON) {
        guard !own.gone, own.list != nil, isMe(from), from != me.id else { return }
        let first = account
        switch s.str("op") {
        case "in":
            if me.id == first {
                if merges[from]?.done != first {
                    // Only what I asked for, and only from the time I asked about
                    guard let g = gaps[from], g.until >= now(), (s.int("ts") ?? 0) >= g.since else { return }
                }
                copy(from, s, mine: false, "device")
            } else if from == first { copy(from, s, mine: false, "") }
            // Mail that people still send to the account it was
            else if merges[from]?.done == first { copy(from, s, mine: false, "device") }
        case "sent": copy(from, s, mine: true, "")
        case "send":
            let to = s.str("to"), m = s.str("m")
            guard me.id == first, Bytes.isHex(to, 64), let id = Bytes.unhex(m), id.count == 16, !isMe(to), !store.isBlocked(to), mine(m) == nil, let b = s["body"] as? JSON else { return }
            engine.sendFor(to, id, Self.bare(b))
        case "got":
            for id in (s["ids"] as? [String] ?? []).prefix(500) {
                if let m = mine(id), m.mine, m.chat == s.str("to"), m.status != .delivered { store.setStatus(m.key, .delivered, m.via) }
            }
        case "gap": answerGap(from, s.int("ts") ?? 0)
        case "read": if s.str("to") == Engine.roomChat || Bytes.isHex(s.str("to"), 64) { store.markRead(s.str("to")) }
        case "people": for w in (s["list"] as? [JSON] ?? []).prefix(100) { decided(w) }
        case "set":
            let t = arrival(s.int("ts") ?? 0)
            guard t > store["setAt"].flatMap(Int64.init) ?? 0 else { return }
            store["setAt"] = String(t)
            // Turning hidden mode off takes a press on this device
            set(Card.validName(s.str("name")) ? s.str("name") : "", Engine.Who(rawValue: s.str("who")) ?? engine.who, s.bool("hidden") || engine.hidden)
        case "dev":
            let names = (s["names"] as? JSON ?? [:]).compactMapValues { $0 as? String }
            takeNames(from == first ? names : names.filter { $0.key == from })
            save()
        case "out" where from == first && me.id != first:
            own.gone = true; own.out = true
            save()
        default: return
        }
        changed()
    }

    /// A time further ahead than this counts as the time of arrival. Otherwise a stolen device could set something that nothing undoes.
    private func arrival(_ t: Int64) -> Int64 { t > now() + Self.ahead ? now() : t }

    private func decided(_ w: JSON) {
        let id = w.str("id"), bar = w.str("bar"), t = arrival(w.int("ts") ?? 0), before = store.decidedAt(id)
        guard Bytes.isHex(id, 64), !isMe(id), ["", "blocked", "refused"].contains(bar), t > before || (t == before && bar == "blocked") else { return }
        switch bar {
        case "blocked": engine.block(id, true, share: false)
        case "refused": store.setBlocked(id, false); engine.refuse(id, share: false)
        default:
            store.setBlocked(id, false); store.setRefused(id, false)
            if w.bool("ok") { engine.accept(id, share: false) } else { store.unaccept(id) }
        }
        store.decide(id, t)
    }

    /// Files a message that another device of mine sent or received.
    private func copy(_ from: String, _ s: JSON, mine isMine: Bool, _ note: String) {
        let chat = isMine ? s.str("to") : s.str("from"), name = s.str("m"), t = s.int("ts") ?? 0
        guard Bytes.isHex(chat, 64), Bytes.isHex(name, 32), t > 0, !isMe(chat), let body = s["body"] as? JSON else { return }
        // The first device sent it for me
        if isMine, let m = mine(name) { if m.mine, m.chat == chat, m.status == .saved { store.setStatus(m.key, .onWay, m.via) }; return }
        let key = "\(isMine ? account : chat):\(name)"
        guard !engine.isKnown(key), let r = engine.reading(body, from: from) else { return }
        let m = Message(key: key, chat: chat, sender: isMine ? me.id : chat, mine: isMine, kind: r.kind, text: r.text, time: min(t, now()), status: isMine ? .onWay : .delivered, via: note)
        if isMine, !store.isBlocked(chat) { engine.accept(chat, share: false) }
        store.atomically {
            store.markSeen("shown:\(key)", now() + 40 * Engine.day)
            store.add(m)
            if let d = r.sound { store.putMedia(key, d, heard: isMine) }
        }
        if let f = r.away { awaits(key, body, f) }
        if !isMine { engine.onMessage(m) }
    }
    func awaits(_ key: String, _ body: JSON, _ f: FileNote) {
        store["voice:\(key)"] = String(decoding: encode(Self.bare(body)), as: UTF8.self)
        voiceFile(key, f)
    }

    /// Voice messages whose sound is still on a server.
    public var away: [(key: String, file: FileNote)] {
        store.keys("voice:").compactMap { k in
            let key = String(k.dropFirst(6))
            guard store.message(key) != nil, let body = store[k].flatMap({ decode($0.data) }), let f = engine.reading(body, from: account)?.away else { store[k] = nil; return nil }
            return (key, f)
        }
    }
    /// The sound came. False if it is none.
    @discardableResult
    public func voiceCame(_ key: String, _ sound: Data) -> Bool {
        store["voice:\(key)"] = nil
        guard store.message(key) != nil, VoiceClip.unpack(sound) != nil else { return false }
        store.putMedia(key, sound, heard: false)
        return true
    }

    /// Asks for what this device missed: a linked one asks the first, and the first asks the others.
    func askGap(_ since: Int64) {
        let from = max(since, now() - Self.gapMost), list = isLinked ? [account] : others
        for id in list { gaps[id] = (from, now() + Engine.day) }
        toMine(list, ["op": "gap", "ts": from])
    }
    /// Nothing from before a device was linked: that takes a decision of the person.
    private func answerGap(_ to: String, _ since: Int64) {
        guard !isLinked || to == account, now() - (own.asked[to] ?? 0) >= 3_600_000 else { return }
        own.asked[to] = now(); save()
        var from = max(since, now() - Self.gapMost)
        if !isLinked { guard let at = own.since[to] else { return }; from = max(from, at) }
        for m in store.since(from) where m.via != "device" { if let b = body(m) { toMine([to], told(m, b)) } }
    }
    private func told(_ m: Message, _ b: JSON) -> JSON {
        m.mine ? ["op": "sent", "to": m.chat, "m": Self.name(m.key), "ts": m.time, "body": b] : ["op": "in", "from": m.chat, "m": Self.name(m.key), "ts": m.time, "body": b]
    }
    /// What waited as a request until I said yes.
    func passOn(accepted all: [Message]) { if own.list != nil, !isLinked { for m in all { if let b = body(m) { passOn(m, b) } } } }

    // MARK: The list of my account

    private func sign(_ devices: [DeviceList.Device]) -> Bool {
        guard !isLinked else { return false }
        let old = own.list
        // After a recovery there may have been lists before, and only a larger number counts
        let n = old.map { $0.n + 1 } ?? (store["back"] == "1" ? now() / 1000 : 1)
        guard let l = DeviceList.from(DeviceList.signed(me, n: n, ts: max(now(), (old?.ts ?? 0) + 1), devices).json) else { return false }
        noteNew(l)
        own.list = l
        merge([], l, into: &own.cards)
        own.since = own.since.filter { l.has($0.key) }; own.names = own.names.filter { l.has($0.key) }
        save()
        publish()
        changed()
        return true
    }
    private func noteNew(_ l: DeviceList) {
        for d in l.devices where own.list?.has(d.id) != true { own.new[d.id] = now(); if own.list != nil || d.id != me.id { added(own.names[d.id]) } }
        own.new = own.new.filter { l.has($0.key) }
    }
    private func takeNames(_ names: [String: String]) {
        for (id, n) in names where id != me.id && isMe(id) { let t = Linking.plain(n); if !t.isEmpty { own.names[id] = t } }
    }

    private var toldAt: Int64 = 0, quietUntil: Int64 = 0
    var cards: [Card] { [engine.myCard].compactMap { $0 } + others.compactMap { own.cards[$0] } }
    private func publish() {
        guard let server, let l = own.list, !own.gone, now() >= quietUntil else { return }
        toldAt = now()
        server.tell(["t": "devs.put", "list": l.json, "cards": cards.map(\.json)])
    }
    /// Servers still go by an older list, so a device that was removed may still get messages.
    public var isUntold: Bool {
        guard let l = own.list, !isLinked, l.n > own.told, l.n > 1 || !l.devices.isEmpty else { return false }
        return now() - l.ts > 6000
    }
    func taken(_ n: Int64?) {
        guard let l = own.list, !isLinked else { return }
        if let n { if n <= l.n { own.told = max(own.told, n) } } else { own.told = 0 }
        save(); changed()
    }

    public enum Refusal: String, Error { case tooMany = "too_many", notFirst = "not_primary", noServer = "no_server_now", oldServer = "old_server_link", wait = "wait_list", pause = "link_wait", hidden = "merge_hidden", hasDevices = "merge_devices", open = "merge_open", failed = "link_failed" }

    private func add(_ d: DeviceList.Device, _ c: Card) throws {
        let all = own.list?.devices ?? []
        guard c.id == d.id, !isMe(d.id) else { throw Refusal.failed }
        guard all.count < DeviceList.most else { throw Refusal.tooMany }
        guard sign(all + [d]) else { throw Refusal.failed }
        own.cards[d.id] = c; own.since[d.id] = now()
        save(); publish()
        var part: [JSON] = []
        for id in Set(store.acceptedIds()).union(store.blocked()).union(store.refused()) {
            part.append(state(id, store.decidedAt(id)))
            if part.count == 100 { toMine([d.id], ["op": "people", "list": part]); part = [] }
        }
        if !part.isEmpty { toMine([d.id], ["op": "people", "list": part]) }
        toMine([d.id], settings)
    }

    public func remove(_ id: String) {
        guard !isLinked, let l = own.list, id != me.id, l.has(id) else { return }
        toMine([id], ["op": "out"])
        // The server cuts it off as soon as it has the list, so the farewell goes first
        quietUntil = now() + 2000
        _ = sign(l.devices.filter { $0.id != id })
        server?.after(2.1) { [weak self] in self?.quietUntil = 0; self?.publish() }
    }

    /// Becomes a device of an account, by the list that its first device signed.
    private func join(_ l: DeviceList, _ cards: [Card], _ names: [String: String]) throws {
        guard l.has(me.id), l.acct != me.id, let c = cards.first(where: { $0.id == l.acct }) else { throw Refusal.failed }
        own = OwnDevices()
        own.list = l
        merge(cards, l, into: &own.cards)
        own.new = [me.id: now()]
        takeNames(names)
        save()
        joined(c.name)
        changed()
    }

    // MARK: Linking

    func host(_ label: String) -> Linking.Host {
        .init(name: engine.myCard?.name ?? "", label: Linking.plain(label), devices: own.list?.devices.count ?? 0, chats: store.chats().count,
              card: { [unowned self] in engine.myCard! },
              add: { [unowned self] d, c, m, name in
                  if let m { try joining(m, d, c) }
                  // It may come back after its last word was lost
                  else if own.list?.has(d.id) != true { try add(d, c) }
                  if !name.isEmpty { own.names[d.id] = name }
                  LinkPause(store: store).worked(); store["back"] = nil
                  var names = own.names.filter { isMe($0.key) }
                  names[me.id] = Linking.plain(label)
                  save()
                  tellMine(["op": "dev", "names": names])
                  guard let l = own.list else { throw Refusal.failed }
                  let waiting = l.devices.map(\.id).filter { !isMe($0) }.compactMap { card($0) }
                  return .init(list: l, cards: cards + waiting, names: names, merge: m)
              },
              join: { [unowned self] g, acct, name in
                  var names = g.names
                  if !name.isEmpty { names[acct] = name }
                  guard let m = g.merge else {
                      guard own.list == nil || own.list?.devices.isEmpty == true else { throw Refusal.failed }
                      return try join(g.list, g.cards, names)
                  }
                  // The server may have been faster
                  take(m, nil)
                  g.cards.filter { $0.id == acct }.forEach { engine.learn($0) }
                  learn(g.list, g.cards)
                  guard merges[me.id] != nil, store.list(acct)?.has(me.id) == true else { throw Refusal.failed }
                  own.names[acct] = Linking.plain(name)
                  save(); changed()
              })
    }
    /// Begins on this side. The caller connects it.
    public func link(_ use: LinkEnd.Use, isNew: Bool, server id: String, typed: LinkCode?, label: String) throws -> Linking {
        if let typed, let p = Linking.problem(typed, use, server: id) { throw LinkProblem(word: p) }
        if use == .merge {
            if isLinked { throw Refusal.notFirst }
            if engine.hidden { throw Refusal.hidden }
            guard let l = own.list else { throw Refusal.wait }
            if isNew, !l.devices.isEmpty { throw Refusal.hasDevices }
            if !waiting.isEmpty { throw Refusal.open }
        }
        if !isNew {
            if isLinked { throw Refusal.notFirst }
            guard server != nil else { throw Refusal.oldServer }
            guard let l = own.list else { throw Refusal.wait }
            if l.devices.count >= DeviceList.most { throw Refusal.tooMany }
            if now() < LinkPause(store: store).until() { throw Refusal.pause }
        }
        let l = Linking(use, isNew: isNew, server: id, typed: typed, me, host(label), now: { [unowned self] in now() })
        l.ended = { [unowned self] proved in if proved { LinkPause(store: store).failed(now()) } }
        return l
    }

    // MARK: Joining two accounts

    public struct Waiting: Identifiable, Equatable {
        /// The account that goes, the one that stays, and when it happens at the earliest.
        public let from: String, to: String, at: Int64, twice: Bool
        public var id: String { "\(from) \(to) \(at)" }
    }
    /// Accounts of mine that are about to be joined.
    public var waiting: [Waiting] {
        merges.flatMap { from, r -> [Waiting] in
            guard r.done.isEmpty else { return [] }
            let open = r.open
            return open.compactMap { s in s.merge.flatMap { $0.from == account || $0.to == account ? Waiting(from: from, to: $0.to, at: s.first + MergeRecord.wait, twice: open.count > 1) : nil } }
        }
    }

    /// Keeps a statement or a stop. Both were checked when they were read.
    @discardableResult
    func take(_ m: Merge?, _ s: Merge.Stop?) -> Bool {
        guard let from = m?.from ?? s?.from, let to = m?.to ?? s?.to else { return false }
        let mine = from == account || to == account
        var r = merges[from] ?? MergeRecord()
        if merges[from] == nil, !mine, merges.count >= Self.mergesMost || (!store.isPersonal(from) && !store.isPersonal(to)) { return false }
        guard r.done.isEmpty, !r.has(m, s) else { return false }
        let known = s.map { s in r.list.contains { $0.merge.map(s.stops) == true } } ?? false
        if r.list.filter({ ($0.merge != nil) == (m != nil) }).count >= Self.mergesAll && !known { return false }
        if m != nil, r.open.count >= Self.mergesOpen { return false }
        r.list.append(.init(merge: m, stop: m == nil ? s : nil, first: now()))
        merges[from] = r; store.putMerge(from, r)
        if mine { changed() }
        return true
    }

    /// The account that stays signs what the other one signed first. The server hears it before the list.
    private func joining(_ m: Merge, _ d: DeviceList.Device, _ c: Card) throws {
        let rest = (own.list?.devices ?? []).filter { $0.id != d.id }
        guard own.list != nil, rest.count < DeviceList.most else { throw Refusal.tooMany }
        guard merges[m.from]?.has(m, nil) == true || take(m, nil) else { throw Refusal.failed }
        tellMerges()
        engine.learn(c)
        guard sign(rest + [d]) else { throw Refusal.failed }
        own.cards[d.id] = c
        save(); publish()
    }
    /// It does no harm to say them again.
    private func tellMerges() {
        guard let server else { return }
        for r in merges.values where r.done.isEmpty {
            let open = r.open.compactMap(\.merge)
            for s in r.list {
                if let m = s.merge, m.from == me.id || m.to == me.id, open.contains(m) { server.tell(["t": "merge.put", "merge": m.json]) }
                if let t = s.stop, t.from == me.id || t.to == me.id { server.tell(["t": "merge.stop", "stop": t.json]) }
            }
        }
    }
    /// Either account can do that during the wait, and it ends the statement for good.
    public func stopMerge(_ from: String) {
        guard !isLinked, let r = merges[from], r.done.isEmpty else { return }
        for m in r.open.compactMap(\.merge) where m.from == me.id || m.to == me.id { take(nil, m.stopped(by: me)) }
        tellMerges()
        dropStopped()
        changed()
    }
    /// An account whose statement was stopped leaves my list, whoever stopped it. A server refuses a list with a person in it whom no statement joins.
    private func dropStopped() {
        guard !isLinked, let l = own.list else { return }
        let rest = l.devices.filter { d in
            guard let r = merges[d.id], r.done.isEmpty else { return true }
            func its(_ s: MergeRecord.Seen) -> Bool { s.merge.map { $0.to == me.id && $0.ts == d.ts } ?? false }
            return !r.list.contains(where: its) || r.open.contains(where: its)
        }
        if rest.count < l.devices.count { _ = sign(rest) }
    }

    /// Joins the accounts whose wait is over.
    private func carryOut() {
        for (from, r) in merges where r.isDue(now()) {
            // No chains and no circles
            guard let to = r.open.first?.merge?.to, merges[to]?.done.isEmpty != false, let l = to == account ? own.list : store.list(to), l.has(from), !(from == me.id && isLinked) else { continue }
            var next = r
            next.done = to
            if from == me.id {
                guard let c = store.card(to) else { continue }
                merges[from] = next; store.putMerge(from, next)
                goInto(to, l, c)
            } else {
                merges[from] = next; store.putMerge(from, next)
                joinPeople(from, to, l)
            }
            changed()
        }
    }
    /// This device, which was an account, becomes a device of the other one.
    private func goInto(_ to: String, _ l: DeviceList, _ c: Card) {
        let names = own.names, all = [c] + store.listCards(to).values.filter { $0.id != to }
        guard (try? join(l, all, names)) != nil else { return }
        store.atomically {
            store.dropList(to)
            // What the two accounts wrote to each other
            store.deleteAll(to); store.unaccept(to); store.forgetCard(to)
        }
        let people = Set(store.acceptedIds()).union(store.blocked()).union(store.refused()).map { state($0, store.decidedAt($0)) }
        for i in stride(from: 0, to: people.count, by: 100) { toMine([to], ["op": "people", "list": Array(people[i..<min(i + 100, people.count)])]) }
    }
    /// One conversation of two.
    private func joinPeople(_ from: String, _ to: String, _ l: DeviceList) {
        let mine = to == account, old = store.card(from), before = store.messages(from).map(\.key), moved = !before.isEmpty
        store.atomically {
            if mine {
                store.deleteAll(from); store.unaccept(from); store.setRefused(from, false); store.setBlocked(from, false); store.forgetCard(from)
                if let old, own.cards[from] == nil { own.cards[from] = old }
                own.since[from] = now()
                save()
                return
            }
            let blocked = store.isBlocked(from) || store.isBlocked(to), ok = store.isAccepted(from) || store.isAccepted(to)
            store.moveChat(from, to)
            for k in before { store.markSeen("shown:\(to):\(Self.name(k))", now() + 40 * Engine.day) }
            if blocked { store.setBlocked(to, true); store.unaccept(to) } else if ok { store.setRefused(to, false); _ = store.accept(to) }
            var cards = store.listCards(to)
            if let old { merge([old], l, into: &cards) }
            store.dropList(from)
            store.putList(l, cards)
            nameDevices(l)
            if moved { store.add(Message(key: "\(to):\(Bytes.hex(Crypto.random(16)))", chat: to, sender: to, mine: false, kind: .joined, text: "", time: now(), status: .delivered, via: "")); store.markRead(to) }
        }
        release(to)
    }

    // MARK: The server

    /// What goes with the login.
    var login: JSON? { own.list.map { ["list": $0.json, "cards": cards.map(\.json)] } }

    func online(_ s: ServerClient) {
        server = s
        let last = store["lastOn"].flatMap(Int64.init) ?? now()
        if own.list == nil { s.tell(["t": "devs.get", "id": me.id]) } else {
            publish(); tellMerges(); dropStopped()
            if now() - last > 5 * Engine.day { askGap(last) }
        }
        store["lastOn"] = String(now())
    }
    func offline(_ s: ServerClient) { if server === s { server = nil; store["lastOn"] = String(now()) } }

    /// `devs` from the server.
    func handle(_ o: JSON) {
        let all = o["list"] as? [JSON] ?? []
        store.atomically {
            for x in all {
                // Before the list, which may already name the account that goes
                for m in (x["merges"] as? [JSON] ?? []).prefix(40) {
                    if let a = Merge.from(m["merge"] as? JSON) { take(a, nil) } else if let b = Merge.Stop.from(m["stop"] as? JSON) { take(nil, b) }
                }
                guard let l = DeviceList.kept(x["list"] as? JSON), news(l, x), let checked = DeviceList.from(l.json) else { continue }
                learn(checked, (x["cards"] as? [Any] ?? []).prefix(DeviceList.most + 1).compactMap { Card.from($0 as? JSON) })
            }
        }
        dropStopped(); carryOut()
        // An empty list says that this app understands devices
        if o.str("id") == me.id, all.isEmpty, own.list == nil, store["back"] != "1" { _ = sign([]) }
        changed()
    }
    /// Signatures cost the most, so what is known already is not checked again.
    private func news(_ l: DeviceList, _ x: JSON) -> Bool {
        guard let have = l.acct == account ? own.list : store.list(l.acct) else { return true }
        if l.isNewer(than: have) { return true }
        return l.n == have.n && (x["cards"] as? [JSON] ?? []).contains { c in
            guard let id = Card.kept(c)?.id, l.has(id) else { return false }
            return (card(id)?.ts ?? 0) < (c.int("ts") ?? 0)
        }
    }

    /// From time to time: renews my list, joins what is due and says again what a server did not take.
    public func tidy() {
        store.cleanDevices(now())
        // Before the lists of people I do not know leave no room for others
        if store.listCount > Self.most * 4 / 5 { store.oldLists(Self.most / 2).filter { !store.isPersonal($0) && $0 != account }.forEach(store.dropList) }
        carryOut()
        if let l = own.list, !isLinked, now() - l.ts > Self.renew { _ = sign(l.devices) }
        if isUntold, now() - toldAt > 600_000 { publish() }
    }

    // MARK: To the screens

    public struct Row: Identifiable, Equatable {
        public let id: String, name: String?, isFirst: Bool, isThis: Bool, since: Int64?
    }
    public var rows: [Row] {
        guard let l = own.list, !own.gone else { return [] }
        return ([l.acct] + active(l)).map { Row(id: $0, name: own.names[$0], isFirst: $0 == l.acct, isThis: $0 == me.id, since: own.since[$0]) }
    }
    /// Devices that were added, until the person closes the notice. It stays for at least a day.
    public var fresh: [(id: String, name: String?, canClose: Bool)] { own.new.sorted { $0.value < $1.value }.filter { isMe($0.key) }.map { ($0.key, own.names[$0.key], now() - $0.value > Engine.day) } }
    public func closeNotice() { own.new = own.new.filter { now() - $0.value <= Engine.day }; save(); changed() }
    /// The key of the account in letters. Only on the device that has it.
    public var recovery: String? { isLinked ? nil : Recovery.code(me.signSeed) }
}

public struct LinkProblem: Error { public let word: String }
