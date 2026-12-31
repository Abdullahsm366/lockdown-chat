import Foundation

/// Live speech from one press, waiting to be played. Unlike a call it never skips to catch up:
/// what is said is heard in full, later if it must be.
public final class PttQueue {
    public enum Step: Equatable { case play(Data), lost, wait, end }
    /// Packets of 40 ms to collect before playing, and again after running dry.
    static let start = 4
    public let id: String, from: String, live: Bool
    private var held: [Int64: Data] = [:], next: Int64 = 0
    private var filling = true, finished = false, inMs = 0
    /// How much was handed to the player.
    public private(set) var heardMs = 0
    /// Something was lost on the way.
    private(set) var gap = false
    /// While this phone's owner talks, so the loudspeaker is not recorded.
    public internal(set) var paused = false

    init(_ id: String, _ from: String, live: Bool = true) { self.id = id; self.from = from; self.live = live }

    func put(_ seq: Int64, _ packet: Data) {
        let ms = OpusPacket.ms(packet)
        guard !finished, seq >= next, held[seq] == nil, ms > 0, inMs + ms <= VoiceClip.maxMs + 1000 else { return }
        inMs += ms; held[seq] = packet
    }
    func finish() { finished = true }

    public func take() -> Step {
        if paused { return .wait }
        guard let first = held.keys.min() else { if finished { return .end }; filling = true; return .wait }
        if filling, held.count < Self.start, !finished { return .wait }
        filling = false
        // The servers keep the order, so a missing packet will not come any more
        if first != next { next = first; gap = true; if heardMs > 0 { return .lost } }
        next += 1
        let p = held.removeValue(forKey: first) ?? Data()
        heardMs += OpusPacket.ms(p)
        return .play(p)
    }
}

/// What push-to-talk is doing, as the screen shows it.
public struct PttView: Equatable {
    /// Whom I am talking to.
    public var to: String?
    /// My words go out as I speak, as far as this phone can tell.
    public var live = false
    /// Whose live voice is playing, or waits for me to finish.
    public var from: String?
    public init() {}
}

public struct PttHost {
    /// False when no server is connected.
    public var live: (_ to: String, _ priority: Int, _ data: Data) -> Bool
    public var inCall: () -> Bool
    /// Did this phone's owner allow this person's voice to play by itself?
    public var allowed: (_ from: String) -> Bool
    /// Something else is sounding, such as a recorded message. Call `playNext` when it ends.
    public var soundBusy: () -> Bool
    /// Play until `.end`, then call `played`.
    public var play: (PttQueue) -> Void
    public var stopPlaying: () -> Void
    public var changed: () -> Void
    public init(live: @escaping (String, Int, Data) -> Bool, inCall: @escaping () -> Bool, allowed: @escaping (String) -> Bool, soundBusy: @escaping () -> Bool,
                play: @escaping (PttQueue) -> Void, stopPlaying: @escaping () -> Void, changed: @escaping () -> Void) {
        self.live = live; self.inCall = inCall; self.allowed = allowed; self.soundBusy = soundBusy; self.play = play; self.stopPlaying = stopPlaying; self.changed = changed
    }
}

/// Push-to-talk between two people over the servers' live traffic. See PROTOCOL.md. Knows nothing about
/// microphones or loudspeakers. One voice sounds at a time: others wait their turn. Call from the engine's queue.
public final class Ptt {
    /// A start that took longer than this is refused, so a recorded one cannot be replayed later.
    static let startAge: Int64 = 10_000, silence: Int64 = 3000, again = [200, 600]
    private static let maxComing = 4

    /// How much of a voice message was already heard live.
    public enum Heard { case all, part, none }

    private let engine: Engine, now: () -> Int64, later: (Int, @escaping () -> Void) -> Void, host: PttHost
    /// - Parameter now: a clock that never jumps.
    public init(_ engine: Engine, now: @escaping () -> Int64, later: @escaping (_ ms: Int, @escaping () -> Void) -> Void, host: PttHost) {
        self.engine = engine; self.now = now; self.later = later; self.host = host
    }

