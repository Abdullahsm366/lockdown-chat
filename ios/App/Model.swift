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

/// One attempt to link a device or to join two accounts.
struct LinkState: Equatable {
    let step: Linking.Step, why: String, merge: Bool, isNew: Bool, shown: Bool, code: String, qr: String, digits: String?, asks: Bool, wrong: Int, name: String, label: String, chats: Int
    init(_ l: Linking) {
        step = l.step; why = l.why; merge = l.use == .merge; isNew = l.isNew; shown = l.isShown; code = l.code.spoken; qr = l.qr; digits = l.digits; asks = l.asksDigits; wrong = l.wrong; name = l.name; label = l.label; chats = l.chats
    }
}
struct NewDevice: Identifiable, Equatable { let id: String, name: String?, canClose: Bool }
/// Two accounts that are about to become one. `goes` is true when mine is the one that goes.
struct MergeRow: Identifiable, Equatable {
    let id: String, from: String, name: String?, at: Int64, twice: Bool, goes: Bool
    init(_ w: Devices.Waiting, name: String?, goes: Bool) { id = w.id; from = w.from; self.name = name; at = w.at; twice = w.twice; self.goes = goes }
}

struct RecordAsk: Equatable { let server: String, rule: RecordRule }

/// Everything the screens need. They know nothing about transports.
struct NodeState {
    var loaded = false
    var failed = false
    /// The key of this phone, and the account it belongs to: the same, unless this phone is linked to another device.
    var myId = "", account = "", myName: String?
    /// The welcome pages are done.
    var asked = false
    var devices: [Devices.Row] = [], newDevices: [NewDevice] = [], merges: [MergeRow] = [], isLinked = false, isRemoved = false
    /// Servers have not taken the newest list of devices.
    var untold = false
    var link: LinkState?, linkProblem: String?
    var visible = true, relay = true, keepDays = 7
    var off: Bool { phase == .off }
    /// The person does not use home servers.
    var serversOff = false
    /// The ways from phone to phone, while the person shows their name.
    var bluetoothOn = true, wifiOn = true
    /// After an update: the way over the router is new and on.
    var tellWifi = false
    /// Calls and files go straight to these people. The call that is on does so now.
    var beside = Set<String>(), callDirect = false
    /// What a request from the lock page changed, until its owner has read it.
    var lockAsk: String?
    /// No way to connect is left.
    var noWay: Bool { serversOff && (!visible || stealth) }
    var phase = ServerPhase.none, serverName = "", serverId: String?
    /// Key of the text that explains what went wrong.
    var problem: String?
    /// Files on their way, by their name in the message.
    var transfers: [String: Transfers.Progress] = [:], maxFile: Int64 = 25 << 20
    var servers: [ServerInfo] = [], found: [ServerInfo] = []
    var area: [AreaServer] = [], areaKnown = 0
    var online: Set<String> = [], nearby: Set<String> = [], bluetoothPeople: Set<String> = [], wifiPeople: Set<String> = [], blocked: Set<String> = []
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
    /// What the lock of the app keeps, read once at the start.
    var lock: String?
    var reports = ReportState()
    /// Changes with every database change, so an open conversation reads again.
    var revision = 0
}

enum Page: Hashable { case join, tech, language, licenses, legal(String), chat(String), safety(String), message(String), file(String), requests, calls, hidden, recorded, helpPick, helpForm(Help.Kind), help(String), helpSounds, lock, devices, link(merge: Bool), recovery, reports, report }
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
    private(set) var lock = AppLock(nil, now: 0) {
        didSet { if oldValue != lock { if oldValue.isOn != lock.isOn || oldValue.locked != lock.locked { node.setLocked(on: lock.isOn, lock.locked) }; draw() } }
    }
    /// The app is in front and takes touches.
    private(set) var front = true
    /// A number is being checked.
    private(set) var checking = false
    var covered: Bool { lock.isOn && (lock.locked || !front) }
    @ObservationIgnored private let curtain = Curtain()
    @ObservationIgnored private var askedFace = false
    @ObservationIgnored private var away = false
    @ObservationIgnored private(set) var node: Node!
    @ObservationIgnored private(set) var voice: Voice!
    @ObservationIgnored private var task = UIBackgroundTaskIdentifier.invalid

    init() {
        node = Node { [weak self] s in Task { @MainActor in self?.show(s) } }
        voice = Voice(node)
        node.model = self
    }

    private func show(_ s: NodeState) {
        // The account was erased
        if !s.loaded, state.loaded { path = []; tab = .radar; welcoming = false; folded = false; lock = AppLock(nil, now: 0); Face.erase() }
        if s.loaded, !state.loaded { lock = AppLock(s.lock, now: AppLock.clock()) }
        let new = s.call?.id != nil && s.call?.id != state.call?.id
        state = s
        if new { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil); folded = false; voice.finish(send: true); voice.stop() }
        if s.call == nil && s.ended == nil { folded = false }
    }

    // MARK: The lock

    func scene(_ p: ScenePhase) {
        front = p == .active
        Journal.shared?.front(front)
        #if DEBUG
        // Only in the program that the screen test runs, never in one for a phone
        if front, CommandLine.arguments.contains("-crash") { DispatchQueue.main.asyncAfter(deadline: .now() + 2) { fatalError() } }
        #endif
        if p != .inactive { active(front) }
        // A keyboard lies above the curtain
        if !front, lock.isOn { UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil) }
        draw()
    }
    private func draw() { curtain.set(covered, locked: lock.locked, self) }
    private func keep() async { await node.saveLock(lock.text) }

    func enter(_ number: String) async -> Bool {
        guard !checking, let known = lock.attempt(AppLock.clock()) else { return false }
        checking = true
        defer { checking = false }
        await keep()
        let s = await Task.detached { AppLock.secret(number, salt: known.salt, rounds: known.rounds) }.value
        let ok = lock.answer(s) { Face.known ? nil : Face.make() }
        left()
        await keep()
        return ok
    }
    func enterFace() async -> Bool { let f = await Face.ask(); defer { left() }; return lock.open(face: f) }
    /// The person may have gone while the answer was on its way.
    private func left() { if away { lock.leave(AppLock.clock()) } }
    /// True the first time after the app locked.
    func firstAsk() -> Bool { defer { askedFace = true }; return !askedFace && lock.usesFace }
    func lockOn(_ number: String) async {
        guard !checking else { return }
        checking = true
        defer { checking = false }
        let s = await Task.detached { AppLock.secret(number) }.value
        lock.turnOn(s)
        left()
        await keep()
    }
    func lockOff() { lock.turnOff(); Face.erase(); Task { await keep() } }
    func setDelay(_ minutes: Int) { lock.delay = minutes; Task { await keep() } }
    func setFace(_ on: Bool) async {
        // One try shows that it works and lets the system ask for its permission
        if on, let f = Face.make(), await Face.ask() == f { lock.setFace(f) } else { lock.setFace(nil); Face.erase() }
        await keep()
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
        away = !on
        if on { lock.back(AppLock.clock()) } else {
            askedFace = false
            lock.leave(AppLock.clock())
        }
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
