import CryptoKit
import Foundation

/// A thin wrapper over Apple's CryptoKit. No hand-written algorithms here.
public enum Crypto {
    static let encSize = 1120
    static let boxPublicSize = 1216
    static let tag = 16

    public static func random(_ n: Int) -> Data {
        var g = SystemRandomNumberGenerator()
        return Data((0..<n).map { _ in UInt8.random(in: 0...255, using: &g) })
    }
    public static func sha256(_ parts: Data...) -> Data {
        var h = SHA256()
        parts.forEach { h.update(data: $0) }
        return Data(h.finalize())
    }
    static func hmac(_ key: Data, _ data: Data) -> Data {
        Data(HMAC<SHA256>.authenticationCode(for: data, using: SymmetricKey(data: key)))
    }

    static func signPublic(_ seed: Data) throws -> Data { try Curve25519.Signing.PrivateKey(rawRepresentation: seed).publicKey.rawRepresentation }
    static func sign(_ seed: Data, _ data: Data) throws -> Data { try Curve25519.Signing.PrivateKey(rawRepresentation: seed).signature(for: data) }
    static func verify(_ pub: Data, _ data: Data, _ sig: Data) -> Bool {
        guard pub.count == 32, sig.count == 64, let key = try? Curve25519.Signing.PublicKey(rawRepresentation: pub) else { return false }
        return key.isValidSignature(sig, for: data)
    }

    // MARK: Seal and open: HPKE (RFC 9180) with post-quantum X-Wing. The only place to change if the algorithm changes.

    private static let suite = HPKE.Ciphersuite.XWingMLKEM768X25519_SHA256_AES_GCM_256
    private static func boxKey(_ seed: Data) throws -> XWingMLKEM768X25519.PrivateKey { try .init(seedRepresentation: seed, publicKey: nil) }

    static func boxPublic(_ seed: Data) throws -> Data { try boxKey(seed).publicKey.rawRepresentation }

    /// enc || ciphertext
    static func seal(to pub: Data, info: Data, aad: Data, _ plain: Data) throws -> Data {
        var sender = try HPKE.Sender(recipientKey: XWingMLKEM768X25519.PublicKey(rawRepresentation: pub), ciphersuite: suite, info: info)
        let sealed = try sender.seal(plain, authenticating: aad)
        return sender.encapsulatedKey + sealed
    }

    static func open(_ seed: Data, info: Data, aad: Data, _ sealed: Data) -> Data? {
        guard sealed.count >= encSize + tag, let key = try? boxKey(seed),
              var r = try? HPKE.Recipient(privateKey: key, ciphersuite: suite, info: info, encapsulatedKey: sealed.part(0, encSize)) else { return nil }
        return try? r.open(sealed.part(encSize, sealed.count), authenticating: aad)
    }

    // MARK: Files

    /// Zero nonce, as the protocol says: call only with a fresh key for each file.
    static func sealFile(_ key: Data, _ plain: Data) throws -> Data {
        let box = try ChaChaPoly.seal(plain, using: SymmetricKey(data: key), nonce: ChaChaPoly.Nonce(data: Data(count: 12)))
        return box.ciphertext + box.tag
    }
    static func openFile(_ key: Data, _ sealed: Data) -> Data? {
        guard sealed.count >= tag, let box = try? ChaChaPoly.SealedBox(combined: Data(count: 12) + sealed) else { return nil }
        return try? ChaChaPoly.open(box, using: SymmetricKey(data: key))
    }

    public static func safetyNumber(_ a: Data, _ b: Data) -> String {
        let aFirst = Bytes.hex(a) <= Bytes.hex(b)
        let h = sha256("LDC1-safety".data, aFirst ? a : b, aFirst ? b : a)
        return (0..<6).map { i in
            let s = String(Bytes.read(h, i * 4, 4) % 100_000)
            return String(repeating: "0", count: 5 - s.count) + s
        }.joined(separator: " ")
    }
}