    // MARK: Talking

    private final class Out {
        let id = Bytes.hex(Crypto.random(16)), key = Crypto.random(32), to: String, born: Int64, sealer: FrameSealer
        var live = true
        init(_ to: String, _ now: Int64) { self.to = to; born = now; sealer = FrameSealer(key) }
    }
    private var out: Out?, holding = false

    /// The finger went down: other voices pause before the microphone opens.
    public func hold() { holding = true; playing?.paused = true; host.changed() }
    /// The microphone is closed again.
    public func release() { end(); holding = false; playing?.paused = false; playNext(); host.changed() }

    /// Sound is being captured. Returns the id the recording must be sent with, or nil if this person's card is unknown or a call is on.
    public func begin(_ to: String) -> String? {
        guard !host.inCall(), out == nil, engine.store.card(to) != nil else { return nil }
        let o = Out(to, now())
        out = o
        start(o)
        // Live traffic can be lost, and without the key nothing is heard
        for ms in Self.again { later(ms) { [weak self] in if let self, self.out === o, o.live { self.start(o) } } }
        host.changed()
        return o.id
    }

    public func frame(_ opus: Data) {
        guard let o = out, o.live else { return }
        if !host.live(o.to, 1, o.sealer.seal(Live.audio, now() - o.born, opus)) { quiet(o) }
    }

    /// Nothing more will be said in this press.
    public func end() {
        guard let o = out else { return }
        out = nil
        if o.live { _ = signal(o.to, ["k": "ptt", "op": "end", "id": o.id]) }
        host.changed()
    }

    /// The person is not connected, so the recording alone will reach them.
    public func onNotOnline(_ to: String?) { if let o = out, to == nil || o.to == to { quiet(o) } }

    private func quiet(_ o: Out) { if o.live { o.live = false; host.changed() } }
    private func start(_ o: Out) { if !signal(o.to, ["k": "ptt", "op": "start", "id": o.id, "key": o.key.b64]) { quiet(o) } }
    private func signal(_ to: String, _ o: JSON) -> Bool { engine.signal(to, o).map { host.live(to, 0, $0) } ?? false }

    // MARK: Listening

    private final class In {
        let q: PttQueue, opener: FrameOpener?, born: Int64, name: String
        var last: Int64, open = true
        init(_ q: PttQueue, _ opener: FrameOpener?, _ now: Int64) { self.q = q; self.opener = opener; born = now; last = now; name = "\(q.from):\(q.id)" }
        func close() { open = false; q.finish() }
    }
    private struct Past { let heardMs: Int, gap: Bool }
    /// In the order they began. The first one plays.
    private var coming: [In] = []
    private var playing: PttQueue?
    private var past: [String: Past] = [:], pastOrder: [String] = []
    private var waiting: [String: (ms: Int, tell: (Heard) -> Void)] = [:]
    private var ticking = false

    private func coming(_ name: String) -> In? { coming.first { $0.name == name } }

    /// False if it is not push-to-talk, so it may belong to a call.
    public func onLive(_ from: String, _ data: Data) -> Bool {
        if data.first == Live.signal { return onSignal(from, data) }
        guard data.first == Live.audio else { return false }
        let person = engine.store.person(from)
        for i in coming where i.open && i.q.from == person {
            if let f = i.opener?.open(data) { i.last = now(); i.q.put(f.seq, f.payload); return true }
        }
        return false
    }

    private func onSignal(_ from: String, _ data: Data) -> Bool {
        guard let (o, age) = engine.opened(from, data), o.str("k") == "ptt" else { return false }
        let from = engine.store.person(from), id = o.str("id"), name = "\(from):\(id)"
        switch o.str("op") {
        case "start":
            guard let key = o.str("key").unb64, key.count == 32, Bytes.isHex(id, 32), coming(name) == nil, past[name] == nil, abs(age) <= Self.startAge,
                  !host.inCall(), host.allowed(from) else { return true }
            // A new press means the one before it is over, even if its end was lost
            coming.filter { $0.q.from == from }.forEach { $0.close() }
            guard coming.filter({ $0.q.live }).count < Self.maxComing else { return true }
            coming.append(In(PttQueue(id, from), FrameOpener(key), now()))
            tick(); playNext(); host.changed()
        case "end": coming(name)?.close()
        default: break
        }
        return true
    }

