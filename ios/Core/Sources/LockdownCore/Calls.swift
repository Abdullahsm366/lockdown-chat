import Foundation

public enum CallPhase { case dialing, ringing, incoming, active, ended }
public enum CallEnd { case hungUp, rejected, busy, noAnswer, offline, lost }

/// A call as the screen shows it.
public struct CallView: Equatable {
    public var id: String, peer: String, outgoing: Bool, phase: CallPhase, video: Bool
    /// `possible` is the best the path allows now, and `cap` what this person chose.
    public var level = Level.chat, possible = Level.chat, cap = Level.video
    /// They talked, even if it is over now.
    public var answered = false
    /// The device of that person which the call goes to.
    public var device = ""
    public var route: [PathLink]?, videoKbps = 0, end: CallEnd?
    /// Once it is over: how long they talked, and how long ago it began.
    public var seconds = 0, ago: Int64 = 0
    /// For the call history.
    public func row(_ now: Int64) -> CallRow {
        let result: CallRow.Result = answered ? .answered : outgoing ? (end == .rejected ? .declined : end == .busy ? .busy : end == .offline ? .offline : .unanswered) : end == .hungUp ? .declined : .missed
        return CallRow(id: id, peer: peer, outgoing: outgoing, video: video, time: now - ago, seconds: seconds, result: result)
    }
    public init(id: String, peer: String, outgoing: Bool, phase: CallPhase, video: Bool) { self.id = id; self.peer = peer; self.outgoing = outgoing; self.phase = phase; self.video = video }
}

public struct CallHost {
    /// False when no server is connected.
    public var live: (_ to: String, _ priority: Int, _ data: Data) -> Bool
    public var askPath: (_ to: String) -> Void
    public var videoBacklog: () -> Int64
    /// What this phone can do. Nil if it cannot make calls.
    public var best: () -> Level?
    public var changed: (CallView?) -> Void
    public var audio: (_ opus: Data, _ seq: Int64) -> Void
    public var picture: (_ h264: Data) -> Void
    public var wantWholePicture: () -> Void
    public var finished: (CallView) -> Void
    public init(live: @escaping (String, Int, Data) -> Bool, askPath: @escaping (String) -> Void, videoBacklog: @escaping () -> Int64, best: @escaping () -> Level?, changed: @escaping (CallView?) -> Void,
                audio: @escaping (Data, Int64) -> Void, picture: @escaping (Data) -> Void, wantWholePicture: @escaping () -> Void, finished: @escaping (CallView) -> Void) {
        self.live = live; self.askPath = askPath; self.videoBacklog = videoBacklog; self.best = best; self.changed = changed
        self.audio = audio; self.picture = picture; self.wantWholePicture = wantWholePicture; self.finished = finished
    }
}

/// One call at a time, over the neighbourhood servers' live traffic. Knows nothing about microphones
/// or cameras: they feed it encoded frames, and `CallHost` plays what it returns. Call from the engine's queue.
public final class Calls {
    static let ringMs: Int64 = 45_000, offerAge: Int64 = 60_000, lostMs: Int64 = 60_000, settleMs: Int64 = 5000
    static let maxBacklog: Int64 = 32 * 1024, rates = [150, 300, 600]

    private final class Call {
        let id: String, peer: String, outgoing: Bool, video: Bool, born: Int64
        /// The devices of that person which ring, and the one that this call goes to: the first until another answers.
        let rings: [String]
        var device: String, away = Set<String>()
        let myKey = Crypto.random(32), sealer: FrameSealer
        var opener: FrameOpener?
        var phase: CallPhase, started: Int64 = 0
        var cap = Level.video, both = Level.voice, theirs = Level.chat, picker = LevelPicker(.voice)
        var stats = ArrivalStats()
        let joiner = PictureJoiner()
        var reportIn: Int64 = 0, reportOut: Int64 = 0, heard = false
        var pictures: Int64 = 0, skipping = true, kbps = 300, kbpsAt: Int64 = 0
        var route: [PathLink]?, askedPath: Int64 = 0, gotPath: Int64 = 0
        var ticking = false
        init(_ id: String, _ peer: String, rings: [String], outgoing: Bool, video: Bool, _ now: Int64) {
            self.rings = rings; device = rings[0]
            self.id = id; self.peer = peer; self.outgoing = outgoing; self.video = video; born = now
            sealer = FrameSealer(myKey); phase = outgoing ? .dialing : .incoming
        }
        var mine: Level { min(picker.level, cap, both) }
        var level: Level { phase == .active ? min(mine, theirs) : .chat }
        var view: CallView {
            var v = CallView(id: id, peer: peer, outgoing: outgoing, phase: phase, video: video)
            v.device = device
            v.answered = started > 0; v.level = level; v.possible = min(picker.level, both); v.cap = cap; v.route = route; v.videoKbps = level == .video ? kbps : 0
            return v
        }
    }

