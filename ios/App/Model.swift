import AVFoundation
import LockdownCore
import SwiftUI

enum ServerPhase { case none, noWifi, searching, connecting, online, stopped, off }
enum BluetoothPhase { case unknown, denied, off, on, unsupported }

/// A radar blip. `name` is what its owner really broadcasts, or nil if none.
struct Blip: Identifiable, Equatable {
    enum Kind { case person, server, bluetooth }
    let id: String, kind: Kind, name: String?, rssi: Int?, detail: String
    var person: String?
}

struct RecordAsk: Equatable { let server: String, rule: RecordRule }

/// Everything the screens need. They know nothing about transports.
struct NodeState {
    var loaded = false
    var failed = false
    var myId = "", myName: String?
    var visible = true, relay = true, keepDays = 7
    var off: Bool { phase == .off }
    /// The person does not use home servers.
    var serversOff = false
    /// No way to connect is left.
    var noWay: Bool { serversOff && (!visible || stealth) }
    var phase = ServerPhase.none, serverName = "", serverId: String?
    /// Key of the text that explains what went wrong.
    var problem: String?
    /// Files on their way, by their name in the message.
    var transfers: [String: Transfers.Progress] = [:], maxFile: Int64 = 25 << 20
    var servers: [ServerInfo] = [], found: [ServerInfo] = []
    var area: [AreaServer] = [], areaKnown = 0
    var online: Set<String> = [], nearby: Set<String> = [], blocked: Set<String> = []
    var bluetooth = BluetoothPhase.unknown
    var localDenied = false
    var blips: [Blip] = []
    /// A computer reached us over Bluetooth and the person has not decided about it yet.
    var invite: Card?
    /// Hidden mode, and the server too old for it that we would join.
    var stealth = false, unhidden: String?, dropped = 0
    var who = Engine.Who.ask, requests: [RequestRow] = [], refused: Set<String> = []
    /// A server records its members. First the question, then the lasting sign.
    var record: RecordAsk?, recording: RecordRule?
    var names: [String: String] = [:]
    var chats: [ChatRow] = [], roomLast: Message?, roomUnread = 0, carrying = 0
    var call: CallView?
    /// An unanswered call, kept on screen until the person chooses what to do next.
    var ended: CallView?
    var callSince = Date(), muted = false, speaker = false
    var talk = PttView(), autoPlay: Set<String> = [], voiceMuted = false
    var helps: [Help] = [], helpSounds: Set<Help.Kind> = []
    /// The time my last request was sent with, if it was not this phone's.
    var helpTime: Int64?
    /// Changes with every database change, so an open conversation reads again.
    var revision = 0
}

enum Page: Hashable { case join, tech, licenses, legal(String), chat(String), safety(String), message(String), file(String), requests, calls, hidden, recorded, helpPick, helpForm(Help.Kind), help(String), helpSounds }
enum Tab: Hashable { case radar, chats, help, hood, settings }

@MainActor @Observable
final class AppModel {
    private(set) var state = NodeState()
    var tab = Tab.radar
    var path: [Page] = [] {
        // Otherwise the keyboard jumps up again on the way back, for example from a photo
        didSet { if path.count > oldValue.count { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) } }
    }
    /// Stays true until the last welcome page is done.
    var welcoming = false
    /// The call goes on behind the other pages.
    var folded = false
    /// Asks before everything stops.
    var stopping = false
    /// Key of the text about a permission that a call needs.
    var needs: String?
    @ObservationIgnored private(set) var node: Node!
    @ObservationIgnored private(set) var voice: Voice!
    @ObservationIgnored private var task = UIBackgroundTaskIdentifier.invalid

    init() {
        node = Node { [weak self] s in Task { @MainActor in self?.show(s) } }
        voice = Voice(node)
        node.model = self
    }

    private func show(_ s: NodeState) {
        let new = s.call?.id != nil && s.call?.id != state.call?.id
        state = s
        if new { folded = false; voice.finish(send: true); voice.stop() }
        if s.call == nil && s.ended == nil { folded = false }
    }

    // MARK: Calls

    func call(_ id: String, video: Bool) { Task { if await allowed(video) { voice.finish(send: true); voice.stop(); folded = false; node.call(id, video: video) } } }
    func accept(video: Bool) { Task { if await allowed(video) { node.accept(voiceOnly: !video) } } }
    /// The microphone is needed. Without the camera the call goes on, and the other side sees nothing.
    private func allowed(_ video: Bool) async -> Bool {
        needs = nil
        guard await AVAudioApplication.requestRecordPermission() else { needs = "need_mic"; return false }
        if video { _ = await AVCaptureDevice.requestAccess(for: .video) }
        return true
    }

    func openChat(_ id: String) {
        if id.hasPrefix(Node.help) { let h = String(id.dropFirst(Node.help.count)); tab = .help; path = h.isEmpty ? [] : [.help(h)]; return }
        tab = .chats; path = [id == Node.requests ? .requests : .chat(id)]
    }

    func active(_ on: Bool) {
        node.setForeground(on)
        // The app does not listen or play in the background
        if !on { voice.finish(send: false); voice.stop() }
        if on { endTask() } else if task == .invalid {
            // The system gives about half a minute to finish sending
            task = UIApplication.shared.beginBackgroundTask { [weak self] in self?.endTask() }
        }
    }
    private func endTask() {
        if task != .invalid { UIApplication.shared.endBackgroundTask(task); task = .invalid }
    }
}
