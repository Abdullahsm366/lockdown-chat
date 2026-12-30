import CoreBluetooth
import LockdownCore

/// Bluetooth Low Energy link, the same as the Android app's. Every phone advertises and scans together.
/// See android/docs/BLE-LINK.md. All state is read and written on `queue` only.
final class BleMesh: NSObject {
    struct Seen { let key: String, name: String?, rssi: Int, isApp: Bool, at: Date }

    static let service = CBUUID(string: "8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70001")
    static let rx = CBUUID(string: "8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70002")
    static let tx = CBUUID(string: "8f1e6c40-5b0a-4d3e-9a57-1dc1c4a70003")
    private static let maxOut = 4, maxAll = 7

    private let queue: DispatchQueue
    private let engine: Engine
    private let card: () -> Card, now: () -> Int64
    private let mayJoin: (Card) -> Bool
    private let changed: (_ content: Bool) -> Void

    private var central: CBCentralManager?
    private var host: CBPeripheralManager?
    private var txChar: CBMutableCharacteristic?
    private var channels: [Channel] = []
    private var retryAt: [String: Date] = [:], failures: [String: Int] = [:], firstSeen: [String: Date] = [:]
    /// Phones running the app that were seen lately, to try again without waiting for a new sighting.
    private var apps: [String: CBPeripheral] = [:]
    /// Android's random token, once its scan response arrived. An iPhone cannot broadcast one.
    private var tokens: [UUID: String] = [:]
    private var running = false, wide = false
    private var sweeper: DispatchSourceTimer?
    private(set) var seen: [String: Seen] = [:]

    init(_ queue: DispatchQueue, _ engine: Engine, card: @escaping () -> Card, now: @escaping () -> Int64, mayJoin: @escaping (Card) -> Bool, changed: @escaping (Bool) -> Void) {
        self.queue = queue; self.engine = engine; self.card = card; self.now = now; self.mayJoin = mayJoin; self.changed = changed
    }

    var phase: BluetoothPhase {
        switch CBManager.authorization {
        case .denied, .restricted: return .denied
        case .notDetermined: return .unknown
        default: break
        }
        switch central?.state {
        case .poweredOn: return .on
        case .poweredOff: return .off
        case .unsupported: return .unsupported
        case .unauthorized: return .denied
        default: return .unknown
        }
    }
    private func cards(computers: Bool) -> [Card] {
        var ids = Set<String>()
        return channels.filter { $0.session.isComputer == computers }.compactMap(\.card).filter { ids.insert($0.id).inserted }
    }
    var people: [Card] { cards(computers: false) }
    var computers: [Card] { cards(computers: true) }
    func rssi(of id: String) -> Int? { channels.first { $0.card?.id == id }.flatMap { seen[$0.key]?.rssi } }
    func isPeer(_ key: String) -> Bool { channels.contains { $0.key == key && $0.card != nil } }

    /// The first call makes the system ask for the Bluetooth permission.
    func start() {
        guard !running else { return }
        running = true
        if central == nil {
            central = CBCentralManager(delegate: self, queue: queue, options: [CBCentralManagerOptionShowPowerAlertKey: false])
            host = CBPeripheralManager(delegate: self, queue: queue, options: [CBPeripheralManagerOptionShowPowerAlertKey: false])
        } else { openHost(); scan() }
        let t = DispatchSource.makeTimerSource(queue: queue)
        t.schedule(deadline: .now() + 3, repeating: 3)
        t.setEventHandler { [weak self] in self?.sweep() }
        t.resume()
        sweeper = t
    }

    func stop() {
        guard running else { return }
        running = false
        sweeper?.cancel(); sweeper = nil
        if central?.state == .poweredOn { central?.stopScan() }
        reset()
        if host?.state == .poweredOn { host?.stopAdvertising(); host?.removeAllServices() }
        changed(false)
    }

    private func reset() {
        channels.forEach { $0.drop() }
        seen = [:]; firstSeen = [:]; apps = [:]; tokens = [:]
    }

