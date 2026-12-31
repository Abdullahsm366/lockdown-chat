import Foundation
import Network

/// What a message says about a file. The file itself waits, encrypted, on a server.
public struct FileNote: Equatable {
    public let name: String, mime: String, size: Int64
    /// Its name on the server, or a name of my own until it is uploaded.
    public let blob: String
    let key: String
    /// `thumb` is a small JPEG in Base64.
    public let ms: Int, w: Int, h: Int, thumb: String
    /// The file is on the phone of whoever sent it, not on a server.
    public private(set) var onPhone = false
    /// On my side of such a file: whose phone, and the name it has there. They choose the name, so `blob` is then one of mine.
    public private(set) var owner: String?
    private(set) var theirs = ""

    static let maxThumb = 8192
    /// More than any server takes now, only to refuse nonsense.
    private static let maxSize: Int64 = 1 << 30

    public var isPicture: Bool { mime.hasPrefix("image/") }
    public var isVideo: Bool { mime.hasPrefix("video/") }

    /// A file of mine that is not on a server yet, with a new key.
    public init(name: String, mime: String, size: Int64, blob: String = Bytes.hex(Crypto.random(16)), ms: Int = 0, w: Int = 0, h: Int = 0, thumb: String = "") {
        self.init(name: Self.cleanName(name), mime: mime, size: size, blob: blob, key: Crypto.random(32).b64, ms: ms, w: w, h: h, thumb: thumb)
    }
    private init(name: String, mime: String, size: Int64, blob: String, key: String, ms: Int, w: Int, h: Int, thumb: String) {
        self.name = name; self.mime = mime; self.size = size; self.blob = blob; self.key = key; self.ms = ms; self.w = w; self.h = h; self.thumb = thumb
    }
    /// The same file under another name, and with its final size.
    public func renamed(_ blob: String, size: Int64? = nil) -> FileNote {
        FileNote(name: name, mime: mime, size: size ?? self.size, blob: blob, key: key, ms: ms, w: w, h: h, thumb: thumb)
    }

    /// The same file, given out by this phone.
    public func fromThisPhone() -> FileNote { var n = self; n.onPhone = true; return n }
    /// A file on the sender's phone. Nobody can name the file of somebody else.
    func held(by sender: String) -> FileNote {
        var n = renamed(Bytes.hex(Crypto.sha256("held".data, sender.data, blob.data)).prefix(32).description)
        n.onPhone = true; n.owner = sender; n.theirs = blob
        return n
    }

    var json: JSON {
        var o: JSON = ["k": "file", "name": name, "mime": mime, "size": size, "blob": blob, "key": key]
        if ms > 0 { o["ms"] = ms }
        if w > 0 && h > 0 { o["w"] = w; o["h"] = h }
        if !thumb.isEmpty { o["thumb"] = thumb }
        if onPhone { o["at"] = "phone" }
        return o
    }
    /// As the database keeps it.
    public var text: String {
        var o = json
        if let owner { o["owner"] = owner; o["theirs"] = theirs }
        return String(decoding: encode(o), as: UTF8.self)
    }

    static func from(_ o: JSON) -> FileNote? {
        func whole(_ k: String, _ most: Int64) -> Int { Int(min(max(o.int(k) ?? 0, 0), most)) }
        let size = o.int("size") ?? -1, blob = o.str("blob"), key = o.str("key"), mime = o.str("mime"), thumb = o.str("thumb")
        guard (0...maxSize).contains(size), Bytes.isHex(blob, 32), key.unb64?.count == 32 else { return nil }
        var n = FileNote(name: cleanName(o.str("name")), mime: validMime(mime) ? mime : "application/octet-stream",
                        size: size, blob: blob, key: key, ms: whole("ms", 86_400_000), w: whole("w", 20_000), h: whole("h", 20_000),
                        thumb: thumb.utf8.count <= maxThumb && thumb.unb64 != nil ? thumb : "")
        n.onPhone = o.str("at") == "phone"
        return n
    }
    public static func from(text: String) -> FileNote? {
        guard let o = decode(text.data), var n = from(o) else { return nil }
        if n.onPhone, Bytes.isHex(o.str("owner"), 64), Bytes.isHex(o.str("theirs"), 32) { n.owner = o.str("owner"); n.theirs = o.str("theirs") }
        return n
    }

