import Foundation

/// State of my message as shown. It only advances on evidence.
public enum Status: String {
    case saved, onWay, delivered
    /// Arrived, but no key opened it.
    case unreadable
    /// Seven days passed without a receipt.
    case expired
}

/// An envelope kept for relaying: mine until they arrive, and others' that I carry.
public struct Carried {
    public let env: Envelope
    let hops: Int, mine: Bool, expires: Int64
}

public struct Message: Identifiable, Equatable {
    /// What a message is. The words for anything but text belong to the screens.
    /// For `voice` the text is its length in milliseconds, for `file` a `FileNote`, and for `help` the id of a request.
    public enum Kind: String { case text, missed, unsupported, voice, file, help }
    public let key: String, chat: String, sender: String, mine: Bool, kind: Kind, text: String, time: Int64
    public let status: Status, via: String
    public var id: String { key }
    public var file: FileNote? { kind == .file ? FileNote.from(text: text) : nil }
    public init(key: String, chat: String, sender: String, mine: Bool, kind: Kind, text: String, time: Int64, status: Status, via: String) {
        self.key = key; self.chat = chat; self.sender = sender; self.mine = mine; self.kind = kind; self.text = text; self.time = time; self.status = status; self.via = via
    }
    public var voiceMs: Int { kind == .voice ? Int(text) ?? 0 : 0 }
}

/// A transport connected now: a server, or a nearby phone over Bluetooth.
public protocol Link: AnyObject {
    var label: String { get }
    var isServerLink: Bool { get }
    func offer(_ c: Carried)
    func offerAck(_ a: Ack)
    /// The mail permissions of phones connected to me have changed.
    func grantsChanged()
}

/// A nearby phone that let me collect its mail.
struct Grant { let card: Card, until: Int64, sig: String }

/// The heart of the app, independent of transports and screens. Call from one queue.
public final class Engine {
    public static let roomChat = "room"
    static let maxHops = 7
    static let day: Int64 = 86_400_000
    public static let ttl: Int64 = 7 * 86_400
    static let seenExtra = 2 * day
    public static let maxText = 8000
    /// Above the server's limit (10), because sync after an outage comes in one burst.
    static let roomPerMinute = 200

    public let me: Identity
    let store: Store
    let now: () -> Int64
    public var onMessage: (Message) -> Void = { _ in }
    /// A voice message, with the id of its recording. Called before `onMessage`.
    public var onVoice: (Message, _ recording: String) -> Void = { _, _ in }
    /// Something from a person I have not accepted. `first` is true when it begins a request.
    public var onRequest: (_ from: String, _ first: Bool) -> Void = { _, _ in }
    /// Who may write to me without asking first. People I accepted always may.
    public enum Who: String, CaseIterable { case everyone, ask, nobody }
    public var who = Who.ask
    /// In hidden mode servers do not hand out my card, so it travels inside what I send. Set `myCard` with it.
    public var hidden = false
    public var myCard: Card?
    /// Does this phone carry other people's messages? Its owner decides.
    public var relay = true

    private var links: [Link] = []
    private var rate: [String: [Int64]] = [:]
    /// Over radio: private messages from people I never wrote to, and room messages from people no server has introduced.
    private var strangers = Budget(), newcomers = Budget()
    private var granted: [Grant] = []
    /// The same for calls for help, so that chatter cannot use up their place.
    private var callers = Budget(), offerers = Budget()

    /// A request came or changed. The alarm is decided already.
    public var onHelp: (Help, Alarm) -> Void = { _, _ in }
    /// Somebody offers to help with my request.
    public var onOffer: (_ help: Help, _ from: String, Alarm) -> Void = { _, _, _ in }
    /// A request of mine went out again, with this time instead of the phone's.
    public var onHelpClock: (Int64) -> Void = { _ in }
    /// The line about a request for apps that do not know them, in the language of this phone.
    public var helpHeading: (Help) -> String = { $0.kind.rawValue }
    /// Which kinds make a sound. All of them are always listed.
    public var helpSounds: Set<Help.Kind> = [.rescue, .medical]
    var bell = Bell(), offerRings: [String: Int] = [:]
    /// Added to the date of my requests, and the last known difference to a server, however large.
    var helpGap: Int64 = 0
    /// When this app was built. A clock before that is wrong.
    public var built: Int64 = 0
    private(set) var serverGap: Int64?

