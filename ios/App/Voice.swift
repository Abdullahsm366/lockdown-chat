import AVFAudio
import LockdownCore
import SwiftUI

/// Listens until it is stopped, and packs what it hears.
private final class Microphone: @unchecked Sendable {
    private let engine = AVAudioEngine(), queue = DispatchQueue(label: "microphone"), encoder = OpusEncoder()
    private var rest: [Int16] = [], packets: [Data] = [], bytes = 0

    /// - Parameter began: called once sound is really being captured.
    func start(_ began: @escaping () -> Void) throws {
        let input = engine.inputNode, from = input.outputFormat(forBus: 0)
        guard encoder != nil, from.sampleRate > 0, from.channelCount > 0, let c = AVAudioConverter(from: from, to: OpusFormat.pcm) else { throw CocoaError(.featureUnsupported) }
        var first = true
        input.installTap(onBus: 0, bufferSize: 2048, format: from) { [weak self] b, _ in
            guard let out = AVAudioPCMBuffer(pcmFormat: OpusFormat.pcm, frameCapacity: AVAudioFrameCount(Double(b.frameLength) * OpusFormat.rate / from.sampleRate) + 64) else { return }
            var given = false
            c.convert(to: out, error: nil) { _, status in
                if given { status.pointee = .noDataNow; return nil }
                given = true; status.pointee = .haveData
                return b
            }
            guard out.frameLength > 0 else { return }
            let samples = Array(UnsafeBufferPointer(start: out.int16ChannelData![0], count: Int(out.frameLength)))
            if first { first = false; began() }
            self?.queue.async { [weak self] in self?.take(samples) }
        }
        engine.prepare()
        try engine.start()
    }

    private func take(_ s: [Int16]) {
        rest += s
        while rest.count >= OpusFormat.frame, packets.count < VoiceClip.maxMs / 20, bytes < VoiceClip.maxBytes - 1500 {
            for p in encoder?.encode(Array(rest.prefix(OpusFormat.frame))) ?? [] { packets.append(p); bytes += p.count + 2 }
            rest.removeFirst(OpusFormat.frame)
        }
        // Past the limit nothing more is kept, and sending stays the person's choice
        if rest.count > OpusFormat.frame { rest = [] }
    }

    func stop() -> (clip: Data, ms: Int) {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        return queue.sync { (VoiceClip.pack(packets), packets.count * 20) }
    }
}

/// Records one voice message at a time, and plays them one after another.
@MainActor @Observable
final class Voice: NSObject, AVAudioPlayerDelegate {
    /// The conversation being recorded for, and since when sound is captured.
    private(set) var recording: String?, since: Date?
    private(set) var playing: String?, at = 0
    private(set) var speed: Float = 1
    var problem: String?
    @ObservationIgnored private var microphone: Microphone?
    @ObservationIgnored private var player: AVAudioPlayer?, chat = ""
    @ObservationIgnored let node: Node
    init(_ n: Node) { node = n }

    func record(_ chat: String) {
        guard recording == nil else { return }
        problem = nil
        switch AVAudioApplication.shared.recordPermission {
        case .granted: break
        // The finger is on the system's question now, so the next press records
        case .undetermined: AVAudioApplication.requestRecordPermission { _ in }; return
        default: problem = "need_mic"; return
        }
        stop()
        let m = Microphone()
        do {
            try AVAudioSession.sharedInstance().setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothHFP])
            try AVAudioSession.sharedInstance().setActive(true)
            recording = chat; microphone = m
            try m.start { [weak self] in Task { @MainActor in
                guard let self, self.microphone === m else { return }
                self.since = .now
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            } }
        } catch { finish(send: false); problem = "e_mic" }
    }

    func finish(send: Bool) {
        guard let m = microphone, let chat = recording else { return }
        let r = m.stop()
        microphone = nil; recording = nil; since = nil
        quiet()
        // Shorter than half a second is a slip of the finger
        if send, r.ms >= 500 { node.sendVoice(chat, r.ms, r.clip) }
    }

    func toggle(_ m: Message) { if playing == m.key { stop() } else { stop(); chat = m.chat; Task { await play(m.key) } } }
    func faster() { speed = speed == 1 ? 1.25 : speed == 1.25 ? 1.5 : 1; player?.rate = speed }
    func stop() {
        guard playing != nil else { return }
        player?.stop(); player = nil; playing = nil
        quiet()
    }
    private func quiet() { try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation) }

    private func play(_ key: String) async {
        playing = key; at = 0
        let clip = await node.read({ $0.media(key) }, fallback: nil)
        let wav = await Task.detached { clip.flatMap(VoiceClip.wav) }.value
        guard playing == key else { return }
        do {
            guard let wav else { throw CocoaError(.fileReadCorruptFile) }
            try AVAudioSession.sharedInstance().setCategory(.playback, mode: .spokenAudio)
            try AVAudioSession.sharedInstance().setActive(true)
            let p = try AVAudioPlayer(data: wav)
            p.delegate = self; p.enableRate = true; p.rate = speed
            guard p.play() else { throw CocoaError(.fileReadUnknown) }
            player = p
            node.heard(key)
        } catch { stop(); problem = "cannot_open"; return }
        while playing == key, let p = player { at = Int(p.currentTime * 1000); try? await Task.sleep(for: .milliseconds(80)) }
    }

    nonisolated func audioPlayerDidFinishPlaying(_ p: AVAudioPlayer, successfully: Bool) { Task { @MainActor in await self.next() } }

    /// Then the ones after it that were not heard.
    private func next() async {
        guard let key = playing else { return }
        let chat = chat
        let after = await node.read({ s -> String? in
            let new = s.unheard(chat)
            return s.messages(chat).drop { $0.key != key }.dropFirst().first { new.contains($0.key) && !$0.mine }?.key
        }, fallback: nil)
        guard playing == key else { return }
        if let after { player = nil; await play(after) } else { stop() }
    }
}