    /// Ends presses whose end was lost.
    private func tick() {
        guard !ticking else { return }
        ticking = true
        later(500) { [weak self] in
            guard let self else { return }
            self.ticking = false
            let t = self.now()
            for i in self.coming where i.open && (t - i.last > Self.silence || t - i.born > Int64(VoiceClip.maxMs) + Self.silence) { i.close() }
            if self.coming.contains(where: { $0.open }) { self.tick() }
        }
    }

    /// Starts the next live voice if nothing else sounds.
    public func playNext() {
        guard playing == nil, !holding, !host.inCall(), !host.soundBusy(), let q = coming.first?.q else { return }
        playing = q
        host.play(q)
        host.changed()
    }

    /// The player reached the end, or could not play.
    public func played(_ q: PttQueue, _ ok: Bool) {
        guard let i = coming.firstIndex(where: { $0.q === q }) else { return }
        let name = coming.remove(at: i).name
        if playing === q { playing = nil }
        settle(name, Past(heardMs: ok ? q.heardMs : 0, gap: q.gap))
        playNext(); host.changed()
    }

    private func settle(_ name: String, _ p: Past) {
        if past.updateValue(p, forKey: name) == nil { pastOrder.append(name) }
        if pastOrder.count > 200 { past[pastOrder.removeFirst()] = nil }
        if let w = waiting.removeValue(forKey: name) { w.tell(Self.judge(p, w.ms)) }
    }

    /// Stops every live voice: a call began, or the owner muted them. What was cut is left as not heard to the end.
    public func silence(_ from: String? = nil) {
        let stop = coming.filter { from == nil || $0.q.from == from }
        guard !stop.isEmpty else { return }
        if stop.contains(where: { $0.q === playing }) { host.stopPlaying(); playing = nil }
        coming.removeAll { i in stop.contains { $0 === i } }
        for i in stop { settle(i.name, Past(heardMs: i.q.heardMs, gap: true)) }
        playNext(); host.changed()
    }

    /// A voice message arrived. `tell` is called at once, or after its live part has been played to the end.
    public func onClip(_ from: String, _ id: String, _ ms: Int, _ tell: @escaping (Heard) -> Void) {
        let name = "\(from):\(id)"
        if coming(name) != nil { waiting[name] = (ms, tell) } else { tell(past[name].map { Self.judge($0, ms) } ?? .none) }
    }

    /// Plays a recorded message in its turn, by itself. `tell` says how much of it was really played.
    public func playClip(_ from: String, _ id: String, _ clip: Data, _ tell: @escaping (Heard) -> Void) {
        guard let packets = VoiceClip.unpack(clip), coming("\(from):clip:\(id)") == nil else { return }
        let i = In(PttQueue("clip:\(id)", from, live: false), nil, now())
        for (n, p) in packets.enumerated() { i.q.put(Int64(n), p) }
        i.close()
        coming.append(i)
        waiting[i.name] = (min(packets.reduce(0) { $0 + OpusPacket.ms($1) }, VoiceClip.maxMs), tell)
        playNext()
    }

    private static func judge(_ p: Past, _ ms: Int) -> Heard { p.heardMs == 0 ? .none : !p.gap && p.heardMs >= ms ? .all : .part }

    public var view: PttView {
        var v = PttView()
        v.to = out?.to; v.live = out?.live == true
        if let q = playing ?? coming.first?.q, q.live { v.from = q.from }
        return v
    }
    /// A live voice is playing or waits its turn.
    public var busy: Bool { !coming.isEmpty }
}
