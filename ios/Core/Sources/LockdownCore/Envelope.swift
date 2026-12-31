import Foundation

/// An LDC2 envelope. The original bytes are always the reference, relayed exactly as received.
public struct Envelope {
    public let bytes: Data

    static let privateType = 1, receipt = 2, room = 3
    static let header = 101, sig = 64, max = 98304
    static let maxPlain = max - header - sig - Crypto.encSize - Crypto.tag
    private static let info = "LDC2-msg".data
    private static let magic = "LDC2".data

    var type: Int { Int(bytes[4]) }
    var messageId: Data { bytes.part(5, 21) }
    var sender: Data { bytes.part(21, 53) }
    var recipient: Data { bytes.part(53, 85) }
    var createdMs: Int64 { Bytes.read(bytes, 85, 8) }
    var ttlSeconds: Int64 { Bytes.read(bytes, 93, 4) }
    private var body: Data { bytes.part(Self.header, bytes.count - Self.sig) }

    var idHex: String { Bytes.hex(messageId) }
    var senderId: String { Bytes.hex(sender) }
    var recipientId: String { Bytes.hex(recipient) }
    /// Deduplication key from the protocol: (sender, id).
    public var key: String { "\(senderId):\(idHex)" }

    private init(_ b: Data) { bytes = b }

    /// The plaintext, or nil if it is not mine or is damaged.
    func plaintext(_ me: Identity) -> Data? {
        if type == Self.room { return body }
        guard recipient == me.signPub else { return nil }
        let head = bytes.part(0, Self.header), b = body
        for k in me.boxKeys { if let p = Crypto.open(k.seed, info: Self.info, aad: head, b) { return p } }
        return nil
    }

    /// Deduplication key from raw bytes, unverified. For sync only.
    static func keyOf(_ b: Data) -> String? { b.count < header ? nil : Bytes.hex(b.part(21, 53)) + ":" + Bytes.hex(b.part(5, 21)) }

    /// From our own store, after `parse` verified it earlier.
    static func stored(_ b: Data) -> Envelope? { b.count > header + sig ? Envelope(Data(b)) : nil }

    /// Checks the shape, then the signature. Never returns an unauthenticated envelope.
    static func parse(_ raw: Data) -> Envelope? {
        let b = Data(raw)
        guard b.count > header + sig, b.count <= max, b.part(0, 4) == magic else { return nil }
        let e = Envelope(b)
        guard (privateType...room).contains(e.type), Bytes.read(b, 97, 4) == Int64(b.count - header - sig), e.ttlSeconds != 0, e.createdMs >= 0 else { return nil }
        guard (e.type == room) == e.recipient.allSatisfy({ $0 == 0 }) else { return nil }
        if e.type != room && e.body.count < Crypto.encSize + Crypto.tag + 1 { return nil }
        return Crypto.verify(e.sender, b.part(0, b.count - sig), b.part(b.count - sig, b.count)) ? e : nil
    }

    static func make(_ type: Int, from me: Identity, to card: Card?, _ plain: Data, now: Int64, ttl: Int64, id: Data = Crypto.random(16)) throws -> Envelope {
        guard !plain.isEmpty, plain.count <= maxPlain else { throw CoreError.badSize }
        var head = magic
        head.append(UInt8(type)); head.append(id); head.append(me.signPub)
        var pub: Data?
        if type == room { head.append(Data(count: 32)) } else {
            guard let c = card, let s = c.signPub, let p = c.boxPub else { throw CoreError.badCard }
            head.append(s); pub = p
        }
        head.append(Bytes.u64(now)); head.append(Bytes.u32(ttl))
        head.append(Bytes.u32(Int64(plain.count + (pub == nil ? 0 : Crypto.encSize + Crypto.tag))))
        var all = head
        all.append(try pub.map { try Crypto.seal(to: $0, info: info, aad: head, plain) } ?? plain)
        all.append(try Crypto.sign(me.signSeed, all))
        return Envelope(all)
    }
}

public enum CoreError: Error { case badSize, badCard, badName, database(String, Int32 = 0), keychain(Int32) }
