import CommonCrypto
import Foundation

/// The optional lock of the app: a number, and on top of it the face or fingerprint the phone knows.
/// It decides, and stores nothing by itself: `text` goes into the encrypted database after every change.
public struct AppLock: Equatable {
    public static let least = 6, delays = [0, 1, 5, 15]

    /// The number itself is never stored.
    public struct Secret: Codable, Equatable, Sendable { public let salt: Data, rounds: Int; let hash: Data }
    private struct Saved: Codable, Equatable { var secret: Secret, delay = 0, fails = 0, face: Data? = nil }

    private var saved: Saved?
    public private(set) var locked = false
    /// No number is accepted before this time.
    public private(set) var waitUntil = 0.0
    private var leftAt: Double?

    /// Every start of the app begins locked, and a wait begins again.
    public init(_ text: String?, now: Double) {
        guard let text else { return }
        // Damaged must never look like "no lock"
        saved = (try? JSONDecoder().decode(Saved.self, from: Data(text.utf8))) ?? Saved(secret: Secret(salt: Data(), rounds: 1, hash: Data()))
        locked = true
        waitUntil = now + Self.wait(saved!.fails)
    }

    public var text: String? { saved.flatMap { try? JSONEncoder().encode($0) }.map { String(decoding: $0, as: UTF8.self) } }
    public var isOn: Bool { saved != nil }
    public var usesFace: Bool { saved?.face != nil }
    /// Minutes away from the app before it locks.
    public var delay: Int { get { saved?.delay ?? 0 } set { saved?.delay = Self.delays.contains(newValue) ? newValue : 0 } }

    /// Goes on while the phone sleeps, and does not follow the date and time of the settings.
    public static func clock() -> Double { Double(clock_gettime_nsec_np(CLOCK_MONOTONIC_RAW)) / 1e9 }

    static func wait(_ fails: Int) -> Double { fails < 5 ? 0 : [30, 60, 300, 900, 3600][min(fails - 5, 4)] }

    /// Digits of any script as 0 to 9. Nil if it cannot be a number for the lock.
    public static func digits(_ s: String) -> String? {
        let d = s.compactMap(\.wholeNumberValue)
        return d.count == s.count && (least...64).contains(d.count) && d.allSatisfy { $0 < 10 } ? d.map(String.init).joined() : nil
    }

    /// Too easy to guess: one to three digits repeated, or counting up or down. The same rule as in the Android app.
    public static func isEasy(_ number: String) -> Bool {
        let d: [Int] = number.compactMap(\.wholeNumberValue)
        for n in 1...3 where d.indices.allSatisfy({ (i: Int) -> Bool in d[i] == d[i % n] }) { return true }
        for step in [1, 9] where d.indices.dropFirst().allSatisfy({ (i: Int) -> Bool in (d[i] - d[i - 1] + 10) % 10 == step }) { return true }
        return false
    }

    // MARK: The number

    /// Slow on purpose.
    public static func secret(_ number: String, salt: Data = Crypto.random(16), rounds: Int = 600_000) -> Secret {
        let word = Array((digits(number) ?? "").utf8).map { Int8(bitPattern: $0) }
        var out = [UInt8](repeating: 0, count: 32)
        let r = CCKeyDerivationPBKDF(CCPBKDFAlgorithm(kCCPBKDF2), word, word.count, Array(salt), salt.count, CCPseudoRandomAlgorithm(kCCPRFHmacAlgSHA256), UInt32(rounds), &out, out.count)
        // An empty hash opens nothing
        return Secret(salt: salt, rounds: rounds, hash: r == Int32(kCCSuccess) ? Data(out) : Data())
    }

    public mutating func turnOn(_ s: Secret) {
        guard s.hash.count == 32 else { return }
        if saved == nil { saved = Saved(secret: s) } else { saved!.secret = s }
    }
    public mutating func turnOff() { self = AppLock(nil, now: 0) }

    /// Counts the try before it is checked, so closing the app in between does not save it. Nil during a wait.
    public mutating func attempt(_ now: Double) -> Secret? {
        guard saved != nil, now >= waitUntil else { return nil }
        saved!.fails += 1
        waitUntil = now + Self.wait(saved!.fails)
        return saved!.secret
    }
    /// - Parameter face: a new value if the phone knows other faces or fingers now. With the number they are accepted.
    public mutating func answer(_ s: Secret, face: () -> Data? = { nil }) -> Bool {
        guard let x = saved?.secret.hash, x.count == 32, s.hash.count == 32, zip(x, s.hash).reduce(0, { $0 | ($1.0 ^ $1.1) }) == 0 else { return false }
        saved!.fails = 0; waitUntil = 0; locked = false
        if usesFace, let f = face() { saved!.face = f }
        return true
    }

    // MARK: Face or fingerprint

    public mutating func setFace(_ state: Data?) { saved?.face = state }
    public mutating func open(face state: Data?) -> Bool {
        guard let state, saved?.face == state else { return false }
        locked = false
        return true
    }

    // MARK: Leaving and coming back

    public mutating func leave(_ now: Double) {
        guard isOn, !locked else { return }
        if delay == 0 { locked = true } else if leftAt == nil { leftAt = now }
    }
    public mutating func back(_ now: Double) {
        if let l = leftAt, isOn, now - l >= Double(delay * 60) || now < l { locked = true }
        leftAt = nil
    }
}