    /// Added to the date of what I send, when the server's clock differs from this phone's by up to a day.
    /// Keys, cards, cleaning and checks use the phone's clock only.
    private var gap: Int64 = 0
    /// The same difference without rounding small ones away. Only for live signals, which live for seconds.
    private var exactGap: Int64 = 0
    /// False if the clocks are too far apart, and then the person has to set the phone's clock.
    @discardableResult
    public func serverTime(_ ms: Int64) -> Bool {
        let d = ms.subtractingReportingOverflow(now())
        let near = !d.overflow && d.partialValue.magnitude < UInt64(Self.day)
        serverGap = d.overflow || d.partialValue.magnitude > 1 << 50 ? nil : d.partialValue
        exactGap = near ? d.partialValue : 0
        gap = near && d.partialValue.magnitude > 120_000 ? d.partialValue : 0
        return near
    }

    public init(_ me: Identity, _ store: Store, now: @escaping () -> Int64) { self.me = me; self.store = store; self.now = now }

    func attach(_ l: Link) { if !links.contains(where: { $0 === l }) { links.append(l) } }
    func detach(_ l: Link) { links.removeAll { $0 === l } }

    func grant(_ g: Grant) {
        guard relay else { return }
        granted.removeAll { $0.card.id == g.card.id }
        granted.append(g)
        links.forEach { $0.grantsChanged() }
    }
    func revoke(_ id: String) {
        let n = granted.count
        granted.removeAll { $0.card.id == id }
        if n != granted.count { links.forEach { $0.grantsChanged() } }
    }
    func grants() -> [Grant] { granted.removeAll { $0.until <= now() }; return granted.suffix(8) }

    // MARK: Who may write to me

    /// I wrote to this person, called them, or said yes. What waited moves into the conversation, and its receipts go out now.
    public func accept(_ id: String) {
        guard id != Self.roomChat, id != me.id else { return }
        // What held only while they needed help is over, so this counts from now on
        store.leaveOldHelp(id, now())
        // Accepted only for answering an offer of help. When that request ends, I choose who stays.
        if !store.isAccepted(id) || store.isHelper(id), let h = store.offeredTo(id), store.help(h)?.isFinal == false { store.addHelper(h, id) }
        guard !store.isAccepted(id) || store.isRefused(id) else { return }
        var waited: [Message] = []
        store.atomically {
            waited = store.accept(id)
            for m in waited where m.kind == .missed { missed(m) }
        }
        let ids = waited.filter { $0.status != .unreadable }.compactMap { $0.key.split(separator: ":").last.map(String.init) }
        if let card = store.card(id) { if !ids.isEmpty { receipt(card, ids) } } else { ids.forEach { store.owe(id, $0) } }
    }
    /// Accepted for good, and not only for a request.
    public func welcome(_ id: String) { accept(id); store.dropHelper(id) }
    /// The sender is told nothing, whatever the answer.
    public func refuse(_ id: String) { store.atomically { store.setRefused(id, true); store.deleteChat(Store.request + id) } }
    public func block(_ id: String, _ on: Bool) { store.atomically { store.setBlocked(id, on); if on { store.deleteChat(Store.request + id) } } }