    /// Radar visible: scan every device. Otherwise only this app, using less power.
    func setWide(_ on: Bool) { if wide != on { wide = on; scan() } }

    private func scan() {
        guard running, let central, central.state == .poweredOn else { return }
        central.scanForPeripherals(withServices: wide ? nil : [Self.service], options: [CBCentralManagerScanOptionAllowDuplicatesKey: wide])
    }

    private func openHost() {
        guard running, let host, host.state == .poweredOn else { return }
        host.removeAllServices()
        let t = CBMutableCharacteristic(type: Self.tx, properties: [.indicate], value: nil, permissions: [.readable])
        let r = CBMutableCharacteristic(type: Self.rx, properties: [.write], value: nil, permissions: [.writeable])
        let s = CBMutableService(type: Self.service, primary: true)
        s.characteristics = [r, t]
        host.add(s)
        txChar = t
        // No name or identity is broadcast. The apps exchange them after connecting.
        host.stopAdvertising()
        host.startAdvertising([CBAdvertisementDataServiceUUIDsKey: [Self.service]])
    }

    private func sweep() {
        let old = Date().addingTimeInterval(-20)
        let connected = Set(channels.map(\.key))
        // With the radar closed the system reports a phone once, so do not expect to see it again
        if wide { seen = seen.filter { $0.value.at > old || connected.contains($0.key) } }
        apps = apps.filter { k, _ in (seen[k]?.at ?? .distantPast) > Date().addingTimeInterval(-600) }
        firstSeen = firstSeen.filter { apps[$0.key] != nil }
        for (k, p) in apps { consider(k, p) }
        changed(false)
    }

    private func consider(_ key: String, _ p: CBPeripheral) {
        guard running, central?.state == .poweredOn, !channels.contains(where: { $0.key == key }),
              channels.filter({ $0.peripheral != nil }).count < Self.maxOut, channels.count < Self.maxAll, (retryAt[key] ?? .distantPast) < Date() else { return }
        let first = firstSeen[key] ?? Date()
        firstSeen[key] = first
        // Android connects at once to a phone without a token, such as this one. Two iPhones both try, and one link stays.
        if tokens[p.identifier] != nil && Date().timeIntervalSince(first) < 20 { return }
        let c = Channel(self, key: key, peripheral: p, central: nil)
        channels.append(c)
        central?.connect(p)
        c.guardHandshake()
    }

    fileprivate func authenticated(_ c: Channel, _ card: Card) {
        failures[c.key] = nil
        // Two links to one person: keep the one started by the smaller identity, a rule both sides reach
        let same = channels.filter { $0.card?.id == card.id }
        if same.count > 1 {
            let meFirst = engine.me.id < card.id
            let keep = same.last { ($0.peripheral != nil) == meFirst } ?? same.last!
            same.filter { $0 !== keep }.forEach { $0.drop(); retryAt[$0.key] = Date().addingTimeInterval(600) }
        }
        changed(true)
    }

    // MARK: Channel

