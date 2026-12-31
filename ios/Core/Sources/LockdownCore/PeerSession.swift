import Foundation

/// Two phones talking over a reliable ordered channel (Bluetooth today). See android/docs/BLE-LINK.md.
public final class PeerSession: Link {
    enum Frame { static let hello: UInt8 = 1, auth: UInt8 = 2, have: UInt8 = 3, want: UInt8 = 4, cards: UInt8 = 5, env: UInt8 = 6, grant: UInt8 = 7, acks: UInt8 = 8, can: UInt8 = 9 }
    static let grantMs: Int64 = 55 * 60_000
    static let maxIds = 1000
    static let bytesPerMinute = 8 * 1024 * 1024
    /// Cards and proofs of arrival taken from one phone in a minute
    static let itemsPerMinute = 400

    public struct Host {
        let myCard: () -> Card
        let now: () -> Int64
        /// Sends a frame and calls back with true once the transport took it.
        let send: (Data, @escaping (Bool) -> Void) -> Void
        let ready: (Card) -> Void
        let close: () -> Void
        /// The other app said what it can do.
        let able: () -> Void
        /// Whether to join this computer's network. My card is not sent before that.
        let allowServer: (Card) -> Bool
        public init(myCard: @escaping () -> Card, now: @escaping () -> Int64, send: @escaping (Data, @escaping (Bool) -> Void) -> Void,
                    ready: @escaping (Card) -> Void = { _ in }, able: @escaping () -> Void = {}, close: @escaping () -> Void = {}, allowServer: @escaping (Card) -> Bool = { _ in true }) {
            self.myCard = myCard; self.now = now; self.send = send; self.ready = ready; self.able = able; self.close = close; self.allowServer = allowServer
        }
    }

    public let label: String
    public let isServerLink = false
    private let engine: Engine
    private let host: Host
    /// The hosting side shows its card only after the connecting side proved who it is.
    private let hosting: Bool
    /// What ties the proof of identity to a sealed link. Nil on an open one.
    private let channel: Data?
    private let nonce = Crypto.random(32)
    private var sentCards = Set<String>()
    private var budget = 0, items = 0
    private var windowStart: Int64 = 0
    private var theirNonce: Data?
    public private(set) var peer: Card?
    /// The other side is a home server's computer, not a person.
    public private(set) var isComputer = false
    /// Calls and files go over this link, if the other app knows how. Only on a sealed link.
    private(set) var canLive = false, canBlob = false

    public init(_ engine: Engine, label: String, hosting: Bool, channel: Data? = nil, host: Host) { self.channel = channel; self.engine = engine; self.label = label; self.hosting = hosting; self.host = host }

    public func start() { send(Frame.hello, nonce) }
    public func stop() {
        engine.detach(self)
        if let peer { engine.revoke(peer.id) }
    }

    private func send(_ type: UInt8, _ body: Data, _ done: @escaping (Bool) -> Void = { _ in }) { host.send(Data([type]) + body, done) }

    /// Called every half hour while connected. A grant lasts an hour at most.
    public func renewGrant() {
        guard let peer else { return }
        let until = host.now() + Self.grantMs
        send(Frame.grant, encode(["until": until, "sig": engine.me.proxyGrant(peer.id, until)] as JSON))
    }

    public func onFrame(_ f: Data) {
        guard let type = f.first else { return }
        let now = host.now()
        if now - windowStart > 60_000 { windowStart = now; budget = 0; items = 0 }
        budget += f.count
        if budget > Self.bytesPerMinute { return fail() }
        let p = f.part(1, f.count)
        switch type {
        case Frame.hello:
            guard p.count == 32, theirNonce == nil else { return fail() }
            theirNonce = p
            if !hosting { introduce() }
        case Frame.auth: authenticated(p)
        case _ where peer == nil: return
        case Frame.have:
            let wanted = Self.tags(p).filter { !engine.store.isSeenTag(Bytes.hex($0)) }
            if !wanted.isEmpty { send(Frame.want, wanted.reduce(Data(), +)) }
        case Frame.want:
            let want = Set(Self.tags(p))
            engine.live().filter { $0.hops > 0 && want.contains(Self.tag(of: $0.env.key)) }.forEach(offer)
        case Frame.cards: counted(p).forEach { if let c = Card.from($0) { engine.learn(c, heard: true) } }
        case Frame.grant:
            guard let c = peer, let o = decode(p), let until = o.int("until"), let sig = o.str("sig").unb64, let pub = c.signPub else { return }
            if until >= now, until <= now + 2 * Self.grantMs, Crypto.verify(pub, "LDC1-proxy\n\(engine.me.id)\n\(until)".data, sig) {
                engine.grant(Grant(card: c, until: until, sig: o.str("sig")))
            }
        case Frame.acks: counted(p).forEach { engine.receiveAck(Ack(key: $0.str("key"), sig: $0.str("sig")), from: self) }
        case Frame.can where channel != nil && !isComputer:
            guard let o = decode(p) else { return }
            canLive = o.int("live") == 1; canBlob = o.int("blob") == 1
            host.able()
        case Frame.env: if p.count > 1 { engine.receive(p.part(1, p.count), hops: min(Int(p[0]), Engine.maxHops), via: label, from: self) }
        default: break
        }
    }

