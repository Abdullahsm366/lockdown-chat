import VideoToolbox
import XCTest
@testable import LockdownCore

/// Whole calls and push-to-talk between phones on a virtual clock. The test sets what is lost and how late things arrive.
final class LiveTests: XCTestCase {
    private struct Dice: RandomNumberGenerator {
        var s: UInt64
        mutating func next() -> UInt64 { s &+= 0x9E3779B97F4A7C15; var z = s; z = (z ^ (z >> 30)) &* 0xBF58476D1CE4E5B9; z = (z ^ (z >> 27)) &* 0x94D049BB133111EB; return z ^ (z >> 31) }
    }

    private final class World {
        var loss = 0.0, delay = 40, clock: Int64 = 1_800_000_000_000
        private var jobs: [(at: Int64, order: Int, run: () -> Void)] = [], n = 0
        var dice = Dice(s: 4), sent = 0
        var all: [Phone] = []
        func later(_ ms: Int, _ b: @escaping () -> Void) { jobs.append((clock + Int64(ms), n, b)); n += 1 }
        func run(_ ms: Int) {
            let end = clock + Int64(ms)
            while let i = jobs.indices.min(by: { (jobs[$0].at, jobs[$0].order) < (jobs[$1].at, jobs[$1].order) }), jobs[i].at <= end {
                let j = jobs.remove(at: i)
                clock = j.at; j.run()
            }
            clock = end
        }
        func phones(_ count: Int) throws -> [Phone] {
            all = try (0..<count).map { try Phone(self, "p\($0)") }
            for x in all { for y in all where x !== y { x.engine.learn(y.card) } }
            return all
        }
        func pass(_ from: Phone, _ to: String, _ data: Data) {
            sent += 1
            let y = all.first { $0.id == to }!
            if !y.online { return later(10) { from.calls.onNotOnline(to); from.ptt.onNotOnline(to) } }
            if Double.random(in: 0..<1, using: &dice) >= loss { later(delay) { if !y.ptt.onLive(from.id, data) { y.calls.onLive(from.id, data) } } }
        }
        deinit { all = [] }
    }

    private final class Phone {
        unowned let w: World
        let card: Card, store: Store, engine: Engine
        var calls: Calls!, ptt: Ptt!
        var id: String { engine.me.id }
        var online = true, server = true, able: Level? = .video, skew: Int64 = 0
        var view: CallView?, ended: CallView?, heard = 0, seen = 0, backlog: Int64 = 0, wanted = 0, levels: [Level] = []
        var allow = Set<String>(), busy = false, said: [UInt8] = [], lost = 0, opened = 0, now: PttQueue?

        init(_ w: World, _ name: String) throws {
            self.w = w
            let me = try Identity.generate(now: w.clock)
            card = try me.card(name, w.clock); store = try Store(path: nil)
            var skewed: () -> Int64 = { 0 }
            engine = Engine(me, store) { skewed() }; engine.who = .everyone; engine.myCard = card
            skewed = { [unowned self, unowned w] in w.clock + self.skew }
            calls = Calls(engine, now: { [unowned w] in w.clock }, later: { [unowned w] in w.later($0, $1) }, host: CallHost(
                live: { [unowned self] in self.send($0, $2) }, askPath: { [unowned self] to in self.w.later(20) { self.calls.onPath(to, [PathLink(name: "House", ms: 12), PathLink(name: "", ms: 9)]) } },
                videoBacklog: { [unowned self] in self.backlog }, best: { [unowned self] in self.able },
                changed: { [unowned self] v in self.view = v; if let v, v.phase == .active, self.levels.last != v.level { self.levels.append(v.level) } },
                audio: { [unowned self] p, _ in XCTAssertEqual(p.count, 60); self.heard += 1 }, picture: { [unowned self] _ in self.seen += 1 },
                wantWholePicture: { [unowned self] in self.wanted += 1 }, finished: { [unowned self] in self.ended = $0 }))
            ptt = Ptt(engine, now: { [unowned w] in w.clock }, later: { [unowned w] in w.later($0, $1) }, host: PttHost(
                live: { [unowned self] in self.send($0, $2) }, inCall: { [unowned self] in self.calls.view != nil }, allowed: { [unowned self] in self.allow.contains($0) },
                soundBusy: { [unowned self] in self.busy }, play: { [unowned self] in self.play($0) }, stopPlaying: { [unowned self] in self.now = nil }, changed: {}))
        }
        private func send(_ to: String, _ d: Data) -> Bool {
            XCTAssertLessThanOrEqual(d.count, 16 * 1024)
            if server { w.pass(self, to, d) }
            return server
        }
        private func play(_ q: PttQueue) {
            XCTAssertNil(now, "two voices at once")
            now = q; opened += 1
            step(q)
        }
        private func step(_ q: PttQueue) {
            w.later(40) { [unowned self] in
                guard self.now === q else { return }
                switch q.take() {
                case .play(let p): self.said.append(p[1]); self.step(q)
                case .lost: self.lost += 1; self.step(q)
                case .wait: self.step(q)
                case .end: self.now = nil; self.ptt.played(q, true)
                }
            }
        }