    private let engine: Engine, now: () -> Int64, later: (Int, @escaping () -> Void) -> Void, host: CallHost
    private var call: Call?
    /// Finished calls, so a late repeated offer does not ring again.
    private var done: [String] = []

    /// - Parameter now: a clock that never jumps.
    public init(_ engine: Engine, now: @escaping () -> Int64, later: @escaping (_ ms: Int, @escaping () -> Void) -> Void, host: CallHost) {
        self.engine = engine; self.now = now; self.later = later; self.host = host
    }
    public var view: CallView? { call?.view }

    // MARK: The person

    public func dial(_ peer: String, video: Bool) {
        guard call == nil, let best = host.best(), engine.store.card(peer) != nil, !engine.devices.needsFirst(peer) else { return }
        let c = Call(Bytes.hex(Crypto.random(16)), peer, rings: [peer] + engine.devices.reach(peer).devices, outgoing: true, video: video && best == .video, now())
        call = c
        engine.accept(peer)
        if !c.video { c.cap = .voice }
        offer(c); tick(c); publish()
    }

    public func accept(voiceOnly: Bool) {
        guard let c = call, c.phase == .incoming else { return }
        if voiceOnly { c.cap = .voice }
        activate(c)
        answer(c)
    }

    public func hangUp() {
        guard let c = call else { return }
        if c.phase == .incoming { signal(c.device, "reject", c.id) } else { end(c) }
        finish(c, .hungUp)
    }

    /// The person may choose less than what is possible, never more.
    public func cap(_ l: Level) {
        guard let c = call else { return }
        c.cap = l; c.skipping = true
        report(c); publish()
    }

    /// The screen that shows the picture was opened, so ask for one that decodes by itself.
    public func refreshPicture() { if let c = call, c.level == .video { c.joiner.restart(); report(c) } }

    // MARK: From the microphone and camera

    public func sendAudio(_ opus: Data) {
        guard let c = call, c.level >= .voice else { return }
        _ = host.live(c.device, 1, c.sealer.seal(Live.audio, now() - c.born, opus))
    }

    public func sendPicture(_ h264: Data, whole: Bool) {
        guard let c = call, c.level == .video else { return }
        // Drop instead of queueing, then resume from a whole picture
        if host.videoBacklog() > Self.maxBacklog {
            if !c.skipping { c.skipping = true; slower(c) }
            return
        }
        if c.skipping { if !whole { return host.wantWholePicture() }; c.skipping = false }
        guard let parts = PictureParts.split(c.pictures, h264) else { return }
        c.pictures += 1
        for p in parts { _ = host.live(c.device, 2, c.sealer.seal(Live.video, now() - c.born, p)) }
    }

    // MARK: From the network

    public func onLive(_ from: String, _ data: Data) {
        if data.first == Live.signal { return onSignal(from, data) }
        guard let c = call, c.device == from, c.phase == .active, let f = c.opener?.open(data) else { return }
        c.heard = true
        c.stats.arrived(f, data.count, now())
        switch f.kind {
        case Live.audio: if c.level >= .voice { host.audio(f.payload, f.seq) }
        case Live.video: if let p = c.joiner.add(f.payload), c.level == .video { host.picture(p) }
        default:
            guard let o = decode(f.payload), let theirs = Level.of(o.str("level")) else { return }
            c.reportIn = now()
            let was = c.level
            c.theirs = theirs
            if o.bool("key") { c.skipping = true; host.wantWholePicture() }
            rate(c, (o["loss"] as? NSNumber)?.doubleValue ?? 0, o.int("late") ?? 0)
            if c.level != was { publish() }
        }
    }