    private static func validMime(_ s: String) -> Bool {
        let p = s.utf8.split(separator: 47, omittingEmptySubsequences: false)
        let ok = Set("abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789!#$&^_.+-".utf8)
        return p.count == 2 && p.allSatisfy { part in !part.isEmpty && part.count <= 80 && part.allSatisfy(ok.contains) }
    }

    /// No folders and nothing invisible. Marks that turn text around could hide the real ending of a name.
    static func cleanName(_ s: String) -> String {
        let last = s.split(whereSeparator: { $0 == "/" || $0 == "\\" }).last.map(String.init) ?? ""
        let kept = String(String.UnicodeScalarView(last.unicodeScalars.filter { ![.control, .format].contains($0.properties.generalCategory) && !":*?\"<>|".unicodeScalars.contains($0) }))
            .trimmingCharacters(in: CharacterSet(charactersIn: " ."))
        return kept.isEmpty ? "file" : kept.count <= 100 ? kept : String(kept.prefix(80) + kept.suffix(20))
    }
}

/// One request to a server's file store, on a connection of its own with the same pinned certificate.
/// HTTP/1.0 keeps the answer plain: a head, then bytes until the end.
final class BlobCall {
    enum Failure: Error { case link, stopped, refused(Int) }
    struct Place { let host: String, port: Int, fp: String }

    private let link: NWConnection, queue: DispatchQueue, idle: Double
    private var lastMove = Date()
    private var done: ((Result<Data, Failure>) -> Void)?
    private var head = Data(), code = 0, left: Int64 = .max, small = Data()
    private var source: FileHandle?
    /// Decides where the body goes once the status is known. Nil keeps it in memory.
    private var sink: ((Int) -> FileHandle?)?
    private var out: FileHandle?
    private var moved: (Int) -> Bool

    /// - Parameter moved: called with the size of each part. False stops the call.
    init(_ p: Place, _ queue: DispatchQueue, idle: Double, moved: @escaping (Int) -> Bool = { _ in true }) {
        self.queue = queue; self.idle = idle; self.moved = moved
        let params = NWParameters.pinned(p.fp, queue) { _ in }
        params.serviceClass = .background
        link = NWConnection(host: .init(p.host), port: .init(rawValue: UInt16(p.port))!, using: params)
    }

    func run(_ method: String, _ path: String, headers: [String] = [], source: FileHandle? = nil, sink: ((Int) -> FileHandle?)? = nil, done: @escaping (Result<Data, Failure>) -> Void) {
        self.done = done; self.source = source; self.sink = sink
        link.stateUpdateHandler = { [self] s in
            switch s {
            case .ready:
                let lines = ["\(method) \(path) HTTP/1.0", "Host: lockdown"] + headers
                link.send(content: Data((lines.joined(separator: "\r\n") + "\r\n\r\n").utf8), completion: .contentProcessed { [self] e in if e == nil { feed() } })
                read()
            case .failed, .waiting: finish(.failure(.link))
            default: break
            }
        }
        link.start(queue: queue)
        watch()
    }
    func stop() { finish(.failure(.stopped)) }
    func drop() { finish(.failure(.link)) }

    private func watch() {
        queue.asyncAfter(deadline: .now() + 10) { [weak self] in
            guard let self, self.done != nil else { return }
            if Date().timeIntervalSince(self.lastMove) > self.idle { self.drop() } else { self.watch() }
        }
    }

    private func feed() {
        guard done != nil, let source else { return }
        guard let part = try? source.read(upToCount: 65_536), !part.isEmpty else { return }
        link.send(content: part, completion: .contentProcessed { [self] e in
            // After an error the server's answer, if any, is still read
            guard e == nil, done != nil else { return }
            lastMove = Date()
            if moved(part.count) { feed() } else { stop() }
        })
    }

