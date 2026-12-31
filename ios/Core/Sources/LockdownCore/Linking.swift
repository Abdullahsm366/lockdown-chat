import Foundation

/// The code by which two devices find each other on a server. It protects nothing by itself.
public struct LinkCode: Equatable {
    static let letters = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"
    public let code: String
    /// Only in a scanned code.
    public internal(set) var server: String?, use: LinkEnd.Use?, account: Data?

    static func random() -> LinkCode { LinkCode(code: String((0..<8).map { _ in letters.randomElement()! })) }
    /// In two halves, to read it out.
    public var spoken: String { "\(code.prefix(4))-\(code.suffix(4))" }
    /// For a QR code. The side that has the account names it, so that the other knows whom it talks to.
    func text(_ use: LinkEnd.Use, server: String, account: String?) -> String {
        "ldc-link:1?r=\(code)&s=\(server)&u=\(use.rawValue)" + (account.map { "&w=has&a=\($0)" } ?? "&w=new")
    }
    /// Typed or scanned. Nil if it is no such code.
    public static func from(_ text: String) -> LinkCode? {
        let t = text.trimmingCharacters(in: .whitespacesAndNewlines), head = "ldc-link:1?"
        guard t.hasPrefix(head) else {
            let c = String(t.uppercased(with: Locale(identifier: "en_US_POSIX")).filter { $0 != " " && $0 != "-" })
            return c.count == 8 && c.allSatisfy(letters.contains) ? LinkCode(code: c) : nil
        }
        var q: [String: String] = [:]
        for p in t.dropFirst(head.count).split(separator: "&") {
            let kv = p.split(separator: "=", maxSplits: 1).map(String.init)
            if kv.count == 2 { q[kv[0]] = kv[1] }
        }
        guard let r = q["r"], var c = LinkCode.from(r), let s = q["s"], Bytes.isHex(s, 64), let u = q["u"].flatMap(LinkEnd.Use.init) else { return nil }
        c.server = s; c.use = u
        if q["w"] == "has" {
            guard let a = q["a"], Bytes.isHex(a, 64) else { return nil }
            c.account = Bytes.unhex(a)
        }
        return c
    }
}

/// One attempt to link two devices, from the code to the list that names the new one. Call from one queue.
public final class Linking {
    public enum Step: String {
        /// Looking for the other device.
        case open
        /// New: shows six digits, and takes six unless a code was scanned. The other: takes six.
        case digits
        /// The one with the account shows its own six digits.
        case reply
        /// New: shows whose account it is, and asks.
        case confirm
        case saving, done, failed
    }
    /// What the one with the account hands over.
    struct Given { let list: DeviceList, cards: [Card], names: [String: String], merge: Merge? }
    /// What the account does. Each may refuse.
    struct Host {
        var name = "", label = "", devices = 0, chats = 0
        var card: () -> Card
        /// Puts the new device into the list. Asked again for one that is there already, it returns the same list.
        var add: (_ dev: DeviceList.Device, Card, _ merge: Merge?, _ label: String) throws -> Given
        /// Becomes a device of this account.
        var join: (Given, _ account: String, _ label: String) throws -> Void
    }

    public private(set) var step = Step.open
    /// Why it failed: a word of the server or of this app.
    public private(set) var why = ""
    /// Of the account, and of the other device. Only after both checks.
    public private(set) var name = "", label = "", devices = 0, chats = 0
    public private(set) var wrong = 0
    public let isNew: Bool, isShown: Bool, code: LinkCode
    public let use: LinkEnd.Use
    public var changed: () -> Void = {}
    /// The last call. `proved` is true when somebody got as far as the digits here and failed.
    var ended: (_ proved: Bool) -> Void = { _ in }
    private let me: Identity, server: String, end: LinkEnd, host: Host, now: () -> Int64
    private var send: ((JSON) -> Void)?
    private var account = "", ready = false, proved = false, keys: Data?, early: Data?, newId = Data()

    /// Without a `typed` code this side shows one.
    init(_ use: LinkEnd.Use, isNew: Bool, server: String, typed: LinkCode?, _ me: Identity, _ host: Host, now: @escaping () -> Int64) {
        self.use = use; self.isNew = isNew; self.server = server; self.me = me; self.host = host; self.now = now
        code = typed ?? .random(); isShown = typed == nil
        end = LinkEnd(use, server: server, isNew: isNew, me)
    }
    /// Why a scanned code cannot be used here, before anything is sent.
    static func problem(_ c: LinkCode, _ use: LinkEnd.Use, server: String) -> String? {
        if let s = c.server, s != server { return "link_other_server" }
        if let u = c.use, u != use { return "link_other_use" }
        return nil
    }
    public var qr: String { code.text(use, server: server, account: isNew ? nil : me.id) }
    public var digits: String? { end.digits }
    /// Whether the person has to type digits here now.
    public var asksDigits: Bool { step == .digits && !ready && end.needsDigits }

