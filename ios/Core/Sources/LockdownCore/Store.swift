import Foundation
import SQLite3

public struct ChatRow: Identifiable {
    public let id: String, name: String?, last: Message, unread: Int
}

/// What is known about a server from a QR code, the network or manual entry.
public struct ServerInfo: Equatable {
    public var host: String, port: Int
    public var id: String?, fp: String?, name = ""
    public var code: String?, ssid: String?, pass: String?

    public init(host: String, port: Int, id: String? = nil, fp: String? = nil, name: String = "", code: String? = nil, ssid: String? = nil, pass: String? = nil) {
        self.host = host; self.port = port; self.id = id; self.fp = fp; self.name = name; self.code = code; self.ssid = ssid; self.pass = pass
    }

    /// http://IP:PORT/#id=..&tls=..&fp=..&c=..&w=..&p=..
    public static func fromQR(_ text: String) -> ServerInfo? {
        guard let u = URLComponents(string: text.trimmingCharacters(in: .whitespacesAndNewlines)), ["http", "https"].contains(u.scheme),
              let host = u.host, !host.isEmpty, let fragment = u.percentEncodedFragment else { return nil }
        var q: [String: String] = [:]
        for pair in fragment.split(separator: "&") {
            guard let i = pair.firstIndex(of: "=") else { continue }
            // Query encoding writes a space as a plus sign
            q[String(pair[..<i])] = String(pair[pair.index(after: i)...]).replacingOccurrences(of: "+", with: " ").removingPercentEncoding
        }
        let fp = q["fp"]?.lowercased()
        guard let port = q["tls"].flatMap(Int.init), (1...65535).contains(port), Bytes.isHex(fp, 64), Bytes.isHex(q["id"], 64) else { return nil }
        func some(_ k: String) -> String? { q[k].flatMap { $0.isEmpty ? nil : $0 } }
        return ServerInfo(host: host.trimmingCharacters(in: CharacterSet(charactersIn: "[]")), port: port, id: q["id"], fp: fp, code: some("c"), ssid: some("w"), pass: some("p"))
    }

    /// An address typed by hand. 7443 is the standard port; the browser page's port does not work here.
    public static func fromAddress(_ text: String) -> ServerInfo? {
        guard let m = text.trimmingCharacters(in: .whitespaces).wholeMatch(of: #/(https?://)?([0-9A-Za-z.\-]+)(?::(\d{1,5}))?/?/#) else { return nil }
        let typed = m.3.flatMap { Int($0) }
        let port = m.1 != nil ? 7443 : typed ?? 7443
        return (1...65535).contains(port) ? ServerInfo(host: String(m.2), port: port) : nil
    }
}

/// The phone's database. Use from one queue.
public final class Store {
    private var db: OpaquePointer?
    private var cache: [String: OpaquePointer] = [:]
    private var depth = 0