    private func authenticated(_ p: Data) {
        let o = decode(p) ?? [:]
        guard peer == nil, let card = Card.from(o["card"] as? JSON), let pub = card.signPub, let sig = o.str("sig").unb64,
              Crypto.verify(pub, Self.proof(nonce, channel).data, sig), card.id != engine.me.id, !(hosting && theirNonce == nil) else { return fail() }
        isComputer = o.bool("server")
        if isComputer && !host.allowServer(card) { return fail() }
        if hosting { introduce() }
        peer = card
        if channel != nil { send(Frame.can, encode(["live": 1, "blob": 1])) }
        // A computer's card is not someone to write to
        if !isComputer { engine.learn(card, heard: true) }
        sentCards.insert(card.sig)
        engine.attach(self)
        renewGrant()
        let acks = Array(engine.store.acks().suffix(200))
        stride(from: 0, to: acks.count, by: 50).forEach { sendAcks(Array(acks[$0..<min($0 + 50, acks.count)])) }
        host.ready(card)
        // What is urgent goes first, then the latest of the rest
        let all = engine.live().filter { $0.hops > 0 }, urgent = Set(engine.store.urgentKeys(host.now()))
        let first = all.prefix { urgent.contains($0.env.key) }, have = first + all.dropFirst(first.count).suffix(max(0, Self.maxIds - first.count))
        if !have.isEmpty { send(Frame.have, have.reduce(Data()) { $0 + Self.tag(of: $1.env.key) }) }
    }

    private func introduce() {
        guard let theirNonce else { return }
        let card = host.myCard()
        sentCards.insert(card.sig)
        send(Frame.auth, encode(["card": card.json, "sig": engine.me.signature(Self.proof(theirNonce, channel))] as JSON))
    }

    public func offer(_ c: Carried) {
        guard peer != nil, c.hops > 0 else { return }
        let sender = c.env.senderId, label = label
        let card = sender == engine.me.id ? host.myCard() : engine.store.card(sender)
        // A card is about 2 KB, so each version is sent once per connection
        if let card, sentCards.insert(card.sig).inserted { send(Frame.cards, encode([card.json])) }
        send(Frame.env, Data([UInt8(c.hops)]) + c.env.bytes) { [weak engine] ok in if ok { engine?.handedOver(c.env.key, label) } }
    }

    public func offerAck(_ a: Ack) { if peer != nil { sendAcks([a]) } }
    public func grantsChanged() {}
    private func sendAcks(_ l: [Ack]) { send(Frame.acks, encode(l.map { ["key": $0.key, "sig": $0.sig] })) }

    private func fail() { stop(); host.close() }

    private func list(_ p: Data) -> [JSON] { decodeList(p).prefix(50).compactMap { $0 as? JSON } }

    private func counted(_ p: Data) -> [JSON] {
        let l = list(p).prefix(max(0, Self.itemsPerMinute - items))
        items += l.count
        return Array(l)
    }

    static func proof(_ n: Data, _ channel: Data?) -> String { channel.map { "LDS1-sealed\n\(Bytes.hex($0))\n\(Bytes.hex(n))" } ?? challengeText(n) }
    static func challengeText(_ n: Data) -> String { "LDC1-peerlink\n\(Bytes.hex(n))" }
    static func challenge(_ n: Data) -> Data { challengeText(n).data }
    static func tag(of key: String) -> Data { Crypto.sha256(key.data).part(0, 8) }
    private static func tags(_ p: Data) -> [Data] { (0..<min(p.count / 8, maxIds)).map { p.part($0 * 8, $0 * 8 + 8) } }
}
