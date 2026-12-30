import LockdownCore
import SwiftUI

enum ServerPhase { case none, noWifi, searching, connecting, online, stopped }
enum BluetoothPhase { case unknown, denied, off, on, unsupported }

/// A radar blip. `name` is what its owner really broadcasts, or nil if none.
struct Blip: Identifiable, Equatable {
    enum Kind { case person, server, bluetooth }
    let id: String, kind: Kind, name: String?, rssi: Int?, detail: String
    var person: String?
}

/// Everything the screens need. They know nothing about transports.
struct NodeState {
    var loaded = false
    var failed = false
    var myId = "", myName: String?
    var visible = true, relay = true, keepDays = 7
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
    var names: [String: String] = [:]
    var chats: [ChatRow] = [], roomLast: Message?, roomUnread = 0, carrying = 0
    /// Changes with every database change, so an open conversation reads again.
    var revision = 0
}

enum Page: Hashable { case join, tech, licenses, legal(String), chat(String), safety(String), message(String), file(String) }
enum Tab: Hashable { case radar, chats, hood, settings }

@MainActor @Observable
final class AppModel {
    private(set) var state = NodeState()
    var tab = Tab.radar
    var path: [Page] = []
    /// Stays true until the last welcome page is done.
    var welcoming = false
    @ObservationIgnored private(set) var node: Node!
    @ObservationIgnored private(set) var voice: Voice!
    @ObservationIgnored private var task = UIBackgroundTaskIdentifier.invalid

    init() { node = Node { [weak self] s in Task { @MainActor in self?.state = s } }; voice = Voice(node) }

    func openChat(_ id: String) { tab = .chats; path = [.chat(id)] }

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