    /// A nil path keeps everything in memory.
    public init(path: String?) throws {
        guard sqlite3_open_v2(path ?? ":memory:", &db, SQLITE_OPEN_READWRITE | SQLITE_OPEN_CREATE | SQLITE_OPEN_FULLMUTEX, nil) == SQLITE_OK else { throw CoreError.database("open") }
        let schema = """
        PRAGMA journal_mode=WAL; PRAGMA secure_delete=ON;
        CREATE TABLE IF NOT EXISTS cards(id TEXT PRIMARY KEY, signKey TEXT, boxKey TEXT, name TEXT, ts INTEGER, sig TEXT);
        CREATE TABLE IF NOT EXISTS heard(id TEXT PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS blocked(id TEXT PRIMARY KEY);
        CREATE TABLE IF NOT EXISTS seen(k TEXT PRIMARY KEY, tag TEXT, until INTEGER);
        CREATE INDEX IF NOT EXISTS seen_tag ON seen(tag);
        CREATE TABLE IF NOT EXISTS carried(k TEXT PRIMARY KEY, env BLOB, hops INTEGER, mine INTEGER, expires INTEGER, added INTEGER);
        CREATE TABLE IF NOT EXISTS messages(k TEXT PRIMARY KEY, chat TEXT, sender TEXT, mine INTEGER, kind TEXT, text TEXT, time INTEGER, status TEXT, via TEXT, unread INTEGER);
        CREATE TABLE IF NOT EXISTS media(k TEXT PRIMARY KEY, data BLOB, heard INTEGER);
        CREATE INDEX IF NOT EXISTS messages_chat ON messages(chat, time);
        CREATE TABLE IF NOT EXISTS cursors(server TEXT, kind TEXT, seq INTEGER, PRIMARY KEY(server, kind));
        CREATE TABLE IF NOT EXISTS servers(id TEXT PRIMARY KEY, name TEXT, host TEXT, port INTEGER, fp TEXT, code TEXT, ssid TEXT, used INTEGER);
        CREATE TABLE IF NOT EXISTS acks(k TEXT PRIMARY KEY, sig TEXT, until INTEGER);
        CREATE TABLE IF NOT EXISTS owed(sender TEXT, id TEXT, PRIMARY KEY(sender, id));
        CREATE TABLE IF NOT EXISTS kv(k TEXT PRIMARY KEY, v TEXT);
        PRAGMA user_version=1;
        """
        guard sqlite3_exec(db, schema, nil, nil, nil) == SQLITE_OK else { throw CoreError.database(String(cString: sqlite3_errmsg(db))) }
    }

    deinit { cache.values.forEach { sqlite3_finalize($0) }; sqlite3_close(db) }

    // MARK: SQL

    private struct Row {
        let s: OpaquePointer
        func text(_ i: Int32) -> String? { sqlite3_column_text(s, i).map { String(cString: $0) } }
        func str(_ i: Int32) -> String { text(i) ?? "" }
        func int(_ i: Int32) -> Int64 { sqlite3_column_int64(s, i) }
        func blob(_ i: Int32) -> Data { sqlite3_column_blob(s, i).map { Data(bytes: $0, count: Int(sqlite3_column_bytes(s, i))) } ?? Data() }
    }
    private static let copy = unsafeBitCast(-1, to: sqlite3_destructor_type.self)

    @discardableResult
    private func q<T>(_ sql: String, _ args: Any?..., map: (Row) -> T) -> [T] {
        let s: OpaquePointer
        if let c = cache.removeValue(forKey: sql) { s = c } else {
            var p: OpaquePointer?
            guard sqlite3_prepare_v2(db, sql, -1, &p, nil) == SQLITE_OK, let p else { assertionFailure(String(cString: sqlite3_errmsg(db))); return [] }
            s = p
        }
        for (i, a) in args.enumerated() {
            let n = Int32(i + 1)
            switch a {
            case let v as String: sqlite3_bind_text(s, n, v, -1, Self.copy)
            case let v as Int64: sqlite3_bind_int64(s, n, v)
            case let v as Int: sqlite3_bind_int64(s, n, Int64(v))
            case let v as Bool: sqlite3_bind_int64(s, n, v ? 1 : 0)
            case let v as Data: _ = v.withUnsafeBytes { sqlite3_bind_blob(s, n, $0.baseAddress, Int32(v.count), Self.copy) }
            default: sqlite3_bind_null(s, n)
            }
        }
        var out: [T] = []
        while sqlite3_step(s) == SQLITE_ROW { out.append(map(Row(s: s))) }
        sqlite3_reset(s); sqlite3_clear_bindings(s)
        if let other = cache.updateValue(s, forKey: sql) { sqlite3_finalize(other) }
        return out
    }
    private func run(_ sql: String, _ a: Any?...) {
        switch a.count {
        case 0: q(sql) { _ in }
        case 1: q(sql, a[0]) { _ in }
        case 2: q(sql, a[0], a[1]) { _ in }
        case 3: q(sql, a[0], a[1], a[2]) { _ in }
        case 6: q(sql, a[0], a[1], a[2], a[3], a[4], a[5]) { _ in }
        case 8: q(sql, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7]) { _ in }
        case 10: q(sql, a[0], a[1], a[2], a[3], a[4], a[5], a[6], a[7], a[8], a[9]) { _ in }
        default: assertionFailure("argument count")
        }
    }

