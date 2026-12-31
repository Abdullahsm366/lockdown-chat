import Foundation
import Network
import Security

/// Another server of the neighbourhood. `fp` is its certificate fingerprint, if that server signed it.
public struct AreaServer: Identifiable, Equatable { public let id: String, name: String, hops: Int, fp: String? }

/// One step of the way to another person, with its last measured round trip. -1 if there is none yet.
public struct PathLink: Equatable { public let name: String, ms: Int }

/// The owner of a server keeps a record of its members' calls and devices, for this many days. `v` changes when it holds more.
public struct RecordRule: Equatable {
    public let v: Int, days: Int
    /// The record this app explains to people. A server that keeps more is not joined.
    static let known = 1
    /// The server keeps a record that this app cannot explain.
    static func isStrange(_ o: Any?) -> Bool { o != nil && !(o is NSNull) && RecordRule(o)?.v != known }
    init?(_ o: Any?) {
        guard let o = o as? JSON, let v = o.int("v"), let days = o.int("days"), v > 0, days > 0 else { return nil }
        self.v = Int(v); self.days = Int(days)
    }
    public init(v: Int, days: Int) { self.v = v; self.days = days }
}

/// One session with a server. Everything runs on the engine's queue.
///
/// It uses the Network framework and not URLSession, because the server's certificate is self-signed and
/// recognised by its fingerprint alone.
public final class ServerClient: Link {
    public struct Events {
        public var ready: (_ info: ServerInfo, _ keepDays: Int) -> Void = { _, _ in }
        public var presence: (Set<String>) -> Void = { _ in }
        public var notice: (String) -> Void = { _ in }
        /// The server's clock, before anything that depends on time.
        public var serverTime: (Int64) -> Void = { _ in }
        public var area: ([AreaServer], Int) -> Void = { _, _ in }
        /// False means that trying again by itself is useless or not allowed.
        public var closed: (_ code: String?, _ retry: Bool) -> Void = { _, _ in }
        public var changed: () -> Void = {}
        public var live: (_ from: String, _ data: Data) -> Void = { _, _ in }
        /// Nil when the server does not say who.
        public var notOnline: (_ to: String?) -> Void = { _ in }
        /// The person has to be told what this server records, and has not agreed to it yet. Before joining, the connection ends here.
        public var record: (_ server: ServerInfo, RecordRule) -> Void = { _, _ in }
        public var path: (_ to: String, [PathLink]) -> Void = { _, _ in }
        /// The answer to a problem report. Without a code it was taken.
        public var report: (_ id: String, _ code: String?) -> Void = { _, _ in }
        public init() {}
    }

    public static let via = "server"
    private static let room = "room", members = "members", devs = "devs", up = "up:"
    private static let burst = 60, maxFrame = 1 << 20
    private static let fatal: Set = ["bad_request", "bad_version", "bad_card", "bad_signature", "bad_code", "join_closed", "blocked", "rate_limited", "server_full", "server_error", "replaced", "device_removed"]
    private static let noRetry: Set = ["bad_version", "bad_card", "bad_signature", "bad_code", "join_closed", "blocked", "replaced", "fingerprint_changed", "server_changed", "old_server", "record", "cannot_hide", "closed_by_app", "device_removed", "old_login"]

    public let label = ServerClient.via
    public let isServerLink = true
    private let engine: Engine, info: ServerInfo, queue: DispatchQueue, events: Events
    private let myCard: () -> Card
    private var store: Store { engine.store }