    private func read() {
        link.receive(minimumIncompleteLength: 1, maximumLength: 65_536) { [self] data, _, end, error in
            guard done != nil else { return }
            lastMove = Date()
            if let data, !data.isEmpty, !take(data) { return }
            if left == 0 || (end && code != 0 && left == .max) { return complete() }
            if end || error != nil { return drop() }
            read()
        }
    }

    /// False when the call ended here.
    private func take(_ data: Data) -> Bool {
        var body = data
        if code == 0 {
            head += data
            guard let gap = head.range(of: Data("\r\n\r\n".utf8)) else {
                if head.count > 16_384 { drop(); return false }
                return true
            }
            let lines = String(decoding: head[..<gap.lowerBound], as: UTF8.self).components(separatedBy: "\r\n")
            let first = lines[0].split(separator: " ")
            guard first.count > 1, first[0].hasPrefix("HTTP/1."), let n = Int(first[1]), n >= 200 else { drop(); return false }
            code = n
            for l in lines.dropFirst() where l.lowercased().hasPrefix("content-length:") { left = Int64(l.dropFirst(15).trimmingCharacters(in: .whitespaces)) ?? .max }
            guard left >= 0 else { drop(); return false }
            if n == 204 { left = 0 }
            if (200...299).contains(n), let sink { out = sink(n); if out == nil { drop(); return false } }
            body = Data(head[gap.upperBound...])
        }
        body = Data(body.prefix(Int(min(left, Int64(body.count)))))
        if left != .max { left -= Int64(body.count) }
        if body.isEmpty { return true }
        if let out {
            guard moved(body.count) else { stop(); return false }
            do { try out.write(contentsOf: body) } catch { fault("file.write", error); drop(); return false }
        } else if small.count < 65_536 { small += body }
        return true
    }

    private func complete() { finish((200...299).contains(code) ? .success(small) : .failure(.refused(code))) }

    private func finish(_ r: Result<Data, Failure>) {
        guard let done else { return }
        self.done = nil; moved = { _ in false }; sink = nil
        try? source?.close(); try? out?.close()
        link.stateUpdateHandler = nil
        link.cancel()
        done(r)
    }
}

/// Sends waiting files one after another and fetches those the person asks for. A transfer that breaks continues later from
/// where it stopped. Call from the engine's queue.
public final class Transfers {
    public struct Host {
        /// The session now, or nil without a server.
        let server: () -> ServerClient?
        /// Files still to send, oldest first. `blob` is my own name for them.
        let waiting: () -> [FileNote]
        /// It is on the server, as the note says. Send the message.
        let uploaded: (_ local: String, _ note: FileNote) -> Void
        let changed: () -> Void
        public init(server: @escaping () -> ServerClient?, waiting: @escaping () -> [FileNote], uploaded: @escaping (String, FileNote) -> Void, changed: @escaping () -> Void) {
            self.server = server; self.waiting = waiting; self.uploaded = uploaded; self.changed = changed
        }
    }
    /// Files straight from phone to phone. All of it is asked on the engine's queue.
    public struct Direct {
        /// This file goes that way, and not over a server.
        let prefers: (FileNote) -> Bool
        let reaches: (_ person: String) -> Bool
        let send: (_ person: String, _ kind: UInt8, _ content: Data) -> Bool
        /// Bytes that still wait to go to this person.
        let backlog: (_ person: String) -> Int
        /// A call or push-to-talk is on, which files would disturb.
        let busy: () -> Bool
        /// The file of this name, if I sent it to this person and still may give it out.
        let given: (_ person: String, _ name: String) -> FileNote?
        public init(prefers: @escaping (FileNote) -> Bool, reaches: @escaping (String) -> Bool, send: @escaping (String, UInt8, Data) -> Bool, backlog: @escaping (String) -> Int,
                    busy: @escaping () -> Bool, given: @escaping (String, String) -> FileNote?) {
            self.prefers = prefers; self.reaches = reaches; self.send = send; self.backlog = backlog; self.busy = busy; self.given = given
        }
    }
    public enum State {
        /// A video is being made smaller.
        case packing, waiting, moving
        /// The daily limit, or a full server.
        case limit
        case tooBig, gone, failed
    }
    public struct Progress: Equatable {
        public let state: State, done: Int64, size: Int64
        public init(_ state: State, _ done: Int64 = 0, _ size: Int64 = 0) { self.state = state; self.done = done; self.size = size }
    }

