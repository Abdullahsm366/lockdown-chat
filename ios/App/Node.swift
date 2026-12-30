import Foundation
import LockdownCore
import UserNotifications

/// Connects the engine to the transports. All its logic runs on one queue.
final class Node {
    static let ble = "ble"
    private let queue = DispatchQueue(label: "chat.lockdown.node", qos: .userInitiated)
    private let output: (NodeState) -> Void

    private var store: Store!, me: Identity!, engine: Engine!, card: Card?, mesh: BleMesh!
    private lazy var lan = Lan(queue) { [weak self] networkChanged in
        guard let self else { return }
        if networkChanged { self.dropServer(); self.attempts = 0 }
        self.reconnect(0.3); self.publish()
    }

    private var client: ServerClient?
    private var phase = ServerPhase.none, current: ServerInfo?, problem: String?
    private var online = Set<String>(), area: [AreaServer] = [], areaKnown = 0
    private var attempts = 0, nextServer = 0
    /// Servers we stopped retrying until the person asks.
    private var halted = Set<String>()
    private var running = false, radar = false, failed = false
    private var foreground = true, leftAt = Date(), openChat: String?
    private var invite: Card?
    private var retry: DispatchWorkItem?
    private var publishing = false, revision = 0
    /// Difference from the server's clock when it is large. Otherwise messages from a phone with a wrong clock are refused or lost.
    private var clockGap: Int64 = 0

    init(output: @escaping (NodeState) -> Void) {
        self.output = output
        queue.async { self.boot() }
    }

