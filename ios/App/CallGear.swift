import AVFoundation
import LockdownCore
import UIKit

/// Hears through the phone's microphone, in one channel of 48 kHz.
enum Ears {
    /// - Parameter heard: called on the system's audio thread, so it has to return at once.
    static func open(_ input: AVAudioInputNode, _ heard: @escaping ([Int16]) -> Void) throws {
        let from = input.outputFormat(forBus: 0)
        // With echo cancelling the system offers several channels, and the first is the clean voice
        guard from.sampleRate > 0, from.channelCount > 0, let one = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: from.sampleRate, channels: 1, interleaved: false),
              let c = AVAudioConverter(from: one, to: OpusFormat.pcm) else { throw CocoaError(.featureUnsupported) }
        input.installTap(onBus: 0, bufferSize: 1024, format: from) { b, _ in
            guard let data = b.floatChannelData, let mono = AVAudioPCMBuffer(pcmFormat: one, frameCapacity: b.frameLength), b.frameLength > 0,
                  let out = AVAudioPCMBuffer(pcmFormat: OpusFormat.pcm, frameCapacity: AVAudioFrameCount(Double(b.frameLength) * OpusFormat.rate / from.sampleRate) + 64) else { return }
            mono.frameLength = b.frameLength
            let step = b.stride
            for i in 0..<Int(b.frameLength) { mono.floatChannelData![0][i] = data[0][i * step] }
            var given = false
            c.convert(to: out, error: nil) { _, status in
                if given { status.pointee = .noDataNow; return nil }
                given = true; status.pointee = .haveData
                return mono
            }
            if out.frameLength > 0 { heard(Array(UnsafeBufferPointer(start: out.int16ChannelData![0], count: Int(out.frameLength)))) }
        }
    }
}

/// Plays packets that keep coming. Everything runs on the queue it is given.
final class Speaker {
    enum Next { case packet(Data), lost, quiet, end }
    private let engine: AVAudioEngine, node = AVAudioPlayerNode(), queue: DispatchQueue
    private let decoder = OpusDecoder(), format = AVAudioFormat(commonFormat: .pcmFormatFloat32, sampleRate: OpusFormat.rate, channels: 1, interleaved: false)!
    private let next: () -> Next, ended: () -> Void
    private var timer: DispatchSourceTimer?, waiting = 0, last: [Float] = [], over = false
    /// Something was really played to the end of a piece.
    private(set) var sounded = false

    init(_ e: AVAudioEngine, _ q: DispatchQueue, next: @escaping () -> Next, ended: @escaping () -> Void = {}) {
        engine = e; queue = q; self.next = next; self.ended = ended
        e.attach(node); e.connect(node, to: e.mainMixerNode, format: format)
    }
    /// The engine must be running.
    func start() {
        node.play()
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now(), repeating: .milliseconds(10), leeway: .milliseconds(2))
        t.setEventHandler { [weak self] in self?.fill() }
        timer = t
        t.resume()
    }
    func stop() { timer?.cancel(); timer = nil; node.stop(); engine.detach(node) }

    /// Keeps a little more than one packet ahead of the ear.
    private func fill() {
        while !over, waiting < 2880 {
            switch next() {
            case .packet(let p):
                let pcm = decoder?.decode(p) ?? Data()
                let s: [Float] = pcm.withUnsafeBytes { $0.bindMemory(to: Int16.self).map { Float($0) / 32768 } }
                last = s
                add(s)
            case .lost:
                // A fading repeat covers the start of what was lost
                let n = Float(max(last.count, 1)), old = last
                last = []
                add(old.enumerated().map { (i, v) -> Float in v * (n - Float(i)) / n / 2 })
            case .quiet: add([Float](repeating: 0, count: 960)); if waiting >= 1920 { return }
            case .end: over = true; if waiting == 0 { finish() }
            }
        }
    }
    private func add(_ s: [Float]) {
        guard !s.isEmpty, let b = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: AVAudioFrameCount(s.count)) else { return }
        b.frameLength = b.frameCapacity
        s.withUnsafeBufferPointer { b.floatChannelData![0].update(from: $0.baseAddress!, count: s.count) }
        waiting += s.count
        node.scheduleBuffer(b, completionCallbackType: .dataPlayedBack) { [weak self, queue] _ in
            queue.async {
                guard let self, self.timer != nil else { return }
                self.waiting -= s.count; self.sounded = true
                if self.over, self.waiting <= 0 { self.finish() }
            }
        }
    }
    private func finish() { if timer != nil { timer?.cancel(); timer = nil; ended() } }
}

