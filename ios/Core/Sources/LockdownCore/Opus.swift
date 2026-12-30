import Foundation

/// The outside of an Opus packet (RFC 6716, section 3). What is inside belongs to the system's codec.
public enum OpusPacket {
    /// How long it plays. 0 if it is not a packet.
    public static func ms(_ p: Data) -> Int {
        guard let toc = p.first else { return 0 }
        let kind = Int(toc >> 3), frames: Int
        // Tenths of a millisecond
        let one: Int = kind < 12 ? [100, 200, 400, 600][kind & 3] : kind < 16 ? [100, 200][kind & 1] : [25, 50, 100, 200][kind & 3]
        switch toc & 3 {
        case 0: frames = 1
        case 3: frames = p.count < 2 ? 0 : Int(p[p.startIndex + 1] & 0x3f)
        default: frames = 2
        }
        return one * frames / 10
    }

    /// Two packets of one frame and the same kind become one, so a call sends fewer and larger frames.
    public static func pair(_ a: Data, _ b: Data) -> Data? {
        guard a.count > 1, b.count > 1, let toc = a.first, toc == b.first, toc & 3 == 0 else { return nil }
        let n = a.count - 1
        if n == b.count - 1 { return Data([toc | 1]) + a.dropFirst() + b.dropFirst() }
        return Data([toc | 2]) + size(n) + a.dropFirst() + b.dropFirst()
    }
    private static func size(_ n: Int) -> Data {
        if n < 252 { return Data([UInt8(n)]) }
        let first = 252 + (n & 3)
        return Data([UInt8(first), UInt8((n - first) / 4)])
    }

    /// Packets of one frame each, because the system's decoder expects a fixed length. Empty if damaged.
    static func split(_ packet: Data) -> [Data] {
        let b = [UInt8](packet)
        guard let toc = b.first else { return [] }
        let head = toc & 0xfc
        var i = 1, end = b.count
        func length() -> Int? {
            guard i < end else { return nil }
            let first = Int(b[i])
            i += 1
            if first < 252 { return first }
            guard i < end else { return nil }
            i += 1
            return first + 4 * Int(b[i - 1])
        }
        var sizes: [Int] = []
        switch toc & 3 {
        case 0: sizes = [end - 1]
        case 1:
            guard (end - 1) % 2 == 0 else { return [] }
            sizes = [(end - 1) / 2, (end - 1) / 2]
        case 2:
            guard let n = length(), n <= end - i else { return [] }
            sizes = [n, end - i - n]
        default:
            guard end > 1 else { return [] }
            let count = Int(b[1] & 0x3f), varies = b[1] & 0x80 != 0
            i = 2
            // More than 120 ms is not allowed
            guard count > 0, ms(packet) <= 120 else { return [] }
            if b[1] & 0x40 != 0 {
                var padding = 0
                while true {
                    guard i < end else { return [] }
                    let v = Int(b[i])
                    i += 1
                    padding += v == 255 ? 254 : v
                    if v != 255 { break }
                }
                guard padding <= end - i else { return [] }
                end -= padding
            }
            if varies {
                for _ in 1..<max(count, 1) { guard let n = length() else { return [] }; sizes.append(n) }
                let rest = end - i - sizes.reduce(0, +)
                guard rest >= 0 else { return [] }
                sizes.append(rest)
            } else {
                guard (end - i) % count == 0 else { return [] }
                sizes = Array(repeating: (end - i) / count, count: count)
            }
        }
        var out: [Data] = []
        for n in sizes {
            guard i + n <= end else { return [] }
            out.append(Data([head]) + Data(b[i..<i + n]))
            i += n
        }
        return out
    }
}