        /// Stands in for the microphone and camera.
        func media() { mic(); film(0) }
        private func mic() { w.later(40) { [unowned self] in if self.ended == nil { self.calls.sendAudio(Data(count: 60)); self.mic() } } }
        private func film(_ i: Int) {
            w.later(66) { [unowned self] in
                guard self.ended == nil else { return }
                let whole = self.wanted > 0 || i % 30 == 0
                if whole { self.wanted = 0 }
                let head = Data([0, 0, 0, 1, whole ? 0x65 : 0x41])
                self.calls.sendPicture(head + Data(repeating: 9, count: whole ? 20_000 : 1500), whole: whole)
                self.film(i + 1)
            }
        }
        /// Holds the button for this many packets of 40 ms.
        func talk(_ to: Phone, _ frames: Int, first: Int = 0) -> String {
            ptt.hold()
            let id = ptt.begin(to.id)!
            for i in 0..<frames { w.later(40 * (i + 1)) { [unowned self] in self.ptt.frame(Data([0x79, UInt8(first + i), 1, 2])) } }
            w.later(40 * frames + 5) { [unowned self] in self.ptt.release() }
            return id
        }
        func verdict(_ from: Phone, _ id: String, _ frames: Int) -> Ptt.Heard? { var h: Ptt.Heard?; ptt.onClip(from.id, id, frames * 40) { h = $0 }; return h }
    }

    private func call(video: Bool = true, setup: (Phone, Phone) -> Void = { _, _ in }) throws -> (World, Phone, Phone, Phone) {
        let w = World(), p = try w.phones(3), a = p[0], b = p[1]
        setup(a, b)
        a.calls.dial(b.id, video: video); w.run(500)
        XCTAssertEqual(a.view?.phase, .ringing); XCTAssertEqual(b.view?.phase, .incoming)
        b.calls.accept(voiceOnly: false); w.run(300)
        XCTAssertEqual(a.view?.phase, .active); XCTAssertEqual(b.view?.phase, .active)
        a.media(); b.media()
        return (w, a, b, p[2])
    }

    func testVideoCallOnAGoodPath() throws {
        let (w, a, b, _) = try call()
        w.run(20_000)
        XCTAssertEqual(a.levels, [.video]); XCTAssertEqual(b.view?.level, .video)
        XCTAssertGreaterThan(b.heard, 450); XCTAssertGreaterThan(b.seen, 250)
        XCTAssertEqual(a.view?.videoKbps, 600); XCTAssertEqual(a.view?.route?.count, 2)
        a.calls.hangUp(); w.run(200)
        XCTAssertEqual(b.ended?.end, .hungUp); XCTAssertNil(b.view)
    }