    func withCard(_ o: JSON) -> JSON {
        guard hidden, let c = myCard else { return o }
        return o.merging(["card": c.json]) { a, _ in a }
    }
    /// The card a hidden person put inside a message. It counts only if it is the sender's own.
    private func introduced(_ from: String, _ content: JSON, heard: Bool) {
        if let c = Card.from(content["card"] as? JSON), c.id == from { learn(c, heard: heard) }
    }
    private func mayReach(_ id: String) -> Bool {
        if store.isBlocked(id) || store.isRefused(id) { return false }
        return who == .everyone || store.isAccepted(id)
    }
    /// For the call history: a call that came while this phone was away.
    private func missed(_ m: Message) {
        if Bytes.isHex(m.text, 32) { store.log(CallRow(id: m.text, peer: m.sender, outgoing: false, video: false, time: m.time, seconds: 0, result: .missed)) }
    }

    /// The saved message, or nil if the recipient's card is unknown.
    @discardableResult
    public func send(_ chat: String, _ text: String) -> Message? { post(chat, .text, text, ["k": "text", "text": text]) }

    /// Only to one person. Nil if the clip does not fit.
    @discardableResult
    public func sendVoice(_ chat: String, ms: Int, _ clip: Data, id: String? = nil) -> Message? {
        guard chat != Self.roomChat, clip.count <= VoiceClip.maxBytes, (1...VoiceClip.maxMs + 1000).contains(ms) else { return nil }
        return post(chat, .voice, String(ms), ["k": "voice", "id": id ?? Bytes.hex(Crypto.random(16)), "ms": ms, "data": clip.b64], media: clip)
    }

    /// Tells a person who did not answer. It waits for them like any message.
    @discardableResult
    public func sendMissed(_ chat: String, _ call: String) -> Message? { post(chat, .missed, call, ["k": "missed", "call": call]) }

    /// A signal of a call or of push-to-talk, for live traffic. Nil if this person's card is unknown.
    func signal(_ to: String, _ content: JSON) -> Data? {
        guard let card = store.card(to), let e = try? Envelope.make(Envelope.privateType, from: me, to: card, encode(withCard(content)), now: now() + exactGap, ttl: 60) else { return nil }
        return Data([Live.signal]) + e.bytes
    }
    /// Opens a signal, and says how long ago it was made. Nil unless `from` really made it and may reach me. Others get no answer of any kind.
    func opened(_ from: String, _ data: Data) -> (content: JSON, age: Int64)? {
        guard data.first == Live.signal, let e = Envelope.parse(data.part(1, data.count)), e.type == Envelope.privateType, e.senderId == from,
              let content = decode(e.plaintext(me)), mayReach(from) else { return nil }
        let age = (now() + exactGap).subtractingReportingOverflow(e.createdMs)
        if age.overflow { return nil }
        introduced(from, content, heard: false)
        return (content, age.partialValue)
    }

    /// The file must be on a server already.
    @discardableResult
    public func sendFile(_ chat: String, _ n: FileNote) -> Message? { post(chat, .file, n.text, n.json) }

    private func post(_ chat: String, _ kind: Message.Kind, _ text: String, _ content: JSON, media: Data? = nil) -> Message? {
        accept(chat)
        if hidden && chat == Self.roomChat { return nil }
        let plain = encode(chat == Self.roomChat ? content : withCard(content)), t = now() + gap
        let env: Envelope?
        if chat == Self.roomChat { env = try? .make(Envelope.room, from: me, to: nil, plain, now: t, ttl: Self.ttl) }
        else { env = store.card(chat).flatMap { try? .make(Envelope.privateType, from: me, to: $0, plain, now: t, ttl: Self.ttl) } }
        guard let env else { return nil }
        let m = Message(key: env.key, chat: chat, sender: me.id, mine: true, kind: kind, text: text, time: t, status: .saved, via: "")
        store.atomically {
            if let media { store.putMedia(env.key, media, heard: true) }
            store.add(m)
        }
        launch(env)
        return m
    }

    var serverTimeNow: Int64 { now() + gap }

    func launch(_ env: Envelope, expires: Int64? = nil) {
        let c = Carried(env: env, hops: Self.maxHops, mine: true, expires: expires ?? expiry(env))
        store.atomically {
            store.markSeen(env.key, c.expires + Self.seenExtra)
            store.putCarried(c, now())
        }
        links.forEach { $0.offer(c) }
    }