    private static let ticketMs: Int64 = 7_000_000, firstPause = 2.0, lastPause = 300.0
    private let dir: URL, store: Store, queue: DispatchQueue, now: () -> Int64, host: Host
    private let worker = DispatchQueue(label: "files", qos: .utility)
    public private(set) var all: [String: Progress] = [:]
    private var stopped = Set<String>(), calls: [String: BlobCall] = [:]
    /// Downloads asked for and not finished.
    private var wanted: [String: FileNote] = [:], fetching = Set<String>()
    private var sending: String?
    private var pause = Transfers.firstPause
    public var direct: Direct?
    private var takes: [String: Take] = [:], again = Set<String>(), given: [String: (day: Int64, bytes: Int64)] = [:]
    /// Slows a transfer in tests.
    var brake: () -> Void = {}

    public init(_ dir: URL, _ store: Store, queue: DispatchQueue, now: @escaping () -> Int64, host: Host) throws {
        self.dir = dir; self.store = store; self.queue = queue; self.now = now; self.host = host
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
    }

    // On this phone too a file lies encrypted, with its own key, which only the encrypted database holds
    private static func sealed(_ dir: URL, _ name: String) -> URL { dir.appending(path: "\(name).enc") }
    private func sealed(_ name: String) -> URL { Self.sealed(dir, name) }
    /// Where versions before 0.3.0 kept it readable.
    private func plain(_ name: String) -> URL { dir.appending(path: name) }

    public static func has(_ dir: URL, _ n: FileNote) -> Bool { size(sealed(dir, n.blob)) == n.size + Int64(Crypto.tag) }
    /// The file itself, in memory only.
    public static func open(_ dir: URL, _ n: FileNote) -> Data? {
        guard let key = n.key.unb64, let d = try? Data(contentsOf: sealed(dir, n.blob), options: .mappedIfSafe) else { return nil }
        return Crypto.openFile(key, d)
    }
    /// Keeps a file of mine. The key belongs to this one content.
    @discardableResult
    public static func keep(_ dir: URL, _ n: FileNote, _ content: Data) -> Bool {
        guard Int64(content.count) == n.size, let key = n.key.unb64, let c = try? Crypto.sealFile(key, content) else { return false }
        do { try c.write(to: sealed(dir, n.blob), options: .atomic); return true } catch { fault("file.save", error); return false }
    }
    public func has(_ n: FileNote) -> Bool { Self.has(dir, n) }
    public func open(_ n: FileNote) -> Data? { Self.open(dir, n) }
    @discardableResult
    public func keep(_ n: FileNote, _ content: Data) -> Bool { Self.keep(dir, n, content) }
    /// Encrypts what an older version left readable. What cannot be done now stays and is tried next time.
    public func adopt(_ all: [FileNote]) {
        for n in all where Self.size(plain(n.blob)) != nil {
            if Self.has(dir, n) { remove(plain(n.blob)); continue }
            autoreleasepool {
                if let d = try? Data(contentsOf: plain(n.blob), options: .mappedIfSafe), Self.keep(dir, n, d), Self.has(dir, n) { remove(plain(n.blob)) }
            }
        }
    }
    /// Nothing is left of it, readable or not.
    public func isGone(_ n: FileNote) -> Bool { !Self.has(dir, n) && Self.size(plain(n.blob)) == nil }
    private func part(_ name: String) -> URL { dir.appending(path: "\(name).part") }
    public static func size(_ u: URL) -> Int64? { ((try? FileManager.default.attributesOfItem(atPath: u.path))?[.size] as? NSNumber)?.int64Value }
    private func remove(_ u: URL) { try? FileManager.default.removeItem(at: u) }