    func testDegradesToVoiceThenChatThenRecovers() throws {
        let (w, a, b, _) = try call()
        w.run(5000); XCTAssertEqual(a.view?.level, .video)
        w.loss = 0.12; w.run(8000); XCTAssertEqual(a.view?.level, .voice); XCTAssertEqual(b.view?.level, .voice)
        let before = b.heard
        w.run(3000); XCTAssertGreaterThan(b.heard, before + 40)
        w.loss = 0.6; w.run(8000); XCTAssertEqual(a.view?.level, .chat); XCTAssertEqual(b.view?.level, .chat)
        w.loss = 0; w.run(60_000); XCTAssertEqual(a.view?.level, .video); XCTAssertEqual(b.view?.level, .video)
        let seen = b.seen
        w.run(3000); XCTAssertGreaterThan(b.seen, seen + 30)
        w.delay = 500; w.run(5000); XCTAssertEqual(a.view?.level, .voice, "delay alone lowers it")
        w.loss = 1; w.run(8000); XCTAssertEqual(a.view?.level, .chat); XCTAssertNil(a.ended)
        w.run(60_000); XCTAssertEqual(a.ended?.end, .lost); XCTAssertEqual(b.ended?.end, .lost)
    }

    func testVoiceOnlyChoices() throws {
        let w = World(), p = try w.phones(2), a = p[0], b = p[1]
        a.calls.dial(b.id, video: true); w.run(300); b.calls.accept(voiceOnly: true); w.run(300); a.media(); b.media(); w.run(5000)
        XCTAssertEqual(a.view?.level, .voice); XCTAssertEqual(b.view?.possible, .video); XCTAssertEqual(b.seen, 0)
        b.calls.cap(.video); w.run(3000); XCTAssertEqual(a.view?.level, .video); XCTAssertGreaterThan(b.seen, 10)
        a.calls.cap(.chat); w.run(1000); XCTAssertEqual(b.view?.level, .chat)
        let (w2, c, _, _) = try call { $1.able = .voice }
        w2.run(15_000); XCTAssertEqual(c.view?.level, .voice); XCTAssertEqual(c.view?.possible, .voice)
    }

    func testWaysNotToTalk() throws {
        try world { w, a, b in a.calls.dial(b.id, video: false); w.run(300); b.calls.hangUp(); w.run(300); XCTAssertEqual(a.ended?.end, .rejected) }
        try world { w, a, b in b.online = false; a.calls.dial(b.id, video: false); w.run(300); XCTAssertEqual(a.ended?.end, .offline) }
        try world { w, a, b in a.calls.dial(b.id, video: false); w.run(60_000); XCTAssertEqual(a.ended?.end, .noAnswer); XCTAssertEqual(b.ended?.end, .noAnswer) }
        try world { w, a, b in w.loss = 1; a.calls.dial(b.id, video: false); w.run(5000); XCTAssertEqual(a.view?.phase, .dialing); w.loss = 0; w.run(3000); XCTAssertEqual(a.view?.phase, .ringing) }
        try world { w, a, b in b.store.setBlocked(a.id, true); a.calls.dial(b.id, video: false); w.run(1000); XCTAssertNil(b.view) }
        // The phone's clock is wrong, and the server tells the difference
        try world { w, a, b in a.skew = 3_600_000; a.engine.serverTime(w.clock); a.calls.dial(b.id, video: false); w.run(500); XCTAssertEqual(a.view?.phase, .ringing) }
        let (w, a, b, c) = try call()
        c.calls.dial(a.id, video: false); w.run(300); XCTAssertEqual(c.ended?.end, .busy); XCTAssertEqual(a.view?.peer, b.id)
    }

    func testBothDialAtOnce() throws {
        let w = World(), p = try w.phones(2), a = p[0], b = p[1]
        a.calls.dial(b.id, video: true); b.calls.dial(a.id, video: true); w.run(3000)
        XCTAssertEqual(a.view?.phase, .active); XCTAssertEqual(b.view?.phase, .active); XCTAssertEqual(a.view?.id, b.view?.id)
        a.media(); b.media(); w.run(3000)
        XCTAssertGreaterThan(a.heard, 30); XCTAssertGreaterThan(b.heard, 30); XCTAssertGreaterThan(a.seen, 10)
    }

    func testAFullQueueDropsPictures() throws {
        let (w, a, b, _) = try call()
        w.run(3000); a.backlog = 100_000; w.run(1000)
        let seen = b.seen
        w.run(3000); XCTAssertEqual(b.seen, seen)
        a.backlog = 0; w.run(2000); XCTAssertGreaterThan(b.seen, seen + 10); XCTAssertLessThan(a.view?.videoKbps ?? 600, 600)
    }