/// The microphone and speaker of one call. Its methods can be called from any thread.
final class CallSound {
    private let queue = DispatchQueue(label: "call-sound", qos: .userInteractive)
    private let send: (Data) -> Void, failed: () -> Void
    private var engine: AVAudioEngine?, ear: Speaker?, encoder: OpusEncoder?
    private var jitter = JitterBuffer(), rest: [Int16] = [], half: Data?
    private var muted = false, paused = false, loud = false, on = false, watch: [NSObjectProtocol] = []

    /// - Parameter failed: the phone refused the microphone or the speaker.
    init(send: @escaping (Data) -> Void, failed: @escaping () -> Void) { self.send = send; self.failed = failed }

    func start(speaker: Bool) {
        queue.async { [self] in
            guard !on else { return }
            on = true; loud = speaker
            let c = NotificationCenter.default, session = AVAudioSession.sharedInstance()
            // Another app or a phone call took the sound and gave it back, or the headset changed
            watch = [
                c.addObserver(forName: AVAudioSession.interruptionNotification, object: session, queue: nil) { [weak self] n in
                    let over = (n.userInfo?[AVAudioSessionInterruptionTypeKey] as? UInt) == AVAudioSession.InterruptionType.ended.rawValue
                    self?.queue.async { if over { self?.open() } else { self?.shut() } }
                },
                c.addObserver(forName: .AVAudioEngineConfigurationChange, object: nil, queue: nil) { [weak self] n in
                    let which = n.object as? AVAudioEngine
                    self?.queue.async { if let e = self?.engine, e === which { self?.open() } }
                },
                c.addObserver(forName: AVAudioSession.mediaServicesWereResetNotification, object: nil, queue: nil) { [weak self] _ in self?.queue.async { self?.open() } },
            ]
            open()
        }
    }

    func stop() {
        queue.async { [self] in
            guard on else { return }
            on = false
            watch.forEach(NotificationCenter.default.removeObserver); watch = []
            shut()
            try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        }
    }
    func mute(_ v: Bool) { queue.async { self.muted = v } }
    /// While the call cannot carry voice, nothing is sent.
    func pause(_ v: Bool) { queue.async { self.paused = v } }
    func route(speaker: Bool) { queue.async { self.loud = speaker; if self.on { self.choose() } } }
    func play(_ packet: Data, _ seq: Int64) { queue.async { self.jitter.put(seq, packet) } }

    private func choose() { try? AVAudioSession.sharedInstance().overrideOutputAudioPort(loud ? .speaker : .none) }

    private func shut() {
        ear?.stop(); ear = nil
        engine?.inputNode.removeTap(onBus: 0); engine?.stop(); engine = nil
        rest = []; half = nil
    }

    private func open() {
        shut()
        guard on else { return }
        do {
            let session = AVAudioSession.sharedInstance()
            try session.setCategory(.playAndRecord, mode: .voiceChat, options: [.allowBluetoothHFP])
            try session.setPreferredIOBufferDuration(0.01)
            try session.setActive(true)
            choose()
            let e = AVAudioEngine()
            engine = e
            // The system removes the echo of the speaker from the microphone. Some simulators cannot.
            try? e.inputNode.setVoiceProcessingEnabled(true)
            encoder = OpusEncoder(bitrate: 24_000)
            guard encoder != nil else { throw CocoaError(.featureUnsupported) }
            try Ears.open(e.inputNode) { [weak self] s in self?.queue.async { self?.take(s) } }
            jitter = JitterBuffer()
            let s = Speaker(e, queue, next: { [weak self] in
                switch self?.jitter.take() {
                case .play(let p): .packet(p)
                case .lost: .lost
                default: .quiet
                }
            })
            ear = s
            e.prepare()
            try e.start()
            s.start()
        } catch { fault("call.audio", error); shut(); failed() }
    }

