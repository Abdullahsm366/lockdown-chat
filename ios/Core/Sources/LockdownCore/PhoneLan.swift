import Foundation
import Network

/// Phones on one router talk directly, without a server and without the internet. The same format as the Android app:
/// `hello "LDS1" || token(8)`, then records `kind(1) || length(4) || bytes`. Kind 0 is a frame of `PeerSession`,
/// 1 the count of frames taken so far, 2 a sign of life. Between two apps that know how, everything after hello is sealed
/// (`LinkSeal`, kinds 8 to 10). An older app goes on in the open. The phones find each other with Bonjour.
/// Everything runs on `queue`.
public final class PhoneLan {
    public static let type = "_lockdownpeer._tcp"
    static let magic = Data("LDS1".utf8), port: UInt16 = 47654
    enum Kind { static let frame: UInt8 = 0, taken: UInt8 = 1, life: UInt8 = 2, live: UInt8 = 3, got: UInt8 = 4, ask: UInt8 = 5, part: UInt8 = 6, none: UInt8 = 7, key: UInt8 = 8, answer: UInt8 = 9, sealed: UInt8 = 10 }
    /// Room for the kind and the tag of a sealed record is left in every frame.
    static let maxRecord = 256 * 1024, maxFrame = maxRecord - 17, maxQueued = 8 << 20, maxLinks = 24, maxFresh = 16

    public struct Host {
        let card: () -> Card, now: () -> Int64
        let mayJoin: (Card) -> Bool
        /// True if messages may have come, false if only the links changed.
        let changed: (Bool) -> Void
        /// Live traffic of calls and push-to-talk, and a word about a file: its kind and content.
        public var live: (_ from: String, _ data: Data) -> Void = { _, _ in }
        public var file: (_ from: String, _ kind: UInt8, _ content: Data) -> Void = { _, _, _ in }
        /// Calls and files work with this person from now on.
        public var able: (_ id: String) -> Void = { _ in }
        public var inCall: (_ id: String) -> Bool = { _ in false }
        public init(card: @escaping () -> Card, now: @escaping () -> Int64, mayJoin: @escaping (Card) -> Bool, changed: @escaping (Bool) -> Void) {
            self.card = card; self.now = now; self.mayJoin = mayJoin; self.changed = changed
        }
    }

    private let queue: DispatchQueue, engine: Engine, label: String, host: Host
    /// Random for each start, so nobody can follow a phone from one day to the next.
    private(set) var token = Crypto.random(8)
    private var listener: NWListener?, browser: NWBrowser?, timer: DispatchSourceTimer?
    private var links: [Wire] = []
    private struct Seen { var endpoint: NWEndpoint, since: Double, retryAt = 0.0, failures = 0 }
    private var seen: [String: Seen] = [:]
    public private(set) var running = false
    /// The person did not allow the local network.
    public private(set) var denied = false
    /// Where others can call this phone, once it listens.
    public private(set) var listening: UInt16?

    // MARK: Calls and files. Only on a sealed link to an app that knows how

    private func wire(_ id: String, _ ok: (PeerSession) -> Bool) -> Wire? { links.first { $0.card?.id == id && $0.isSealed && $0.able(ok) } }
    public func canLive(_ id: String) -> Bool { wire(id) { $0.canLive } != nil }
    public func canBlob(_ id: String) -> Bool { wire(id) { $0.canBlob } != nil }
    /// Seconds since the last sealed record from this person.
    func silence(_ id: String) -> Double { wire(id) { $0.canLive }.map { Self.clock() - $0.proven } ?? .infinity }
    /// The same bytes and priorities as over a server.
    func live(_ to: String, _ priority: Int, _ data: Data) -> Bool {
        guard data.count <= Self.maxLive, let w = wire(to, { $0.canLive }) else { return false }
        w.live(UInt8(priority), data)
        return true
    }
    func videoBacklog(_ to: String) -> Int64 { wire(to) { $0.canLive }?.videoBacklog ?? 0 }
    public func file(_ to: String, _ kind: UInt8, _ content: Data) -> Bool {
        guard let w = wire(to, { $0.canBlob }) else { return false }
        w.put(3, kind, content)
        return true
    }
    /// Bytes of files that still wait to go to this person.
    public func fileBacklog(_ to: String) -> Int { wire(to) { $0.canBlob }?.fileBacklog ?? 0 }
    /// A call begins: what waits of any file is taken back, and the other side is told to ask again.
    public func holdFiles() { links.forEach { $0.holdFiles() } }
    /// Ends every link with this person.
    public func drop(_ id: String) { links.filter { $0.card?.id == id }.forEach { $0.drop() } }