    func testFramesRefuseTamperingAndReplay() {
        let key = Crypto.random(32), s = FrameSealer(key), o = FrameOpener(key)
        let f = s.seal(1, 77, "x".data), g = s.seal(1, 78, "y".data)
        XCTAssertEqual(o.open(g)?.payload, "y".data); XCTAssertEqual(o.open(f)?.timeMs, 77); XCTAssertNil(o.open(f)); XCTAssertNil(o.open(g))
        var bad = s.seal(1, 1, Data(count: 9)); bad[15] ^= 1; XCTAssertNil(o.open(bad))
        var kind = s.seal(2, 1, Data(count: 9)); kind[0] = 1; XCTAssertNil(o.open(kind))
        XCTAssertNil(FrameOpener(Crypto.random(32)).open(f))
        for n in 0..<500 { XCTAssertNil(o.open(Crypto.random(n % 60))) }
    }

    func testHostileSignals() throws {
        let (w, a, b, c) = try call()
        for n in 0..<500 { b.calls.onLive(a.id, Data([UInt8(n % 5)]) + Crypto.random(n % 80)); _ = b.ptt.onLive(a.id, Data([UInt8(n % 5)]) + Crypto.random(n % 80)) }
        let fake = c.engine.signal(b.id, ["k": "call", "op": "end", "call": b.view!.id])!
        b.calls.onLive(a.id, fake); b.calls.onLive(c.id, fake); w.run(100)
        XCTAssertEqual(b.view?.phase, .active)
        let j = PictureJoiner()
        for n in 0..<500 { _ = j.add(Crypto.random(n % 40)) }
        for n in 0..<3000 { _ = OpusPacket.split(Crypto.random(n % 50)) }
    }

    func testPictures() {
        let j = PictureJoiner(), whole = Data([0, 0, 0, 1, 0x67, 1, 0, 0, 0, 1, 0x68, 2, 0, 0, 1, 0x65]) + Data(repeating: 9, count: 20_000)
        XCTAssertEqual(H264.units(whole).map { H264.type($0) }, [7, 8, 5]); XCTAssertEqual(H264.units(whole)[0], Data([0x67, 1]))
        let parts = PictureParts.split(0, whole)!
        XCTAssertEqual(parts.count, 2); XCTAssertNil(j.add(parts[1])); XCTAssertEqual(j.add(parts[0]), whole); XCTAssertFalse(j.needKey)
        let small = Data([0, 0, 0, 1, 0x41, 5])
        XCTAssertNil(j.add(PictureParts.split(2, small)![0]), "one before it was lost"); XCTAssertTrue(j.needKey)
        XCTAssertNil(j.add(PictureParts.split(3, small)![0])); XCTAssertEqual(j.add(PictureParts.split(4, Data([0, 0, 1, 0x65]))![0])?.count, 4)
        XCTAssertNil(PictureParts.split(0, Data()))
    }

