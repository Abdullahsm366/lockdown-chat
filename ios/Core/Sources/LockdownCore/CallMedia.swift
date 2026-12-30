import CryptoKit
import Foundation

/// What a call carries now. Each level includes those before it.
public enum Level: Int, Comparable, CaseIterable {
    case chat, voice, video
    public static func < (a: Level, b: Level) -> Bool { a.rawValue < b.rawValue }
    var wire: String { String(describing: self) }
    static func of(_ s: String) -> Level? { allCases.first { $0.wire == s } }
}

/// The kinds of frames in live traffic.
enum Live {
    static let signal: UInt8 = 0, audio: UInt8 = 1, video: UInt8 = 2, report: UInt8 = 3
    static func header(_ kind: UInt8, _ seq: Int64) -> Data { Data([kind]) + Bytes.u64(seq) }
    static func nonce(_ header: Data) throws -> AES.GCM.Nonce { try AES.GCM.Nonce(data: Data([header[header.startIndex], 0, 0, 0]) + header.dropFirst()) }
}

/// Encrypts the frames one side sends. See PROTOCOL.md, "What a call contains".
final class FrameSealer {
    private let key: SymmetricKey
    private var next = [Int64](repeating: 0, count: 4)
    init(_ key: Data) { self.key = SymmetricKey(data: key) }

    func seal(_ kind: UInt8, _ timeMs: Int64, _ payload: Data) -> Data {
        let head = Live.header(kind, next[Int(kind)])
        next[Int(kind)] += 1
        guard let box = try? AES.GCM.seal(Bytes.u32(timeMs) + payload, using: key, nonce: Live.nonce(head), authenticating: head) else { return Data() }
        return head + box.ciphertext + box.tag
    }
}

struct MediaFrame { let kind: UInt8, seq: Int64, timeMs: Int64, payload: Data }

/// Opens the other side's frames. Refuses damaged, repeated and very old ones.
final class FrameOpener {
    private static let window: Int64 = 1024, last: Int64 = 1 << 40
    private let key: SymmetricKey
    private var seen = [Set<Int64>](repeating: [], count: 4)
    private var top = [Int64](repeating: -1, count: 4)
    init(_ key: Data) { self.key = SymmetricKey(data: key) }

    func open(_ raw: Data) -> MediaFrame? {
        let data = Data(raw)
        guard data.count >= 9 + 4 + 16, (Live.audio...Live.report).contains(data[0]) else { return nil }
        let k = Int(data[0]), seq = Bytes.read(data, 1, 8), head = data.part(0, 9)
        guard seq >= 0, seq < Self.last, seq > top[k] - Self.window, !seen[k].contains(seq) else { return nil }
        guard let nonce = try? Live.nonce(head),
              let box = try? AES.GCM.SealedBox(nonce: nonce, ciphertext: data.part(9, data.count - 16), tag: data.part(data.count - 16, data.count)),
              let plain = try? AES.GCM.open(box, using: key, authenticating: head) else { return nil }
        seen[k].insert(seq)
        if seq > top[k] {
            top[k] = seq
            if seen[k].count > 2 * Int(Self.window) { seen[k] = seen[k].filter { $0 > seq - Self.window } }
        }
        return MediaFrame(kind: data[0], seq: seq, timeMs: Bytes.read(plain, 0, 4), payload: plain.part(4, plain.count))
    }
}

/// Splits an encoded picture so each part fits in one live frame.
enum PictureParts {
    static let maxPart = 15 * 1024
    static func split(_ number: Int64, _ picture: Data) -> [Data]? {
        let n = (picture.count + maxPart - 1) / maxPart
        guard (1...255).contains(n) else { return nil }
        return (0..<n).map { i in
            let head = Bytes.u32(number) + Data([UInt8(i), UInt8(n)])
            return head + picture.part(i * maxPart, min((i + 1) * maxPart, picture.count))
        }
    }
}

/// Rebuilds pictures. A lost part or picture breaks those that follow it, so nothing more is
/// returned until a whole picture (one that decodes by itself) arrives, and `needKey` is set.
final class PictureJoiner {
    private var number: Int64 = -1, last: Int64 = -1
    private var parts: [Data?] = []
    private(set) var needKey = true

    /// The decoder lost its state, for example because the screen was closed.
    func restart() { needKey = true }

    func add(_ p: Data) -> Data? {
        guard p.count >= 7 else { return nil }
        let n = Bytes.read(p, 0, 4), i = Int(Bytes.read(p, 4, 1)), count = Int(Bytes.read(p, 5, 1))
        guard i < count, n >= number, n > last else { return nil }
        if n > number { number = n; parts = Array(repeating: nil, count: count) }
        guard parts.count == count else { return nil }
        parts[i] = p.part(6, p.count)
        let all = parts.compactMap { $0 }
        guard all.count == count else { return nil }
        let picture = all.reduce(into: Data()) { $0.append($1) }
        if n != last + 1 { needKey = true }
        last = n
        if needKey { if !H264.hasIdr(picture) { return nil }; needKey = false }
        return picture
    }
}