    private var link: NWConnection?
    private var seenFp: String?
    private var serverId = "", serverName = ""
    private var ready = false, closed = false
    private var fatalCode: String?
    private var online = Set<String>(), away = Set<String>()
    private var videoIn: Int64 = 0, videoOut: Int64 = 0, videoConfirmed: Int64 = 0
    /// What waits for the server's `stored`, in order.
    private var unsent: [(key: String, c: Carried)] = []
    private var inFlight = Set<String>(), refused = Set<String>()
    private var tokens = ServerClient.burst
    private var backoff: [String: Double] = [:]
    private var hadGrants = false
    private var canHide = false, knowsDevices = false
    /// Nil when this server takes no problem reports. Otherwise, whether its owner passes them on to the project's website now.
    public private(set) var reports: Bool?
    public func send(_ r: Report, site: Bool) -> Bool {
        guard ready, !closed, !linksOnly, reports != nil else { return false }
        tx(["t": "report", "site": site, "report": r.json])
        return true
    }
    /// An attempt to link two devices. On its own connection, or on the ordinary one of the device that has the account.
    private weak var linking: Linking?
    private let linksOnly: Bool
    /// Hidden mode was turned on or off. False if this server does not know it.
    public func hide(_ on: Bool) -> Bool {
        guard canHide, ready, !closed else { return false }
        tx(["t": "hide", "on": on])
        return true
    }
    /// What this server records about me now. Nothing without my agreement.
    public private(set) var recording: RecordRule?
    /// The kind of phone, for a record that the person agreed to. Nothing here tells two phones of one kind apart.
    private let device: [String: String]
    /// The largest encrypted file this server takes.
    public private(set) var maxBlob: Int64 = 25 << 20
    private var tickets: [String: (String?, String?) -> Void] = [:], asked = 0

    public init(_ engine: Engine, _ info: ServerInfo, queue: DispatchQueue, card: @escaping () -> Card, device: [String: String] = [:], linking: Linking? = nil, events: Events) {
        self.linking = linking; linksOnly = linking != nil
        self.device = device.mapValues { String($0.prefix(40)) }
        self.engine = engine; self.info = info; self.queue = queue; myCard = card; self.events = events
    }

    // MARK: Connection

    public func connect() {
        var u = URLComponents()
        u.scheme = "wss"; u.host = info.host.contains(":") ? "[\(info.host)]" : info.host; u.port = info.port; u.path = "/v1/ws"
        guard let url = u.url else { return finish("unreachable") }
        let expected = info.fp
        let p = NWParameters.pinned(expected, queue) { [weak self] got in
            if let expected, expected != got { self?.fatalCode = "fingerprint_changed" } else { self?.seenFp = got }
        }
        let ws = NWProtocolWebSocket.Options()
        ws.autoReplyPing = true; ws.maximumMessageSize = Self.maxFrame
        p.defaultProtocolStack.applicationProtocols.insert(ws, at: 0)
        let c = NWConnection(to: .url(url), using: p)
        link = c
        c.stateUpdateHandler = { [weak self] s in
            switch s {
            // Waiting would try forever by itself. Node decides when and where to try next.
            case .failed, .waiting: self?.finish("unreachable")
            default: break
            }
        }
        c.start(queue: queue)
        read(c)
        later(20) { if !$0.ready { $0.finish("timeout") } }
        keepAlive()
    }

    /// Notices a server that vanished without closing.
    private func keepAlive() {
        later(20) { me in
            guard let link = me.link else { return }
            let meta = NWProtocolWebSocket.Metadata(opcode: .ping)
            var answered = false
            meta.setPongHandler(me.queue) { if $0 == nil { answered = true } }
            link.send(content: Data("p".utf8), contentContext: .init(identifier: "ping", metadata: [meta]), completion: .contentProcessed { _ in })
            me.later(15) { if !answered { $0.finish("unreachable") } }
            me.keepAlive()
        }
    }

    public func close() { finish("closed_by_app") }

    private func finish(_ reason: String?) {
        guard !closed else { return }
        closed = true
        engine.detach(self)
        engine.devices.offline(self)
        linking?.lost(fatalCode ?? reason ?? "away")
        let asked = tickets.values
        tickets = [:]
        asked.forEach { $0(nil, nil) }
        link?.stateUpdateHandler = nil
        link?.cancel(); link = nil
        let code = fatalCode ?? reason
        events.closed(code, !Self.noRetry.contains(code ?? ""))
    }

    private func later(_ seconds: Double, _ block: @escaping (ServerClient) -> Void) {
        queue.asyncAfter(deadline: .now() + seconds) { [weak self] in if let self, !self.closed { block(self) } }
    }

