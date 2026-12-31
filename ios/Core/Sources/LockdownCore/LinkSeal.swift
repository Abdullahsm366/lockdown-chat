import CryptoKit
import Foundation

/// Seals a direct link between two phones. The side that called sends a fresh X-Wing key, the other answers with HPKE,
/// and both take one key for each direction from it. See "Sealing the link" in the direct protocol.
struct LinkSeal {
    static let keySize = Crypto.boxPublicSize, answerSize = Crypto.encSize
    /// What both sides saw. The proof of identity signs it, so nobody can stand in the middle.
    let channel: Data
    let writes: Data, reads: Data
    private var sent: UInt64 = 0, received: UInt64 = 0

    private init(_ export: (Data) throws -> SymmetricKey, info: Data, key: Data, answer: Data, called: Bool) throws {
        channel = Crypto.sha256(info, key, answer)
        let caller = try export("caller".data + channel), host = try export("host".data + channel)
        writes = (called ? host : caller).withUnsafeBytes { Data($0) }
        reads = (called ? caller : host).withUnsafeBytes { Data($0) }
    }

    private static func info(_ caller: Data, _ host: Data) -> Data { "LDS1-seal".data + caller + host }

    /// The side that was called. The answer goes back in the open.
    static func answer(_ key: Data, callerHello: Data, hostHello: Data) throws -> (LinkSeal, Data) {
        let info = info(callerHello, hostHello)
        let s = try HPKE.Sender(recipientKey: XWingMLKEM768X25519.PublicKey(rawRepresentation: key), ciphersuite: Crypto.suite, info: info), enc = s.encapsulatedKey
        return (try LinkSeal({ try s.exportSecret(context: $0, outputByteCount: 32) }, info: info, key: key, answer: enc, called: true), enc)
    }
    /// The side that called, with the seed of the key it sent.
    static func opened(_ seed: Data, _ answer: Data, callerHello: Data, hostHello: Data) throws -> LinkSeal {
        let info = info(callerHello, hostHello)
        let r = try HPKE.Recipient(privateKey: Crypto.boxKey(seed), ciphersuite: Crypto.suite, info: info, encapsulatedKey: answer)
        return try LinkSeal({ try r.exportSecret(context: $0, outputByteCount: 32) }, info: info, key: Crypto.boxPublic(seed), answer: answer, called: false)
    }

    private static func nonce(_ n: UInt64) throws -> AES.GCM.Nonce { try .init(data: Data(count: 4) + withUnsafeBytes(of: n.bigEndian) { Data($0) }) }
    static func header(_ size: Int) -> Data { Data([PhoneLan.Kind.sealed]) + PhoneLan.bytes(UInt32(size)) }

    /// A whole record of kind 10.
    mutating func seal(_ kind: UInt8, _ content: Data) throws -> Data {
        let head = Self.header(1 + content.count + Crypto.tag)
        let box = try AES.GCM.seal(Data([kind]) + content, using: SymmetricKey(data: writes), nonce: Self.nonce(sent), authenticating: head)
        sent += 1
        return head + box.ciphertext + box.tag
    }
    /// The kind and content of the next record. Nil ends the link: it was changed, lost or repeated.
    mutating func open(_ body: Data) -> (UInt8, Data)? {
        guard body.count > Crypto.tag, let n = try? Self.nonce(received),
              let box = try? AES.GCM.SealedBox(nonce: n, ciphertext: body.part(0, body.count - Crypto.tag), tag: body.part(body.count - Crypto.tag, body.count)),
              let plain = try? AES.GCM.open(box, using: SymmetricKey(data: reads), authenticating: Self.header(body.count)) else { return nil }
        received += 1
        return (plain[plain.startIndex], plain.part(1, plain.count))
    }
}