    /// Everything inside is saved together.
    func atomically(_ block: () -> Void) {
        if depth == 0 { sqlite3_exec(db, "BEGIN IMMEDIATE", nil, nil, nil) }
        depth += 1
        block()
        depth -= 1
        if depth == 0 { sqlite3_exec(db, "COMMIT", nil, nil, nil) }
    }

    // MARK: Seen, cards and blocking

    func isSeen(_ key: String) -> Bool { !q("SELECT 1 FROM seen WHERE k=?", key) { _ in 1 }.isEmpty }
    func isSeenTag(_ tag: String) -> Bool { !q("SELECT 1 FROM seen WHERE tag=? LIMIT 1", tag) { _ in 1 }.isEmpty }
    func markSeen(_ key: String, _ until: Int64) { run("REPLACE INTO seen VALUES(?,?,?)", key, Bytes.hex(PeerSession.tag(of: key)), until) }

    private func card(_ r: Row) -> Card { Card(signKey: r.str(1), boxKey: r.str(2), name: r.str(3), ts: r.int(4), sig: r.str(5)) }
    public func card(_ id: String) -> Card? { q("SELECT * FROM cards WHERE id=?", id, map: card).first }
    public func putCard(_ c: Card) { run("REPLACE INTO cards VALUES(?,?,?,?,?,?)", c.id, c.signKey, c.boxKey, c.name, c.ts, c.sig) }
    func isHeard(_ id: String) -> Bool { !q("SELECT 1 FROM heard WHERE id=?", id) { _ in 1 }.isEmpty }
    func confirm(_ id: String) { run("DELETE FROM heard WHERE id=?", id) }
    /// Keeps the latest 500 people known by radio alone. Those with messages stay.
    func hear(_ id: String) {
        run("REPLACE INTO heard VALUES(?)", id)
        for old in q("SELECT id FROM heard ORDER BY rowid DESC LIMIT -1 OFFSET 500", map: { $0.str(0) }) {
            if q("SELECT 1 FROM messages WHERE chat=? OR sender=? LIMIT 1", old, old, map: { _ in 1 }).isEmpty { run("DELETE FROM cards WHERE id=?", old) }
            confirm(old)
        }
    }
    /// A receipt that waits for the sender's card.
    func owe(_ sender: String, _ id: String) {
        run("REPLACE INTO owed VALUES(?,?)", sender, id)
        run("DELETE FROM owed WHERE rowid IN (SELECT rowid FROM owed ORDER BY rowid DESC LIMIT -1 OFFSET 2000)")
    }
    func takeOwed(_ sender: String) -> [String] {
        let all = q("SELECT id FROM owed WHERE sender=? ORDER BY rowid", sender) { $0.str(0) }
        if !all.isEmpty { run("DELETE FROM owed WHERE sender=?", sender) }
        return all
    }
    /// Whether I ever wrote to this person.
    public func wroteTo(_ id: String) -> Bool { !q("SELECT 1 FROM messages WHERE chat=? AND mine=1 LIMIT 1", id) { _ in 1 }.isEmpty }
    public func names() -> [String: String] { Dictionary(q("SELECT id,name FROM cards") { ($0.str(0), $0.str(1)) }, uniquingKeysWith: { a, _ in a }) }

    public func isBlocked(_ id: String) -> Bool { !q("SELECT 1 FROM blocked WHERE id=?", id) { _ in 1 }.isEmpty }
    public func setBlocked(_ id: String, _ on: Bool) { run(on ? "REPLACE INTO blocked VALUES(?)" : "DELETE FROM blocked WHERE id=?", id) }
    public func blocked() -> Set<String> { Set(q("SELECT id FROM blocked") { $0.str(0) }) }

    // MARK: Carrying