    private func read(_ c: NWConnection) {
        c.receiveMessage { [weak self] data, context, _, error in
            guard let self, !self.closed else { return }
            let meta = context?.protocolMetadata(definition: NWProtocolWebSocket.definition) as? NWProtocolWebSocket.Metadata
            if error != nil || meta == nil || meta?.opcode == .close { return self.finish(self.ready ? nil : "unreachable") }
            if meta?.opcode == .text, let data { self.handle(data) }
            if !self.closed { self.read(c) }
        }
    }

    private func tx(_ o: JSON) {
        link?.send(content: encode(o), contentContext: .init(identifier: "text", metadata: [NWProtocolWebSocket.Metadata(opcode: .text)]), isComplete: true, completion: .contentProcessed { _ in })
    }

    // MARK: Frames

    private func handle(_ data: Data) {
        guard let o = decode(data) else { return finish("bad_server") }
        switch o.str("t") {
        case "hello": hello(o)
        case "error": error(o)
        case "log" where ready:
            recording = nil
            if RecordRule.isStrange(o["log"]) { fatalCode = "bad_version"; return finish(nil) }
            if let r = RecordRule(o["log"]) { if Self.agreed(store, serverId, r) { agree(r) } else { events.record(full, r) } }
            events.changed()
        case "ready" where linksOnly:
            guard !serverId.isEmpty, !ready, o.int("link") == 1 else { return finish("bad_server") }
            ready = true
            linking?.begin { [weak self] in self?.tx($0) }
        case "ready":
            guard !serverId.isEmpty, !ready else { return finish("bad_server") }
            let n = String(o.str("name").prefix(60))
            if !n.isEmpty { serverName = n }
            if let most = o.int("maxBlob"), most > 0 { maxBlob = most }
            started(Int(o.int("keepDays") ?? 7))
        case _ where !ready: break
        case "link", "link.open", "link.end": linking?.handle(o)
        case _ where linksOnly: break
        case "devs":
            engine.devices.handle(o)
            if let seq = o.int("seq") { store.setCursor(serverId, Self.devs, seq) }
            events.changed()
        case "report.ok": events.report(o.str("id"), nil)
        case "report.no": events.report(o.str("id"), o.str("code"))
        case "devs.ok": engine.devices.taken(o.int("n"))
        case "members":
            store.atomically {
                (o["list"] as? [Any] ?? []).forEach { if let c = Card.from($0 as? JSON) { engine.learn(c) } }
                // Only the last page has it
                if let seq = o.int("seq") { store.setCursor(serverId, Self.members, seq) }
            }
            events.changed()
        case "presence":
            if let all = o["online"] as? [String] { online = Set(all) }
            let id = o.str("id")
            if !id.isEmpty { if o.bool("on") { online.insert(id) } else { online.remove(id) } }
            present()
        case "area":
            away.formUnion(o["on"] as? [String] ?? []); away.subtract(o["off"] as? [String] ?? [])
            let list = (o["servers"] as? [JSON] ?? []).map {
                AreaServer(id: $0.str("id"), name: String($0.str("name").prefix(60)), hops: Int($0.int("hops") ?? 0), fp: vouched($0.str("id"), $0.str("fp"), $0.str("fpSig")))
            }
            events.area(list, Int(o.int("known") ?? 0))
            present()
        case "env":
            guard let seq = o.int("seq") else { return }
            // Unacknowledged, it stays on the server and comes again
            if receive(o) != .tooEarly { tx(["t": "ack", "seq": seq]) }
        case "room":
            guard let seq = o.int("seq") else { return }
            receive(o)
            store.setCursor(serverId, Self.room, seq)
        case "relay", "urgent": receive(o)
        case "reach":
            guard Bytes.isHex(o.str("id"), 32), let n = o.int("servers"), (0...100_000).contains(n) else { return }
            let mine = "\(engine.me.id):\(o.str("id"))"
            store.helpReached(copies[mine] ?? mine, Int(n))
            events.changed()
        case "stored":
            guard let key = match(o) else { return }
            unsent.removeAll { $0.key == key }
            inFlight.remove(key); backoff[key] = nil
            uploaded(key)
            engine.handedOver(copies[key] ?? key, label)
            events.changed()
        case "blob.ticket":
            let id = o.str("id"), good = Bytes.isHex(id, 32)
            tickets.removeValue(forKey: o.str("req"))?(good ? id : nil, good ? nil : o.str("error"))
        case "live":
            guard let d = o.str("data").unb64 else { return }
            // Video has to be confirmed, or the server stops sending it
            if o.int("p") == 2 { videoIn += Int64(d.count); tx(["t": "got", "n": videoIn]) }
            events.live(o.str("from"), d)
        case "got": videoConfirmed = min(max(o.int("n") ?? 0, 0), videoOut)
        case "path":
            let links = (o["links"] as? [JSON] ?? []).prefix(12).map { PathLink(name: String($0.str("name").prefix(60)), ms: Int($0.int("ms") ?? -1)) }
            events.path(o.str("to"), links)
        default: break
        }
    }