    private func take(_ s: [Int16]) {
        guard on, engine != nil else { return }
        rest += muted ? [Int16](repeating: 0, count: s.count) : s
        while rest.count >= OpusFormat.frame {
            for p in encoder?.encode(Array(rest.prefix(OpusFormat.frame))) ?? [] { pack(p) }
            rest.removeFirst(OpusFormat.frame)
        }
    }
    /// Two packets of 20 ms travel together.
    private func pack(_ p: Data) {
        guard !paused else { half = nil; return }
        guard let first = half else { half = p; return }
        half = nil
        if let both = OpusPacket.pair(first, p) { send(both) } else { send(first); half = p }
    }
}

/// The phone's camera during a video call, and the encoder of what it sees.
final class CallCamera: NSObject, AVCaptureVideoDataOutputSampleBufferDelegate {
    let session = AVCaptureSession()
    private let queue = DispatchQueue(label: "call-camera", qos: .userInitiated)
    private let encoder: VideoEncoder
    private var on = false, front = true
    private var lost: NSObjectProtocol?
    static var exists: Bool { AVCaptureDevice.default(for: .video) != nil }

    init(_ out: @escaping (Data, Bool) -> Void) {
        encoder = VideoEncoder(out)
        super.init()
        lost = NotificationCenter.default.addObserver(forName: AVCaptureSession.runtimeErrorNotification, object: session, queue: nil) { [weak self] _ in
            self?.queue.asyncAfter(deadline: .now() + 1) { if let self, self.on { self.session.startRunning() } }
        }
    }
    deinit { if let lost { NotificationCenter.default.removeObserver(lost) } }

    func run(_ v: Bool) {
        queue.async { [self] in
            guard v != on else { return }
            on = v
            if v { if session.inputs.isEmpty { setUp() }; encoder.whole(); session.startRunning() } else { session.stopRunning(); encoder.close() }
        }
    }
    func turn() { queue.async { self.front.toggle(); self.setUp(); self.encoder.whole() } }
    func whole() { encoder.whole() }
    func rate(_ kbps: Int) { if kbps > 0 { encoder.kbps = kbps } }

    private func setUp() {
        session.beginConfiguration()
        defer { session.commitConfiguration() }
        session.inputs.forEach(session.removeInput); session.outputs.forEach(session.removeOutput)
        // The call's own sound settings must stay as they are
        session.automaticallyConfiguresApplicationAudioSession = false
        session.sessionPreset = .vga640x480
        let want: AVCaptureDevice.Position = front ? .front : .back
        guard let cam = AVCaptureDevice.default(.builtInWideAngleCamera, for: .video, position: want) ?? AVCaptureDevice.default(for: .video),
              let input = try? AVCaptureDeviceInput(device: cam), session.canAddInput(input) else { return fault("call.camera") }
        session.addInput(input)
        let out = AVCaptureVideoDataOutput()
        out.videoSettings = [kCVPixelBufferPixelFormatTypeKey as String: kCVPixelFormatType_420YpCbCr8BiPlanarVideoRange]
        out.alwaysDiscardsLateVideoFrames = true
        out.setSampleBufferDelegate(self, queue: queue)
        guard session.canAddOutput(out) else { return }
        session.addOutput(out)
        // The app stands upright only, so the picture does too
        if let c = out.connection(with: .video), c.isVideoRotationAngleSupported(90) { c.videoRotationAngle = 90 }
        if (try? cam.lockForConfiguration()) != nil {
            let rate = CMTime(value: 1, timescale: CMTimeScale(VideoEncoder.fps))
            let fits = cam.activeFormat.videoSupportedFrameRateRanges.contains { $0.minFrameRate <= Double(VideoEncoder.fps) && $0.maxFrameRate >= Double(VideoEncoder.fps) }
            if fits { cam.activeVideoMinFrameDuration = rate; cam.activeVideoMaxFrameDuration = rate }
            cam.unlockForConfiguration()
        }
    }

    func captureOutput(_ o: AVCaptureOutput, didOutput s: CMSampleBuffer, from c: AVCaptureConnection) {
        if on, let image = CMSampleBufferGetImageBuffer(s) { encoder.encode(image, at: CMSampleBufferGetPresentationTimeStamp(s)) }
    }
}

