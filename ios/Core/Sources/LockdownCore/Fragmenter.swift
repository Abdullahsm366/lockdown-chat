import Foundation

/// Splits a message for Bluetooth Low Energy, where one write is at most MTU-3 bytes.
///
/// Chunk: flags(1) | seq(2) | payload, big-endian. Flags: 1 first, 2 last.
/// The first chunk's payload starts with total(4) | crc32(4). Any gap drops the message in progress.
public enum Fragmenter {
    static let head = 3
    static let maxFrame = 256 * 1024

    public static func split(_ frame: Data, _ maxChunk: Int) -> [Data] {
        guard maxChunk >= head + 9, (1...maxFrame).contains(frame.count) else { return [] }
        let body = Bytes.u32(Int64(frame.count)) + Bytes.u32(Int64(crc32(frame))) + frame
        let step = maxChunk - head, count = (body.count + step - 1) / step
        guard count <= 0x10000 else { return [] }
        return (0..<count).map { i in
            Data([(i == 0 ? 1 : 0) | (i == count - 1 ? 2 : 0)]) + Bytes.u16(i) + body.part(i * step, min((i + 1) * step, body.count))
        }
    }

    private static let table: [UInt32] = (0..<256).map { n in (0..<8).reduce(UInt32(n)) { c, _ in c & 1 == 1 ? 0xEDB8_8320 ^ (c >> 1) : c >> 1 } }
    /// The CRC-32 of zip.
    static func crc32(_ d: Data) -> UInt32 { ~d.reduce(~UInt32(0)) { table[Int(($0 ^ UInt32($1)) & 0xff)] ^ ($0 >> 8) } }
}

/// Collects chunks from one connection. One instance per connection.
public final class Reassembler {
    private var buffer: Data?
    private var next = 0, total = 0
    private var crc: Int64 = 0

    public init() {}

    /// The whole message when its last valid chunk arrives, otherwise nil.
    public func accept(_ raw: Data) -> Data? {
        let chunk = Data(raw)
        guard chunk.count >= Fragmenter.head else { reset(); return nil }
        let seq = Int(Bytes.read(chunk, 1, 2))
        var offset = Fragmenter.head
        if chunk[0] & 1 != 0 {
            reset()
            guard seq == 0, chunk.count >= offset + 8 else { return nil }
            let size = Bytes.read(chunk, offset, 4)
            guard size >= 1, size <= Int64(Fragmenter.maxFrame) else { return nil }
            total = Int(size); crc = Bytes.read(chunk, offset + 4, 4)
            offset += 8
            buffer = Data()
        }
        guard let have = buffer?.count else { return nil }
        guard seq == next, have + chunk.count - offset <= total else { reset(); return nil }
        buffer!.append(chunk.part(offset, chunk.count))
        next += 1
        guard chunk[0] & 2 != 0 else { return nil }
        let frame = buffer!, ok = frame.count == total && Int64(Fragmenter.crc32(frame)) == crc
        reset()
        return ok ? frame : nil
    }

    private func reset() { buffer = nil; next = 0; total = 0; crc = 0 }
}
