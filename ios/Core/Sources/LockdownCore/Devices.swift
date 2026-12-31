import CryptoKit
import Foundation

/// The key of the account in letters, to bring it back on another device. Whoever has it is this person.
public enum Recovery {
    /// The account of this code, with a new key for messages. Nil if the code has a typing error.
    public static func identity(_ code: String, now: Int64) throws -> Identity? {
        try key(code).map { try Identity(signSeed: $0, boxKeys: [BoxKey(seed: Crypto.random(32), created: now, retired: 0)]) }
    }
    private static let letters = Array("ABCDEFGHJKMNPQRSTVWXYZ0123456789".utf8)
    private static func sum(_ key: Data) -> Data { Crypto.sha256("LDC1-recovery\n".data, key).part(0, 3) }

    /// 56 letters in groups of four.
    static func code(_ key: Data) -> String {
        var out = "", bits = 0, held = 0
        for b in key + sum(key) {
            held = (held << 8) | Int(b); bits += 8
            while bits >= 5 { bits -= 5; out.unicodeScalars.append(Unicode.Scalar(letters[(held >> bits) & 31])) }
            held &= (1 << bits) - 1
        }
        return stride(from: 0, to: out.count, by: 4).map { String(out.dropFirst($0).prefix(4)) }.joined(separator: "-")
    }
    /// Nil if it has a typing error. Spaces, dashes and small letters do not matter.
    static func key(_ code: String) -> Data? {
        var raw = Data(), bits = 0, held = 0, n = 0
        for u in code.uppercased(with: Locale(identifier: "en_US_POSIX")).utf8 {
            let c: UInt8 = u == 79 ? 48 : u == 73 || u == 76 ? 49 : u
            guard let v = letters.firstIndex(of: c) else { continue }
            n += 1; held = (held << 5) | v; bits += 5
            if bits >= 8 { bits -= 8; raw.append(UInt8((held >> bits) & 255)) }
            held &= (1 << bits) - 1
            if n > 56 { return nil }
        }
        guard n == 56, raw.count == 35, sum(raw.part(0, 32)) == raw.part(32, 35) else { return nil }
        return raw.part(0, 32)
    }
}

/// The other devices of an account, signed by its first device. Each of them signed that it agrees.
public struct DeviceList: Equatable {
    static let most = 4
    public struct Device: Equatable {
        public let id: String, ts: Int64
        let sig: String
        static func text(_ acct: String, _ id: String, _ ts: Int64) -> String { "LDC1-dev-in\n\(acct)\n\(id)\n\(ts)" }
        /// What a device signs to become part of an account.
        static func consent(_ me: Identity, _ acct: String, _ ts: Int64) -> Device { Device(id: me.id, ts: ts, sig: me.signature(text(acct, me.id, ts))) }
        var json: JSON { ["id": id, "ts": ts, "sig": sig] }
        static func from(_ o: JSON) -> Device { Device(id: o.str("id"), ts: o.int("ts") ?? 0, sig: o.str("sig")) }
        func isValid(_ acct: String) -> Bool { goodTime(ts) && signedBy(id, Self.text(acct, id, ts), sig) }
    }
    public let acct: String, n: Int64, ts: Int64
    /// Reserved for a recovery key on paper.
    let rk: String
    public let devices: [Device]
    let sig: String

    var text: String { Self.text(acct, n, ts, rk, devices) }
    /// It does not depend on the order in which the devices came.
    private static func text(_ acct: String, _ n: Int64, _ ts: Int64, _ rk: String, _ d: [Device]) -> String {
        "LDC1-devs\n\(acct)\n\(n)\n\(ts)\n\(rk)\n" + d.sorted { $0.id < $1.id }.map { "\($0.id),\($0.ts)\n" }.joined()
    }
    static func signed(_ me: Identity, n: Int64, ts: Int64, _ d: [Device]) -> DeviceList {
        DeviceList(acct: me.id, n: n, ts: ts, rk: "", devices: d, sig: me.signature(text(me.id, n, ts, "", d)))
    }
    var json: JSON { ["acct": acct, "n": n, "ts": ts, "rk": rk, "devs": devices.map(\.json), "sig": sig] }

    /// The form is checked first and the signatures last, because they cost the most.
    static func from(_ o: JSON?) -> DeviceList? {
        guard let o, let d = o["devs"] as? [Any], d.count <= most, let n = o.int("n"), let ts = o.int("ts") else { return nil }
        let l = DeviceList(acct: o.str("acct"), n: n, ts: ts, rk: o.str("rk"), devices: d.compactMap { ($0 as? JSON).map(Device.from) }, sig: o.str("sig"))
        guard l.devices.count == d.count, Bytes.isHex(l.acct, 64), (1...1 << 53).contains(n), goodTime(ts), l.rk.isEmpty || Bytes.isHex(l.rk, 64),
              l.devices.allSatisfy({ Bytes.isHex($0.id, 64) }), Set(l.devices.map(\.id) + [l.acct]).count == d.count + 1,
              signedBy(l.acct, l.text, l.sig), l.devices.allSatisfy({ $0.isValid(l.acct) }) else { return nil }
        return l
    }
    public func has(_ id: String) -> Bool { id == acct || devices.contains { $0.id == id } }
    /// Whether this one takes the place of `old`. A changed recovery key does not count, because nothing here can check it yet.
    func isNewer(than old: DeviceList?) -> Bool {
        guard let old else { return true }
        guard acct == old.acct, old.rk.isEmpty || rk == old.rk else { return false }
        if n != old.n { return n > old.n }
        if ts != old.ts { return ts > old.ts }
        return Bytes.hex(Crypto.sha256(text.data)) < Bytes.hex(Crypto.sha256(old.text.data))
    }
}