/// Shows the other side's pictures as soon as they arrive.
@MainActor
final class RemotePicture: UIView {
    override class var layerClass: AnyClass { AVSampleBufferDisplayLayer.self }
    private var screen: AVSampleBufferDisplayLayer { layer as! AVSampleBufferDisplayLayer }
    private var reader = VideoReader()
    var needWhole: () -> Void = {}

    override init(frame: CGRect) { super.init(frame: frame); backgroundColor = .black; screen.videoGravity = .resizeAspect }
    required init?(coder: NSCoder) { nil }

    func show(_ picture: Data) {
        let r = screen.sampleBufferRenderer
        if r.status == .failed || r.requiresFlushToResumeDecoding { r.flush(); reader = VideoReader(); return needWhole() }
        if let s = reader.sample(picture) { r.enqueue(s) }
    }
}

/// Starts and stops the microphone, the speaker and the camera as the call changes.
/// `follow`, `play` and `whole` are called on the node's queue.
final class CallGear {
    private let queue: DispatchQueue, calls: () -> Calls, changed: () -> Void
    private var sound: CallSound?, tone: Tone?
    private(set) var muted = false, speaker = false, since = Date()
    lazy var camera = CallCamera { [weak self] p, whole in self?.queue.async { self?.calls().sendPicture(p, whole: whole) } }
    /// Set by the screen while it shows the other side.
    @MainActor weak var picture: RemotePicture?

    init(_ queue: DispatchQueue, changed: @escaping () -> Void, calls: @escaping () -> Calls) { self.queue = queue; self.changed = changed; self.calls = calls }

    static var best: Level? { CallCamera.exists ? .video : .voice }

    func follow(_ v: CallView?) {
        let ring: Tone.Kind? = v?.phase == .ringing ? .waiting : v?.phase == .incoming ? .incoming : nil
        if ring != tone?.kind { tone?.stop(last: v == nil); tone = ring.map(Tone.init) }
        if let v, v.phase == .active {
            if sound == nil {
                since = Date(); muted = false; speaker = v.level == .video
                let s = CallSound(send: { [weak self] p in self?.queue.async { self?.calls().sendAudio(p) } }, failed: { [weak self] in self?.queue.async { self?.calls().cap(.chat) } })
                sound = s
                s.start(speaker: speaker)
                let near = !speaker
                DispatchQueue.main.async { UIApplication.shared.isIdleTimerDisabled = true; UIDevice.current.isProximityMonitoringEnabled = near }
            }
            sound?.pause(v.level < .voice)
            camera.rate(v.videoKbps)
            camera.run(v.level == .video)
        } else if let s = sound {
            s.stop(); sound = nil
            camera.run(false)
            DispatchQueue.main.async { UIApplication.shared.isIdleTimerDisabled = false; UIDevice.current.isProximityMonitoringEnabled = false }
        }
    }
    func mute(_ v: Bool) { muted = v; sound?.mute(v); changed() }
    func speaker(_ v: Bool) {
        speaker = v; sound?.route(speaker: v); changed()
        // With the phone at the ear, the screen turns off so the cheek presses nothing
        DispatchQueue.main.async { UIDevice.current.isProximityMonitoringEnabled = !v }
    }
    func play(_ opus: Data, _ seq: Int64) { sound?.play(opus, seq) }
    func whole() { camera.whole() }
    func show(_ h264: Data) { Task { @MainActor in self.picture?.show(h264) } }
}

/// The tone the caller hears while the other phone rings, and the ring itself.
final class Tone {
    enum Kind { case waiting, incoming }
    let kind: Kind
    private var player: AVAudioPlayer?, shake: DispatchSourceTimer?
    private static let queue = DispatchQueue(label: "tone")