    /// The next hop refused it for good, or its time ran out.
    func expired(_ key: String) {
        store.dropCarried(key)
        if let m = store.message(key), m.mine, m.status == .saved || m.status == .onWay { store.setStatus(key, .expired, m.via) }
    }

    enum Outcome { case new, duplicate, rejected, tooEarly }

    /// Takes envelope bytes from any transport. `rejected` means damaged, expired or refused.
    @discardableResult
    func receive(_ bytes: Data, hops: Int, via: String, from: Link?) -> Outcome {
        guard let env = Envelope.parse(bytes) else { return .rejected }
        let key = env.key, t = now()
        if store.isSeen(key) { return .duplicate }
        // Dated over a day ahead of this phone's clock. Checked before anything is added to the time.
        if env.createdMs > t + Self.day { return .tooEarly }
        let expires = expiry(env), isRoom = env.type == Envelope.room
        let forMe = !isRoom && env.recipient == me.signPub
        if expires <= t { return .rejected }
        let body = isRoom ? env.plaintext(me) : nil, told = exact(body), request = told.flatMap { Help.read($0, env, size: body?.count ?? 0) }
        // Of someone I blocked, only a call for rescue or for a doctor is heard
        if !forMe && store.isBlocked(env.senderId) && request?.kind.isUrgent != true { return .rejected }
        // The server applies its own limit, and its sync after an absence comes in one burst
        let fromServer = from?.isServerLink == true
        if isRoom && !fromServer {
            if !allow(env.senderId, Self.roomPerMinute) { return .rejected }
            if store.card(env.senderId) == nil || store.isHeard(env.senderId) {
                // A flood from new people does not keep out a call from somebody known
                let room = request?.kind.isUrgent == true ? !store.isNewcomer(env.senderId, t) || callers.take(from, now()) : newcomers.take(from, now())
                if !room { return .rejected }
            }
        }

        let full = forMe && !fromServer && !store.wroteTo(env.senderId) && !store.isAccepted(env.senderId) && !strangers.take(from, now())
        let content = forMe ? decode(env.plaintext(me)) : told
        let isOffer = env.type == Envelope.privateType && content?.str("k") == "offer"
        let wanted = isOffer ? content.flatMap(offered) : nil
        if full && (wanted == nil || !offerers.take(from, now())) { return .rejected }
        if isOffer, let content {
            store.markSeen(key, expires + Self.seenExtra)
            // It does not wait among the requests to write. The blocked and the refused get the same answer as always.
            if let wanted, !store.isBlocked(env.senderId), !store.isRefused(env.senderId) {
                introduced(env.senderId, content, heard: !fromServer)
                take(offer: content, for: wanted, env)
                if store.isAccepted(env.senderId) { acknowledge(env) }
            }
            if !fromServer { receiveAck(.of(me, env), from: nil) }
            return .new
        }
        // What a stranger sends becomes a request. What nobody will see is taken from the network all the same, or it would come again and again.
        let welcome = !forMe || mayReach(env.senderId)
        let asks = !welcome && who == .ask && env.type == Envelope.privateType && !store.isBlocked(env.senderId) && !store.isRefused(env.senderId)
        let chat = isRoom ? Self.roomChat : asks ? Store.request + env.senderId : env.senderId
        if forMe, welcome, let content { introduced(env.senderId, content, heard: !fromServer) }
        var first = false
        var shown: Message?, sound: Data?, carry: Carried?, stale = false, lost = false
        func show(_ kind: Message.Kind, _ text: String, _ status: Status = .delivered) {
            shown = Message(key: key, chat: chat, sender: env.senderId, mine: false, kind: kind, text: text, time: min(env.createdMs, t), status: status, via: via)
        }
        store.atomically {
            store.markSeen(key, expires + Self.seenExtra)
            if !welcome && !asks { return }
            if env.type == Envelope.receipt {
                if forMe, let content { applyReceipt(env, content, via) }
            } else if forMe, content == nil { show(.text, "", .unreadable) }
            else if let content {
                switch content.str("k") {
                case "text" where request != nil:
                    guard let request else { break }
                    switch store.putHelp(request, t, me: me.id) {
                    // In the room it is one line, at its first state
                    case .first: if !request.isFinal && request.phase(t) != .gone && !store.isBlocked(env.senderId) { show(.help, request.id) }
                    case .newer(let old):
                        store.dropCarried(old.key)
                        if request.isFinal { store.release(request.id, request.owner) }
                    // Something newer is known, so this one is not passed on
                    case .stale: stale = true
                    // It is still passed on, and shown as the text it also is
                    case .full:
                        lost = true
                        if !request.isFinal, !store.isBlocked(env.senderId) { show(.text, Help.plain(content.str("text"))) }
                    }
                case "text":
                    let text = String(content.str("text").prefix(Self.maxText))
                    if !text.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty { show(.text, text) }
                case "voice":
                    if let clip = content.str("data").unb64, clip.count <= VoiceClip.maxBytes, VoiceClip.unpack(clip) != nil {
                        show(.voice, String(min(max(content.int("ms") ?? 0, 0), Int64(VoiceClip.maxMs + 1000))))
                        sound = clip
                    } else { show(.unsupported, "") }
                case "file":
                    if let n = FileNote.from(content), !(n.onPhone && isRoom) { show(.file, (n.onPhone ? n.held(by: env.senderId) : n).text) } else { show(.unsupported, "") }
                case "missed" where forMe:
                    let call = content.str("call")
                    show(.missed, Bytes.isHex(call, 32) ? call : "")
                    if welcome, let shown { missed(shown) }
                case "call", "ptt": break
                // A Wi-Fi password in the public room is dropped without showing it
                case "wifi" where isRoom: break
                // A receipt goes out for it, so the recipient must at least see that something came
                default: show(.unsupported, "")
                }
            }
            // Only something to show takes a place in the list
            if asks, shown != nil {
                if store.makeRoom(forRequest: env.senderId, t) { first = store.lastMessage(chat) == nil } else { shown = nil }
            }
            if let shown { store.add(shown); if let sound { store.putMedia(key, sound, heard: false) } }
            if !forMe && relay && !stale {
                let c = Carried(env: env, hops: min(max(hops - 1, 0), Self.maxHops), mine: false, expires: expires)
                store.putCarried(c, now())
                carry = c
            }
        }
        if let request, !stale, !lost, let h = store.help(request.id) { onHelp(h, alarm(for: h, first: shown != nil)) }
        if asks {
            if shown != nil {
                if let content { introduced(env.senderId, content, heard: !fromServer) }
                onRequest(env.senderId, first)
            }
        } else if let shown {
            if shown.kind == .voice, let id = content?.str("id") { onVoice(shown, id) }
            onMessage(shown)
        }
        if forMe && content != nil {
            if env.type == Envelope.privateType && welcome { acknowledge(env) }
            // It reached me outside the server, so tell its carriers it arrived
            if !fromServer { receiveAck(.of(me, env), from: nil) }
        }
        if let carry, carry.hops > 0 { links.filter { $0 !== from }.forEach { $0.offer(carry) } }
        return .new
    }