    public func show(_ name: String, _ p: Progress?) { all[name] = p; host.changed() }
    private func later(_ s: Double) { queue.asyncAfter(deadline: .now() + s) { [weak self] in self?.next() } }

    private func counter(_ name: String, _ from: Int64, _ size: Int64) -> (Int) -> Bool {
        var at = from, shown: Int64 = -1
        return { [weak self] n in
            guard let self else { return false }
            at += Int64(n)
            let step = at * 50 / max(size, 1)
            if step != shown { shown = step; self.show(name, Progress(.moving, min(at, size), size)) }
            self.brake()
            return !self.stopped.contains(name)
        }
    }

    /// The session ended. What was moving continues in the next one.
    public func dropped() { calls.values.forEach { $0.drop() } }

    /// Call when a session starts or a file is added.
    public func next() {
        for n in wanted.values where all[n.blob]?.state == .waiting { fetch(n) }
        if let direct {
            for n in host.waiting() where n.blob != sending && !stopped.contains(n.blob) && n.size <= Self.maxDirect && direct.prefers(n) { all[n.blob] = nil; host.uploaded(n.blob, n.fromThisPhone()) }
        }
        guard sending == nil, let s = host.server(), let n = host.waiting().first(where: { !stopped.contains($0.blob) && all[$0.blob]?.state != .tooBig }) else { return }
        let name = n.blob, total = n.size + Int64(Crypto.tag)
        sending = name
        show(name, Progress(.moving, 0, total))
        if let t = store["ticket:\(name)"]?.split(separator: " "), t.count == 3, t[0] == s.id, let made = Int64(t[2]), made > now() - Self.ticketMs { return ask(n, s, String(t[1]), total) }
        if total > s.maxBlob { return ended(name, Progress(.tooBig, 0, n.size), 0) }
        s.ticket(total) { [weak self] id, error in
            guard let self, self.sending == name else { return }
            if let id { self.store["ticket:\(name)"] = "\(s.id) \(id) \(self.now())"; self.ask(n, s, id, total) }
            else if error == "too_large" { self.ended(name, Progress(.tooBig, 0, n.size), 0) }
            else { self.ended(name, Progress(error == nil ? .waiting : .limit, 0, n.size), error == nil ? 15 : 900) }
        }
    }

    private func ended(_ name: String, _ p: Progress?, _ wait: Double?) {
        sending = nil; calls["up"] = nil
        show(name, stopped.contains(name) ? nil : p)
        if let wait { later(wait) }
    }
    private func broke(_ n: FileNote, _ f: BlobCall.Failure) {
        let name = n.blob, at = Progress(.waiting, all[name]?.done ?? 0, n.size)
        if case .stopped = f { return ended(name, at, 0) }
        // A ticket that no longer works is replaced
        if case .refused = f { store["ticket:\(name)"] = nil }
        pause = min(pause * 2, Self.lastPause)
        ended(name, at, pause)
    }

    private func ask(_ n: FileNote, _ s: ServerClient, _ id: String, _ total: Int64) {
        if stopped.contains(n.blob) { return broke(n, .stopped) }
        guard let place = s.place else { return broke(n, .link) }
        let c = BlobCall(place, queue, idle: 60)
        calls["up"] = c
        c.run("GET", "/v1/blob/\(id)/have") { [weak self] r in
            switch r {
            case .success(let d):
                let o = decode(d) ?? [:], have = o.int("have") ?? 0
                if o.bool("done") { self?.arrived(n, id) } else { self?.put(n, place, id, total, from: have < total ? max(have, 0) : 0) }
            // The server is too old to say
            case .failure(.refused(404)): self?.put(n, place, id, total, from: 0)
            case .failure(let f): self?.broke(n, f)
            }
        }
    }