    public func onNotOnline(_ to: String?) {
        guard let c = call, c.phase == .dialing else { return }
        if let to { cannot(c, to, .offline) } else if c.rings.count == 1 { finish(c, .offline) }
    }
    /// It counts only when it is true for every device of that person.
    private func cannot(_ c: Call, _ device: String, _ why: CallEnd) {
        guard c.rings.contains(device) else { return }
        c.away.insert(device)
        if c.away.isSuperset(of: c.rings) { finish(c, why) }
    }
    public func onPath(_ to: String, _ links: [PathLink]) { if let c = call, c.device == to { c.route = links; c.gotPath = now(); publish() } }

    private func onSignal(_ from: String, _ data: Data) {
        guard let (o, age) = engine.opened(from, data), o.str("k") == "call" else { return }
        let id = o.str("call")
        guard Bytes.isHex(id, 32) else { return }
        let key = o.str("key").unb64.flatMap { $0.count == 32 ? $0 : nil }, theirBest: Level = o.str("max") == "video" ? .video : .voice
        let c = call, ours = c?.id == id && (c?.device == from || (c?.phase != .active && c?.rings.contains(from) == true)), person = engine.store.person(from)
        switch o.str("op") {
        case "offer":
            guard let key, engine.devices.card(from) != nil, !done.contains(id), abs(age) <= Self.offerAge else { return }
            if engine.hidden, c?.peer != person {
                // The caller was told that I am away. It shows here as missed, and nothing goes back
                remember(id)
                engine.store.log(CallRow(id: id, peer: person, outgoing: false, video: theirBest == .video, time: engine.now(), seconds: 0, result: .missed))
                return host.changed(call?.view)
            }
            offered(id, from, key, theirBest)
        case "ringing": if let c, ours, c.phase == .dialing { c.phase = .ringing; publish() }
        case "accept":
            guard let c, ours, c.outgoing, c.phase != .active, let key else { return }
            c.device = from
            for d in c.rings where d != from { signal(d, "taken", id) }
            c.opener = FrameOpener(key)
            c.both = min(host.best() ?? .voice, theirBest, c.video ? .video : .voice)
            activate(c)
        case "reject":
            guard let c, ours, c.outgoing, c.phase != .active else { return }
            for d in c.rings where d != from { signal(d, "taken", id) }
            finish(c, .rejected)
        case "busy": if let c, ours, c.outgoing, c.phase != .active { cannot(c, from, .busy) }
        // Another device of mine answered or refused. Nothing was missed here
        case "taken":
            guard let c, ours, c.phase == .incoming else { return }
            call = nil
            remember(id)
            host.changed(nil)
        case "end": if let c, ours { finish(c, c.phase == .incoming ? .noAnswer : .hungUp) }
        default: break
        }
    }

    private func offered(_ id: String, _ from: String, _ key: Data, _ theirBest: Level) {
        guard let best = host.best() else { return signal(from, "reject", id) }
        guard let c = call else {
            let c = incoming(id, from, key, theirBest, best)
            signal(from, "ringing", id); tick(c)
            return publish()
        }
        if c.id == id, c.device == from {
            // A repeated offer means our answer was lost
            if c.phase == .incoming { signal(from, "ringing", id) } else if c.phase == .active, !c.outgoing { answer(c) }
        } else if c.outgoing, c.phase != .active, c.peer == engine.store.person(from) {
            // Both called each other: the call of the smaller identity stands, and the other side joins it
            guard c.peer < engine.devices.account else { return }
            for d in c.rings where d != from { signal(d, "end", c.id) }
            remember(c.id)
            let n = incoming(id, from, key, theirBest, best)
            n.cap = c.cap
            activate(n); answer(n)
        } else { signal(from, "busy", id) }
    }

    // MARK: Inside

    private func incoming(_ id: String, _ from: String, _ key: Data, _ theirBest: Level, _ best: Level) -> Call {
        let c = Call(id, engine.store.person(from), rings: [from], outgoing: false, video: min(theirBest, best) == .video, now())
        c.opener = FrameOpener(key); c.both = min(theirBest, best)
        call = c
        return c
    }

