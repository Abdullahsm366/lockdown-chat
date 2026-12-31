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
func decode(_ d: Data?) -> JSON? { anyJSON(d) as? JSON }
func decodeList(_ d: Data) -> [Any] { anyJSON(d) as? [Any] ?? [] }
private func anyJSON(_ d: Data?) -> Any? {
    // The system would also take UTF-16 and UTF-32. Everything here speaks UTF-8.
    guard let d, !d.contains(0), String(data: d, encoding: .utf8) != nil, isFlat(d) else { return nil }
    return try? JSONSerialization.jsonObject(with: d)
}

/// Nothing in the protocol is nested deeper than a few levels.
private func isFlat(_ d: Data) -> Bool {
    var depth = 0, inText = false, skip = false
    for c in d {
        if skip { skip = false; continue }
        if inText { if c == 92 { skip = true } else if c == 34 { inText = false }; continue }
        switch c {
        case 34: inText = true
        case 91, 123:
            depth += 1
            if depth > 64 { return false }
        case 93, 125: depth -= 1
        default: break
        }
    }
    return true
}

/// Reads JSON the same way as every other app and server: names count exactly as written, the last of two equal names wins,
/// and a number out of range spoils only itself. The system leaves the last two open.
func exact(_ d: Data?) -> JSON? {
    guard let d, String(data: d, encoding: .utf8) != nil else { return nil }
    var r = JSONReader(Array(d))
    return r.document() as? JSON
}

private struct JSONReader {
    private let b: [UInt8]
    private var i = 0
    init(_ b: [UInt8]) { self.b = b }

    mutating func document() -> Any? {
        guard let v = value(0) else { return nil }
        space()
        return i == b.count ? v : nil
    }
    private var next: UInt8? { i < b.count ? b[i] : nil }
    private mutating func space() { while let c = next, c == 32 || (9...10).contains(c) || c == 13 { i += 1 } }
    private mutating func take(_ c: Character) -> Bool {
        guard next == c.asciiValue else { return false }
        i += 1
        return true
    }
    private mutating func word(_ w: String) -> Bool {
        guard b[i...].starts(with: w.utf8) else { return false }
        i += w.utf8.count
        return true
    }
    private mutating func value(_ depth: Int) -> Any? {
        guard depth < 32 else { return nil }
        space()
        if take("{") { return object(depth) }
        if take("[") { return array(depth) }
        if next == 34 { return string() }
        if word("true") { return true }
        if word("false") { return false }
        if word("null") { return NSNull() }
        return number()
    }
    private mutating func object(_ depth: Int) -> Any? {
        var o: JSON = [:]
        space()
        if take("}") { return o }
        while true {
            space()
            guard let name = string() else { return nil }
            space()
            guard take(":"), let v = value(depth + 1) else { return nil }
            o[name] = v
            space()
            if take("}") { return o }
            guard take(",") else { return nil }
        }
    }
    private mutating func array(_ depth: Int) -> Any? {
        var a: [Any] = []
        space()
        if take("]") { return a }
        while true {
            guard let v = value(depth + 1) else { return nil }
            a.append(v)
            space()
            if take("]") { return a }
            guard take(",") else { return nil }
        }
    }
    private mutating func digits() -> Bool {
        let from = i
        while let c = next, (48...57).contains(c) { i += 1 }
        return i > from
    }
    private mutating func number() -> Any? {
        let from = i
        _ = take("-")
        if !take("0") { guard digits() else { return nil } }
        if take(".") { guard digits() else { return nil } }
        if take("e") || take("E") {
            if !take("+") { _ = take("-") }
            guard digits() else { return nil }
        }
        let s = String(decoding: b[from..<i], as: UTF8.self)
        return Int64(s).map { NSNumber(value: $0) } ?? Double(s).map { NSNumber(value: $0) }
    }
    private mutating func hex() -> UInt32? {
        guard i + 4 <= b.count else { return nil }
        var n: UInt32 = 0
        for c in b[i..<i + 4] {
            guard let d = Character(UnicodeScalar(c)).hexDigitValue, c < 128 else { return nil }
            n = n << 4 | UInt32(d)
        }
        i += 4
        return n
    }
    private mutating func string() -> String? {
        guard next == 34 else { return nil }
        i += 1
        var out: [UInt8] = []
        while let c = next {
            i += 1
            if c == 34 { return String(decoding: out, as: UTF8.self) }
            if c < 32 { return nil }
            if c != 92 { out.append(c); continue }
            guard let e = next else { return nil }
            i += 1
            switch e {
            case 34, 47, 92: out.append(e)
            case 98: out.append(8)
            case 102: out.append(12)
            case 110: out.append(10)
            case 114: out.append(13)
            case 116: out.append(9)
            case 117:
                guard var u = hex() else { return nil }
                if (0xD800..<0xDC00).contains(u) {
                    // Two halves make one character
                    let back = i
                    if word("\\u"), let low = hex(), (0xDC00..<0xE000).contains(low) { u = 0x10000 + (u - 0xD800) << 10 + (low - 0xDC00) } else { i = back }
                }
                out += Array(String(UnicodeScalar(u) ?? "\u{FFFD}").utf8)
            default: return nil
            }
        }
        return nil
    }
}

extension Dictionary where Key == String, Value == Any {
    /// A whole number by its value, so 1.0 is 1. True and "1" are none.
    func whole(_ k: String) -> Int? {
        guard let n = self[k] as? NSNumber, CFGetTypeID(n) != CFBooleanGetTypeID(), n.doubleValue.rounded() == n.doubleValue, abs(n.doubleValue) <= 1_000_000 else { return nil }
        return n.intValue
    }
    /// Missing or null.
    func lacks(_ k: String) -> Bool { self[k] == nil || self[k] is NSNull }
    func str(_ k: String) -> String { self[k] as? String ?? "" }
    func int(_ k: String) -> Int64? { (self[k] as? NSNumber)?.int64Value }
    func bool(_ k: String) -> Bool { (self[k] as? NSNumber)?.boolValue ?? false }
}