/// H.264 with start codes between its units, as it travels.
public enum H264 {
    static let code = Data([0, 0, 0, 1])
    /// The units without their start codes.
    public static func units(_ picture: Data) -> [Data] {
        let b = [UInt8](picture)
        var starts: [(code: Int, body: Int)] = [], i = 0
        while i + 2 < b.count {
            if b[i] == 0, b[i + 1] == 0, b[i + 2] == 1 {
                starts.append((i > 0 && b[i - 1] == 0 ? i - 1 : i, i + 3))
                i += 3
            } else { i += 1 }
        }
        var out: [Data] = []
        for (k, s) in starts.enumerated() {
            let end = k + 1 < starts.count ? starts[k + 1].code : b.count
            if end > s.body { out.append(Data(b[s.body..<end])) }
        }
        return out
    }
    /// 5 is a picture that decodes by itself, 7 and 8 are the settings.
    public static func type(_ unit: Data) -> UInt8 { (unit.first ?? 0) & 0x1f }
    static func hasIdr(_ picture: Data) -> Bool { units(picture).contains { type($0) == 5 } }
}

/// Loss and lateness of what arrives.
struct ArrivalStats {
    struct Result { let loss: Double, lateMs: Int64, kbps: Int64, frames: Int }
    private struct Arrival { let at: Int64, kind: UInt8, seq: Int64, transit: Int64, bytes: Int }
    private var all: [Arrival] = []

    mutating func arrived(_ f: MediaFrame, _ bytes: Int, _ now: Int64) {
        // The wire time wraps at 32 bits, after 49 days
        all.append(Arrival(at: now, kind: f.kind, seq: f.seq, transit: now - f.timeMs, bytes: bytes))
        if let first = all.first, first.at < now - 31_000 { all.removeAll { $0.at < now - 30_000 } }
    }

    /// Counts one kind for loss: audio while it flows, otherwise the reports that probe the path.
    func over(_ span: Int64, _ kind: UInt8, _ now: Int64) -> Result {
        var best = Int64.max, sum: Int64 = 0, timed: Int64 = 0, bytes = 0, frames = 0
        var low = Int64.max, high: Int64 = -1
        for a in all {
            let fresh = a.at > now - span
            if a.kind != Live.video {
                best = min(best, a.transit)
                if fresh { sum += a.transit; timed += 1 }
            }
            guard fresh else { continue }
            bytes += a.bytes
            if a.kind == kind { frames += 1; low = min(low, a.seq); high = max(high, a.seq) }
        }
        let loss = frames == 0 ? 0 : 1 - Double(frames) / Double(high - low + 1)
        return Result(loss: loss, lateMs: timed == 0 ? 0 : sum / timed - best, kbps: Int64(bytes) * 8 / span, frames: frames)
    }
}

/// Picks the level from what is measured: down at once, up one step after ten steady seconds.
struct LevelPicker {
    static let upMs: Int64 = 10_000, silentMs: Int64 = 5000
    private(set) var level: Level
    private var goodSince: Int64?, wait = upMs, climbedAt: Int64?
    init(_ start: Level) { level = start }

    mutating func update(_ loss: Double, _ lateMs: Int64, _ silent: Int64, _ now: Int64) {
        let fits: Level = silent > Self.silentMs ? .chat : loss < 0.05 && lateMs < 250 ? .video : loss < 0.20 && lateMs < 800 ? .voice : .chat
        if fits < level {
            // A climb that failed quickly makes the next one wait longer, so the call does not swing
            wait = climbedAt.map { now - $0 < 20_000 } == true ? min(wait * 2, 160_000) : Self.upMs
            level = fits; goodSince = nil
        } else if fits > level {
            let since = goodSince ?? now
            goodSince = since
            if now - since >= wait { level = Level(rawValue: level.rawValue + 1) ?? level; climbedAt = now; goodSince = nil }
        } else { goodSince = nil }
    }
}

/// Smooths the arrival of voice packets. Waits for a few before it starts, and for one more
/// each time it runs dry. Goes back down after a long smooth stretch.
public struct JitterBuffer {
    public enum Next: Equatable { case play(Data), lost, wait }
    private static let least = 2, most = 10, slack = 3, long = 750
    private var held: [Int64: Data] = [:], next: Int64 = -1
    private var filling = true, smooth = 0
    private(set) var target = 3
    public init() {}

    public mutating func put(_ seq: Int64, _ packet: Data) {
        guard seq >= next else { return }
        held[seq] = packet
        // After a long gap, or when the clocks drift, old packets only add delay
        while held.count > target + Self.slack, let old = held.keys.min() { held[old] = nil; next = held.keys.min() ?? old + 1 }
    }

    public mutating func take() -> Next {
        if filling {
            guard held.count >= target, let first = held.keys.min() else { return .wait }
            filling = false; next = first
        }
        if held.isEmpty { filling = true; smooth = 0; target = min(target + 1, Self.most); return .wait }
        smooth += 1
        if smooth >= Self.long, target > Self.least { target -= 1; smooth = 0 }
        next += 1
        return held.removeValue(forKey: next - 1).map { .play($0) } ?? .lost
    }
}