    func carried() -> [Carried] {
        q("SELECT env,hops,mine,expires FROM carried ORDER BY added, rowid") { r in
            Envelope.stored(r.blob(0)).map { Carried(env: $0, hops: Int(r.int(1)), mine: r.int(2) == 1, expires: r.int(3)) }
        }.compactMap { $0 }
    }
    func putCarried(_ c: Carried) {
        run("REPLACE INTO carried VALUES(?,?,?,?,?,?)", c.env.key, c.env.bytes, c.hops, c.mine, c.expires, Int64(Date().timeIntervalSince1970 * 1000))
        guard !c.mine else { return }
        // A cap on what we carry for others. My own messages are never dropped.
        run("DELETE FROM carried WHERE mine=0 AND k IN (SELECT k FROM carried WHERE mine=0 ORDER BY added DESC LIMIT -1 OFFSET 2000)")
        if (q("SELECT SUM(LENGTH(env)) FROM carried WHERE mine=0") { $0.int(0) }.first ?? 0) > 16 * 1024 * 1024 {
            run("DELETE FROM carried WHERE mine=0 AND k IN (SELECT k FROM carried WHERE mine=0 ORDER BY added LIMIT 100)")
        }
    }
    func dropCarried(_ key: String) { run("DELETE FROM carried WHERE k=?", key) }
    public func carriedForOthers() -> Int { Int(q("SELECT COUNT(*) FROM carried WHERE mine=0") { $0.int(0) }.first ?? 0) }

    func acks() -> [Ack] { q("SELECT k,sig FROM acks ORDER BY until") { Ack(key: $0.str(0), sig: $0.str(1)) } }
    /// False if already known.
    func putAck(_ a: Ack, _ until: Int64) -> Bool {
        guard q("SELECT 1 FROM acks WHERE k=?", a.key, map: { _ in 1 }).isEmpty else { return false }
        run("REPLACE INTO acks VALUES(?,?,?)", a.key, a.sig, until)
        run("DELETE FROM acks WHERE rowid IN (SELECT rowid FROM acks ORDER BY rowid DESC LIMIT -1 OFFSET 5000)")
        return true
    }

    // MARK: Messages

    private static let columns = "k,chat,sender,mine,kind,text,time,status,via"
    private func message(_ r: Row) -> Message {
        Message(key: r.str(0), chat: r.str(1), sender: r.str(2), mine: r.int(3) == 1, kind: .init(rawValue: r.str(4)) ?? .unsupported, text: r.str(5),
                time: r.int(6), status: Status(rawValue: r.str(7)) ?? .saved, via: r.str(8))
    }
    public func add(_ m: Message) { run("REPLACE INTO messages VALUES(?,?,?,?,?,?,?,?,?,?)", m.key, m.chat, m.sender, m.mine, m.kind.rawValue, m.text, m.time, m.status.rawValue, m.via, !m.mine) }
    public func message(_ key: String) -> Message? { q("SELECT \(Self.columns) FROM messages WHERE k=?", key, map: message).first }
    func setStatus(_ key: String, _ s: Status, _ via: String) { run("UPDATE messages SET status=?, via=? WHERE k=?", s.rawValue, via, key) }
    /// The last 500, oldest first.
    public func messages(_ chat: String) -> [Message] {
        q("SELECT \(Self.columns) FROM messages WHERE chat=? ORDER BY time DESC, rowid DESC LIMIT 500", chat, map: message).reversed()
    }
    public func lastMessage(_ chat: String) -> Message? { q("SELECT \(Self.columns) FROM messages WHERE chat=? ORDER BY time DESC, rowid DESC LIMIT 1", chat, map: message).first }
    public func markRead(_ chat: String) { run("UPDATE messages SET unread=0 WHERE chat=? AND unread=1", chat) }
    public func deleteMessage(_ key: String) { run("DELETE FROM media WHERE k=?", key); run("DELETE FROM messages WHERE k=?", key) }
    public func deleteChat(_ chat: String) {
        run("DELETE FROM media WHERE k IN (SELECT k FROM messages WHERE chat=?)", chat); run("DELETE FROM messages WHERE chat=?", chat)
    }

    // MARK: Voice and files

