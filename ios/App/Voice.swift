import AVFAudio
import LockdownCore
import SwiftUI

/// Listens until it is stopped, and packs what it hears.
private final class Microphone: @unchecked Sendable {
    private let engine = AVAudioEngine(), queue = DispatchQueue(label: "microphone"), encoder = OpusEncoder()
    private var rest: [Int16] = [], packets: [Data] = [], bytes = 0

    private var half: Data?, live: (Data) -> Void = { _ in }

    /// - Parameters:
    ///   - began: called once sound is really being captured.
    ///   - live: gets the same packets as they are ready, two together.
    func start(_ began: @escaping () -> Void, live: @escaping (Data) -> Void) throws {
        guard encoder != nil else { throw CocoaError(.featureUnsupported) }
        self.live = live
        var first = true
        try Ears.open(engine.inputNode) { [weak self] samples in
            if first { first = false; began() }
            self?.queue.async { [weak self] in self?.take(samples) }
        }
        engine.prepare()
        try engine.start()
    }

    private func pair(_ p: Data) {
        guard let a = half else { half = p; return }
        half = nil
        if let both = OpusPacket.pair(a, p) { live(both) } else { live(a); half = p }
    }

    private func take(_ s: [Int16]) {
        rest += s
        while rest.count >= OpusFormat.frame, packets.count < VoiceClip.maxMs / 20, bytes < VoiceClip.maxBytes - 1500 {
            for p in encoder?.encode(Array(rest.prefix(OpusFormat.frame))) ?? [] { packets.append(p); bytes += p.count + 2; pair(p) }
            rest.removeFirst(OpusFormat.frame)
        }
        // Past the limit nothing more is kept, and sending stays the person's choice
        if rest.count > OpusFormat.frame { rest = [] }
    }

    func stop() -> (clip: Data, ms: Int) {
        engine.inputNode.removeTap(onBus: 0)
        engine.stop()
        return queue.sync {
            if let half { live(half) }
            half = nil
            return (VoiceClip.pack(packets), packets.count * 20)
        }
    }
}

/// Records one voice message at a time, and plays them one after another.
@MainActor @Observable
final class Voice: NSObject, AVAudioPlayerDelegate {
    /// The conversation being recorded for, and since when sound is captured.
    private(set) var recording: String?
    private(set) var since: Date?
    private(set) var playing: String?
    private(set) var at = 0
    private(set) var speed: Float = 1
    var problem: String?
    @ObservationIgnored private var microphone: Microphone?
    @ObservationIgnored private var player: AVAudioPlayer?
    @ObservationIgnored private var chat = ""
    @ObservationIgnored let node: Node
    init(_ n: Node) { node = n }

    func record(_ chat: String) {
        guard recording == nil, node.model?.state.call == nil else { return }
        problem = nil
        switch AVAudioApplication.shared.recordPermission {
        case .granted: break
        // The finger is on the system's question now, so the next press records
        case .undetermined: AVAudioApplication.requestRecordPermission { _ in }; return
        default: problem = "need_mic"; return
        }
        stop()
        node.hold()
        let m = Microphone(), node = node
        do {
            try AVAudioSession.sharedInstance().setCategory(.playAndRecord, mode: .default, options: [.defaultToSpeaker, .allowBluetoothHFP])
            try AVAudioSession.sharedInstance().setActive(true)
            recording = chat; microphone = m
            // The packets that follow must find it begun
            try m.start { [weak self] in node.talk(chat); Task { @MainActor in
                guard let self, self.microphone === m else { return }
                self.since = .now
                UIImpactFeedbackGenerator(style: .medium).impactOccurred()
            } } live: { node.said($0) }
        } catch { fault("voice.record", error); finish(send: false); problem = "e_mic" }
    }

    func finish(send: Bool) {
        guard let m = microphone, let chat = recording else { return }
        let r = m.stop()
        microphone = nil; recording = nil; since = nil
        quiet()
        // Shorter than half a second is a slip of the finger
        node.talked(send && r.ms >= 500 ? (chat, r.ms, r.clip) : nil)
    }

    func toggle(_ m: Message) { if playing == m.key { stop() } else if node.model?.state.call == nil { stop(); chat = m.chat; node.sounding(true); Task { await play(m.key) } } }
    func faster() { speed = speed == 1 ? 1.25 : speed == 1.25 ? 1.5 : 1; player?.rate = speed }
    func stop() {
        guard playing != nil else { return }
        player?.stop(); player = nil; playing = nil
        quiet(); node.sounding(false)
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
        } catch { fault("voice.play", error); stop(); problem = "cannot_open"; return }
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
            if on { Button { v.faster() } label: { Text(verbatim: "\(v.speed.formatted(.number.locale(appLocale)))×").font(.strong).frame(width: 48, height: 44) }.buttonStyle(.plain).accessibilityLabel(tr("speed")) }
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
                    if m.state.talk.live { Text(tr("ptt_live")).font(.small).foregroundStyle(Color(.accent)) }
                    Text(tr(ms >= VoiceClip.maxMs ? "rec_full" : "rec_how")).font(.small).foregroundStyle(Color(.inkSoft))
                }.frame(maxWidth: .infinity, alignment: .leading)
                Button { v.finish(send: false) } label: { Image(systemName: "xmark").frame(width: 48, height: 48) }.buttonStyle(.plain).accessibilityLabel(tr("discard"))
            }.padding(.leading, 16).frame(minHeight: 56).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
        }
    }
}

func minutes(_ ms: Int) -> String { let s = ms / 1000; return "\(s / 60):\(s % 60 < 10 ? "0" : "")\(s % 60)" }