    private func put(_ n: FileNote, _ place: BlobCall.Place, _ id: String, _ total: Int64, from: Int64) {
        guard let f = try? FileHandle(forReadingFrom: sealed(n.blob)), (try? f.seek(toOffset: UInt64(from))) != nil else { return broke(n, .link) }
        let c = BlobCall(place, queue, idle: 60, moved: counter(n.blob, from, total))
        calls["up"] = c
        c.run("PUT", "/v1/blob/\(id)" + (from > 0 ? "?from=\(from)" : ""), headers: ["Content-Type: application/octet-stream", "Content-Length: \(total - from)"], source: f) { [weak self] r in
            switch r {
            case .success: self?.arrived(n, id)
            case .failure(let e): self?.broke(n, e)
            }
        }
    }

    private func arrived(_ n: FileNote, _ id: String) {
        pause = Self.firstPause
        store["ticket:\(n.blob)"] = nil
        if !stopped.contains(n.blob) {
            try? FileManager.default.moveItem(at: sealed(n.blob), to: sealed(id))
            host.uploaded(n.blob, n.renamed(id))
        }
        ended(n.blob, nil, 0)
    }

    /// Stops an upload for good, or a download until it is asked for again.
    public func stop(_ name: String) {
        stopped.insert(name); wanted[name] = nil; store["want:\(name)"] = nil
        if let t = takes[name] { return leave(t, nil) }
        if sending == name { calls["up"]?.stop() } else if let c = calls["down:\(name)"] { c.stop() } else { all[name] = nil }
        host.changed()
    }

    public func fetch(_ n: FileNote) {
        let name = n.blob, total = n.size + Int64(Crypto.tag)
        guard !fetching.contains(name), !Self.has(dir, n) else { return }
        stopped.remove(name); wanted[name] = n
        let have = Self.size(part(name)) ?? 0
        if n.onPhone { return take(n, have, total) }
        guard let place = host.server()?.place else { return show(name, Progress(.waiting, have, n.size)) }
        fetching.insert(name)
        show(name, Progress(.moving, min(have, total), total))
        if have >= total { return open(n, total) }
        let to = part(name)
        var at = have
        let count = counter(name, have, total)
        let c = BlobCall(place, queue, idle: 330) { at += Int64($0); return at <= total && count($0) }
        calls["down:\(name)"] = c
        c.run("GET", "/v1/blob/\(name)", headers: have > 0 ? ["Range: bytes=\(have)-"] : [], sink: { code in
            if Self.size(to) == nil { FileManager.default.createFile(atPath: to.path, contents: nil) }
            guard let f = try? FileHandle(forWritingTo: to) else { return nil }
            // Anything but 206 is the whole file from its start
            if code != 206 { at = 0; try? f.truncate(atOffset: 0) } else { _ = try? f.seekToEnd() }
            return f
        }) { [weak self] r in
            guard let self else { return }
            self.calls["down:\(name)"] = nil
            switch r {
            case .success: self.open(n, total)
            case .failure(.refused(let code)): self.fetched(n, Progress(code == 404 ? .gone : .failed))
            case .failure(.link): self.fetched(n, Progress(.waiting, min(Self.size(to) ?? 0, n.size), n.size))
            case .failure(.stopped): self.fetched(n, self.stopped.contains(name) ? nil : Progress(.failed))
            }
        }
    }

    private func open(_ n: FileNote, _ total: Int64) {
        let from = part(n.blob), to = sealed(n.blob)
        worker.async { [weak self] in
            let size = Self.size(from) ?? 0
            // Ended early: continue later. Otherwise it opens or it is damaged.
            var end: Progress? = size < total ? Progress(.waiting, size, n.size) : Progress(.failed)
            if size == total, let key = n.key.unb64, let d = try? Data(contentsOf: from, options: .mappedIfSafe), Crypto.openFile(key, d) != nil, rename(from.path, to.path) == 0 { end = nil }
            else if size >= total { try? FileManager.default.removeItem(at: from) }
            self?.queue.async { [weak self] in self?.fetched(n, end) }
        }
    }

    private func fetched(_ n: FileNote, _ end: Progress?) {
        fetching.remove(n.blob)
        if n.owner != nil {
            // A damaged one is fetched once more by itself
            if end?.state == .failed, again.insert(n.blob).inserted { return fetch(n) }
            if end?.state != .waiting { store["want:\(n.blob)"] = nil }
        }
        show(n.blob, end)
        if end?.state == .waiting { pause = min(pause * 2, Self.lastPause); later(pause) } else { wanted[n.blob] = nil; pause = Self.firstPause }
    }