    init(_ k: Kind) {
        kind = k
        Self.queue.async { [self] in
            let session = AVAudioSession.sharedInstance()
            // The silent switch keeps an incoming ring quiet
            try? session.setCategory(k == .incoming ? .soloAmbient : .playback)
            try? session.setActive(true)
            player = try? AVAudioPlayer(data: Self.sound(k))
            player?.numberOfLoops = -1; player?.volume = k == .incoming ? 1 : 0.3
            player?.play()
            guard k == .incoming else { return }
            let t = DispatchSource.makeTimerSource(queue: Self.queue)
            t.schedule(deadline: .now(), repeating: 2)
            t.setEventHandler { AudioServicesPlaySystemSound(kSystemSoundID_Vibrate) }
            shake = t
            t.resume()
        }
    }
    /// - Parameter last: no call follows, so other apps may sound again.
    func stop(last: Bool) {
        Self.queue.async { [self] in
            player?.stop(); player = nil; shake?.cancel(); shake = nil
            if last { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
        }
    }

    /// Drawn here, so no recording is needed: two soft notes for a call that comes, one long for a call that waits.
    private static func sound(_ k: Kind) -> Data {
        let rate = 16_000, seconds = k == .incoming ? 3 : 4
        let notes: [(at: Double, length: Double, hz: Double)] = k == .incoming ? [(0, 0.5, 660), (0.35, 0.8, 880), (1.0, 0.5, 660), (1.35, 0.8, 880)] : [(0, 1.2, 425)]
        var s = [Float](repeating: 0, count: rate * seconds)
        for n in notes {
            let begin = Int(n.at * Double(rate)), count = Int(n.length * Double(rate))
            for i in 0..<count where begin + i < s.count {
                let t = Double(i) / Double(rate), left = n.length - t
                let shape = min(t / 0.02, 1) * min(left / 0.1, 1) * (k == .incoming ? exp(-3 * t) : 1)
                s[begin + i] += Float(0.4 * shape * sin(2 * Double.pi * n.hz * t))
            }
        }
        var pcm = Data()
        for v in s { withUnsafeBytes(of: Int16(max(-1, min(1, v)) * 32_000).littleEndian) { pcm.append(contentsOf: $0) } }
        return VoiceClip.wave(pcm, rate: rate)
    }
}

/// Plays one live voice after another. Called on the node's queue.
final class LiveVoice {
    private let queue = DispatchQueue(label: "live-voice", qos: .userInteractive), node: DispatchQueue
    private var engine: AVAudioEngine?, speaker: Speaker?
    init(_ node: DispatchQueue) { self.node = node }

    /// - Parameter done: called on the node's queue, unless it was stopped. False if nothing could sound.
    func play(_ q: PttQueue, _ done: @escaping (Bool) -> Void) { queue.async { self.open(q, tries: 3, done) } }
    func stop() { queue.async { self.close(); self.rest() } }

    private func open(_ q: PttQueue, tries: Int, _ done: @escaping (Bool) -> Void) {
        close()
        do {
            guard tries > 0 else { throw CocoaError(.featureUnsupported) }
            // The silent switch keeps it quiet
            try AVAudioSession.sharedInstance().setCategory(.soloAmbient)
            try AVAudioSession.sharedInstance().setActive(true)
            let e = AVAudioEngine()
            engine = e
            let s = Speaker(e, queue, next: { [node] in
                switch node.sync(execute: { q.take() }) {
                case .play(let p): .packet(p)
                case .lost: .lost
                case .wait: .quiet
                case .end: .end
                }
            }, ended: { [weak self] in
                let ok = self?.speaker?.sounded == true
                self?.close(); self?.rest(); self?.node.async { done(ok) }
            })
            speaker = s
            e.prepare()
            try e.start()
            s.start()
            watch(e, q, tries: tries, done)
        } catch { if tries > 0 { fault("voice.live", error) }; close(); node.async { done(false) } }
    }
    /// The microphone, a phone call or a headset can stop the sound. It goes on once nobody here is talking.
    private func watch(_ e: AVAudioEngine, _ q: PttQueue, tries: Int, _ done: @escaping (Bool) -> Void) {
        queue.asyncAfter(deadline: .now() + 0.5) { [weak self] in
            guard let self, self.engine === e else { return }
            if e.isRunning || self.node.sync(execute: { q.paused }) { return self.watch(e, q, tries: tries, done) }
            self.open(q, tries: tries - 1, done)
        }
    }
    private func close() {
        speaker?.stop(); speaker = nil
        engine?.stop(); engine = nil
    }
    private func rest() { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }
}