    /// The sound of a voice message, kept beside the message.
    func putMedia(_ key: String, _ d: Data, heard: Bool) { run("REPLACE INTO media VALUES(?,?,?)", key, d, heard) }
    public func media(_ key: String) -> Data? { q("SELECT data FROM media WHERE k=?", key) { $0.blob(0) }.first }
    public func setHeard(_ key: String) { run("UPDATE media SET heard=1 WHERE k=?", key) }
    public func unheard(_ chat: String) -> Set<String> { Set(q("SELECT media.k FROM media JOIN messages ON messages.k=media.k WHERE chat=? AND heard=0", chat) { $0.str(0) }) }
    /// A file that is not on a server yet is a message whose key begins with this.
    public static let out = "out:"
    public func outgoing() -> [Message] { q("SELECT \(Self.columns) FROM messages WHERE k LIKE 'out:%' AND status='saved' ORDER BY time, rowid", map: message) }
    public func files(_ chat: String? = nil) -> [FileNote] { q("SELECT text FROM messages WHERE kind='file' AND (chat=?1 OR ?1 IS NULL)", chat) { FileNote.from(text: $0.str(0)) }.compactMap { $0 } }
    public func unread(_ chat: String) -> Int { Int(q("SELECT COUNT(*) FROM messages WHERE chat=? AND unread=1", chat) { $0.int(0) }.first ?? 0) }
    /// Private chats, newest first.
    public func chats() -> [ChatRow] {
        let last = q("SELECT \(Self.columns) FROM messages WHERE rowid IN (SELECT (SELECT rowid FROM messages x WHERE x.chat=c.chat ORDER BY time DESC, rowid DESC LIMIT 1) FROM (SELECT DISTINCT chat FROM messages WHERE chat<>?) c) ORDER BY time DESC", Engine.roomChat, map: message)
        return last.map { ChatRow(id: $0.chat, name: card($0.chat)?.name, last: $0, unread: unread($0.chat)) }
    }

    // MARK: Servers

    func cursor(_ server: String, _ kind: String) -> Int64 { q("SELECT seq FROM cursors WHERE server=? AND kind=?", server, kind) { $0.int(0) }.first ?? 0 }
    func setCursor(_ server: String, _ kind: String, _ seq: Int64) { run("REPLACE INTO cursors VALUES(?,?,?)", server, kind, seq) }

    public func servers() -> [ServerInfo] {
        q("SELECT id,name,host,port,fp,code,ssid FROM servers ORDER BY used DESC") {
            ServerInfo(host: $0.str(2), port: Int($0.int(3)), id: $0.str(0), fp: $0.text(4), name: $0.str(1), code: $0.text(5), ssid: $0.text(6))
        }
    }
    public func putServer(_ s: ServerInfo, _ now: Int64) {
        guard let id = s.id else { return }
        run("REPLACE INTO servers VALUES(?,?,?,?,?,?,?,?)", id, s.name, s.host, s.port, s.fp, s.code, s.ssid, now)
    }
    public func dropServer(_ id: String) { run("DELETE FROM servers WHERE id=?", id); run("DELETE FROM cursors WHERE server=?", id) }

    public subscript(_ k: String) -> String? {
        get { q("SELECT v FROM kv WHERE k=?", k) { $0.str(0) }.first }
        set { if let newValue { run("REPLACE INTO kv VALUES(?,?)", k, newValue) } else { run("DELETE FROM kv WHERE k=?", k) } }
    }

    public func cleanup(_ now: Int64) {
        atomically {
            run("DELETE FROM carried WHERE expires<?", now)
            run("UPDATE messages SET status='expired' WHERE mine=1 AND time<? AND (status='saved' OR (status='onWay' AND chat<>?))", now - Engine.ttl * 1000, Engine.roomChat)
            run("DELETE FROM acks WHERE until<?", now)
            run("DELETE FROM seen WHERE until<?", now)
            run("DELETE FROM cursors WHERE kind LIKE 'up:%' AND seq<?", now - 10 * Engine.day)
        }
    }
}