    @discardableResult
    private func receive(_ o: JSON) -> Engine.Outcome {
        guard let b = o.str("env").unb64 else { return .rejected }
        // Already stored on this server, so it is not sent back
        if o.str("t") != "env", let k = Envelope.keyOf(b) { uploaded(k) }
        let r = engine.receive(b, hops: Engine.maxHops, via: label, from: self)
        if r == .new { events.changed() }
        return r
    }

    /// A neighbour's fingerprint counts only if that neighbour signed it with its own identity.
    private func vouched(_ id: String, _ fp: String, _ sig: String) -> String? {
        guard Bytes.isHex(fp, 64), Bytes.isHex(id, 64), let pub = Bytes.unhex(id), let s = sig.unb64 else { return nil }
        return Crypto.verify(pub, "LDC1-fp\n\(fp)".data, s) ? fp : nil
    }

    private func present() { events.presence(online.union(away).filter { !engine.devices.isMe($0) }) }

    private func hello(_ o: JSON) {
        let id = o.str("serverId"), nonce = o.str("nonce")
        guard serverId.isEmpty, Bytes.isHex(id, 64), Bytes.isHex(nonce, 64) else { return finish("bad_server") }
        if let want = info.id, want != id { fatalCode = "server_changed"; return finish(nil) }
        guard let fp = seenFp else { return finish("bad_server") }
        // The id is only what the server says of itself. Nothing is signed for it or saved until its certificate fits what we know.
        if info.fp == nil, let old = store.servers().first(where: { $0.id == id })?.fp, old != fp { fatalCode = "fingerprint_changed"; return finish(nil) }
        let named = (o.int("auth") ?? 0) >= 2
        if !named, info.fp == nil { fatalCode = "old_server"; return finish(nil) }
        if let t = o.int("now"), t > 0 { events.serverTime(t) }
        serverId = id
        serverName = String(o.str("name").prefix(60))
        var auth: JSON = ["t": "auth", "v": 1, "card": myCard().json, "sig": engine.me.authSignature(id, nonce),
            "joinProof": info.code.map { engine.me.joinProof($0, nonce) } ?? "",
            "roomAfter": store.cursor(id, Self.room), "membersAfter": store.cursor(id, Self.members)]
        if named { auth["fp"] = fp; auth["sig"] = engine.me.authSignature(id, nonce, fp: fp) }
        // The server may send urgent requests before the rest of the room
        if (o.int("req") ?? 0) >= 1 { auth["req"] = 1 }
        knowsDevices = (o.int("dev") ?? 0) >= 1
        if linksOnly {
            // The server stores nothing about this connection, and it asks for no code
            guard knowsDevices else { fatalCode = "old_server_link"; return finish(nil) }
            return tx(["t": "auth", "v": 1, "card": myCard().json, "link": 1, "fp": fp, "sig": engine.me.authSignature(id, nonce, fp: fp)])
        }
        if knowsDevices {
            auth["dev"] = 1; auth["devsAfter"] = store.cursor(id, Self.devs)
            if let l = engine.devices.login { auth["devs"] = l }
        }
        canHide = (o.int("hide") ?? 0) >= 1
        if let r = o["rep"] as? JSON, (r.int("v") ?? 0) >= 1 { reports = r.bool("site") }
        if engine.hidden {
            // An older server would show me to everyone. The person decides.
            guard canHide else { fatalCode = "cannot_hide"; return finish(nil) }
            auth["hide"] = true
        }
        if RecordRule.isStrange(o["log"]) { fatalCode = "bad_version"; return finish(nil) }
        if let r = RecordRule(o["log"]) {
            guard Self.agreed(store, id, r) else { events.record(full, r); fatalCode = "record"; return finish(nil) }
            recording = r
            auth["log"] = ["v": r.v, "days": r.days]; auth["device"] = device
        }
        tx(auth)
    }

