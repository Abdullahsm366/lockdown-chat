import Foundation
import LockdownCore
import Security
import UserNotifications

/// Connects the engine to the transports. All its logic runs on one queue.
final class Node {
    static let ble = "ble", wifi = "lan"
    private let queue = DispatchQueue(label: "chat.lockdown.node", qos: .userInitiated)
    private let output: (NodeState) -> Void

    private var store: Store!, me: Identity!, engine: Engine!, card: Card?, mesh: BleMesh!, phones: PhoneLan!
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
    /// Those left only because they cannot hide me.
    private var cannotHide = Set<String>()
    private var running = false, radar = false, failed = false
    /// The person stopped all sending and receiving. It stays so until they turn it on again.
    private var off = false
    /// The app has a lock, and it is closed.
    private var lockOn = false, locked = false
    /// The person uses home servers. Without them only Bluetooth is left.
    private var servers = true
    private var foreground = true, leftAt = Date(), openChat: String?
    private var invite: Card?
    /// A server too old for hidden mode, until the person decides.
    private var unhidden: ServerInfo?
    /// The same for a server that records its members.
    private var record: (ServerInfo, RecordRule)?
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
    private var reports: Reports!

    init(output: @escaping (NodeState) -> Void) {
        self.output = output
        queue.async { self.boot() }
    }

    private func now() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
    private func on(_ block: @escaping (Node) -> Void) { queue.async { if self.engine != nil { block(self) } } }