    // MARK: Straight from the other phone

    static let maxDirect: Int64 = (25 << 20) - Int64(Crypto.tag), maxAsk: Int64 = 65_536
    private static let dayPerson: Int64 = 100 << 20, dayAll: Int64 = 500 << 20, dayMs: Int64 = 86_400_000

    private final class Take {
        let n: FileNote, owner: String, total: Int64, file: FileHandle, count: (Int) -> Bool
        var at: Int64, asked: Int64, moved = Date()
        init(_ n: FileNote, _ owner: String, _ total: Int64, _ file: FileHandle, _ at: Int64, _ count: @escaping (Int) -> Bool) { self.n = n; self.owner = owner; self.total = total; self.file = file; self.at = at; asked = at; self.count = count }
    }

    private func take(_ n: FileNote, _ have: Int64, _ total: Int64) {
        let name = n.blob
        guard let owner = n.owner else { return show(name, Progress(.gone)) }
        store["want:\(name)"] = "1"
        if have >= total { fetching.insert(name); return open(n, total) }
        // One file at a time from each person
        guard let direct, direct.reaches(owner), !direct.busy(), !takes.values.contains(where: { $0.owner == owner }) else { return show(name, Progress(.waiting, have, n.size)) }
        let to = part(name)
        if have == 0 { FileManager.default.createFile(atPath: to.path, contents: nil) }
        guard let f = try? FileHandle(forWritingTo: to), (try? f.seekToEnd()) != nil else { return show(name, Progress(.failed)) }
        fetching.insert(name)
        let t = Take(n, owner, total, f, have, counter(name, have, total))
        takes[name] = t
        show(name, Progress(.moving, have, total))
        askFor(t); watch(t)
    }
    /// At most four questions are open.
    private func askFor(_ t: Take) {
        while t.asked < t.total, t.asked - t.at <= 3 * Self.maxAsk {
            let n = min(Self.maxAsk, t.total - t.asked)
            guard let blob = Bytes.unhex(t.n.theirs), direct?.send(t.owner, PhoneLan.Kind.ask, blob + Bytes.u64(t.asked) + PhoneLan.bytes(UInt32(n))) == true else { return leave(t, .waiting) }
            t.asked += n
        }
    }
    private func watch(_ t: Take) {
        queue.asyncAfter(deadline: .now() + 10) { [weak self, weak t] in
            guard let self, let t, self.takes[t.n.blob] === t else { return }
            if -t.moved.timeIntervalSinceNow > 20 || self.direct?.reaches(t.owner) != true { self.leave(t, .waiting) } else { self.watch(t) }
        }
    }
    private func leave(_ t: Take, _ s: State?, busy: Bool = false) {
        guard takes[t.n.blob] === t else { return }
        takes[t.n.blob] = nil
        try? t.file.close()
        fetched(t.n, s.map { Progress($0, $0 == .waiting ? min(t.at, t.n.size) : 0, t.n.size) })
        // This one is tried again after a pause, and so are the others while that phone is busy
        if busy { return }
        for n in wanted.values where n.owner == t.owner && n.blob != t.n.blob && all[n.blob]?.state == .waiting { fetch(n) }
    }
    /// A call begins. What was coming goes on after it.
    public func pauseDirect() { takes.values.forEach { leave($0, .waiting) } }
    /// This person can be reached. Goes on with what was wanted from them, also before the app was started again.
    public func reached(_ files: [FileNote]) {
        for n in files where n.owner != nil && wanted[n.blob] == nil && store["want:\(n.blob)"] != nil { fetch(n) }
        next()
    }