    private func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) + clockGap }
    private func on(_ block: @escaping (Node) -> Void) { queue.async { if self.engine != nil { block(self) } } }

    private func boot() {
        do {
            var dir = URL.applicationSupportDirectory.appending(path: "Lockdown", directoryHint: .isDirectory)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            var v = URLResourceValues(); v.isExcludedFromBackup = true
            try dir.setResourceValues(v)
            store = try Store(path: dir.appending(path: "lockdown.db").path)
            // The Keychain outlives the app. Deleting the app means starting over, so an identity without its database goes too.
            if store["started"] == nil { Keys.erase() }
            if let old = try Keys.load() { me = old } else {
                me = try Identity.generate(now: now())
                try Keys.save(me)
            }
            store["started"] = "1"
        } catch {
            // Nothing is replaced: the phone may be locked since it restarted. Try again soon.
            failed = true; publish()
            queue.asyncAfter(deadline: .now() + 5) { self.boot() }
            return
        }
        failed = false
        store.cleanup(now())
        engine = Engine(me, store) { [unowned self] in self.now() }
        engine.relay = store["relay"] != "0"
        engine.onMessage = { [unowned self] in self.arrived($0) }
        mesh = BleMesh(queue, engine, card: { [unowned self] in self.card! }, now: { [unowned self] in self.now() }, mayJoin: { [unowned self] in self.mayJoin($0) }) { [unowned self] in $0 ? self.touch() : self.publish() }
        if let name = store["name"], let ts = store["nameTs"].flatMap(Int64.init) { card = try? me.card(name, ts) }
        rotate()
        housekeeping()
        if store["asked"] == "1" { begin() }
        touch()
    }

    private func housekeeping() {
        queue.asyncAfter(deadline: .now() + 3600) { self.store.cleanup(self.now()); self.rotate(); self.housekeeping(); self.touch() }
    }

    private func rotate() {
        let before = me.keyCount
        let fresh = me.rotate(now())
        guard fresh || me.keyCount != before else { return }
        try? Keys.save(me)
        if fresh, let name = store["name"] { publishCard(name) }
    }

    private func publishCard(_ name: String) {
        let ts = max(now(), (store["nameTs"].flatMap(Int64.init) ?? 0) + 1)
        guard let c = try? me.card(name, ts) else { return }
        card = c
        store["name"] = name; store["nameTs"] = String(ts)
        // Open connections still carry the old card
        if running { mesh.stop(); refreshBluetooth(); dropServer(); reconnect(0.2) }
        touch()
    }

    private func arrived(_ m: Message) {
        touch()
        guard m.chat != Engine.roomChat, !(foreground && openChat == m.chat) else { return }
        let c = UNMutableNotificationContent()
        c.title = store.card(m.sender)?.name ?? tr("n_unknown")
        c.body = shownText(m); c.threadIdentifier = m.chat; c.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: m.key, content: c, trigger: nil))
    }

    // MARK: Commands from the screens

    /// Reads the database without blocking the screen.
    func read<T>(_ block: @escaping (Store) -> T, fallback: T) async -> T {
        await withCheckedContinuation { c in queue.async { c.resume(returning: self.store.map(block) ?? fallback) } }
    }

    func setName(_ name: String) { on { n in let t = name.trimmingCharacters(in: .whitespacesAndNewlines); if Card.validName(t) { n.publishCard(t) } } }
    /// After the welcome pages. The system asks for its permissions from here.
    func start() { on { $0.store["asked"] = "1"; $0.begin(); $0.publish() } }
    private func begin() {
        guard card != nil, !running else { return }
        running = true
        lan.start(); refreshBluetooth(); reconnect(0)
    }

    func setForeground(_ on: Bool) {
        queue.async {
            let was = self.foreground
            self.foreground = on
            guard self.engine != nil else { return }
            self.mesh.setWide(on && self.radar)
            if !on { self.leftAt = Date() } else if !was, self.running {
                // The system freezes the app in the background, and its connection is likely dead
                if Date().timeIntervalSince(self.leftAt) > 20 { self.dropServer(); self.attempts = 0; self.lan.refresh(); self.reconnect(0.2) }
            }
            self.publish()
        }
    }

    func setRadar(_ v: Bool) { on { $0.radar = v; $0.mesh.setWide(v && $0.foreground); $0.publish() } }
    func setVisible(_ v: Bool) { on { $0.store["hidden"] = v ? "0" : "1"; $0.refreshBluetooth(); $0.publish() } }
    func setRelay(_ v: Bool) { on { $0.store["relay"] = v ? "1" : "0"; $0.engine.relay = v; $0.publish() } }
    func send(_ chat: String, _ text: String) {
        let t = String(text.trimmingCharacters(in: .whitespacesAndNewlines).prefix(Engine.maxText))
        on { n in if n.card != nil, !t.isEmpty { n.engine.send(chat, t); n.touch() } }
    }
    func resend(_ key: String) { on { n in if let m = n.store.message(key), m.mine, m.kind == .text, n.engine.send(m.chat, m.text) != nil { n.store.deleteMessage(key); n.touch() } } }
    func opened(_ chat: String?) { on { $0.openChat = chat; if let chat { $0.markRead(chat) } } }
    private func markRead(_ chat: String) {
        guard store.unread(chat) > 0 else { return }
        store.markRead(chat)
        UNUserNotificationCenter.current().getDeliveredNotifications { all in
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: all.filter { $0.request.content.threadIdentifier == chat }.map(\.request.identifier))
        }
        touch()
    }
    func setBlocked(_ id: String, _ v: Bool) { on { $0.store.setBlocked(id, v); $0.touch() } }
    func deleteChat(_ id: String) { on { $0.store.deleteChat(id); $0.touch() } }
    func connect(_ s: ServerInfo) { on { n in if let id = s.id { n.halted.remove(id) }; n.dropServer(); n.attempts = 0; n.problem = nil; n.dial(s) } }
    func forget(_ id: String) { on { n in n.store.dropServer(id); if n.current?.id == id { n.dropServer(); n.current = nil; n.reconnect(0.5) }; n.publish() } }
    func answerInvite(_ id: String, _ join: Bool) { on { n in n.store["join:\(id)"] = join ? "1" : "0"; if n.invite?.id == id { n.invite = nil }; n.publish() } }

    // MARK: Server

    private func reconnect(_ seconds: Double) {
        retry?.cancel()
        let w = DispatchWorkItem { [weak self] in self?.choose() }
        retry = w
        queue.asyncAfter(deadline: .now() + seconds, execute: w)
    }

    /// A known server visible on the network now comes first, then the last saved addresses.
    private func choose() {
        guard running, client == nil, card != nil else { return }
        let all = store.servers(), saved = all.filter { !halted.contains($0.id ?? "") }
        phase = saved.isEmpty ? (all.isEmpty ? .none : .stopped) : lan.connected ? .searching : .noWifi
        if phase == .searching {
            let here = saved.compactMap { s -> ServerInfo? in
                guard let f = lan.found[s.id ?? ""] else { return nil }
                var x = s; x.host = f.host; x.port = f.port; return x
            }
            // Servers of the same neighbourhood seen here, whose fingerprint they signed and a server we trust passed on
            let hood = lan.found.values.filter { f in !saved.contains { $0.id == f.id } && !halted.contains(f.id!) && f.fp != nil && store["hood:\(f.id!)"] == f.fp }
            let list = here + hood + saved.filter { s in !here.contains { $0.id == s.id } }
            dial(list[nextServer % list.count])
            nextServer += 1
        }
        publish()
    }

    private func dial(_ s: ServerInfo) {
        guard let card else { return }
        _ = card
        current = s; phase = .connecting
        var e = ServerClient.Events()
        e.ready = { [weak self] full, days in
            guard let self else { return }
            self.store["keepDays"] = String(days)
            self.store.putServer(full, self.now())
            self.current = full; self.phase = .online; self.problem = nil; self.attempts = 0; self.nextServer = 0
            self.touch()
        }
        e.presence = { [weak self] in self?.online = $0; self?.publish() }
        e.changed = { [weak self] in self?.touch() }
        e.serverTime = { [weak self] ms in
            let gap = ms - Int64(Date().timeIntervalSince1970 * 1000)
            self?.clockGap = abs(gap) > 120_000 ? gap : 0
        }
        e.area = { [weak self] list, known in
            guard let self else { return }
            self.area = list; self.areaKnown = known
            for a in list { if let fp = a.fp { self.store["hood:\(a.id)"] = fp } }
            self.publish()
        }
        e.notice = { [weak self] in if let p = Self.explain($0) { self?.problem = p; self?.publish() } }
        e.closed = { [weak self] code, again in
            guard let self else { return }
            self.client = nil; self.online = []; self.area = []; self.areaKnown = 0
            if code == "closed_by_app" { return }
            self.problem = Self.explain(code) ?? self.problem
            if !again, let id = s.id { self.halted.insert(id) }
            self.phase = again ? .searching : .stopped
            self.attempts += 1
            self.reconnect(min(2 * pow(2, Double(min(self.attempts, 5))), 60))
            self.publish()
        }
        let c = ServerClient(engine, s, queue: queue, card: { [unowned self] in self.card! }, events: e)
        client = c
        c.connect()
        publish()
    }

    private func dropServer() {
        client?.close(); client = nil
        online = []; area = []; areaKnown = 0
        if phase != .none { phase = .searching }
    }

    private static func explain(_ code: String?) -> String? {
        switch code {
        case "unreachable", "timeout": "e_unreach"
        case "bad_code": "e_code"
        case "join_closed": "e_closed"
        case "blocked": "e_blocked"
        case "server_full": "e_full"
        case "rate_limited", "slow_down": "e_rate"
        case "replaced": "e_replaced"
        case "fingerprint_changed", "server_changed": "e_fp"
        case "bad_time": "e_time"
        case "unknown_recipient": "e_unknown"
        case "queue_full", "storage_full": "e_queue"
        case "bad_version": "e_ver"
        case "bad_server", "bad_request", "bad_card", "bad_signature", "server_error": "e_other"
        default: nil
        }
    }

    // MARK: Bluetooth

    /// A computer's network shares my name with all its servers, so the person decides once per computer.
    private func mayJoin(_ c: Card) -> Bool {
        let answer = store.servers().contains { $0.id == c.id } ? "1" : store["join:\(c.id)"]
        if answer == nil { invite = c; publish() }
        return answer == "1"
    }

    private func refreshBluetooth() { if running && store["hidden"] != "1" { mesh.start() } else { mesh.stop() } }

    // MARK: To the screens

    private func touch() { revision += 1; publish() }

    /// Several changes in a row become one update.
    private func publish() {
        guard !publishing else { return }
        publishing = true
        queue.asyncAfter(deadline: .now() + 0.05) { self.publishing = false; self.output(self.snapshot()) }
    }

    private func snapshot() -> NodeState {
        var s = NodeState()
        s.failed = failed
        guard engine != nil else { return s }
        let people = mesh.people
        s.loaded = true; s.myId = me.id; s.myName = card?.name
        s.visible = store["hidden"] != "1"; s.relay = engine.relay; s.keepDays = store["keepDays"].flatMap(Int.init) ?? 7
        s.phase = phase; s.serverName = current?.name ?? ""; s.serverId = current?.id; s.problem = problem
        s.servers = store.servers(); s.found = lan.found.values.sorted { $0.name < $1.name }
        s.area = area; s.areaKnown = areaKnown; s.online = online; s.nearby = Set(people.map(\.id)); s.blocked = store.blocked()
        s.bluetooth = mesh.phase; s.localDenied = lan.denied; s.invite = invite
        s.blips = radar ? blips(people) : []
        s.names = store.names(); s.chats = store.chats(); s.roomLast = store.lastMessage(Engine.roomChat); s.roomUnread = store.unread(Engine.roomChat)
        s.carrying = store.carriedForOthers(); s.revision = revision
        return s
    }

    private func blips(_ people: [Card]) -> [Blip] {
        var out = people.map { Blip(id: "p:\($0.id)", kind: .person, name: $0.name, rssi: mesh.rssi(of: $0.id), detail: tr("d_ble"), person: $0.id) }
        out += mesh.computers.filter { lan.found[$0.id] == nil }.map { Blip(id: "s:\($0.id)", kind: .server, name: $0.name, rssi: mesh.rssi(of: $0.id), detail: tr("d_srv_ble")) }
        out += lan.found.values.map { Blip(id: "s:\($0.id!)", kind: .server, name: $0.name, rssi: nil, detail: tr($0.id == current?.id && phase == .online ? "d_srv_on" : "d_srv")) }
        if phase == .online, let c = current, lan.found[c.id ?? ""] == nil { out.append(Blip(id: "s:\(c.id ?? "")", kind: .server, name: c.name, rssi: nil, detail: tr("d_srv_on"))) }
        out += mesh.seen.values.filter { !mesh.isPeer($0.key) }.map { Blip(id: "b:\($0.key)", kind: .bluetooth, name: $0.name, rssi: $0.rssi, detail: tr($0.isApp ? "d_app" : "d_dev")) }
        func rank(_ b: Blip) -> Int { b.kind == .bluetooth ? 1 : 0 }
        return out.sorted { (rank($0), -($0.rssi ?? -30), $0.id) < (rank($1), -($1.rssi ?? -30), $1.id) }
    }
}

/// Words for a message, whatever it holds.
func shownText(_ m: Message) -> String {
    switch m.kind {
    case .missed: tr(m.mine ? "missed_mine" : "missed")
    case .unsupported: tr("unsupported")
    case .text: m.status == .unreadable ? tr("unreadable") : m.text
    }
}