    private func offer(_ c: Call) { c.rings.forEach { signal($0, "offer", c.id, c.myKey, c.video) } }
    private func end(_ c: Call) { (c.phase == .active ? [c.device] : c.rings).forEach { signal($0, "end", c.id) } }
    private func answer(_ c: Call) { signal(c.device, "accept", c.id, c.myKey, host.best() == .video) }
    private func signal(_ to: String, _ op: String, _ id: String, _ key: Data? = nil, _ video: Bool = false) {
        var o: JSON = ["k": "call", "op": op, "call": id]
        if let key { o["key"] = key.b64; o["max"] = video ? "video" : "voice" }
        if let d = engine.signal(to, o) { _ = host.live(to, 0, d) }
    }

    private func activate(_ c: Call) {
        c.phase = .active; c.started = now(); c.reportIn = now()
        // Start with what was agreed, and let the measurements correct it within seconds
        c.picker = LevelPicker(c.both); c.theirs = c.both
        report(c); tick(c); publish()
    }

    /// One heartbeat a second for as long as the call lives.
    private func tick(_ c: Call) { if !c.ticking { c.ticking = true; again(c) } }
    private func again(_ c: Call) { later(1000) { [weak self] in if let self, self.call === c { self.beat(c); self.again(c) } } }

    private func beat(_ c: Call) {
        let age = now() - c.born
        switch c.phase {
        case .dialing, .ringing:
            if age >= Self.ringMs { end(c); return finish(c, .noAnswer) }
            // One device rings already, but the others may have lost it
            if c.phase == .dialing || (c.rings.count > 1 && age < 10_000), (age + 100) / 1000 % 2 == 0 { offer(c) }
        case .incoming: if age >= Self.ringMs + 5000 { finish(c, .noAnswer) }
        case .active:
            let silent = now() - c.reportIn
            if silent > Self.lostMs { end(c); return finish(c, .lost) }
            // Our accept may have been lost
            if !c.outgoing, !c.heard { answer(c) }
            let r = measured(c)
            // Opening the microphone and speaker takes a while, so sound is late at first
            c.picker.update(r.loss, now() - c.started < Self.settleMs ? 0 : r.lateMs, silent, now())
            if c.level != .chat || now() - c.reportOut >= 2000 { report(c) }
            if now() - c.askedPath >= 5000 { c.askedPath = now(); host.askPath(c.device) }
            if c.route != nil, now() - c.gotPath > 8000 { c.route = nil }
            publish()
        case .ended: break
        }
    }

    private func measured(_ c: Call) -> ArrivalStats.Result {
        let r = c.stats.over(3000, Live.audio, now())
        // With no audio, two reports in three seconds say little about loss, so look further back
        return c.level >= .voice && r.frames > 0 ? r : c.stats.over(10_000, Live.report, now())
    }

    private func report(_ c: Call) {
        guard c.phase == .active else { return }
        let r = measured(c)
        c.reportOut = now()
        var o: JSON = ["loss": (r.loss * 1000).rounded() / 1000, "late": r.lateMs, "kbps": r.kbps, "level": c.mine.wire]
        if c.level == .video, c.joiner.needKey { o["key"] = true }
        _ = host.live(c.device, 1, c.sealer.seal(Live.report, now() - c.born, encode(o)))
    }

    /// Lowers the picture's rate well before the limits that would turn it off.
    private func rate(_ c: Call, _ loss: Double, _ late: Int64) {
        if loss > 0.02 || late > 120 { return slower(c) }
        if now() - c.kbpsAt > 10_000, let more = Self.rates.first(where: { $0 > c.kbps }) { c.kbps = more; c.kbpsAt = now() }
    }
    private func slower(_ c: Call) {
        guard now() - c.kbpsAt >= 2000, let less = Self.rates.last(where: { $0 < c.kbps }) else { return }
        c.kbps = less; c.kbpsAt = now(); publish()
    }

    private func publish() { host.changed(call?.view) }
    private func remember(_ id: String) { done.append(id); if done.count > 200 { done.removeFirst() } }

    private func finish(_ c: Call, _ why: CallEnd) {
        guard call === c else { return }
        var last = c.view
        last.phase = .ended; last.level = .chat; last.end = why
        last.seconds = c.started > 0 ? Int((now() - c.started) / 1000) : 0; last.ago = now() - c.born
        call = nil
        remember(c.id)
        engine.store.log(last.row(engine.now()))
        host.changed(nil)
        host.finished(last)
    }
}