    /// A proof of arrival that stops carrying an envelope. It passes between phones up to the server.
    @discardableResult
    func receiveAck(_ a: Ack, from: Link?) -> Bool {
        guard a.isValid else { return false }
        if let e = store.carried(a.envelopeKey), e.type == Envelope.room || e.recipient != Bytes.unhex(a.signer) { return false }
        guard store.putAck(a, now() + 9 * Self.day) else { return false }
        // Signed by the recipient. For a message of mine nothing is shown: only their encrypted receipt changes its state
        store.dropCarried(a.envelopeKey)
        links.filter { $0 !== from }.forEach { $0.offerAck(a) }
        return true
    }

    private func acknowledge(_ env: Envelope) {
        // It waits until the sender's card comes
        guard let card = store.card(env.senderId) else { return store.owe(env.senderId, env.idHex) }
        receipt(card, [env.idHex])
    }
    private func receipt(_ card: Card, _ ids: [String]) {
        if let r = try? Envelope.make(Envelope.receipt, from: me, to: card, encode(withCard(["k": "receipt", "ids": ids])), now: now() + gap, ttl: Self.ttl) { launch(r) }
    }

    private func applyReceipt(_ env: Envelope, _ content: JSON, _ via: String) {
        for id in (content["ids"] as? [String] ?? []).prefix(500) {
            let key = "\(me.id):\(id)"
            // An offer of help is no message, but it has arrived too
            if let e = store.carried(key), e.recipient == env.sender { store.dropCarried(key) }
            // A receipt from anyone but the recipient is worthless
            guard let m = store.message(key), m.mine, m.chat == env.senderId else { continue }
            store.setStatus(key, .delivered, via)
            store.dropCarried(key)
        }
    }

