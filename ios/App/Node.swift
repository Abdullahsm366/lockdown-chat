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
    private var files: Transfers!, packing: [String: Task<Void, Never>] = [:]
    private var calls: Calls!, ptt: Ptt!, ended: CallView?, sounding = false, recording: String?, rung: String?
    private lazy var gear = CallGear(queue, changed: { [unowned self] in self.publish() }, calls: { [unowned self] in self.calls })
    private lazy var ear = LiveVoice(queue)
    private var autoPlay = Set<String>(), voiceMuted = false
    @MainActor weak var model: AppModel?
    /// This phone's clock and the server's are more than a day apart.
    private var clocksDiffer = false

    init(output: @escaping (NodeState) -> Void) {
        self.output = output
        queue.async { self.boot() }
    }

    private func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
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
            files = try Transfers(Self.dir, store, queue: queue, now: { [unowned self] in self.now() }, host: .init(
                server: { [unowned self] in self.phase == .online ? self.client : nil },
                waiting: { [unowned self] in self.store.outgoing().compactMap(\.file).filter { self.packing[$0.blob] == nil && Transfers.size(Self.file($0)) == $0.size } },
                uploaded: { [unowned self] in self.uploaded($0, $1) }, changed: { [unowned self] in self.publish() }))
        } catch {
            // Nothing is replaced: the phone may be locked since it restarted. Try again soon.
            failed = true; publish()
            queue.asyncAfter(deadline: .now() + 5) { self.boot() }
            return
        }
        failed = false
        store.cleanup(now())
        Media.clean()
        // A video whose shrinking was cut short
        for m in store.outgoing() where m.file.map({ Transfers.size(Self.file($0)) == $0.size }) != true { store.deleteMessage(m.key) }
        files.sweep(Set(store.files().map(\.blob)))
        engine = Engine(me, store) { [unowned self] in self.now() }
        engine.relay = store["relay"] != "0"
        engine.onMessage = { [unowned self] in self.arrived($0) }
        openLive()
        mesh = BleMesh(queue, engine, card: { [unowned self] in self.card! }, now: { [unowned self] in self.now() }, mayJoin: { [unowned self] in self.mayJoin($0) }) { [unowned self] in $0 ? self.touch() : self.publish() }
        if let name = store["name"], let ts = store["nameTs"].flatMap(Int64.init) { card = try? me.card(name, ts) }
        rotate()
        housekeeping()
        if store["asked"] == "1" { begin() }
        touch()
    }

    private func housekeeping() {
        queue.asyncAfter(deadline: .now() + 3600) { self.store.cleanup(self.now()); self.files.sweep(Set(self.store.files().map(\.blob))); self.rotate(); self.housekeeping(); self.touch() }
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
        // Small pictures from people I talk to come by themselves
        if let n = m.file, n.isPicture, n.size <= 1 << 20, m.chat != Engine.roomChat, store.wroteTo(m.sender) { files.fetch(n) }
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
            if !on { self.leftAt = Date(); self.ptt.silence() } else if !was, self.running, self.calls.view == nil {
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
    func resend(_ key: String) { on { n in
        guard let m = n.store.message(key), m.mine else { return }
        switch m.kind {
        case .text: if n.engine.send(m.chat, m.text) == nil { return }
        case .voice: if n.store.media(key).flatMap({ n.engine.sendVoice(m.chat, ms: m.voiceMs, $0) }) == nil { return }
        case .file:
            // Its copy on the server is gone by now, so it goes up again under a new key
            guard let old = m.file else { return }
            let new = FileNote(name: old.name, mime: old.mime, size: old.size, ms: old.ms, w: old.w, h: old.h, thumb: old.thumb)
            guard (try? FileManager.default.moveItem(at: Self.file(old), to: Self.file(new))) != nil else { return }
            n.hold(m.chat, new); n.files.next()
        default: return
        }
        n.store.deleteMessage(key); n.touch()
    } }

    // MARK: Calls and live voice

    private func openLive() {
        autoPlay = Set((store["ptt:auto"] ?? "").split(separator: ",").map(String.init)); voiceMuted = store["ptt:muted"] == "1"
        // Time since the phone started, because the clock may be set during a call
        let steady = { Int64(ProcessInfo.processInfo.systemUptime * 1000) }
        let later = { [unowned self] (ms: Int, b: @escaping () -> Void) in self.queue.asyncAfter(deadline: .now() + .milliseconds(ms), execute: b) }
        let live = { [unowned self] (to: String, p: Int, d: Data) in self.client?.live(to, p, d) ?? false }
        calls = Calls(engine, now: steady, later: later, host: CallHost(
            live: live, askPath: { [unowned self] in self.client?.askPath($0) }, videoBacklog: { [unowned self] in self.client?.videoBacklog ?? 0 }, best: { CallGear.best },
            changed: { [unowned self] in self.callChanged($0) }, audio: { [unowned self] in self.gear.play($0, $1) }, picture: { [unowned self] in self.gear.show($0) },
            wantWholePicture: { [unowned self] in self.gear.whole() }, finished: { [unowned self] in self.callFinished($0) }))
        ptt = Ptt(engine, now: steady, later: later, host: PttHost(
            live: live, inCall: { [unowned self] in self.calls.view != nil }, allowed: { [unowned self] in self.mayPlay($0) }, soundBusy: { [unowned self] in self.sounding },
            play: { [unowned self] q in self.ear.play(q) { [weak self] ok in self?.ptt.played(q, ok) } }, stopPlaying: { [unowned self] in self.ear.stop() }, changed: { [unowned self] in self.publish() }))
        engine.onVoice = { [unowned self] m, id in
            guard m.chat != Engine.roomChat, let clip = self.store.media(m.key) else { return }
            // Not heard as it was said. Hours later it would only startle, so then it waits like any message
            self.ptt.onClip(m.sender, id, m.voiceMs) { h in
                if h == .none, self.mayPlay(m.sender), self.calls.view == nil, abs(self.now() - m.time) < 300_000 { self.ptt.playClip(m.sender, id, clip) { _ in } }
            }
        }
    }

    private func mayPlay(_ id: String) -> Bool { foreground && !voiceMuted && autoPlay.contains(id) }
    /// The finger went down, so other voices pause.
    func hold() { on { $0.ptt.end(); $0.ptt.hold() } }
    /// Sound is captured. It goes out as it is said, if the other side is connected.
    func talk(_ chat: String) { on { $0.recording = $0.ptt.begin(chat) } }
    func said(_ opus: Data) { on { $0.ptt.frame(opus) } }
    /// The recording follows as an ordinary message with the same id, or nothing if it was discarded.
    func talked(_ r: (chat: String, ms: Int, clip: Data)?) { on { n in
        n.ptt.release()
        if let r { n.engine.sendVoice(r.chat, ms: r.ms, r.clip, id: n.recording); n.touch() }
        n.recording = nil
    } }
    /// A recorded message is playing, so live voices wait.
    func sounding(_ v: Bool) { on { $0.sounding = v; if v { $0.ptt.silence() } else { $0.ptt.playNext() } } }
    func setAutoPlay(_ id: String, _ v: Bool) { on { n in
        if v { n.autoPlay.insert(id); n.voiceMuted = false } else { n.autoPlay.remove(id); n.ptt.silence(id) }
        n.store["ptt:auto"] = n.autoPlay.sorted().joined(separator: ","); n.store["ptt:muted"] = n.voiceMuted ? "1" : "0"; n.publish()
    } }
    func muteVoice(_ v: Bool) { on { n in n.voiceMuted = v; n.store["ptt:muted"] = v ? "1" : "0"; if v { n.ptt.silence() }; n.publish() } }

    func call(_ id: String, video: Bool) { on { n in
        n.ended = nil
        if n.phase == .online { n.calls.dial(id, video: video) } else { var v = CallView(id: "", peer: id, outgoing: true, phase: .ended, video: video); v.end = .offline; n.ended = v }
        n.publish()
    } }
    func accept(voiceOnly: Bool) { on { $0.calls.accept(voiceOnly: voiceOnly) } }
    func hangUp() { on { $0.calls.hangUp() } }
    func closeEnded() { on { $0.ended = nil; $0.publish() } }
    func callLevel(_ l: Level) { on { $0.calls.cap(l) } }
    func mute(_ v: Bool) { on { $0.gear.mute(v) } }
    func speaker(_ v: Bool) { on { $0.gear.speaker(v) } }
    func turnCamera() { gear.camera.turn() }
    var camera: CallCamera { gear.camera }
    /// The screen that shows the other side opened.
    @MainActor func attach(_ p: RemotePicture) {
        p.needWhole = { [weak self] in self?.on { $0.calls.refreshPicture() } }
        gear.picture = p
        p.needWhole()
    }

    private func callChanged(_ v: CallView?) {
        if v != nil { ptt.silence(); ended = nil }
        gear.follow(v)
        let center = UNUserNotificationCenter.current()
        if let v, v.phase == .incoming, !foreground, rung != v.id {
            rung = v.id
            let c = UNMutableNotificationContent()
            c.title = store.card(v.peer)?.name ?? tr("n_unknown")
            c.body = tr(v.video ? "call_in_video" : "call_in"); c.sound = .default; c.interruptionLevel = .timeSensitive
            center.add(UNNotificationRequest(identifier: "call", content: c, trigger: nil))
        } else if rung != nil, v?.phase != .incoming { rung = nil; center.removeDeliveredNotifications(withIdentifiers: ["call"]) }
        publish()
    }
    private func callFinished(_ v: CallView) {
        guard v.outgoing, v.answered == false else { return }
        if v.end == .noAnswer || v.end == .offline || v.end == .hungUp { engine.sendMissed(v.peer, v.id) }
        if v.end == .noAnswer || v.end == .offline || v.end == .busy { ended = v }
        touch()
    }

    // MARK: Voice and files

    static let dir = URL.applicationSupportDirectory.appending(path: "Lockdown/files", directoryHint: .isDirectory)
    static func file(_ n: FileNote) -> URL { dir.appending(path: n.blob) }

    func heard(_ key: String) { on { $0.store.setHeard(key); $0.touch() } }

    /// Shows a file of mine in its conversation before it is on a server.
    private func hold(_ chat: String, _ n: FileNote) {
        store.add(Message(key: Store.out + n.blob, chat: chat, sender: me.id, mine: true, kind: .file, text: n.text, time: now(), status: .saved, via: ""))
    }
    func sendFile(_ chat: String, _ p: Picked) {
        let thumb = p.thumb.map(Media.thumb) ?? ""
        on { n in
            let note = FileNote(name: p.name, mime: p.mime, size: p.size, ms: p.ms, w: p.w, h: p.h, thumb: thumb), name = note.blob, to = Self.file(note)
            if p.isVideo {
                n.packing[name] = Task { [weak n] in
                    let ok = await Media.shrink(p, to: to) { at in n?.on { if $0.packing[name] != nil { $0.files.show(name, .init(.packing, Int64(at * 100), 100)) } } }
                    n?.on { $0.packed(name, chat, note, ok) }
                }
                n.hold(chat, note)
                n.files.show(name, .init(.packing, 0, 100))
            } else {
                guard (try? FileManager.default.moveItem(at: p.url, to: to)) != nil else { return }
                n.hold(chat, note); n.files.next()
            }
            n.touch()
        }
    }
    private func packed(_ name: String, _ chat: String, _ note: FileNote, _ ok: Bool) {
        packing[name] = nil
        let size = Transfers.size(Self.file(note)) ?? 0
        // Taken back meanwhile
        guard store.message(Store.out + name) != nil else { return files.delete(name) }
        guard ok, size > 0, size <= maxFile else { files.show(name, .init(.failed)); return }
        hold(chat, note.renamed(name, size: size))
        files.show(name, nil); touch(); files.next()
    }
    private func uploaded(_ local: String, _ note: FileNote) {
        guard let m = store.message(Store.out + local) else { return }
        if engine.sendFile(m.chat, note) != nil { store.deleteMessage(m.key) }
        touch()
    }
    /// Fetches a file that came, or tries one that failed again.
    func fetchFile(_ key: String) { on { n in
        guard let f = n.store.message(key)?.file else { return }
        let free = (try? Self.dir.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? .max
        if free < f.size * 2 + 20_000_000 { n.problem = "e_space"; n.publish() } else { n.files.fetch(f) }
    } }
    /// Stops a download, or takes back a file that is not on a server yet.
    func stopFile(_ key: String) { on { n in
        guard let f = n.store.message(key)?.file else { return }
        guard key.hasPrefix(Store.out) else { return n.files.stop(f.blob) }
        n.packing.removeValue(forKey: f.blob)?.cancel()
        n.files.delete(f.blob); n.store.deleteMessage(key); n.touch()
    } }
    private var maxFile: Int64 { (client?.maxBlob ?? 25 << 20) - 16 }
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
    func deleteChat(_ id: String) { on { n in
        for f in n.store.files(id) { n.packing.removeValue(forKey: f.blob)?.cancel(); n.files.delete(f.blob) }
        n.store.deleteChat(id); n.touch()
    } }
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
            self.current = full; self.phase = .online; self.problem = self.clocksDiffer ? "e_clock" : nil; self.attempts = 0; self.nextServer = 0
            self.touch(); self.files.next()
        }
        e.presence = { [weak self] in self?.online = $0; self?.publish() }
        e.changed = { [weak self] in self?.touch() }
        e.serverTime = { [weak self] ms in
            guard let self else { return }
            self.clocksDiffer = !self.engine.serverTime(ms)
        }
        e.area = { [weak self] list, known in
            guard let self else { return }
            self.area = list; self.areaKnown = known
            for a in list { if let fp = a.fp { self.store["hood:\(a.id)"] = fp } }
            self.publish()
        }
        e.live = { [weak self] from, data in if let self, !self.ptt.onLive(from, data) { self.calls.onLive(from, data) } }
        e.notOnline = { [weak self] to in self?.ptt.onNotOnline(to); self?.calls.onNotOnline(to) }
        e.path = { [weak self] to, links in self?.calls.onPath(to, links) }
        e.notice = { [weak self] in if let p = Self.explain($0) { self?.problem = p; self?.publish() } }
        e.closed = { [weak self] code, again in
            guard let self else { return }
            self.client = nil; self.online = []; self.area = []; self.areaKnown = 0
            self.files.dropped()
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
        case "old_server": "e_old"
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
        s.call = calls.view; s.ended = ended; s.callSince = gear.since; s.muted = gear.muted; s.speaker = gear.speaker
        s.talk = ptt.view; s.autoPlay = autoPlay; s.voiceMuted = voiceMuted
        s.transfers = files.all; s.maxFile = maxFile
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
    case .voice: tr("voice_msg", minutes(m.voiceMs))
    case .file: m.file.map { $0.isPicture ? tr("photo") : $0.isVideo ? tr("video") : "\u{2068}\($0.name)\u{2069}" } ?? tr("a_file")
    case .text: m.status == .unreadable ? tr("unreadable") : m.text
    }
}