    fileprivate final class Channel: NSObject {
        unowned let mesh: BleMesh
        let key: String
        let peripheral: CBPeripheral?
        let central: CBCentral?
        var card: Card?
        var rx: CBCharacteristic?
        private(set) var session: PeerSession!
        private let inbox = Reassembler()
        private var out: [(Data, ((Bool) -> Void)?)] = []
        private var busy = false, up = true, open = false

        init(_ mesh: BleMesh, key: String, peripheral: CBPeripheral?, central: CBCentral?) {
            self.mesh = mesh; self.key = key; self.peripheral = peripheral; self.central = central
            super.init()
            peripheral?.delegate = mesh
            session = PeerSession(mesh.engine, label: Node.ble, hosting: central != nil, host: .init(
                myCard: mesh.card, now: mesh.now,
                send: { [weak self] f, done in if let self { self.enqueue(f, done) } else { done(false) } },
                ready: { [weak self] c in
                    guard let self else { return }
                    self.card = c
                    self.renew()
                    self.mesh.authenticated(self, c)
                },
                close: { [weak self] in self?.drop() }, allowServer: mesh.mayJoin))
        }

        /// Whoever does not finish the handshake within 30 seconds is cut off.
        func guardHandshake() { mesh.queue.asyncAfter(deadline: .now() + 30) { [weak self] in if let self, self.card == nil { self.drop() } } }
        private func renew() {
            mesh.queue.asyncAfter(deadline: .now() + 1800) { [weak self] in if let self, self.up { self.session.renewGrant(); self.renew() } }
        }

        func begin() { if !open && up { open = true; session.start() } }
        func input(_ d: Data) { if up, let f = inbox.accept(d) { session.onFrame(f) } }

        /// What fits in one plain write. For writes with a response the system reports 512 and splits them itself,
        /// which the other apps refuse, so the size for writes without a response is used: MTU minus 3.
        private var chunk: Int { min(peripheral?.maximumWriteValueLength(for: .withoutResponse) ?? central?.maximumUpdateValueLength ?? 20, 512) }

        private func enqueue(_ f: Data, _ done: @escaping (Bool) -> Void) {
            guard up, out.count <= 4000 else { return done(false) }
            let parts = Fragmenter.split(f, chunk)
            guard !parts.isEmpty else { return done(false) }
            for (i, p) in parts.enumerated() { out.append((p, i == parts.count - 1 ? done : nil)) }
            next()
        }

        func next() {
            while up, !busy, let (p, done) = out.first {
                if let peripheral {
                    guard let rx, peripheral.state == .connected else { return drop() }
                    busy = true
                    peripheral.writeValue(p, for: rx, type: .withResponse)
                } else {
                    // The system queues indications and does not report each confirmation. False means wait for room.
                    guard let host = mesh.host, let tx = mesh.txChar, let central, host.updateValue(p, for: tx, onSubscribedCentrals: [central]) else { return }
                    out.removeFirst()
                    done?(true)
                }
            }
        }

        /// The answer to a write.
        func sent(_ ok: Bool) {
            guard busy else { return }
            busy = false
            guard ok else { return drop() }
            let done = out.removeFirst().1
            done?(true)
            next()
        }

        func drop() {
            guard up else { return }
            up = false
            mesh.channels.removeAll { $0 === self }
            session.stop()
            if let peripheral, mesh.central?.state == .poweredOn { mesh.central?.cancelPeripheralConnection(peripheral) }
            let waiting = out; out = []
            waiting.forEach { $0.1?(false) }
            let n = (mesh.failures[key] ?? 0) + 1
            mesh.failures[key] = n
            mesh.retryAt[key] = Date().addingTimeInterval(5 * pow(2, Double(min(n - 1, 6))))
            if mesh.retryAt.count > 500 { mesh.retryAt = [:]; mesh.failures = [:] }
            mesh.changed(false)
        }
    }

    private func channel(_ p: CBPeripheral) -> Channel? { channels.first { $0.peripheral === p || $0.peripheral?.identifier == p.identifier } }
    private func channel(_ c: CBCentral) -> Channel? { channels.first { $0.central?.identifier == c.identifier } }
}

// MARK: Connecting side

extension BleMesh: CBCentralManagerDelegate, CBPeripheralDelegate {
    func centralManagerDidUpdateState(_ c: CBCentralManager) {
        if c.state == .poweredOn { scan() } else { reset() }
        changed(false)
    }

    func centralManager(_ c: CBCentralManager, didDiscover p: CBPeripheral, advertisementData ad: [String: Any], rssi: NSNumber) {
        guard running else { return }
        let uuids = (ad[CBAdvertisementDataServiceUUIDsKey] as? [CBUUID] ?? []) + (ad[CBAdvertisementDataOverflowServiceUUIDsKey] as? [CBUUID] ?? [])
        if let t = (ad[CBAdvertisementDataServiceDataKey] as? [CBUUID: Data])?[Self.service], t.count == 8 { tokens[p.identifier] = Bytes.hex(t) }
        let key = tokens[p.identifier] ?? p.identifier.uuidString
        let isApp = uuids.contains(Self.service) || tokens[p.identifier] != nil || seen[key]?.isApp == true
        // 127 means the strength is unknown. A moving average keeps the blip from jumping.
        let r = rssi.intValue == 127 ? seen[key]?.rssi ?? -90 : rssi.intValue
        let name = (ad[CBAdvertisementDataLocalNameKey] as? String).map { String($0.prefix(40)) } ?? seen[key]?.name
        seen[key] = Seen(key: key, name: name, rssi: seen[key].map { ($0.rssi * 3 + r) / 4 } ?? r, isApp: isApp, at: Date())
        if isApp { apps[key] = p; consider(key, p) }
    }

