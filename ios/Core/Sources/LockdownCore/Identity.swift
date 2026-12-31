import Foundation

/// An encryption key and when it was replaced (zero for the current one).
public struct BoxKey: Codable {
    let seed: Data, created: Int64, retired: Int64
}

/// The owner's private keys. The first of `boxKeys` is current, the rest open late arrivals.
public final class Identity {
    let signSeed: Data
    private(set) var boxKeys: [BoxKey]
    public let signPub: Data
    public let id: String

    init(signSeed: Data, boxKeys: [BoxKey]) throws {
        self.signSeed = signSeed; self.boxKeys = boxKeys
        signPub = try Crypto.signPublic(signSeed)
        id = Bytes.hex(signPub)
    }
    public static func generate(now: Int64) throws -> Identity {
        try Identity(signSeed: Crypto.random(32), boxKeys: [BoxKey(seed: Crypto.random(32), created: now, retired: 0)])
    }

    private struct Saved: Codable { let sign: Data, box: [BoxKey] }
    /// Everything secret, for the Keychain only.
    public func export() -> Data { (try? JSONEncoder().encode(Saved(sign: signSeed, box: boxKeys))) ?? Data() }
    public convenience init(exported d: Data) throws {
        let s = try JSONDecoder().decode(Saved.self, from: d)
        try self.init(signSeed: s.sign, boxKeys: s.box)
    }

    public func card(_ name: String, _ ts: Int64) throws -> Card {
        guard Card.validName(name) else { throw CoreError.badName }
        let box = try Crypto.boxPublic(boxKeys[0].seed).b64
        return Card(signKey: signPub.b64, boxKey: box, name: name, ts: ts, sig: try Crypto.sign(signSeed, Card.signedText(box, ts, name)).b64)
    }

    func signature(_ text: String) -> String { (try? Crypto.sign(signSeed, text.data).b64) ?? "" }
    func authSignature(_ serverId: String, _ nonce: String) -> String { signature("LDC1-auth\n\(serverId)\n\(nonce)") }
    /// Names the certificate seen on this connection, so that the signature is of no use on another one.
    func authSignature(_ serverId: String, _ nonce: String, fp: String) -> String { signature("LDC1-auth-tls\n\(serverId)\n\(nonce)\n\(fp)") }
    func joinProof(_ code: String, _ nonce: String) -> String {
        Bytes.hex(Crypto.hmac(Self.normalize(code).data, "LDC1-join\n\(nonce)\n\(signPub.b64)".data))
    }
    /// Signed permission for a nearby phone to collect my mail from the server for me.
    func proxyGrant(_ courier: String, _ until: Int64) -> String { signature("LDC1-proxy\n\(courier)\n\(until)") }

    static func normalize(_ code: String) -> String {
        String(code.filter { $0 != "-" && !$0.isWhitespace }).uppercased(with: Locale(identifier: "en_US_POSIX"))
    }

    /// `now` is the phone's own clock, never a server's.
    /// Replaces the encryption key every 7 days and erases keys replaced over 30 days ago. True when the current one changed.
    public func rotate(_ now: Int64) -> Bool {
        let age = now - boxKeys[0].created
        // A key from the future was made while the phone's clock was wrong
        let due = age >= 7 * Engine.day || age < -Engine.day
        if due {
            let old = boxKeys[0]
            boxKeys = [BoxKey(seed: Crypto.random(32), created: now, retired: 0), BoxKey(seed: old.seed, created: old.created, retired: max(now, old.created))] + boxKeys.dropFirst()
        }
        // The one before the current stays in any case, because the clock may have been set back or ahead
        boxKeys = boxKeys.enumerated().filter { $0.offset < 2 || now - $0.element.retired < 30 * Engine.day }.map(\.element)
        return due
    }
    public var keyCount: Int { boxKeys.count }
}

public struct Card: Equatable {
    public let signKey: String, boxKey: String, name: String, ts: Int64, sig: String

    var signPub: Data? { signKey.unb64.flatMap { $0.count == 32 ? $0 : nil } }
    var boxPub: Data? { boxKey.unb64.flatMap { $0.count == Crypto.boxPublicSize ? $0 : nil } }
    public var id: String { signPub.map(Bytes.hex) ?? "" }

    var isValid: Bool {
        guard let pub = signPub, boxPub != nil, ts > 0, ts <= 1 << 53, Self.validName(name), let s = sig.unb64 else { return false }
        return Crypto.verify(pub, Self.signedText(boxKey, ts, name), s)
    }
    var json: JSON { ["signKey": signKey, "boxKey": boxKey, "name": name, "ts": ts, "sig": sig] }

    /// Nil unless the signature is right.
    static func from(_ o: JSON?) -> Card? {
        guard let o, let ts = o.int("ts") else { return nil }
        let c = Card(signKey: o.str("signKey"), boxKey: o.str("boxKey"), name: o.str("name"), ts: ts, sig: o.str("sig"))
        return c.isValid ? c : nil
    }

    static func signedText(_ box: String, _ ts: Int64, _ name: String) -> Data { "LDC1-card\n\(box)\n\(ts)\n\(name)".data }

    public static func validName(_ n: String) -> Bool {
        let u = n.unicodeScalars
        guard (1...40).contains(u.count), n.trimmingCharacters(in: .whitespacesAndNewlines).unicodeScalars.count == u.count else { return false }
        return !u.contains { [.control, .format].contains($0.properties.generalCategory) }
    }
}

/// The recipient's signed proof of arrival. It stops servers and phones from carrying the envelope. Key: to|from|id
public struct Ack {
    let key: String, sig: String

    /// Who says that it arrived.
    var signer: String { String(key.prefix(64)) }
    var envelopeKey: String { let p = key.split(separator: "|"); return p.count == 3 ? "\(p[1]):\(p[2])" : "" }
    var isValid: Bool {
        let p = key.split(separator: "|", omittingEmptySubsequences: false).map(String.init)
        guard p.count == 3, Bytes.isHex(p[0], 64), Bytes.isHex(p[1], 64), Bytes.isHex(p[2], 32), let to = Bytes.unhex(p[0]), let s = sig.unb64 else { return false }
        return Crypto.verify(to, "LDC1-ack\n\(key)".data, s)
    }
    static func of(_ me: Identity, _ e: Envelope) -> Ack {
        let k = "\(me.id)|\(e.senderId)|\(e.idHex)"
        return Ack(key: k, sig: me.signature("LDC1-ack\n\(k)"))
    }
}