    static let maxLive = 16 * 1024, maxPart = 16 * 1024

    /// False makes it behave like the first version, for tests.
    var seals = true
    /// Whether the link with this person is sealed.
    func isSealed(_ id: String) -> Bool { links.contains { $0.card?.id == id && $0.isSealed } }

    public init(_ queue: DispatchQueue, _ engine: Engine, label: String, host: Host) { self.queue = queue; self.engine = engine; self.label = label; self.host = host }

    public var people: [Card] {
        var ids = Set<String>()
        return links.compactMap(\.card).filter { ids.insert($0.id).inserted }
    }

    public func start() {
        guard !running else { return }
        running = true
        token = Crypto.random(8)
        listen(NWEndpoint.Port(rawValue: Self.port)!)
        browse()
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 2, repeating: 2)
        t.setEventHandler { [weak self] in self?.consider() }
        t.resume()
        timer = t
    }
    public func stop() {
        guard running else { return }
        running = false; denied = false; listening = nil
        timer?.cancel(); timer = nil
        listener?.stateUpdateHandler = nil; listener?.newConnectionHandler = nil; listener?.cancel(); listener = nil
        browser?.stateUpdateHandler = nil; browser?.browseResultsChangedHandler = nil; browser?.cancel(); browser = nil
        seen = [:]
        links.forEach { $0.drop() }
        host.changed(false)
    }

    private static func parameters() -> NWParameters {
        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true; tcp.connectionTimeout = 8
        let p = NWParameters(tls: nil, tcp: tcp)
        p.prohibitedInterfaceTypes = [.cellular]
        return p
    }

    // MARK: Finding each other

    private func listen(_ port: NWEndpoint.Port) {
        let p = Self.parameters()
        p.allowLocalEndpointReuse = true
        let l: NWListener
        do { l = try NWListener(using: p, on: port) } catch { return fault("phones.listen", error) }
        let id = Bytes.hex(token)
        l.service = .init(name: "ld-\(id)", type: Self.type, txtRecord: NWTXTRecord(["t": id]))
        l.stateUpdateHandler = { [weak self, weak l] s in
            guard let self, let l, self.listener === l else { return }
            switch s {
            case .ready: self.listening = l.port?.rawValue
            case .failed(let e):
                if port == .any { fault("phones.listen", e) }
                // Another app may have the usual port, and Bonjour tells whichever it is
                l.cancel(); self.listener = nil; self.listening = nil
                self.queue.asyncAfter(deadline: .now() + (port == .any ? 10 : 0)) { [weak self] in if let self, self.running, self.listener == nil { self.listen(.any) } }
            default: break
            }
        }
        l.newConnectionHandler = { [weak self] c in
            guard let self, self.running else { return c.cancel() }
            self.adopt(c, weCalled: false, name: nil)
        }
        listener = l
        l.start(queue: queue)
    }

    private func browse() {
        let b = NWBrowser(for: .bonjour(type: Self.type, domain: "local."), using: Self.parameters())
        b.stateUpdateHandler = { [weak self, weak b] s in
            guard let self, let b, self.browser === b else { return }
            switch s {
            case .ready: if self.denied { self.denied = false; self.host.changed(false) }
            case .waiting(let e), .failed(let e):
                // -65570 is the system's "policy denied"
                if case .dns(let code) = e, code == -65570, !self.denied { self.denied = true; self.host.changed(false) }
                if case .failed = s { if !self.denied { fault("phones.browse", e) }; b.cancel(); self.browser = nil; self.queue.asyncAfter(deadline: .now() + 10) { [weak self] in if let self, self.running, self.browser == nil { self.browse() } } }
            default: break
            }
        }
        b.browseResultsChangedHandler = { [weak self, weak b] all, _ in
            guard let self, let b, self.browser === b else { return }
            var here: [String: Seen] = [:]
            for r in all.prefix(500) {
                guard case .service(let name, _, _, _) = r.endpoint, let t = Self.token(of: name), t != Bytes.hex(self.token) else { continue }
                var s = self.seen[t] ?? Seen(endpoint: r.endpoint, since: Self.clock())
                s.endpoint = r.endpoint
                here[t] = s
            }
            self.seen = here
            self.consider()
        }
        browser = b
        b.start(queue: queue)
    }

    static func token(of name: String) -> String? {
        let t = name.dropFirst(3)
        return name.hasPrefix("ld-") && Bytes.isHex(String(t), 16) ? String(t) : nil
    }
    private static func clock() -> Double { Double(DispatchTime.now().uptimeNanoseconds) / 1e9 }

    /// The smaller token calls. The other waits 12 seconds and then calls too.
    private func consider() {
        guard running else { return }
        let now = Self.clock(), mine = Bytes.hex(token)
        for (t, s) in seen where s.retryAt <= now && (mine < t || now - s.since >= 12) && links.count < Self.maxLinks && !links.contains(where: { $0.theirs == t || $0.name == t }) {
            seen[t]!.failures += 1
            seen[t]!.retryAt = now + min(8 * pow(2, Double(min(s.failures, 5))), 120)
            adopt(NWConnection(to: s.endpoint, using: Self.parameters()), weCalled: true, name: t)
        }
    }
    /// Calls a known address.
    func dial(_ address: String, _ port: UInt16) { adopt(NWConnection(host: .init(address), port: .init(rawValue: port)!, using: Self.parameters()), weCalled: true, name: nil) }

    /// Nobody reaches this from the internet, and nobody makes the phone call out to it.
    static func isNear(_ e: NWEndpoint?) -> Bool {
        guard case .hostPort(let h, _)? = e else { return false }
        func v4(_ a: IPv4Address) -> Bool {
            let b = [UInt8](a.rawValue)
            return b[0] == 10 || b[0] == 127 || (b[0] == 172 && b[1] & 0xf0 == 16) || (b[0] == 192 && b[1] == 168) || (b[0] == 169 && b[1] == 254)
        }
        switch h {
        case .ipv4(let a): return v4(a)
        case .ipv6(let a): return a.asIPv4.map(v4) ?? (a.isLinkLocal || a.isLoopback || a.rawValue[a.rawValue.startIndex] & 0xfe == 0xfc)
        default: return false
        }
    }

    private func adopt(_ c: NWConnection, weCalled: Bool, name: String?) {
        let fresh = links.filter { $0.theirs == nil }
        // An honest phone says hello at once, so many silent ones only push each other out
        if fresh.count >= Self.maxFresh { fresh[0].drop() }
        let w = Wire(self, c, weCalled: weCalled, name: name)
        links.append(w)
        w.begin()
    }

    /// Two phones can call each other at once. Both keep the call made by the smaller token.
    private func greeted(_ w: Wire, _ theirs: Data) -> Bool {
        let t = Bytes.hex(theirs), mine = Bytes.hex(token)
        guard running, t != mine else { return false }
        w.bySmaller = (mine < t) == w.weCalled
        if let old = links.first(where: { $0 !== w && $0.theirs == t }) {
            if old.bySmaller && !w.bySmaller { return false }
            // The token is public. A link that works is not given up for a stranger who repeats it.
            if old.bySmaller == w.bySmaller && Self.clock() - old.heard < 20 { return false }
            old.drop()
        } else if links.filter({ $0.theirs != nil }).count >= Self.maxLinks { return false }
        w.theirs = t
        return true
    }

    private func proved(_ w: Wire, _ card: Card) {
        if let t = w.name ?? w.theirs { seen[t]?.failures = 0 }
        // The same person under another token started the app again, and the older link is dead
        links.filter { $0 !== w && $0.card?.id == card.id }.forEach { $0.drop() }
        host.changed(true)
    }

    // MARK: One connection

    private final class Wire {
        unowned let lan: PhoneLan
        let c: NWConnection, weCalled: Bool, name: String?
        var theirs: String?, bySmaller = false, heard = PhoneLan.clock(), card: Card?
        private var session: PeerSession?, up = true, confirming = false
        /// Until both sides know whether the link is sealed, no frame goes out.
        private var settled = false, seed: Data?, seal: LinkSeal?
        private var hello = Data()
        var isSealed: Bool { seal != nil }
        func able(_ ok: (PeerSession) -> Bool) -> Bool { session.map(ok) ?? false }
        /// When the last record opened, which only the proved other side can make.
        private(set) var proven = 0.0
        private var queued = 0, waiting: [(Int, (Bool) -> Void)] = [], taken: UInt32 = 0, told: UInt32 = 0, confirmed: UInt32 = 0

        init(_ lan: PhoneLan, _ c: NWConnection, weCalled: Bool, name: String?) { self.lan = lan; self.c = c; self.weCalled = weCalled; self.name = name }

        func begin() {
            c.stateUpdateHandler = { [weak self] s in
                guard let self, self.up else { return }
                switch s {
                case .ready:
                    guard PhoneLan.isNear(self.c.currentPath?.remoteEndpoint ?? self.c.endpoint) else { return self.drop() }
                    self.write(PhoneLan.magic + self.lan.token)
                    self.read(12) { d in
                        guard d.prefix(4) == PhoneLan.magic, self.lan.greeted(self, d.part(4, 12)) else { return self.drop() }
                        self.hello = Data(d)
                        // As an older app would, for the tests
                        if !self.lan.seals { self.settled = true; self.open() } else if self.weCalled { self.offerKey() }
                        self.next()
                    }
                case .failed, .waiting, .cancelled: self.drop()
                default: break
                }
            }
            c.start(queue: lan.queue)
            later(12) { if $0.theirs == nil { $0.drop() } }
            later(40) { if $0.card == nil { $0.drop() } }
            life()
        }
        private func later(_ s: Double, _ block: @escaping (Wire) -> Void) { lan.queue.asyncAfter(deadline: .now() + s) { [weak self] in if let self, self.up { block(self) } } }
        private func life() {
            later(15) { me in
                if PhoneLan.clock() - me.heard > 50 { return me.drop() }
                if me.settled { me.put(0, Kind.life) }
                me.life()
            }
        }

        private var ours: Data { PhoneLan.magic + lan.token }
        private func offerKey() {
            let s = Crypto.random(32)
            guard let key = try? Crypto.boxPublic(s) else { return }
            seed = s
            write(PhoneLan.record(Kind.key, key))
        }
        /// The first record says whether the other app knows how to seal.
        private func settle(_ kind: UInt8, _ b: Data) {
            settled = true
            do {
                if !weCalled, kind == Kind.key, lan.seals {
                    let (s, answer) = try LinkSeal.answer(b, callerHello: hello, hostHello: ours)
                    write(PhoneLan.record(Kind.answer, answer))
                    seal = s
                    return open()
                }
                if weCalled, kind == Kind.answer, let seed {
                    seal = try LinkSeal.opened(seed, b, callerHello: ours, hostHello: hello)
                    self.seed = nil
                    return open()
                }
            } catch { return drop() }
            open()
            arrived(kind, b)
        }
        private func open() {
            let s = PeerSession(lan.engine, label: lan.label, hosting: !weCalled, channel: seal?.channel, host: .init(
                myCard: lan.host.card, now: lan.host.now,
                send: { [weak self] f, done in if let self { self.send(f, done) } else { done(false) } },
                ready: { [weak self] c in
                    guard let self, self.up else { return }
                    self.card = c
                    self.renew()
                    self.lan.proved(self, c)
                },
                able: { [weak self] in if let self, let id = self.card?.id { self.lan.host.able(id) } },
                close: { [weak self] in self?.drop() }, allowServer: lan.host.mayJoin))
            session = s
            s.start()
        }
        private func renew() { later(1800) { $0.session?.renewGrant(); $0.renew() } }

        private func read(_ n: Int, _ then: @escaping (Data) -> Void) {
            c.receive(minimumIncompleteLength: n, maximumLength: n) { [weak self] d, _, _, _ in
                guard let self, self.up else { return }
                guard let d, d.count == n else { return self.drop() }
                self.heard = PhoneLan.clock()
                then(d)
            }
        }
        /// The next record is read only after this one was handled, so a fast sender waits.
        private func next() {
            read(5) { [weak self] h in
                guard let self else { return }
                let size = Int(PhoneLan.number(h.part(1, 5)))
                let kind = h[h.startIndex]
                guard PhoneLan.fits(kind, size), self.seal == nil || kind == Kind.sealed else { return self.drop() }
                if size == 0 { self.took(kind, Data()) } else { self.read(size) { [weak self] b in self?.took(kind, b) } }
            }
        }
        private func took(_ kind: UInt8, _ b: Data) {
            if !settled { settle(kind, b) }
            else if seal != nil {
                guard let (k, content) = seal!.open(b), PhoneLan.fits(k, content.count) else { return drop() }
                proven = PhoneLan.clock()
                arrived(k, content)
            } else { arrived(kind, b) }
            guard up else { return }
            // Reading stops until the next second. Nothing is lost, so an honest fast transfer goes on
            if asks > 256 { later(max(0.05, second + 1 - PhoneLan.clock())) { $0.asks = 0; $0.next() } } else { next() }
        }

        // MARK: Calls and files

        private var second = 0.0, liveBytes = 0, signals = 0, asks = 0
        private var videoIn: UInt32 = 0, videoOut: UInt32 = 0, videoTaken: UInt32 = 0
        var videoBacklog: Int64 { Int64(videoOut &- videoTaken) }
        var fileBacklog: Int { lines[3].reduce(0) { $0 + $1.content.count } }

        func live(_ p: UInt8, _ data: Data) {
            if p == 2 { videoOut &+= UInt32(data.count) }
            put(p == 2 ? 2 : 0, Kind.live, Data([p]) + data, perishable: p != 0)
        }
        func holdFiles() {
            let names = Set(lines[3].filter { $0.kind == Kind.part }.map { $0.content.part(0, 16) })
            lines[3].removeAll { $0.kind == Kind.part }
            names.forEach { put(3, Kind.none, $0 + Data([2])) }
        }
        private func direct(_ kind: UInt8, _ b: Data) {
            guard let id = card?.id else { return }
            let now = PhoneLan.clock()
            if now - second >= 1 { second = now; liveBytes = 0; signals = 0; asks = 0 }
            switch kind {
            case Kind.live:
                let p = b[b.startIndex], data = b.part(1, b.count)
                guard p <= 2, (p == 0) == (data.first == Live.signal) else { return }
                liveBytes += b.count + 64
                if p == 0 { signals += 1 }
                if p == 2, lan.host.inCall(id) { videoIn &+= UInt32(data.count); lines[0].removeAll { $0.kind == Kind.got }; put(0, Kind.got, PhoneLan.bytes(videoIn)) }
                if liveBytes <= 500_000, signals <= 10 || p != 0 { lan.host.live(id, data) }
            case Kind.got: videoTaken = PhoneLan.number(b)
            case Kind.ask, Kind.none: asks += 1; lan.host.file(id, kind, b)
            default: lan.host.file(id, kind, b)
            }
        }
        private func confirm() {
            guard !confirming, told != taken else { return }
            confirming = true; told = taken
            put(0, Kind.taken, PhoneLan.bytes(taken))
        }
        private func arrived(_ kind: UInt8, _ b: Data) {
            switch kind {
            case Kind.frame where !b.isEmpty:
                session?.onFrame(b)
                taken &+= 1
                guard up else { return }
                // One waiting confirmation counts everything until it is written
                confirm()
                if b[b.startIndex] == PeerSession.Frame.env { lan.host.changed(true) }
            case Kind.taken where b.count == 4:
                let upTo = PhoneLan.number(b)
                var done: [(Bool) -> Void] = []
                while confirmed != upTo, !waiting.isEmpty {
                    confirmed &+= 1
                    let w = waiting.removeFirst()
                    queued -= w.0; done.append(w.1)
                }
                done.forEach { $0(true) }
                if !done.isEmpty { lan.host.changed(true) }
            case Kind.live...Kind.none where seal != nil: direct(kind, b)
            default: break
            }
        }

        private func send(_ f: Data, _ done: @escaping (Bool) -> Void) {
            guard up, !f.isEmpty, f.count <= PhoneLan.maxFrame, queued + f.count <= PhoneLan.maxQueued else { return done(false) }
            queued += f.count
            waiting.append((f.count, done))
            put(1, Kind.frame, f)
        }
        private struct Out { let kind: UInt8, content: Data, since: Double, perishable: Bool }
        /// What waits, the most urgent first: signals and sound, messages, pictures of a call, files.
        private var lines = [[Out]](repeating: [], count: 4), inFlight = 0

        func put(_ line: Int, _ kind: UInt8, _ content: Data = Data(), perishable: Bool = false) {
            guard up else { return }
            // Whoever asks and never reads the answers
            if line == 3, lines[3].count >= 512 { return drop() }
            lines[line].append(Out(kind: kind, content: content, since: PhoneLan.clock(), perishable: perishable))
            pump()
        }
        /// Little is given to the system at a time, because what it has cannot be overtaken any more.
        private func pump() {
            while up, inFlight < 65_536, let i = lines.firstIndex(where: { !$0.isEmpty }) {
                let o = lines[i].removeFirst()
                if o.perishable, PhoneLan.clock() - o.since > 0.4 {
                    if i == 2 { videoOut &-= UInt32(o.content.count - 1) }
                    continue
                }
                var d = PhoneLan.record(o.kind, o.content)
                if seal != nil {
                    guard let s = try? seal!.seal(o.kind, o.content) else { return drop() }
                    d = s
                }
                let size = d.count
                inFlight += size
                c.send(content: d, completion: .contentProcessed { [weak self] e in
                    guard let self, self.up else { return }
                    self.inFlight -= size
                    if e != nil { return self.drop() }
                    if o.kind == Kind.taken { self.confirming = false; self.confirm() }
                    self.pump()
                })
            }
        }
        private func write(_ d: Data) { c.send(content: d, completion: .contentProcessed { [weak self] e in if e != nil { self?.drop() } }) }

        func drop() {
            guard up else { return }
            up = false
            lan.links.removeAll { $0 === self }
            c.stateUpdateHandler = nil
            c.cancel()
            session?.stop(); session = nil
            let left = waiting; waiting = []
            left.forEach { $0.1(false) }
            if card != nil { lan.host.changed(false) }
        }
    }

    /// The length of a record, checked before there is room for it.
    static func fits(_ kind: UInt8, _ n: Int) -> Bool {
        switch kind {
        case Kind.taken, Kind.got: n == 4
        case Kind.live: (2...1 + maxLive).contains(n)
        case Kind.ask: n == 28
        case Kind.part: (25...24 + maxPart).contains(n)
        case Kind.none: n == 17
        case Kind.key: n == LinkSeal.keySize
        case Kind.answer: n == LinkSeal.answerSize
        default: n <= maxRecord
        }
    }
    static func bytes(_ n: UInt32) -> Data { withUnsafeBytes(of: n.bigEndian) { Data($0) } }
    static func number(_ d: Data) -> UInt32 { d.reduce(0) { $0 << 8 | UInt32($1) } }
    static func record(_ kind: UInt8, _ b: Data = Data()) -> Data { Data([kind]) + bytes(UInt32(b.count)) + b }
}