    /// The next hop really has it: a server sent `stored`, or a phone confirmed the write.
    func handedOver(_ key: String, _ via: String) {
        store.helpSent(key)
        if let m = store.message(key), m.mine, m.status == .saved { store.setStatus(key, .onWay, via) }
    }

    /// Takes a card whose signature was checked by `Card.from`.
    /// `heard` means over radio, where anyone can invent people. Only the latest of those are kept.
    func learn(_ card: Card, heard: Bool = false) {
        let old = store.card(card.id)
        if old == nil { store.meet(card.id, now()) }
        if old == nil || old!.ts < card.ts { store.putCard(card) }
        if !heard { store.confirm(card.id) } else if old == nil || store.isHeard(card.id) { store.hear(card.id) }
        if old == nil {
            let ids = store.takeOwed(card.id)
            for i in stride(from: 0, to: ids.count, by: 100) { receipt(card, Array(ids[i..<min(i + 100, ids.count)])) }
        }
    }

    /// Calls for rescue go first on every link.
    func live() -> [Carried] {
        let t = now(), all = store.carried().filter { $0.expires > t }, first = store.urgentKeys(t)
        if first.isEmpty { return all }
        let byKey = Dictionary(all.map { ($0.env.key, $0) }, uniquingKeysWith: { a, _ in a }), urgent = Set(first)
        return first.compactMap { byKey[$0] } + all.filter { !urgent.contains($0.env.key) }
    }
    private func expiry(_ e: Envelope) -> Int64 { e.createdMs + min(e.ttlSeconds, Self.ttl) * 1000 }

    private func allow(_ who: String, _ perMinute: Int) -> Bool {
        let from = now() - 60_000
        var q = (rate[who] ?? []).filter { $0 >= from }
        guard q.count < perMinute else { return false }
        q.append(now())
        rate[who] = q
        if rate.count > 5000 { rate = rate.filter { ($0.value.last ?? 0) >= from } }
        return true
    }
}

/// How much people the phone does not know may leave on it, all together. It refills slowly, and one link can use only half,
/// so whoever fills it leaves room for the others.
struct Budget {
    static let full = 1000.0, perHour = 200.0
    private var all = full, links: [ObjectIdentifier: Double] = [:], at: Int64?

    mutating func take(_ link: Link?, _ now: Int64) -> Bool {
        let more = Double(max(0, now - (at ?? now))) / 3_600_000 * Self.perHour
        at = now
        all = min(Self.full, all + more)
        // A link that recovered fully is forgotten
        links = links.mapValues { $0 + more / 2 }.filter { $0.value < Self.full / 2 }
        let who = link.map { ObjectIdentifier($0) }, left = who.flatMap { links[$0] } ?? Self.full / 2
        guard all >= 1, left >= 1 else { return false }
        all -= 1
        if let who { links[who] = left - 1 }
        return true
    }
}