struct VoiceRow: View {
    @Environment(AppModel.self) private var m
    let x: Message, fresh: Bool
    var body: some View {
        let v = m.voice!, on = v.playing == x.key
        HStack(spacing: 10) {
            Button { v.toggle(x) } label: {
                Image(systemName: on ? "stop.fill" : "play.fill").foregroundStyle(Color(.onLamp)).frame(width: 48, height: 48).background(Color(.lamp), in: .circle)
            }.buttonStyle(.plain).accessibilityLabel(tr(on ? "stop_play" : "play"))
            VStack(alignment: .leading, spacing: 6) {
                ProgressView(value: on ? min(Double(v.at) / Double(max(x.voiceMs, 1)), 1) : 0).tint(Color(.accent))
                HStack {
                    Text(verbatim: minutes(on ? v.at : x.voiceMs)).font(.label).monospacedDigit()
                    Spacer()
                    if fresh { Text(tr("not_heard")).font(.small).foregroundStyle(Color(.accent)) }
                }
            }
            if on { Button { v.faster() } label: { Text(verbatim: "\(v.speed.formatted())×").font(.strong).frame(width: 48, height: 44) }.buttonStyle(.plain).accessibilityLabel(tr("speed")) }
        }.frame(width: 230)
    }
}

/// Hold it and let go to send, or tap to start and tap again to send.
struct TalkButton: View {
    @Environment(AppModel.self) private var m
    let chat: String
    @State private var pressed: Date?
    @State private var started = false
    var body: some View {
        let v = m.voice!, on = v.recording == chat
        Image(systemName: on ? "paperplane.fill" : "mic.fill").foregroundStyle(Color(.onLamp)).frame(width: 52, height: 52).background(Color(.lamp), in: .rect(cornerRadius: on ? 26 : 12)).contentShape(.rect)
            .gesture(DragGesture(minimumDistance: 0).onChanged { _ in
                guard pressed == nil else { return }
                pressed = .now; started = !on
                if !on { v.record(chat) }
            }.onEnded { g in
                let held = Date.now.timeIntervalSince(pressed ?? .now)
                pressed = nil
                if started && held < 0.5 { return }
                // Sliding away from the button drops the recording
                v.finish(send: g.translation.height > -60)
            })
            .accessibilityElement().accessibilityAddTraits(.isButton).accessibilityLabel(tr(on ? "send" : "record")).accessibilityIdentifier("talk")
            .accessibilityAction { if on { v.finish(send: true) } else { v.record(chat) } }
    }
}

struct RecordingBar: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        let v = m.voice!
        TimelineView(.periodic(from: .now, by: 0.2)) { t in
            let ms = v.since.map { min(Int(max(0, t.date.timeIntervalSince($0)) * 1000), VoiceClip.maxMs) } ?? 0
            HStack(spacing: 10) {
                Circle().fill(v.since == nil ? Color(.outline) : Color(.danger)).frame(width: 12, height: 12)
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: v.since == nil ? tr("wait_mic") : "\(minutes(ms)) / \(minutes(VoiceClip.maxMs))").font(.strong).monospacedDigit()
                    Text(tr(ms >= VoiceClip.maxMs ? "rec_full" : "rec_how")).font(.small).foregroundStyle(Color(.inkSoft))
                }.frame(maxWidth: .infinity, alignment: .leading)
                Button { v.finish(send: false) } label: { Image(systemName: "xmark").frame(width: 48, height: 48) }.buttonStyle(.plain).accessibilityLabel(tr("discard"))
            }.padding(.leading, 16).frame(minHeight: 56).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
        }
    }
}

func minutes(_ ms: Int) -> String { let s = ms / 1000; return "\(s / 60):\(s % 60 < 10 ? "0" : "")\(s % 60)" }