    /// The connection is ready.
    func begin(_ send: @escaping (JSON) -> Void) {
        self.send = send
        send(["t": "link.open", "r": code.code, "w": isNew ? "new" : "has"])
        changed()
    }
    public func stop() { fail("stopped") }
    /// The connection is gone.
    func lost(_ why: String) { send = nil; fail(why) }

    private func fail(_ w: String) {
        guard step != .done, step != .failed else { return }
        send?(["t": "link.end", "why": ["digits", "stopped"].contains(w) ? w : "failed"])
        finish(.failed, w)
    }
    private func finish(_ s: Step, _ w: String) {
        step = s; why = w; send = nil
        changed()
        ended(s == .failed && proved)
    }

    // MARK: Frames

    func handle(_ o: JSON) {
        guard step != .done, step != .failed else { return }
        switch o.str("t") {
        case "link.open":
            guard o.str("r") == code.code, o.bool("met"), isNew, end.step == .start else { return }
            tryTo { put(["c": try end.start(scanned: code.account).b64]) }
        case "link.end", "error":
            let w = o.str("why").isEmpty ? o.str("code") : o.str("why")
            send = nil
            fail(w.isEmpty || w == "done" ? "link_failed" : w)
        case "link":
            guard let f = o.str("data").unb64.flatMap(decode) else { return fail("link_failed") }
            tryTo { try take(f) }
            changed()
        default: break
        }
    }
    private func tryTo(_ block: () throws -> Void) { do { try block() } catch { fail("link_failed") } }
    private func put(_ o: JSON) { send?(["t": "link", "data": encode(o).b64]) }
    private func say(_ o: JSON) throws { put(["b": try end.seal(encode(o)).b64]) }
    private func bytes(_ f: JSON, _ k: String) throws -> Data {
        guard let d = f.str(k).unb64 else { throw LinkEnd.Fault() }
        return d
    }

    private func take(_ f: JSON) throws {
        if f["b"] != nil {
            let b = try bytes(f, "b")
            // The first one may come before the person has typed the digits here
            if isNew, step == .digits, !ready {
                guard keys != nil, early == nil else { throw LinkEnd.Fault() }
                early = b
                return
            }
            guard let s = decode(try end.open(b)) else { throw LinkEnd.Fault() }
            return isNew ? try heardFromAccount(s) : try heardFromNew(s)
        }
        if isNew {
            if f["k"] != nil {
                guard keys == nil, step == .digits else { throw LinkEnd.Fault() }
                keys = try bytes(f, "k")
                if !end.needsDigits { ready = true }
                return try openKeys()
            }
            let id = try bytes(f, "id"), v = try end.show(id, bytes(f, "r"))
            account = Bytes.hex(id); step = .digits
            return put(["e": v.e.b64, "id": v.id.b64, "r": v.r.b64])
        }
        if f["c"] != nil {
            let a = try end.choose(bytes(f, "c"))
            return put(["id": a.id.b64, "r": a.r.b64])
        }
        let v = LinkEnd.Reveal(e: try bytes(f, "e"), id: try bytes(f, "id"), r: try bytes(f, "r"))
        try end.check(v)
        newId = v.id; step = .digits; proved = true
    }

    /// Goes on once the keys are here and the digits are right, in whichever order.
    private func openKeys() throws {
        guard let k = keys, ready else { return }
        try end.take(k)
        if let e = early { early = nil; try take(["b": e.b64]) }
    }

    /// False if they are wrong. Three wrong entries end the attempt.
    @discardableResult
    public func type(_ digits: String) -> Bool {
        guard asksDigits else { return false }
        do {
            guard try end.typed(digits) else { wrong += 1; changed(); return false }
        } catch { fail("digits"); return false }
        ready = true
        tryTo {
            if isNew { return try openKeys() }
            put(["k": try end.keys().b64])
            try say(["name": host.name, "label": host.label, "more": host.devices, "chats": host.chats])
            step = .reply
        }
        changed()
        return true
    }