    private var told = false
    private func boot() {
        do {
            var dir = URL.applicationSupportDirectory.appending(path: "Lockdown", directoryHint: .isDirectory)
            try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true, attributes: [.protectionKey: FileProtectionType.completeUntilFirstUserAuthentication])
            var v = URLResourceValues(); v.isExcludedFromBackup = true
            try dir.setResourceValues(v)
            let db = dir.appending(path: "lockdown.db").path, new = !FileManager.default.fileExists(atPath: db)
            if new { Keys.eraseDatabase() }
            store = try Store(path: db, key: Keys.database(fresh: new || Store.isPlain(db)))
            // The Keychain outlives the app. Deleting the app means starting over, so an identity without its database goes too.
            if store["started"] == nil { Keys.erase() }
            if let old = try Keys.load() { me = old } else {
                me = try Identity.generate(now: now())
                try Keys.save(me)
            }
            store["started"] = "1"
            files = try Transfers(Self.dir, store, queue: queue, now: { [unowned self] in self.now() }, host: .init(
                server: { [unowned self] in self.phase == .online ? self.client : nil },
                waiting: { [unowned self] in self.store.outgoing().compactMap(\.file).filter { self.packing[$0.blob] == nil && Transfers.has(Self.dir, $0) } },
                uploaded: { [unowned self] in self.uploaded($0, $1) }, changed: { [unowned self] in self.voicesCame(); self.publish() }))
        } catch {
            // Before the first unlock the Keychain is closed, and that is no fault
            if case CoreError.keychain(errSecInteractionNotAllowed) = error {} else if !told { told = true; fault("store.open", error) }
            // Nothing is replaced: the phone may be locked since it restarted. Try again soon.
            failed = true; publish()
            queue.asyncAfter(deadline: .now() + 5) { self.boot() }
            return
        }
        failed = false; told = false
        reports = Reports(store, Self.phone) { [unowned self] in self.now() }
        reports.tidy(); Journal.shared?.tidy()
        Journal.shared?.changed = { [weak self] in self?.on { $0.publish() } }
        store.cleanup(now())
        Media.clean()
        files.adopt(store.files())
        // A video whose shrinking was cut short
        for m in store.outgoing() where m.file.map({ files.isGone($0) }) != false { store.deleteMessage(m.key) }
        engine = Engine(me, store) { [unowned self] in self.now() }
        openDevices()
        files.sweep(inUse)
        engine.hidden = store["stealth"] == "1"
        engine.relay = store["relay"] != "0" && !engine.hidden
        engine.who = store["who"].flatMap(Engine.Who.init) ?? .ask
        engine.onMessage = { [unowned self] in self.arrived($0) }
        engine.helpHeading = heading; engine.built = Self.built
        if let s = store["help:sounds"] { engine.helpSounds = Set(s.split(separator: ",").compactMap { Help.Kind(rawValue: String($0)) }) }
        engine.onHelp = { [unowned self] in self.called($0, $1) }
        engine.onOffer = { [unowned self] in self.offered($0, $1, $2) }
        engine.onHelpClock = { [unowned self] in self.helpTime = $0 }
        engine.onRequest = { [unowned self] in self.asked($0, $1) }
        openLive()
        away.forEach { files.fetch($0.value) }
        var beside = PhoneLan.Host(card: { [unowned self] in self.card! }, now: { [unowned self] in self.now() }, mayJoin: { [unowned self] in self.mayJoin($0) }, changed: { [unowned self] in $0 ? self.touch() : self.publish() })
        beside.live = { [unowned self] in self.lived($0, $1) }
        beside.file = { [unowned self] in self.files.onDirect($0, $1, $2) }
        beside.able = { [unowned self] id in if !self.store.isBlocked(id) { self.files.reached(self.store.files(id)) }; self.publish() }
        beside.inCall = { [unowned self] in self.calls.view?.device == $0 }
        mesh = BleMesh(queue, engine, card: { [unowned self] in self.card! }, now: { [unowned self] in self.now() }, mayJoin: { [unowned self] in self.mayJoin($0) }) { [unowned self] in $0 ? self.touch() : self.publish() }
        phones = PhoneLan(queue, engine, label: Self.wifi, host: beside)
        way = LiveWay(phones, server: { [unowned self] in self.phase == .online ? self.client : nil }, online: { [unowned self] in self.online.contains($0) })
        files.direct = .init(
            prefers: { [unowned self] n in
                guard let chat = self.store.message(Store.out + n.blob)?.chat, chat != Engine.roomChat else { return false }
                return self.beside(chat) && !(self.phase == .online && self.online.contains(chat))
            },
            reaches: { [unowned self] in self.beside($0) }, send: { [unowned self] in self.phones.file($0, $1, $2) }, backlog: { [unowned self] in self.phones.fileBacklog($0) },
            busy: { [unowned self] in self.liveOn }, given: { [unowned self] in self.store.isBlocked($0) ? nil : self.store.given($0, $1) })
        if let name = store["name"], let ts = store["nameTs"].flatMap(Int64.init) { card = try? me.card(name, ts); engine.myCard = card }
        rotate()
        if !keeping { keeping = true; housekeeping() }
        engine.devices.tidy()
        lockOn = store["lock"] != nil; locked = lockOn
        off = store["off"] == "1"; servers = store["way:server"] != "0"
        // Whoever comes from an older version is told once about a way that now runs by itself
        if store["asked"] != "1" { store["told:lan"] = "1" }
        // Told to erase itself, and stopped before it was done
        if engine.devices.wasTold { queue.asyncAfter(deadline: .now() + 2) { if self.engine?.devices.wasTold == true { self.startOver() } } } else if store["asked"] == "1" { begin() }
        touch()
    }
    private var keeping = false

    // MARK: Several devices of one person

    private var linking: Linking?, linkClient: ServerClient?, linkServer: ServerInfo?
    /// Voice messages whose sound is on its way, by their key.
    private var away: [String: FileNote] = [:]
    /// What belonged to an account that was erased. Something may still hold on to it for a moment.
    private var gone: [Any] = []
    private var inUse: Set<String> { Set(store.files().map(\.blob)).union(away.values.map(\.blob)) }

    private func openDevices() {
        let d = engine.devices
        away = Dictionary(d.away, uniquingKeysWith: { a, _ in a })
        d.changed = { [unowned self] in if self.engine.devices.wasTold { self.queue.async { self.startOver() } } else { self.touch() } }
        d.added = { [unowned self] name in
            let c = UNMutableNotificationContent()
            c.title = tr("dev_new"); c.body = self.lockOn ? "" : name ?? ""; c.sound = .default
            UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "device", content: c, trigger: nil))
        }
        d.set = { [unowned self] name, who, hidden in
            // Later, because this may close the connection that is being read
            self.on { n in
                n.engine.who = who; n.store["who"] = who.rawValue
                if !name.isEmpty, name != n.store["name"] { n.publishCard(name) }
                if hidden != n.engine.hidden { n.hide(hidden) }
                n.publish()
            }
        }
        d.joined = { [unowned self] name in
            self.on { n in
                if let s = n.linkServer { n.store.putServer(s, n.now()) }
                n.publishCard(name)
            }
        }
        d.voiceFile = { [unowned self] key, n in self.away[key] = n; self.files.fetch(n) }
    }
    private func voicesCame() {
        guard engine != nil else { return }
        for (key, n) in away where files.has(n) {
            away[key] = nil
            if let d = files.open(n), engine.devices.voiceCame(key, d) { touch() }
            files.delete(n.blob)
        }
    }

    /// Looks for computers before the first start, for a phone that joins an account.
    func look() { on { $0.lan.start() } }
    /// Links a device or joins two accounts. `isNew` is true on the device that joins, which connects only for this.
    /// Without a `code` this phone shows one.
    func link(merge: Bool, isNew: Bool, server: ServerInfo? = nil, code: String? = nil) { on { n in
        n.dropLink()
        n.linkProblem = nil
        defer { n.publish() }
        var typed: LinkCode?
        if let code { typed = LinkCode.from(code); if typed == nil { n.linkProblem = "bad_link_code"; return } }
        guard let s = server ?? (n.phase == .online ? n.current : nil), let id = s.id else { n.linkProblem = "no_server_now"; return }
        do {
            // A name for the time before the account gives its own
            if n.engine.myCard == nil { n.engine.myCard = try n.me.card("iPhone", n.now()) }
            let l = try n.engine.devices.link(merge ? .merge : .link, isNew: isNew, server: id, typed: typed, label: "iPhone")
            n.linking = l; n.linkServer = isNew && !merge ? s : nil
            l.changed = { [weak n, weak l] in
                guard let n, let l, n.linking === l else { return }
                if l.step == .done { n.queue.asyncAfter(deadline: .now() + 2) { [weak n] in if n?.linking === l { n?.closeLink() } } }
                n.publish()
            }
            guard isNew else { n.client?.link(l); return }
            let c = ServerClient(n.engine, s, queue: n.queue, card: { [unowned n] in n.engine.myCard! }, linking: l, events: .init())
            n.linkClient = c
            c.connect()
        } catch let e as Devices.Refusal { n.linkProblem = e.rawValue } catch let e as LinkProblem { n.linkProblem = e.word } catch { n.linkProblem = "link_failed" }
    } }
    private var linkProblem: String?
    func linkDigits(_ d: String) { on { $0.linking?.type(d); $0.publish() } }
    func linkAgree() { on { $0.linking?.agree(); $0.publish() } }
    /// Ends an attempt, or closes the page about one that has ended.
    func endLink() { on { $0.dropLink(); $0.linkProblem = nil; $0.publish() } }
    private func closeLink() { linkClient?.close(); linkClient = nil }
    private func dropLink() {
        let l = linking
        linking = nil
        l?.stop()
        // The other device is told, which takes a moment
        if let c = linkClient { linkClient = nil; queue.asyncAfter(deadline: .now() + 0.5) { c.close() } }
    }
    func removeDevice(_ id: String) { on { $0.engine.devices.remove(id); $0.touch() } }
    func stopMerge(_ from: String) { on { $0.engine.devices.stopMerge(from); $0.touch() } }
    func closeDeviceNotice() { on { $0.engine.devices.closeNotice(); $0.publish() } }
    func recoveryCode() async -> String? { await ask(nil) { $0.engine.devices.recovery } }

    /// Only before this phone has a name. False if the code has a typing error.
    func restore(_ code: String) async -> Bool {
        await ask(false) { n in
            guard n.store["name"] == nil, let new = try? Recovery.identity(code, now: n.now()), (try? Keys.save(new)) != nil else { return false }
            n.dropLink()
            n.gone.append([n.engine as Any, n.store as Any, n.mesh as Any, n.phones as Any, n.calls as Any, n.ptt as Any, n.files as Any])
            n.store["back"] = "1"
            n.engine = nil
            n.boot()
            return true
        }
    }
    /// Erases the account from this phone, as if the app were new.
    func erase() { on { $0.startOver() } }
    private func startOver() {
        guard engine != nil else { return }
        dropLink(); linkProblem = nil
        if calls.view != nil { calls.hangUp() }
        ptt.silence()
        running = false
        leaveServers(); mesh.stop(); phones.stop(); invite = nil; current = nil; problem = nil; halted = []; cannotHide = []
        packing.values.forEach { $0.cancel() }; packing = [:]; away = [:]; card = nil; openChat = nil; recording = nil
        gone.append([engine as Any, store as Any, mesh as Any, phones as Any, calls as Any, ptt as Any, files as Any])
        engine = nil
        Journal.shared?.erase()
        UNUserNotificationCenter.current().removeAllDeliveredNotifications(); UNUserNotificationCenter.current().removeAllPendingNotificationRequests()
        // The keys go last: an app that was stopped in between finds no database at its next start, and then erases them too
        let dir = URL.applicationSupportDirectory.appending(path: "Lockdown", directoryHint: .isDirectory)
        try? FileManager.default.removeItem(at: dir)
        if !FileManager.default.fileExists(atPath: dir.appending(path: "lockdown.db").path) { Keys.erase(); Keys.eraseDatabase() }
        output(NodeState())
        // What was on its way out of the queue finishes first
        queue.asyncAfter(deadline: .now() + 0.3) { self.boot() }
    }

    private var way: LiveWay!
    /// Files go straight to this person's phone now.
    private func beside(_ id: String) -> Bool { !store.isBlocked(id) && phones.canBlob(id) }
    private var liveOn: Bool { calls.view != nil || ptt.view.to != nil || ptt.view.from != nil }
    private var wasLive = false
    /// Files wait while a call or live voice is on.
    private func liveChanged() {
        guard liveOn != wasLive else { return }
        wasLive.toggle()
        if wasLive { phones.holdFiles(); files.pauseDirect() } else { files.next() }
    }
    private func lived(_ from: String, _ data: Data) { if !ptt.onLive(from, data) { calls.onLive(from, data) } }

    private func housekeeping() {
        queue.asyncAfter(deadline: .now() + 3600) { if self.engine != nil { self.store.cleanup(self.now()); self.files.sweep(self.inUse); self.rotate(); self.engine.devices.tidy(); self.reports.tidy(); Journal.shared?.tidy(); self.report(); self.touch() }; self.housekeeping() }
    }

    private func rotate() {
        let before = me.keyCount
        let fresh = me.rotate(now())
        guard fresh || me.keyCount != before else { return }
        do { try Keys.save(me) } catch { fault("keys.save", error) }
        if fresh, let name = store["name"] { publishCard(name) }
    }

    private func publishCard(_ name: String) {
        let ts = max(now(), (store["nameTs"].flatMap(Int64.init) ?? 0) + 1)
        guard let c = try? me.card(name, ts) else { return }
        card = c; engine.myCard = c
        store["name"] = name; store["nameTs"] = String(ts)
        // Open connections still carry the old card
        if running { mesh.stop(); phones.stop(); refreshNear(); dropServer(); reconnect(0.2) }
        touch()
    }

    private func arrived(_ m: Message) {
        touch()
        // Small pictures from people I talk to come by themselves
        if let n = m.file, n.isPicture, n.size <= 1 << 20, m.chat != Engine.roomChat, !n.onPhone, store.wroteTo(m.sender) { files.fetch(n) }
        // The other phone may soon be gone, so what lies there comes at once from people accepted for good
        if let n = m.file, n.owner != nil, m.chat == m.sender, store.isAccepted(m.sender), !store.isHelper(m.sender), Self.free > 1 << 30, files.allows(n) { files.fetch(n) }
        guard m.chat != Engine.roomChat, !(foreground && !locked && openChat == m.chat) else { return }
        let c = UNMutableNotificationContent()
        if lockOn { c.title = tr("n_message") } else { c.title = store.card(m.sender)?.name ?? tr("n_unknown"); c.body = shownText(m) }
        c.threadIdentifier = m.chat; c.sound = .default
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: m.key, content: c, trigger: nil))
    }

    /// Somebody new wrote. One silent notification for each, which does not say what they sent.
    private func asked(_ from: String, _ first: Bool) {
        touch()
        guard first, !foreground else { return }
        let c = UNMutableNotificationContent()
        c.title = tr("n_request"); c.body = tr("n_request_b"); c.threadIdentifier = Self.requests; c.interruptionLevel = .passive
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: "req:\(from)", content: c, trigger: nil))
    }
    static let requests = "requests"

    // MARK: Requests for help

    /// Notifications about requests begin with this, followed by the id of the request.
    static let help = "help:"
    private var helpTime: Int64?, quiet = 0
    private func note(_ id: String, _ title: String, _ body: String, _ thread: String, sound: Bool, at: Int64? = nil) {
        let c = UNMutableNotificationContent()
        c.title = title; c.body = body; c.threadIdentifier = Self.help + thread
        // The silent switch and a Focus win. Only an approval by Apple would let an app pass them.
        if sound { c.sound = UNNotificationSound(named: .init("alarm.wav")); c.interruptionLevel = .timeSensitive }
        let wait = at.map { Double($0 - now()) / 1000 }
        if let wait, wait < 1 { return }
        UNUserNotificationCenter.current().add(UNNotificationRequest(identifier: Self.help + id, content: c, trigger: wait.map { UNTimeIntervalNotificationTrigger(timeInterval: $0, repeats: false) }))
    }
    /// With a lock, a notification says the kind and nothing else.
    private func headline(_ h: Help) -> String { lockOn ? h.kind.name : heading(h) }
    private func called(_ h: Help, _ a: Alarm) {
        touch()
        if h.owner == me.id { return remind(h) }
        let body = lockOn ? "" : [h.place, store.card(h.owner)?.name ?? ""].filter { !$0.isEmpty }.joined(separator: " · ")
        switch a {
        case .none: if h.isFinal { UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: [Self.help + h.id]) }
        case .sound: note(h.id, headline(h), body, h.id, sound: true)
        // Many silent ones stay one line with a count
        case .silent: if !foreground { quiet += 1; note("quiet", quiet == 1 ? headline(h) : tr("help_more", String(quiet)), quiet == 1 ? body : headline(h), quiet == 1 ? h.id : "", sound: false) }
        }
    }
    private func offered(_ h: Help, _ from: String, _ a: Alarm) {
        touch()
        guard a != .none, a == .sound || !foreground else { return }
        note("offer:\(h.id)", tr("offer_came"), lockOn ? "" : store.card(from)?.name ?? tr("n_unknown"), h.id, sound: a == .sound)
    }
    /// The questions to me about my own request. The system shows them also when the app is closed.
    private func remind(_ h: Help) {
        let ids = ["still:", "arrived:"].map { Self.help + $0 + h.id }
        UNUserNotificationCenter.current().removePendingNotificationRequests(withIdentifiers: ids)
        UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: ids)
        guard !h.isFinal else { return }
        note("still:\(h.id)", tr("help_still"), headline(h), h.id, sound: h.kind.isUrgent, at: h.askAgainAt)
        if let at = h.arrivalAt { note("arrived:\(h.id)", tr("help_arrived"), headline(h), h.id, sound: h.kind.isUrgent, at: at) }
    }
    /// The signing gives the program its date, in an unknown time zone.
    private static let built: Int64 = {
        let d = Bundle.main.executableURL.flatMap { try? $0.resourceValues(forKeys: [.contentModificationDateKey]) }?.contentModificationDate
        return d.map { Int64($0.timeIntervalSince1970 * 1000) - 86_400_000 } ?? 0
    }()
    private func ask<T>(_ fallback: T, _ block: @escaping (Node) -> T) async -> T {
        await withCheckedContinuation { c in queue.async { c.resume(returning: self.engine == nil ? fallback : block(self)) } }
    }
    func helpClock() async -> Engine.Clock { await ask(.fine) { $0.engine.clock() } }
    func fits(_ k: Help.Kind, _ place: String, _ details: String, _ people: Int?, _ spot: Bool) async -> Bool { await ask(true) { $0.engine.fits(k, place: place, details: details, people: people, spot: spot) } }
    func mayAsk() async -> Bool { await ask(true) { $0.engine.mayAsk } }
    /// Kept until the owner of the phone has read it: a request went out from the lock page, and what it turned off (s) or on (o).
    /// A second request before the owner looked adds to what the first one changed.
    func tellLockAsk(_ what: String?) { on { n in n.store["told:ask"] = what.map { String(Set($0 + (n.store["told:ask"] ?? "")).sorted()) }; n.publish() } }
    /// The id of the new request. Nil with three open ones.
    func ask(_ k: Help.Kind, place: String, details: String, people: Int?, spot: String?, at: Int64?) async -> String? {
        await ask(nil) { n in
            n.helpTime = at
            guard let h = n.engine.ask(k, place: place, details: details, people: people, spot: spot, at: at) else { return nil }
            n.remind(h); n.touch()
            return h.id
        }
    }
    private func changed(_ id: String) { if let h = store.help(id) { remind(h) }; touch() }
    func helped(_ id: String, _ minutes: Int?) { on { $0.engine.helped(id, minutes: minutes); $0.changed(id) } }
    func reopen(_ id: String) { on { $0.engine.reopen(id); $0.changed(id) } }
    func finish(_ id: String) { on { $0.engine.finish(id); $0.changed(id) } }
    func offer(_ id: String, _ minutes: Int?, _ text: String, on yes: Bool) { on { $0.engine.offer(id, minutes: minutes, text, on: yes); $0.touch() } }
    func hideHelp(_ id: String) { on { $0.engine.hideHelp(id); $0.touch() } }
    func keep(_ id: String, _ chosen: Set<String>) { on { $0.engine.keep(id, chosen); $0.touch() } }
    func setHelpSound(_ k: Help.Kind, _ v: Bool) { on { n in
        if v { n.engine.helpSounds.insert(k) } else { n.engine.helpSounds.remove(k) }
        n.store["help:sounds"] = n.engine.helpSounds.map(\.rawValue).sorted().joined(separator: ","); n.publish()
    } }

    // MARK: Commands from the screens

    /// Nobody can discover a hidden person. Bluetooth stays off, because each link begins with the card.
    func setStealth(_ v: Bool) { on { n in
        guard n.engine.hidden != v else { return }
        n.hide(v); n.engine.devices.shareSettings()
        n.publish()
    } }
    private func hide(_ v: Bool) {
        store["stealth"] = v ? "1" : "0"
        engine.hidden = v; engine.relay = store["relay"] != "0" && !v
        refreshNear(); unhidden = nil
        if !v { halted.subtract(cannotHide); cannotHide = [] }
        // A server that does not know the mode is left at once, and asked about when it is tried again
        if client?.hide(v) != true { dropServer(); attempts = 0; reconnect(0.2) }
    }
    /// A server is too old to hide anyone. Go there seen by all, or stay away.
    func answerUnhidden(_ go: Bool) { on { n in
        guard let s = n.unhidden else { return }
        n.unhidden = nil
        if go { if let id = s.id { n.halted.remove(id) }; n.setStealth(false); n.on { $0.dropServer(); $0.attempts = 0; $0.dial(s) } }
        n.publish()
    } }
    func setWho(_ w: Engine.Who) { on { $0.store["who"] = w.rawValue; $0.engine.who = w; $0.engine.devices.shareSettings(); $0.publish() } }
    func accept(_ id: String) { on { $0.engine.welcome(id); $0.touch() } }
    func forgetDropped() { on { if $0.store.requests().isEmpty { $0.store["dropped"] = nil; $0.publish() } } }
    func refuse(_ id: String) { on { $0.engine.refuse(id); $0.touch() } }
    func forgive(_ id: String) { on { $0.engine.forgive(id); $0.touch() } }
    func deleteCall(_ id: String?) { on { n in if let id { n.store.deleteCall(id) } else { n.store.clearCallLog() }; n.touch() } }

    /// Reads the database without blocking the screen.
    func read<T>(_ block: @escaping (Store) -> T, fallback: T) async -> T {
        await withCheckedContinuation { c in queue.async { c.resume(returning: self.store.map(block) ?? fallback) } }
    }

    func setName(_ name: String) { on { n in let t = name.trimmingCharacters(in: .whitespacesAndNewlines); if Card.validName(t) { n.publishCard(t); n.engine.devices.shareSettings() } } }
    /// After the welcome pages. The system asks for its permissions from here.
    func start() { on { $0.store["asked"] = "1"; $0.begin(); $0.publish() } }
    private func begin() {
        guard card != nil, !running, !off else { return }
        running = true
        refreshNear()
        if servers { lan.start(); reconnect(0) }
    }
    /// Stops or starts everything that sends or receives. Reading and writing go on, and what is written waits.
    func setOff(_ v: Bool) { on { n in
        guard n.off != v else { return }
        n.off = v; n.store["off"] = v ? "1" : "0"
        n.publish()
        if !v { n.attempts = 0; n.problem = nil; return n.begin() }
        n.ptt.silence()
        // The other side is told that the call ends, which takes a moment
        n.afterCall { n.halt() }
    } }
    private func afterCall(_ block: @escaping () -> Void) {
        if calls.view == nil { block() } else { calls.hangUp(); queue.asyncAfter(deadline: .now() + 0.5, execute: block) }
    }
    /// Home servers as a way to connect. Bluetooth has its own switch, the one that shows my name.
    func setServers(_ v: Bool) { on { n in
        guard n.servers != v else { return }
        n.servers = v; n.store["way:server"] = v ? "1" : "0"
        n.publish()
        if v { n.attempts = 0; n.problem = nil; if n.running { n.lan.start(); n.reconnect(0) } } else { n.ptt.silence(); n.afterCall { if !n.servers { n.leaveServers(); n.publish() } } }
    } }
    private func leaveServers() {
        retry?.cancel(); retry = nil
        dropServer(); files.dropped(); lan.stop()
        phase = .none; unhidden = nil; record = nil; ended = nil
    }
    private func halt() {
        guard off else { return }
        running = false
        leaveServers(); mesh.stop(); phones.stop(); invite = nil
        publish()
    }

    // MARK: The lock of the app

    /// Returns when it is written.
    func saveLock(_ text: String?) async { await ask(()) { $0.store["lock"] = text } }
    func setLocked(on: Bool, _ locked: Bool) { self.on { n in
        let new = on && !n.lockOn
        n.lockOn = on; n.locked = locked
        if locked { n.ptt.silence() }
        // Older notifications still say who wrote and what
        if new { UNUserNotificationCenter.current().removeAllDeliveredNotifications(); n.store.helpOf(n.me.id).filter { !$0.isFinal }.forEach(n.remind) }
        // An open conversation counts as read only now
        n.touch()
    } }

    func setForeground(_ on: Bool) {
        queue.async {
            let was = self.foreground
            self.foreground = on
            guard self.engine != nil else { return }
            self.mesh.setWide(on && self.radar)
            if on { self.quiet = 0 }
            if !on { self.leftAt = Date(); self.ptt.silence() } else if !was, self.running, self.calls.view == nil {
                // The system freezes the app in the background, and its connection is likely dead
                if Date().timeIntervalSince(self.leftAt) > 20 { self.dropServer(); self.attempts = 0; self.lan.refresh(); self.reconnect(0.2); self.phones.stop(); self.refreshNear() }
            }
            self.publish()
        }
    }

    func setRadar(_ v: Bool) { on { $0.radar = v; $0.mesh.setWide(v && $0.foreground); $0.publish() } }
    func setVisible(_ v: Bool) { on { $0.store["hidden"] = v ? "0" : "1"; $0.refreshNear(); $0.publish() } }
    func setRelay(_ v: Bool) { on { $0.store["relay"] = v ? "1" : "0"; $0.engine.relay = v && !$0.engine.hidden; $0.publish() } }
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
            guard let d = Transfers.open(Self.dir, old), Transfers.keep(Self.dir, new, d) else { return }
            n.files.delete(old.blob); n.hold(m.chat, new); n.files.next()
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
        let live = { [unowned self] (to: String, p: Int, d: Data) in self.way.send(to, p, d) }
        calls = Calls(engine, now: steady, later: later, host: CallHost(
            live: live, askPath: { [unowned self] in self.client?.askPath($0) }, videoBacklog: { [unowned self] in self.calls.view.map { self.way.videoBacklog($0.device) } ?? 0 }, best: { CallGear.best },
            changed: { [unowned self] in self.callChanged($0) }, audio: { [unowned self] in self.gear.play($0, $1) }, picture: { [unowned self] in self.gear.show($0) },
            wantWholePicture: { [unowned self] in self.gear.whole() }, finished: { [unowned self] in self.callFinished($0) }))
        ptt = Ptt(engine, now: steady, later: later, host: PttHost(
            live: live, inCall: { [unowned self] in self.calls.view != nil }, allowed: { [unowned self] in self.mayPlay($0) }, soundBusy: { [unowned self] in self.sounding },
            play: { [unowned self] q in self.ear.play(q) { [weak self] ok in self?.ptt.played(q, ok) } }, stopPlaying: { [unowned self] in self.ear.stop() }, changed: { [unowned self] in self.liveChanged(); self.publish() }))
        engine.onVoice = { [unowned self] m, id in
            guard m.chat != Engine.roomChat, let clip = self.store.media(m.key) else { return }
            // Not heard as it was said. Hours later it would only startle, so then it waits like any message
            self.ptt.onClip(m.sender, id, m.voiceMs) { h in
                if h == .none, self.mayPlay(m.sender), self.calls.view == nil, abs(self.now() - m.time) < 300_000 { self.ptt.playClip(m.sender, id, clip) { _ in } }
            }
        }
    }

    private func mayPlay(_ id: String) -> Bool { foreground && !locked && !voiceMuted && autoPlay.contains(id) }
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
        if n.engine.devices.needsFirst(id) { Task { @MainActor in n.model?.needs = "call_first" }; return }
        n.ended = nil
        if n.phase == .online || (!n.store.isBlocked(id) && n.phones.canLive(id)) { n.calls.dial(id, video: video) } else { var v = CallView(id: "", peer: id, outgoing: true, phase: .ended, video: video); v.end = .offline; n.ended = v }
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
        liveChanged()
        gear.follow(v)
        let center = UNUserNotificationCenter.current()
        if let v, v.phase == .incoming, !foreground, rung != v.id {
            rung = v.id
            let c = UNMutableNotificationContent()
            c.title = lockOn ? tr("lock_call") : store.card(v.peer)?.name ?? tr("n_unknown")
            c.body = tr(v.video ? "call_in_video" : "call_in"); c.sound = .default; c.interruptionLevel = .timeSensitive
            center.add(UNNotificationRequest(identifier: "call", content: c, trigger: nil))
        } else if rung != nil, v?.phase != .incoming { rung = nil; center.removeDeliveredNotifications(withIdentifiers: ["call"]) }
        // A finished or missed call has a line in the history
        if v == nil { touch() } else { publish() }
    }
    private func callFinished(_ v: CallView) {
        touch()
        guard v.outgoing, v.answered == false else { return }
        if v.end == .noAnswer || v.end == .offline || v.end == .hungUp { engine.sendMissed(v.peer, v.id) }
        if v.end == .noAnswer || v.end == .offline || v.end == .busy { ended = v }
        touch()
    }

    // MARK: Voice and files

    static let dir = URL.applicationSupportDirectory.appending(path: "Lockdown/files", directoryHint: .isDirectory)

    func heard(_ key: String) { on { $0.store.setHeard(key); $0.touch() } }

    /// Shows a file of mine in its conversation before it is on a server.
    private func hold(_ chat: String, _ n: FileNote) {
        engine.accept(chat)
        store.add(Message(key: Store.out + n.blob, chat: chat, sender: me.id, mine: true, kind: .file, text: n.text, time: now(), status: .saved, via: ""))
    }
    func sendFile(_ chat: String, _ p: Picked) {
        let thumb = p.thumb.map(Media.thumb) ?? ""
        on { n in
            let note = FileNote(name: p.name, mime: p.mime, size: p.size, ms: p.ms, w: p.w, h: p.h, thumb: thumb), name = note.blob
            if p.isVideo {
                let to = Media.fresh("mp4")
                n.packing[name] = Task { [weak n] in
                    let ok = await Media.shrink(p, to: to) { at in n?.on { if $0.packing[name] != nil { $0.files.show(name, .init(.packing, Int64(at * 100), 100)) } } }
                    n?.on { $0.packed(name, chat, note, ok ? to : nil) }
                }
                n.hold(chat, note)
                n.files.show(name, .init(.packing, 0, 100))
            } else {
                defer { try? FileManager.default.removeItem(at: p.url) }
                guard let d = try? Data(contentsOf: p.url, options: .mappedIfSafe), Transfers.keep(Self.dir, note, d) else { n.problem = "e_space"; return n.publish() }
                n.hold(chat, note); n.files.next()
            }
            n.touch()
        }
    }
    private func packed(_ name: String, _ chat: String, _ note: FileNote, _ made: URL?) {
        packing[name] = nil
        defer { if let made { try? FileManager.default.removeItem(at: made) } }
        // Taken back meanwhile
        guard store.message(Store.out + name) != nil else { return files.delete(name) }
        guard let made, let d = try? Data(contentsOf: made, options: .mappedIfSafe), !d.isEmpty, Int64(d.count) <= maxFile else { files.show(name, .init(.failed)); return }
        let final = note.renamed(name, size: Int64(d.count))
        guard Transfers.keep(Self.dir, final, d) else { files.show(name, .init(.failed)); return }
        hold(chat, final)
        files.show(name, nil); touch(); files.next()
    }
    private func uploaded(_ local: String, _ note: FileNote) {
        guard let m = store.message(Store.out + local) else { return }
        if engine.sendFile(m.chat, note) != nil { store.deleteMessage(m.key) }
        touch()
    }
    private static var free: Int64 { (try? dir.resourceValues(forKeys: [.volumeAvailableCapacityForImportantUsageKey]))?.volumeAvailableCapacityForImportantUsage ?? .max }
    /// Fetches a file that came, or tries one that failed again.
    func fetchFile(_ key: String) { on { n in
        guard let f = n.store.message(key)?.file else { return }
        if Self.free < f.size * 2 + 20_000_000 { n.problem = "e_space"; n.publish() } else { n.files.fetch(f) }
    } }
    /// Stops a download, or takes back a file that is not on a server yet.
    func stopFile(_ key: String) { on { n in
        guard let f = n.store.message(key)?.file else { return }
        guard key.hasPrefix(Store.out) else { return n.files.stop(f.blob) }
        n.packing.removeValue(forKey: f.blob)?.cancel()
        n.files.delete(f.blob); n.store.deleteMessage(key); n.touch()
    } }
    private var maxFile: Int64 { (client?.maxBlob ?? 25 << 20) - 16 }
    func opened(_ chat: String?) { on { $0.openChat = chat; if let chat, !$0.locked { $0.markRead(chat) } } }
    private func markRead(_ chat: String) {
        guard store.unread(chat) > 0 else { return }
        store.markRead(chat)
        engine.devices.shareRead(chat)
        UNUserNotificationCenter.current().getDeliveredNotifications { all in
            UNUserNotificationCenter.current().removeDeliveredNotifications(withIdentifiers: all.filter { $0.request.content.threadIdentifier == chat }.map(\.request.identifier))
        }
        touch()
    }
    func setBlocked(_ id: String, _ v: Bool) { on { n in
        n.engine.block(id, v)
        if v, n.calls.view?.peer == id { n.calls.hangUp() }
        if v { n.ptt.silence(id); n.phones.drop(id) }
        n.touch()
    } }
    /// The answer to what a server records. Without agreement we leave it, and nothing was recorded.
    func answerRecord(_ yes: Bool) { on { n in
        guard let (s, r) = n.record, let id = s.id else { return }
        n.record = nil
        if yes {
            ServerClient.agree(n.store, id, r)
            if n.phase == .online, n.current?.id == id { n.client?.agree(r) } else { n.halted.remove(id); n.dropServer(); n.attempts = 0; n.dial(s) }
        } else if n.current?.id == id { n.halted.insert(id); n.dropServer(); n.phase = .stopped; n.problem = nil; n.reconnect(0.5) }
        n.publish()
    } }
    func deleteChat(_ id: String) { on { n in
        for f in n.store.files(id) { n.packing.removeValue(forKey: f.blob)?.cancel(); n.files.delete(f.blob) }
        n.store.deleteAll(id); n.touch()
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
        guard running, servers, client == nil, card != nil else { return }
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
        guard running, servers, card != nil else { return }
        current = s; phase = .connecting
        var e = ServerClient.Events()
        e.ready = { [weak self] full, days in
            guard let self else { return }
            self.store["keepDays"] = String(days)
            self.store.putServer(full, self.now())
            self.current = full; self.phase = .online; self.problem = self.clocksDiffer ? "e_clock" : nil; self.attempts = 0; self.nextServer = 0
            self.touch(); self.files.next(); self.away.values.forEach { self.files.fetch($0) }
            self.report()
        }
        e.report = { [weak self] id, code in self?.reports.answered(id, code); self?.report(); self?.publish() }
        e.presence = { [weak self] in self?.online = $0; self?.publish() }
        e.changed = { [weak self] in self?.touch() }
        e.serverTime = { [weak self] ms in
            guard let self else { return }
            self.clocksDiffer = !self.engine.serverTime(ms)
        }
        e.record = { [weak self] in self?.record = ($0, $1); self?.publish() }
        e.area = { [weak self] list, known in
            guard let self else { return }
            self.area = list; self.areaKnown = known
            for a in list { if let fp = a.fp { self.store["hood:\(a.id)"] = fp } }
            self.publish()
        }
        e.live = { [weak self] in self?.lived($0, $1) }
        e.notOnline = { [weak self] to in
            // Who can be reached directly is not away
            guard let self, (to ?? self.calls.view?.device ?? self.ptt.view.to).map({ self.phones.canLive($0) }) != true else { return }
            self.ptt.onNotOnline(to); self.calls.onNotOnline(to)
        }
        e.path = { [weak self] to, links in self?.calls.onPath(to, links) }
        e.notice = { [weak self] in if let p = Self.explain($0) { self?.problem = p; self?.publish() } }
        e.closed = { [weak self] code, again in
            guard let self else { return }
            self.client = nil; self.online = []; self.area = []; self.areaKnown = 0
            self.files.dropped(); self.reports.lost()
            if code == "closed_by_app" { return }
            // The two programs did not understand each other
            switch code {
            case "bad_server": fault("server.frame")
            case "bad_request": fault("server.request")
            case "bad_card": fault("server.card")
            case "bad_signature": fault("server.signature")
            case "server_error": fault("server.error")
            default: break
            }
            if code == "cannot_hide" { self.unhidden = s }
            self.problem = Self.explain(code) ?? self.problem
            if !again, let id = s.id { self.halted.insert(id); if code == "cannot_hide" { self.cannotHide.insert(id) } }
            self.phase = again ? .searching : .stopped
            self.attempts += 1
            self.reconnect(min(2 * pow(2, Double(min(self.attempts, 5))), 60))
            self.publish()
        }
        let c = ServerClient(engine, s, queue: queue, card: { [unowned self] in self.card! }, device: Self.device, events: e)
        client = c
        c.connect()
        publish()
    }

    /// For servers whose record the person agreed to. `iPhone14,5` names a model, never one phone.
    private static let device: [String: String] = {
        let v = ProcessInfo.processInfo.operatingSystemVersion
        return ["os": "iOS \(v.majorVersion).\(v.minorVersion)", "model": model, "app": Bundle.main.infoDictionary?["CFBundleShortVersionString"] as? String ?? ""]
    }()

    private func dropServer() {
        client?.close(); client = nil; reports?.lost()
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
        case "device_removed": "e_removed"
        case "old_login": "e_login"
        case "bad_merge", "merge_circle", "is_merged", "merge_stopped", "unknown_merge": "e_merge"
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

    /// The ways from phone to phone. Both show my name, so hidden stops both.
    private func refreshNear() {
        let may = running && store["hidden"] != "1" && !engine.hidden
        if may && store["way:ble"] != "0" { mesh.start() } else { mesh.stop() }
        if may && store["way:lan"] != "0" { phones.start() } else { phones.stop() }
    }
    func toldWifi(_ keep: Bool) { on { $0.store["told:lan"] = "1"; $0.publish() }; if !keep { setNear(wifi: false) } }
    /// Nil leaves a way as it is. With neither, nobody sees me, and turning my name on again brings both back.
    func setNear(ble: Bool? = nil, wifi: Bool? = nil) { on { n in
        let shown = n.store["hidden"] != "1"
        let b = ble ?? (shown && n.store["way:ble"] != "0"), w = wifi ?? (shown && n.store["way:lan"] != "0"), any = b || w
        n.store["way:ble"] = b || !any ? "1" : "0"; n.store["way:lan"] = w || !any ? "1" : "0"; n.store["hidden"] = any ? "0" : "1"
        n.refreshNear(); n.publish()
    } }

    // MARK: Problem reports

    /// The home computer that is connected, if it takes reports.
    private var reportServer: ReportServer? {
        guard phase == .online, let id = current?.id, let site = client?.reports else { return nil }
        return ReportServer(id: id, name: current?.name ?? "", site: site)
    }
    private func report() {
        guard let s = reportServer, let c = client, let r = reports.next(s) else { return }
        if !c.send(r.report, site: r.site) { reports.lost() }
    }
    func send(_ r: Report, _ taken: [Entry], to s: ReportServer) { on { n in n.reports.send(r, taken, to: s, site: n.reports.site); n.report(); n.publish() } }
    func keepDraft(_ note: String) { on { $0.reports.draft = note; $0.publish() } }
    func dropDraft() { on { $0.reports.draft = nil; $0.publish() } }
    func reportsAsk() { on { $0.reports.ask(); $0.publish() } }
    func reportsNever() { on { $0.reports.never(); $0.publish() } }
    func reportsAuto(_ s: ReportServer) { on { $0.reports.auto(s); $0.report(); $0.publish() } }
    func setReportSite(_ v: Bool) { on { $0.reports.site = v; $0.publish() } }
    func clearReports() { on { $0.reports.clear(); $0.publish() } }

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
        let blocked = store.blocked(), d = engine.devices
        // A device of somebody stands for its person, and my own are not shown
        func others(_ all: [Card]) -> [Card] { all.filter { !d.isMe($0.id) && !blocked.contains($0.id) && !blocked.contains(store.person($0.id)) } }
        let near = others(mesh.people), router = others(phones.people), who = { [store] (c: Card) in store!.person(c.id) }
        let people = near + router.filter { p in !near.contains { $0.id == p.id } }
        s.loaded = true; s.lock = store["lock"]; s.myId = me.id; s.account = d.account; s.myName = store["name"]; s.asked = store["asked"] == "1"
        s.devices = d.rows; s.newDevices = d.fresh.filter { $0.id != me.id }.map { NewDevice(id: $0.id, name: $0.name, canClose: $0.canClose) }; s.merges = d.waiting.map { MergeRow($0, name: store.card($0.from == d.account ? $0.to : $0.from)?.name, goes: $0.from == d.account) }
        s.isLinked = d.isLinked; s.isRemoved = d.isRemoved; s.untold = d.isUntold; s.linkProblem = linkProblem; s.link = linking.map(LinkState.init)
        s.visible = store["hidden"] != "1"; s.relay = engine.relay; s.keepDays = store["keepDays"].flatMap(Int.init) ?? 7
        s.call = calls.view; s.ended = ended; s.callSince = gear.since; s.muted = gear.muted; s.speaker = gear.speaker
        s.talk = ptt.view; s.autoPlay = autoPlay; s.voiceMuted = voiceMuted
        s.transfers = files.all; s.maxFile = maxFile
        s.phase = off ? .off : phase; s.serversOff = !servers; s.serverName = current?.name ?? ""; s.serverId = current?.id; s.problem = problem
        s.servers = store.servers(); s.found = lan.found.values.sorted { $0.name < $1.name }
        s.area = area; s.areaKnown = areaKnown; s.online = online; s.nearby = Set(people.map(who)); s.bluetoothPeople = Set(near.map(who)); s.wifiPeople = Set(router.map(who)); s.beside = Set(router.map(\.id).filter { phones.canBlob($0) }); s.callDirect = calls.view.map { way.isDirect($0.device) } ?? false; s.bluetoothOn = store["way:ble"] != "0"; s.wifiOn = store["way:lan"] != "0"; s.blocked = blocked; s.refused = store.refused()
        s.who = engine.who; s.stealth = engine.hidden; s.unhidden = unhidden?.name; s.dropped = store.dropped; s.requests = store.requests(); s.record = record.map { RecordAsk(server: $0.0.name, rule: $0.1) }; s.recording = client?.recording
        s.bluetooth = mesh.phase; s.lockAsk = store["told:ask"]; s.tellWifi = store["told:lan"] == nil && store["hidden"] != "1" && !engine.hidden; s.localDenied = lan.denied || phones.denied; s.invite = invite
        s.blips = radar ? blips(people) : []
        s.names = store.names(); s.chats = store.chats(); s.roomLast = store.lastMessage(Engine.roomChat); s.roomUnread = store.unread(Engine.roomChat)
        s.helps = store.helps(now(), me: me.id); s.helpSounds = engine.helpSounds; s.helpTime = helpTime
        s.reports = ReportState(mode: reports.mode, site: reports.site, autoName: reports.autoName, server: reportServer, old: phase == .online && client?.reports == nil, waiting: reports.waiting, sent: reports.sent, draft: reports.draft, asks: Journal.shared?.asks == true)
        s.carrying = store.carriedForOthers(); s.revision = revision
        return s
    }

    private func blips(_ people: [Card]) -> [Blip] {
        let overBluetooth = Set(mesh.people.map(\.id))
        var out = people.map { Blip(id: "p:\($0.id)", kind: .person, name: $0.name, rssi: mesh.rssi(of: $0.id), detail: tr(overBluetooth.contains($0.id) ? "d_ble" : "d_lan"), person: store.person($0.id)) }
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
    case .joined: tr("merge_line")
    case .unsupported: tr("unsupported")
    case .help: tr("help_one")
    case .voice: tr("voice_msg", minutes(m.voiceMs))
    case .file: m.file.map { $0.isPicture ? tr("photo") : $0.isVideo ? tr("video") : "\u{2068}\($0.name)\u{2069}" } ?? tr("a_file")
    case .text: m.status == .unreadable ? tr("unreadable") : m.text
    }
}
