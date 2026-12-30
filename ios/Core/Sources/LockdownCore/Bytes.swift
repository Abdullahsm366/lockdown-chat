import Foundation

public enum Bytes {
    static func u16(_ v: Int) -> Data { Data([UInt8(truncatingIfNeeded: v >> 8), UInt8(truncatingIfNeeded: v)]) }
    static func u32(_ v: Int64) -> Data { Data((0..<4).map { UInt8(truncatingIfNeeded: v >> (24 - 8 * $0)) }) }
    static func u64(_ v: Int64) -> Data { Data((0..<8).map { UInt8(truncatingIfNeeded: v >> (56 - 8 * $0)) }) }
    static func read(_ b: Data, _ offset: Int, _ count: Int) -> Int64 {
        b.dropFirst(offset).prefix(count).reduce(Int64(0)) { ($0 << 8) | Int64($1) }
    }
    public static func hex(_ b: Data) -> String {
        let digits = Array("0123456789abcdef".utf8)
        var out = [UInt8](); out.reserveCapacity(b.count * 2)
        for x in b { out.append(digits[Int(x >> 4)]); out.append(digits[Int(x & 15)]) }
        return String(decoding: out, as: UTF8.self)
    }
    public static func unhex(_ s: String) -> Data? {
        let u = Array(s.utf8)
        guard u.count % 2 == 0 else { return nil }
        func value(_ c: UInt8) -> UInt8? {
            switch c {
            case 48...57: c - 48
            case 97...102: c - 87
            case 65...70: c - 55
            default: nil
            }
        }
        var out = Data(capacity: u.count / 2)
        for i in stride(from: 0, to: u.count, by: 2) {
            guard let a = value(u[i]), let b = value(u[i + 1]) else { return nil }
            out.append(a << 4 | b)
        }
        return out
    }
    static func isHex(_ s: String?, _ count: Int) -> Bool {
        guard let s, s.utf8.count == count else { return false }
        return s.utf8.allSatisfy { (48...57).contains($0) || (97...102).contains($0) }
    }
}

extension Data {
    /// A slice with indices that start at zero.
    func part(_ from: Int, _ to: Int) -> Data { Data(dropFirst(from).prefix(Swift.max(0, to - from))) }
    var b64: String { base64EncodedString() }
}

extension String {
    var unb64: Data? { Data(base64Encoded: self) }
    var data: Data { Data(utf8) }
}

typealias JSON = [String: Any]

func encode(_ o: Any) -> Data { (try? JSONSerialization.data(withJSONObject: o, options: [.withoutEscapingSlashes])) ?? Data() }
func decode(_ d: Data?) -> JSON? { d.flatMap { try? JSONSerialization.jsonObject(with: $0) } as? JSON }

extension Dictionary where Key == String, Value == Any {
    func str(_ k: String) -> String { self[k] as? String ?? "" }
    func int(_ k: String) -> Int64? { (self[k] as? NSNumber)?.int64Value }
    func bool(_ k: String) -> Bool { (self[k] as? NSNumber)?.boolValue ?? false }
}