    /// Twenty drawn pictures through the encoder, the wire's form and the system's decoder.
    func testVideo() throws {
        let lock = NSLock()
        var sent: [(Data, Bool)] = []
        let e = VideoEncoder { p, w in lock.withLock { sent.append((p, w)) } }
        for i in 0..<20 {
            var b: CVPixelBuffer?
            CVPixelBufferCreate(nil, 480, 640, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
            let image = try XCTUnwrap(b)
            CVPixelBufferLockBaseAddress(image, [])
            memset(CVPixelBufferGetBaseAddress(image)!, Int32(40 + i * 5), CVPixelBufferGetBytesPerRow(image) * 640)
            CVPixelBufferUnlockBaseAddress(image, [])
            if i == 10 { e.whole(); e.kbps = 150 }
            e.encode(image, at: CMTime(value: Int64(i), timescale: 15))
            Thread.sleep(forTimeInterval: 0.05)
        }
        for _ in 0..<50 where lock.withLock({ sent.count }) < 20 { Thread.sleep(forTimeInterval: 0.1) }
        e.close()
        let all = lock.withLock { sent }
        XCTAssertGreaterThanOrEqual(all.count, 18)
        XCTAssertTrue(all[0].1); XCTAssertEqual(all.filter { $0.1 }.count, 2, "whole only at the start and when asked")
        for (p, w) in all { XCTAssertEqual(H264.hasIdr(p), w); if w { XCTAssertEqual(H264.units(p).prefix(2).map { H264.type($0) }, [7, 8]) } }
        var r = VideoReader(), d: VTDecompressionSession?, shown = 0, bright = 0
        for (n, x) in all.enumerated() {
            let joined = try XCTUnwrap(PictureParts.split(Int64(n), x.0)).reduce(into: Data()) { $0 += $1.dropFirst(6) }
            let s = try XCTUnwrap(r.sample(joined))
            if d == nil { VTDecompressionSessionCreate(allocator: nil, formatDescription: CMSampleBufferGetFormatDescription(s)!, decoderSpecification: nil, imageBufferAttributes: [kCVPixelBufferPixelFormatTypeKey: kCVPixelFormatType_32BGRA] as CFDictionary, outputCallback: nil, decompressionSessionOut: &d) }
            VTDecompressionSessionDecodeFrame(try XCTUnwrap(d), sampleBuffer: s, flags: [], infoFlagsOut: nil) { status, _, image, _, _ in
                guard status == noErr, let image else { return }
                CVPixelBufferLockBaseAddress(image, .readOnly)
                shown += 1; bright = Int(CVPixelBufferGetBaseAddress(image)!.load(fromByteOffset: 4 * 200, as: UInt8.self))
                CVPixelBufferUnlockBaseAddress(image, .readOnly)
            }
        }
        XCTAssertEqual(shown, all.count); XCTAssertEqual(r.size, CGSize(width: 480, height: 640))
        XCTAssertEqual(Double(bright), 135, accuracy: 25, "the last picture looks as it was drawn")
        XCTAssertNil(r.sample(Data([1, 2, 3])))
        for _ in 0..<200 { var x = VideoReader(); _ = x.sample(Data([0, 0, 1, 0x67]) + Crypto.random(20) + Data([0, 0, 1, 0x68]) + Crypto.random(5) + Data([0, 0, 1, 0x65, 1])) }
    }

    func testJitterBuffer() {
        var j = JitterBuffer()
        XCTAssertEqual(j.take(), .wait)
        for i in [5, 7, 6, 9] as [Int64] { j.put(i, Data([UInt8(i)])) }
        XCTAssertEqual((0..<5).map { _ in j.take() }, [.play(Data([5])), .play(Data([6])), .play(Data([7])), .lost, .play(Data([9]))])
        XCTAssertEqual(j.take(), .wait); XCTAssertEqual(j.target, 4)
        j.put(8, Data([8])); XCTAssertEqual(j.take(), .wait, "too late")
        for i in 10..<40 { j.put(Int64(i), Data([UInt8(i)])) }
        XCTAssertEqual(j.take(), .play(Data([33])), "it never falls far behind")
    }

    func testOpusPackets() throws {
        XCTAssertEqual([[], [0x78], [0x79], [0x7a], [0x7b, 3], [0x7b], [0x18], [0x08], [0xf8], [0x60]].map { OpusPacket.ms(Data($0 as [UInt8])) }, [0, 20, 40, 40, 60, 0, 60, 20, 20, 10])
        for (x, y) in [(5, 5), (5, 9), (300, 20), (251, 252), (252, 1000)] {
            let a = Data([0x78]) + Data(repeating: 1, count: x), b = Data([0x78]) + Data(repeating: 2, count: y)
            XCTAssertEqual(OpusPacket.pair(a, b).map { OpusPacket.split($0) }, [a, b])
        }
        XCTAssertNil(OpusPacket.pair(Data([0x78, 1]), Data([0x70, 1]))); XCTAssertNil(OpusPacket.pair(Data([0x79, 1]), Data([0x79, 1])))
        // Three frames with two bytes of padding, of equal and of different sizes
        XCTAssertEqual(OpusPacket.split(Data([0x7b, 0x43, 2, 1, 2, 3, 0, 0])), [Data([0x78, 1]), Data([0x78, 2]), Data([0x78, 3])])
        XCTAssertEqual(OpusPacket.split(Data([0x7b, 0x83, 1, 2, 7, 8, 8, 9])), [Data([0x78, 7]), Data([0x78, 8, 8]), Data([0x78, 9])])
        // Pairs, as calls and Android's recordings have them, sound the same as single packets
        let e = try XCTUnwrap(OpusEncoder(bitrate: 24_000)), one = try XCTUnwrap(OpusDecoder()), two = try XCTUnwrap(OpusDecoder())
        var packets: [Data] = []
        for i in 0..<50 { packets += e.encode((0..<960).map { (n: Int) -> Int16 in let t = Double(i * 960 + n) / 48_000; return Int16(9000 * sin(t * 2 * Double.pi * 300)) }) }
        let even = packets.count / 2 * 2
        let single = packets.prefix(even).reduce(into: Data()) { $0 += one.decode($1) }
        var pairs = Data()
        for i in stride(from: 0, to: even, by: 2) { pairs += two.decode(try XCTUnwrap(OpusPacket.pair(packets[i], packets[i + 1]))) }
        XCTAssertGreaterThan(single.count, 80_000); XCTAssertEqual(single, pairs)
    }

    // MARK: Push-to-talk

    private func three() throws -> (World, Phone, Phone, Phone) { let w = World(), p = try w.phones(3); return (w, p[0], p[1], p[2]) }

    func testHeardLiveAndNotPlayedAgain() throws {
        let (w, a, b, c) = try three()
        b.allow = [a.id]
        let id = a.talk(b, 100)
        w.run(1000)
        XCTAssertEqual(a.ptt.view.to, b.id); XCTAssertTrue(a.ptt.view.live); XCTAssertEqual(b.ptt.view.from, a.id)
        XCTAssertGreaterThan(b.said.count, 15, "it plays while the other still speaks")
        XCTAssertNil(b.verdict(a, id, 100))
        w.run(5000)
        XCTAssertEqual(b.said, (0..<100).map { UInt8($0) }); XCTAssertEqual(b.ptt.view, PttView()); XCTAssertEqual(a.ptt.view, PttView())
        XCTAssertEqual(b.verdict(a, id, 100), .all)
        XCTAssertEqual(b.verdict(c, id, 100), Ptt.Heard.none, "someone else cannot mark it with the same id")
        // Nobody allowed c
        let other = c.talk(b, 20)
        w.run(3000)
        XCTAssertEqual(b.opened, 1); XCTAssertEqual(b.verdict(c, other, 20), Ptt.Heard.none)
    }

    func testLostWordsLeaveTheMessageNew() throws {
        let (w, a, b, _) = try three()
        b.allow = [a.id]
        let id = a.talk(b, 100)
        w.run(1000); w.loss = 0.3; w.run(1000); w.loss = 0; w.run(4000)
        XCTAssertGreaterThan(b.lost, 0); XCTAssertEqual(b.verdict(a, id, 100), .part)
        let cut = a.talk(b, 50)
        w.run(1900); w.loss = 1; w.run(400); w.loss = 0; w.run(6000)
        XCTAssertEqual(b.ptt.view, PttView(), "three silent seconds end it"); XCTAssertEqual(b.verdict(a, cut, 50), .part)
        // A lost start is sent again
        b.said = []; w.loss = 1
        let late = a.talk(b, 50)
        w.run(100); w.loss = 0; w.run(5000)
        XCTAssertEqual(b.said.last, 49); XCTAssertEqual(b.verdict(a, late, 50), .part)
    }

    func testOfflineSendsNoSound() throws {
        let (w, a, b, _) = try three()
        b.online = false
        _ = a.talk(b, 100)
        w.run(200)
        XCTAssertFalse(a.ptt.view.live); XCTAssertEqual(a.ptt.view.to, b.id)
        let sent = w.sent
        w.run(2000); XCTAssertEqual(w.sent, sent)
        w.run(5000); a.server = false; a.ptt.hold()
        XCTAssertNotNil(a.ptt.begin(b.id)); XCTAssertFalse(a.ptt.view.live)
        a.ptt.release()
    }

    func testVoicesTakeTurns() throws {
        let (w, a, b, c) = try three()
        a.allow = [b.id]; b.allow = [a.id, c.id]
        let x = a.talk(b, 50)
        w.run(300)
        let y = b.talk(a, 50, first: 100)
        w.run(1000)
        XCTAssertLessThan(b.said.count, 10, "b's loudspeaker is quiet while b talks"); XCTAssertTrue(a.said.isEmpty)
        w.run(8000)
        XCTAssertEqual(b.said, (0..<50).map { UInt8($0) }); XCTAssertEqual(a.said, (100..<150).map { UInt8($0) })
        XCTAssertEqual(b.verdict(a, x, 50), .all); XCTAssertEqual(a.verdict(b, y, 50), .all)
        // Two people to one, then a recording
        b.said = []
        _ = a.talk(b, 40); w.run(500); _ = c.talk(b, 40, first: 100)
        var told: Ptt.Heard?
        b.ptt.playClip(c.id, "1", VoiceClip.pack((0..<20).map { Data([0x79, UInt8(200 + $0)]) })) { told = $0 }
        w.run(9000)
        XCTAssertEqual(Set(b.said.prefix(40)), Set((0..<40).map { UInt8($0) })); XCTAssertEqual(b.said.count, 100); XCTAssertEqual(told, .all)
        // Something else is sounding
        b.said = []; b.busy = true
        _ = a.talk(b, 40); w.run(4000); XCTAssertTrue(b.said.isEmpty)
        b.busy = false; b.ptt.playNext(); w.run(4000); XCTAssertEqual(b.said.count, 40)
        // An old start is refused, and a call stops everything
        let old = a.engine.signal(b.id, ["k": "ptt", "op": "start", "id": String(repeating: "a", count: 32), "key": Crypto.random(32).b64])!
        w.run(11_000); XCTAssertTrue(b.ptt.onLive(a.id, old)); XCTAssertFalse(b.ptt.busy)
        _ = a.talk(b, 40); w.run(500); XCTAssertTrue(b.ptt.busy)
        b.ptt.silence(); XCTAssertFalse(b.ptt.busy); XCTAssertNil(b.now)
        w.run(3000)
    }

    private func world(_ block: (World, Phone, Phone) throws -> Void) throws { let w = World(), p = try w.phones(2); try block(w, p[0], p[1]) }

    func testHistoryStrangersAndHiddenMode() throws {
        try world { w, a, b in
            a.calls.dial(b.id, video: false); w.run(1000); b.calls.accept(voiceOnly: false); w.run(5000); a.calls.hangUp(); w.run(1000)
            b.calls.dial(a.id, video: true); w.run(1000); a.calls.hangUp(); w.run(1000)
            a.calls.dial(b.id, video: false); w.run(1000); a.calls.hangUp(); w.run(1000)
            XCTAssertEqual(a.store.callLog().reversed().map { "\($0.outgoing) \($0.result)" }, ["true answered", "false declined", "true unanswered"])
            XCTAssertEqual(b.store.callLog().reversed().map { "\($0.outgoing) \($0.result)" }, ["false answered", "true declined", "false missed"])
            XCTAssertTrue((4...6).contains(a.store.callLog().last!.seconds))
        }
        // A stranger's call does not ring, and nothing at all goes back
        try world { w, a, b in
            b.engine.who = .ask
            a.calls.dial(b.id, video: false); w.run(40_000)
            XCTAssertNil(b.view); XCTAssertEqual(a.view?.phase, .dialing); XCTAssertTrue(b.store.callLog().isEmpty)
            w.run(10_000); XCTAssertEqual(a.ended?.end, .noAnswer)
            b.calls.dial(a.id, video: false); w.run(500); a.calls.accept(voiceOnly: true); w.run(1000)
            XCTAssertEqual(a.view?.phase, .active, "whom I call may answer")
        }
        try world { w, a, b in
            b.engine.hidden = true
            a.calls.dial(b.id, video: false); w.run(3000)
            XCTAssertNil(b.view); XCTAssertEqual(a.view?.phase, .dialing); XCTAssertEqual(b.store.callLog().map(\.result), [.missed])
            a.calls.hangUp(); w.run(500)
            b.calls.dial(a.id, video: false); w.run(500); a.calls.accept(voiceOnly: true); w.run(1000)
            XCTAssertEqual(b.view?.phase, .active)
        }
    }
}