    // MARK: The server's record

    private static func agreed(_ s: Store, _ id: String, _ r: RecordRule) -> Bool {
        let old = (s["log:\(id)"] ?? "").split(separator: " ").compactMap { Int($0) }
        return old.count == 2 && old[0] == r.v && old[1] >= r.days
    }
    /// The person read what the server records and goes on.
    public static func agree(_ s: Store, _ id: String, _ r: RecordRule) { s["log:\(id)"] = "\(r.v) \(r.days)" }
    /// The same while connected.
    public func agree(_ r: RecordRule) {
        guard ready, !closed else { return }
        recording = r
        tx(["t": "log.ok", "log": ["v": r.v, "days": r.days], "device": device])
    }

    private var full: ServerInfo {
        var s = info
        s.id = serverId; s.name = serverName; s.fp = seenFp ?? info.fp
        return s
    }

    private func started(_ keepDays: Int) {
        ready = true
        engine.attach(self)
        events.ready(full, keepDays)
        for c in engine.live() where store.cursor(serverId, Self.up + c.env.key) == 0 { queueUp(c) }
        store.acks().filter { store.cursor(serverId, Self.up + $0.key) == 0 }.forEach(offerAck)
        grantsChanged()
        if knowsDevices { engine.devices.online(self) }
        refill()
        pump()
    }

    // MARK: Devices

    func tell(_ o: JSON) { if ready, !closed { tx(o) } }
    func after(_ seconds: Double, _ block: @escaping () -> Void) { later(seconds) { _ in block() } }
    /// Links another device from this one, which has the account.
    public func link(_ l: Linking) {
        guard ready, !closed, knowsDevices else { return l.lost("old_server_link") }
        linking = l
        l.begin { [weak self] in self?.tx($0) }
    }

    // MARK: Files

    var id: String { serverId }
    /// Where files go, with the certificate seen on this connection.
    var place: BlobCall.Place? { ready && !closed ? seenFp.map { .init(host: info.host, port: info.port, fp: $0) } : nil }
    /// Asks for room for a file. `done` gets its name on the server, or an error, or neither if no answer came.
    func ticket(_ size: Int64, _ done: @escaping (_ id: String?, _ error: String?) -> Void) {
        guard ready, !closed else { return done(nil, nil) }
        let req = "f\(asked)"
        asked += 1; tickets[req] = done
        tx(["t": "blob.new", "req": req, "size": size])
        later(15) { $0.tickets.removeValue(forKey: req)?(nil, nil) }
    }

    // MARK: Live traffic

    /// Bytes of video sent and not confirmed yet.
    public var videoBacklog: Int64 { videoOut - videoConfirmed }
    /// False when not connected. It can be lost, and nothing sends it again.
    public func live(_ to: String, _ priority: Int, _ data: Data) -> Bool {
        guard ready, !closed else { return false }
        if priority == 2 { videoOut += Int64(data.count) }
        tx(["t": "live", "to": to, "p": priority, "data": data.b64])
        return true
    }
    public func askPath(_ to: String) { if ready, !closed { tx(["t": "path", "to": to]) } }

    // MARK: Sending

    public func offerAck(_ a: Ack) {
        guard ready, !closed else { return }
        tx(["t": "ack.for", "key": a.key, "sig": a.sig])
        uploaded(a.key)
    }

    public func grantsChanged() {
        guard ready, !closed else { return }
        let g = engine.grants()
        if g.isEmpty && !hadGrants { return }
        hadGrants = !g.isEmpty
        tx(["t": "proxy", "list": g.map { ["card": $0.card.json, "until": $0.until, "sig": $0.sig] as JSON }])
    }

    private func queueUp(_ c: Carried) { if !unsent.contains(where: { $0.key == c.env.key }) { unsent.append((c.env.key, c)) } }
    public func offer(_ c: Carried) { queueUp(c); pump() }