    /// The person on the new device says that this is the right account.
    public func agree() {
        guard isNew, step == .confirm else { return }
        step = .saving
        tryTo {
            let d = DeviceList.Device.consent(me, account, now())
            var o: JSON = ["card": host.card().json, "dev": d.json, "label": host.label]
            // Both carry the same time, so that a stopped merge can be told from a later linking
            if use == .merge { o["merge"] = ["from": me.id, "to": account, "ts": d.ts, "sigFrom": me.signature(Merge.text(me.id, account, d.ts))] as JSON }
            try say(o)
        }
        changed()
    }

    private func heardFromAccount(_ s: JSON) throws {
        if step == .digits, ready, s["name"] != nil {
            guard Card.validName(s.str("name")) else { throw LinkEnd.Fault() }
            name = s.str("name"); label = Self.plain(s.str("label")); step = .confirm
            devices = Int(min(max(s.int("more") ?? 0, 0), 99)); chats = Int(min(max(s.int("chats") ?? 0, 0), 1_000_000))
            return
        }
        guard step == .saving, let l = DeviceList.from(s["list"] as? JSON), l.acct == account, l.has(me.id) else { throw LinkEnd.Fault() }
        let m = Merge.from(s["merge"] as? JSON)
        if use == .merge { guard let m, m.from == me.id, m.to == account else { throw LinkEnd.Fault() } }
        let cards = (s["cards"] as? [Any] ?? []).prefix(DeviceList.most + 1).compactMap { Card.from($0 as? JSON) }.filter { l.has($0.id) }
        guard cards.contains(where: { $0.id == account }) else { throw LinkEnd.Fault() }
        var names: [String: String] = [:]
        for (id, n) in s["names"] as? [String: Any] ?? [:] where l.has(id) { if let n = n as? String { names[id] = Self.plain(n) } }
        try host.join(Given(list: l, cards: cards, names: names, merge: use == .merge ? m : nil), account, label)
        try say(["ok": true])
        finish(.done, "")
    }

    private func heardFromNew(_ s: JSON) throws {
        if step == .saving, s.bool("ok") {
            send?(["t": "link.end", "why": "done"])
            return finish(.done, "")
        }
        guard step == .reply, let c = Card.from(s["card"] as? JSON), let o = s["dev"] as? JSON else { throw LinkEnd.Fault() }
        let d = DeviceList.Device.from(o)
        guard d.id == Bytes.hex(newId), c.id == d.id, d.isValid(me.id), (use == .merge) == (s["merge"] != nil) else { throw LinkEnd.Fault() }
        var merge: Merge?
        if use == .merge {
            guard let m = s["merge"] as? JSON, m.str("from") == d.id, m.str("to") == me.id, m.int("ts") == d.ts else { throw LinkEnd.Fault() }
            merge = Merge.from(m.merging(["sigTo": me.signature(Merge.text(d.id, me.id, d.ts))]) { _, new in new })
            if merge == nil { throw LinkEnd.Fault() }
        }
        label = Self.plain(s.str("label"))
        let g = try host.add(d, c, merge, label)
        step = .saving; proved = false
        var out: JSON = ["list": g.list.json, "cards": g.cards.map(\.json), "names": g.names]
        if let m = g.merge { out["merge"] = m.json }
        try say(out)
    }

    /// A name that another device gives itself: one line, without anything invisible, at most 60 bytes.
    static func plain(_ s: String) -> String {
        var out = "", n = 0
        for c in s {
            if c.unicodeScalars.contains(where: { [.control, .format, .lineSeparator, .paragraphSeparator].contains($0.properties.generalCategory) }) { continue }
            n += c.utf8.count
            if n > 60 { break }
            out.append(c)
        }
        return out.trimmingCharacters(in: .whitespaces)
    }
}

/// After three attempts that came as far as the digits and failed, the device with the account waits, twice as long each time.
struct LinkPause {
    let store: Store
    private static let free = 3, first: Int64 = 600_000
    func until() -> Int64 { store["linkWait"].flatMap(Int64.init) ?? 0 }
    func failed(_ now: Int64) {
        let n = (store["linkFails"].flatMap(Int.init) ?? 0) + 1
        store["linkFails"] = String(n)
        if n >= Self.free { store["linkWait"] = String(now + (Self.first << Int64(min(n - Self.free, 10)))) }
    }
    func worked() { store["linkFails"] = nil; store["linkWait"] = nil }
}