    public func onDirect(_ from: String, _ kind: UInt8, _ b: Data) {
        let blob = Bytes.hex(b.part(0, 16))
        if kind == PhoneLan.Kind.ask { return give(from, blob, b) }
        guard let t = takes.values.first(where: { $0.owner == from && $0.n.theirs == blob }) else { return }
        if kind == PhoneLan.Kind.none, b.last != 1 { pause = max(pause, 7.5) }
        if kind == PhoneLan.Kind.none { return leave(t, b.last == 1 ? .gone : .waiting, busy: b.last != 1) }
        let bytes = b.part(24, b.count)
        guard kind == PhoneLan.Kind.part, Bytes.read(b, 16, 8) == t.at, t.at + Int64(bytes.count) <= t.asked else { return }
        do { try t.file.write(contentsOf: bytes) } catch { fault("file.write", error); return leave(t, .failed) }
        t.at += Int64(bytes.count); t.moved = Date()
        guard t.count(bytes.count) else { return leave(t, nil) }
        guard t.at == t.total else { return askFor(t) }
        takes[t.n.blob] = nil
        try? t.file.close()
        open(t.n, t.total)
        next()
    }

    /// Whoever may not have it gets the same answer as for a file that never was, before anything else is said.
    private func give(_ to: String, _ blob: String, _ b: Data) {
        guard let direct, let name = Bytes.unhex(blob) else { return }
        func no(_ why: UInt8) { _ = direct.send(to, PhoneLan.Kind.none, name + Data([why])) }
        let from = Bytes.read(b, 16, 8), n = Bytes.read(b, 24, 4)
        guard let f = direct.given(to, blob), f.onPhone, f.owner == nil, Self.has(dir, f) else { return no(1) }
        let total = f.size + Int64(Crypto.tag), key = "\(to):\(blob)", day = now() / Self.dayMs
        guard (1...Self.maxAsk).contains(n), from >= 0, from <= total, n <= total - from else { return no(1) }
        var used = given[key] ?? (day, 0)
        if used.day != day { used = (day, 0) }
        guard used.bytes + n <= 3 * total else { return no(1) }
        if direct.busy() { return no(2) }
        // More than four open questions are not honest
        guard direct.backlog(to) + Int(n) <= 5 * Int(Self.maxAsk), let h = try? FileHandle(forReadingFrom: sealed(blob)) else { return }
        defer { try? h.close() }
        guard (try? h.seek(toOffset: UInt64(from))) != nil, let d = try? h.read(upToCount: Int(n)), Int64(d.count) == n else { return no(1) }
        given[key] = (day, used.bytes + n)
        for at in stride(from: 0, to: d.count, by: PhoneLan.maxPart) where !direct.send(to, PhoneLan.Kind.part, name + Bytes.u64(from + Int64(at)) + d.part(at, min(at + PhoneLan.maxPart, d.count))) { return }
    }

    /// Whether a file may come by itself today, and counts it. More than this waits for a tap.
    public func allows(_ n: FileNote) -> Bool {
        guard let owner = n.owner, n.size <= Self.maxDirect else { return false }
        let day = now() / Self.dayMs, size = max(n.size, 65_536)
        var o = store["taken"].flatMap { decode($0.data) } ?? [:]
        if o.int("day") != day { o = ["day": day] }
        let all = (o.int("all") ?? 0) + size, one = (o.int(owner) ?? 0) + size
        guard all <= Self.dayAll, one <= Self.dayPerson else { return false }
        o["all"] = all; o[owner] = one
        store["taken"] = String(decoding: encode(o), as: UTF8.self)
        return true
    }

    public func delete(_ name: String) { stop(name); [plain(name), sealed(name), part(name)].forEach(remove); store["ticket:\(name)"] = nil }

    /// Removes what no message mentions any more.
    public func sweep(_ keep: Set<String>) {
        for u in (try? FileManager.default.contentsOfDirectory(at: dir, includingPropertiesForKeys: [.contentModificationDateKey])) ?? [] {
            let old = (try? u.resourceValues(forKeys: [.contentModificationDateKey]))?.contentModificationDate ?? .now
            if !keep.contains(String(u.lastPathComponent.prefix(32))), old.timeIntervalSinceNow < -3600 { remove(u) }
        }
    }
}