    func centralManager(_ c: CBCentralManager, didConnect p: CBPeripheral) { p.discoverServices([Self.service]) }
    func centralManager(_ c: CBCentralManager, didFailToConnect p: CBPeripheral, error: Error?) { channel(p)?.drop() }
    func centralManager(_ c: CBCentralManager, didDisconnectPeripheral p: CBPeripheral, error: Error?) { channel(p)?.drop() }

    func peripheral(_ p: CBPeripheral, didDiscoverServices error: Error?) {
        guard let s = p.services?.first(where: { $0.uuid == Self.service }) else { channel(p)?.drop(); return }
        p.discoverCharacteristics([Self.rx, Self.tx], for: s)
    }
    func peripheral(_ p: CBPeripheral, didDiscoverCharacteristicsFor s: CBService, error: Error?) {
        guard let c = channel(p) else { return }
        guard let rx = s.characteristics?.first(where: { $0.uuid == Self.rx }), let tx = s.characteristics?.first(where: { $0.uuid == Self.tx }) else { return c.drop() }
        c.rx = rx
        p.setNotifyValue(true, for: tx)
    }
    func peripheral(_ p: CBPeripheral, didUpdateNotificationStateFor c: CBCharacteristic, error: Error?) {
        if error == nil && c.isNotifying { channel(p)?.begin() } else { channel(p)?.drop() }
    }
    func peripheral(_ p: CBPeripheral, didModifyServices invalidated: [CBService]) {
        if invalidated.contains(where: { $0.uuid == Self.service }) { channel(p)?.drop() }
    }
    func peripheral(_ p: CBPeripheral, didWriteValueFor c: CBCharacteristic, error: Error?) { channel(p)?.sent(error == nil) }
    func peripheral(_ p: CBPeripheral, didUpdateValueFor c: CBCharacteristic, error: Error?) {
        if error == nil, let v = c.value { channel(p)?.input(v) }
    }
}

// MARK: Hosting side

extension BleMesh: CBPeripheralManagerDelegate {
    func peripheralManagerDidUpdateState(_ h: CBPeripheralManager) {
        if h.state == .poweredOn { openHost() } else { channels.filter { $0.central != nil }.forEach { $0.drop() } }
        changed(false)
    }
    func peripheralManager(_ h: CBPeripheralManager, central: CBCentral, didSubscribeTo ch: CBCharacteristic) {
        guard running, channel(central) == nil, channels.count < Self.maxAll else { return }
        let c = Channel(self, key: "in:\(central.identifier)", peripheral: nil, central: central)
        channels.append(c)
        c.guardHandshake()
        c.begin()
    }
    func peripheralManager(_ h: CBPeripheralManager, central: CBCentral, didUnsubscribeFrom ch: CBCharacteristic) { channel(central)?.drop() }
    func peripheralManager(_ h: CBPeripheralManager, didReceiveWrite all: [CBATTRequest]) {
        guard let first = all.first else { return }
        // An app cannot hang up on a connected phone, so refusing its write is how it learns that the link is over
        guard let c = channel(first.central), all.allSatisfy({ $0.characteristic.uuid == Self.rx && $0.offset == 0 }) else { return h.respond(to: first, withResult: .unlikelyError) }
        h.respond(to: first, withResult: .success)
        all.forEach { if let v = $0.value { c.input(v) } }
    }
    func peripheralManagerIsReady(toUpdateSubscribers h: CBPeripheralManager) { channels.filter { $0.central != nil }.forEach { $0.next() } }
}