    /// Sends slower than the server's limit. An envelope waits here until its `stored` reply.
    private func pump() {
        guard ready, !closed else { return }
        for (k, c) in unsent where !refused.contains(k) && !inFlight.contains(k) {
            if tokens <= 0 { return }
            inFlight.insert(k)
            tokens -= 1
            tx(["t": "send", "env": c.env.bytes.b64])
        }
    }
    private func refill() { later(1.2) { $0.tokens = min($0.tokens + 1, Self.burst); $0.pump(); $0.refill() } }

    /// Copies of my requests with the date of this server, and the key of the real one.
    private var copies: [String: String] = [:]
    private func redate(_ key: String) {
        switch engine.redate(key) {
        // Only my own are given up. What I carry for others may be fine for the next server.
        case .no: if key.hasPrefix(engine.me.id) && copies[key] == nil { engine.expired(key) }
        case .keep, .again: break
        case .only(let e):
            copies[e.key] = key
            queueUp(Carried(env: e, hops: Engine.maxHops, mine: true, expires: .max))
            pump()
        }
    }

    private func uploaded(_ key: String) { store.setCursor(serverId, Self.up + key, engine.now()) }

    /// The server replies with id and to only, so match them with what we sent.
    private func match(_ o: JSON) -> String? {
        let id = o.str("id"), to = o.str("to")
        return id.isEmpty ? nil : unsent.first { $0.c.env.idHex == id && (to.isEmpty || $0.c.env.type == Envelope.room || $0.c.env.recipientId == to) }?.key
    }

    private func error(_ o: JSON) {
        let code = o.str("code")
        if let l = linking, l.step != .done, l.step != .failed, linksOnly || ["link_busy", "link_full", "not_primary"].contains(code) { return l.handle(o) }
        if ["is_account", "bad_devs", "old_devs"].contains(code) { engine.devices.taken(nil); return events.changed() }
        if ["bad_merge", "no_devs", "merge_circle", "is_merged", "merge_stopped", "unknown_merge", "hidden"].contains(code) { return events.notice(code) }
        // An error about someone I relay for, not about my own connection
        if o["who"] != nil { return events.notice("proxy_\(code)") }
        if code == "not_online" { let to = o.str("to"); return events.notOnline(to.isEmpty ? nil : to) }
        if Self.fatal.contains(code) { fatalCode = code; return finish(nil) }
        if let key = match(o) {
            switch code {
            case "slow_down", "queue_full", "storage_full":
                let wait = backoff[key] ?? 5
                backoff[key] = min(wait * 2, 300)
                later(wait) { $0.inFlight.remove(key); $0.pump() }
            case "expired", "bad_envelope":
                unsent.removeAll { $0.key == key }
                uploaded(key)
                if code == "expired" { redate(key) }
            case "bad_time" where engine.isMyRequest(key):
                unsent.removeAll { $0.key == key }
                uploaded(key)
                redate(key)
            // Stays saved, to arrive another way
            default: refused.insert(key)
            }
        }
        events.notice(code)
        events.changed()
    }
}

extension NWParameters {
    /// TLS to a server of the neighbourhood. Its certificate's fingerprint is its identity, not a name or an issuer.
    static func pinned(_ expected: String?, _ queue: DispatchQueue, seen: @escaping (String) -> Void) -> NWParameters {
        let tls = NWProtocolTLS.Options()
        sec_protocol_options_set_verify_block(tls.securityProtocolOptions, { _, trust, done in
            let chain = SecTrustCopyCertificateChain(sec_trust_copy_ref(trust).takeRetainedValue()) as? [SecCertificate]
            guard let first = chain?.first else { return done(false) }
            let got = Bytes.hex(Crypto.sha256(SecCertificateCopyData(first) as Data))
            seen(got)
            done(expected == nil || expected == got)
        }, queue)
        let tcp = NWProtocolTCP.Options()
        tcp.connectionTimeout = 8; tcp.noDelay = true
        let p = NWParameters(tls: tls, tcp: tcp)
        // The server is on the local network. Without this, a Wi-Fi without internet could be passed over for mobile data.
        p.prohibitedInterfaceTypes = [.cellular]
        p.preferNoProxies = true
        return p
    }
}