private func goodTime(_ t: Int64) -> Bool { t > 0 && t <= 1 << 53 }
private func signedBy(_ id: String, _ text: String, _ sig: String) -> Bool {
    guard Bytes.isHex(id, 64), let pub = Bytes.unhex(id), let s = sig.unb64 else { return false }
    return Crypto.verify(pub, text.data, s)
}

/// One account becomes a device of another. Both signed it, and it counts 72 hours after it was first seen.
public struct Merge: Equatable {
    public let from: String, to: String, ts: Int64
    var sigFrom = "", sigTo = ""
    static func text(_ from: String, _ to: String, _ ts: Int64) -> String { "LDC1-merge\n\(from)\n\(to)\n\(ts)" }
    var json: JSON { ["from": from, "to": to, "ts": ts, "sigFrom": sigFrom, "sigTo": sigTo] }
    static func from(_ o: JSON?) -> Merge? {
        guard let o, let ts = o.int("ts"), goodTime(ts) else { return nil }
        let m = Merge(from: o.str("from"), to: o.str("to"), ts: ts, sigFrom: o.str("sigFrom"), sigTo: o.str("sigTo")), text = text(m.from, m.to, ts)
        return m.from != m.to && signedBy(m.from, text, m.sigFrom) && signedBy(m.to, text, m.sigTo) ? m : nil
    }

    /// Either of the two takes it back.
    struct Stop: Equatable {
        let from: String, to: String, ts: Int64, by: String, sig: String
        static func text(_ from: String, _ to: String, _ ts: Int64) -> String { "LDC1-merge-stop\n\(from)\n\(to)\n\(ts)" }
        var json: JSON { ["from": from, "to": to, "ts": ts, "by": by, "sig": sig] }
        static func from(_ o: JSON?) -> Stop? {
            guard let o, let ts = o.int("ts"), goodTime(ts) else { return nil }
            let s = Stop(from: o.str("from"), to: o.str("to"), ts: ts, by: o.str("by"), sig: o.str("sig"))
            return s.from != s.to && [s.from, s.to].contains(s.by) && Bytes.isHex(s.from, 64) && Bytes.isHex(s.to, 64) && signedBy(s.by, text(s.from, s.to, ts), s.sig) ? s : nil
        }
        func stops(_ m: Merge) -> Bool { from == m.from && to == m.to && ts == m.ts }
    }
    func stopped(by me: Identity) -> Stop { Stop(from: from, to: to, ts: ts, by: me.id, sig: me.signature(Stop.text(from, to, ts))) }
}

/// One side of linking two devices. N is the new one and P the one with the account. Each step is taken once and in order,
/// and any fault ends it.
public final class LinkEnd {
    public enum Use: String { case link, merge, move }
    enum Step: Int { case dead, start, committed, chosen, shown, proved, open }
    struct Fault: Error {}
    struct Reveal { let e: Data, id: Data, r: Data }

    let use: Use, server: String, isNew: Bool
    private let me: Identity
    private(set) var step = Step.start
    private var seed: Data?, wanted: Data?, commit = Data(), idP = Data(), rP = Data(), reveal: Reveal?
    private(set) var transcript = Data()
    private var tries = 0, writes: SymmetricKey?, reads: SymmetricKey?, sent: UInt64 = 0, received: UInt64 = 0

    init(_ use: Use, server: String, isNew: Bool, _ me: Identity) { self.use = use; self.server = server; self.isNew = isNew; self.me = me }

    /// Each part comes after its length, so no two different lists give the same bytes.
    private static func hash(_ label: String, _ parts: Data...) -> Data { Crypto.sha256(parts.reduce(label.data) { $0 + Bytes.u32(Int64($1.count)) + $1 }) }
    private func fail() -> Fault { step = .dead; seed = nil; writes = nil; reads = nil; return Fault() }
    private func at(_ new: Bool, _ s: Step) throws { if isNew != new || step != s { throw fail() } }
    private func commitment(_ v: Reveal) -> Data { Self.hash("LDC1-link-1", use.rawValue.data, server.data, v.e, v.id, v.r) }
    private func show(_ v: Reveal) {
        transcript = Self.hash("LDC1-link-2", use.rawValue.data, server.data, commit, idP, rP, v.e, v.id, v.r)
        reveal = v; step = .shown
    }

    /// First, from N. `scanned` is the account in a code that P showed.
    func start(scanned: Data?, seed s: Data = Crypto.random(32), r: Data = Crypto.random(32)) throws -> Data {
        try at(true, .start)
        guard scanned.map({ $0.count == 32 }) ?? true, let e = try? Crypto.boxPublic(s) else { throw fail() }
        wanted = scanned; seed = s
        let v = Reveal(e: e, id: me.signPub, r: r)
        reveal = v; commit = commitment(v); step = .committed
        return commit
    }
    /// Second, from P.
    func choose(_ c: Data, r: Data = Crypto.random(32)) throws -> (id: Data, r: Data) {
        try at(false, .start)
        guard c.count == 32 else { throw fail() }
        commit = c; idP = me.signPub; rP = r; step = .chosen
        return (idP, rP)
    }
    /// Third, from N.
    func show(_ id: Data, _ r: Data) throws -> Reveal {
        try at(true, .committed)
        guard id.count == 32, r.count == 32, wanted == nil || wanted == id, let v = reveal, id != v.id else { throw fail() }
        idP = id; rP = r
        show(v)
        return v
    }
    /// P reads the third.
    func check(_ v: Reveal) throws {
        try at(false, .chosen)
        guard v.e.count == Crypto.boxPublicSize, v.id.count == 32, v.r.count == 32, v.id != idP, commitment(v) == commit else { throw fail() }
        show(v)
    }

    private func digits(forP: Bool) -> String {
        let n = Self.hash(forP ? "LDC1-link-sas" : "LDC1-link-sas2", transcript).prefix(8).reduce(UInt64(0)) { ($0 << 8) | UInt64($1) } % 1_000_000
        return String(repeating: "0", count: 6 - String(n).count) + String(n)
    }
    /// What this side shows, to be typed on the other. P shows its own only after its check.
    var digits: String? {
        if isNew { return step == .shown ? digits(forP: true) : nil }
        return step.rawValue >= Step.proved.rawValue ? digits(forP: false) : nil
    }
    /// A scanned code already named P, and then nothing is typed on N.
    var needsDigits: Bool { !isNew || wanted == nil }
    /// Three wrong entries end the attempt.
    func typed(_ s: String) throws -> Bool {
        guard step == .shown else { throw fail() }
        if s.compactMap(\.wholeNumberValue).map(String.init).joined() == digits(forP: !isNew) { step = .proved; return true }
        tries += 1
        if tries >= 3 { throw fail() }
        return false
    }

    private static let info = "LDC2-link".data
    private func text(_ kP: Data, _ kN: Data) -> String { "LDC1-link\n" + Bytes.hex(Self.hash("", transcript, kP, kN)) }
    /// The keys of the channel, from P.
    func keys() throws -> Data {
        try at(false, .proved)
        let kP = Crypto.random(32), kN = Crypto.random(32)
        guard let e = reveal?.e, let m = try? Crypto.seal(to: e, info: Self.info, aad: transcript, encode(["kP": kP.b64, "kN": kN.b64, "sig": me.signature(text(kP, kN))])) else { throw fail() }
        open(kP, kN)
        return m
    }
    func take(_ m: Data) throws {
        if isNew, step == .shown, wanted != nil { step = .proved }
        try at(true, .proved)
        guard let seed, let o = decode(Crypto.open(seed, info: Self.info, aad: transcript, m)), let kP = o.str("kP").unb64, let kN = o.str("kN").unb64, kP.count == 32, kN.count == 32,
              signedBy(Bytes.hex(idP), text(kP, kN), o.str("sig")) else { throw fail() }
        open(kN, kP)
    }
    private func open(_ mine: Data, _ theirs: Data) { writes = SymmetricKey(data: mine); reads = SymmetricKey(data: theirs); seed = nil; step = .open }

    private static func nonce(_ n: UInt64) throws -> AES.GCM.Nonce { try .init(data: Data(count: 4) + Bytes.u64(Int64(n))) }
    /// The rest: the account, the consent and the list. The counter travels in front.
    func seal(_ plain: Data) throws -> Data {
        guard step == .open, let writes, let b = try? AES.GCM.seal(plain, using: writes, nonce: Self.nonce(sent), authenticating: transcript) else { throw fail() }
        sent += 1
        return Bytes.u64(Int64(sent - 1)) + b.ciphertext + b.tag
    }
    func open(_ m: Data) throws -> Data {
        guard step == .open, let reads, m.count >= 24, m.part(0, 8) == Bytes.u64(Int64(received)), let n = try? Self.nonce(received),
              let b = try? AES.GCM.SealedBox(nonce: n, ciphertext: m.part(8, m.count - 16), tag: m.part(m.count - 16, m.count)),
              let plain = try? AES.GCM.open(b, using: reads, authenticating: transcript) else { throw fail() }
        received += 1
        return plain
    }
}
