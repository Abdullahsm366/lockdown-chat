import Foundation
import LockdownCore
import Network

/// The local network, even without internet, and server discovery on it. All state lives on `queue`.
final class Lan {
    private let queue: DispatchQueue
    private let changed: (_ networkChanged: Bool) -> Void
    private var monitor: NWPathMonitor?
    private var browser: NWBrowser?
    private var resolving: [NWEndpoint: NWConnection] = [:]
    private var ids: [NWEndpoint: String] = [:]
    private var lastPath: NWPath?
    private(set) var connected = false
    /// The person refused the Local Network permission.
    private(set) var denied = false
    private(set) var found: [String: ServerInfo] = [:]

    init(_ queue: DispatchQueue, changed: @escaping (Bool) -> Void) { self.queue = queue; self.changed = changed }

    func start() {
        guard monitor == nil else { return }
        // Anything but mobile data: a server is only ever on a local network
        let m = NWPathMonitor(prohibitedInterfaceTypes: [.cellular])
        m.pathUpdateHandler = { [weak self, weak m] p in
            // A change that waited while the search was stopped starts nothing
            guard let self, let m, self.monitor === m, p != self.lastPath else { return }
            self.lastPath = p
            self.connected = p.status == .satisfied
            self.forget()
            if self.connected { self.browse() }
            self.changed(true)
        }
        monitor = m
        m.start(queue: queue)
    }

    func stop() {
        monitor?.cancel(); monitor = nil
        lastPath = nil; connected = false; denied = false
        forget()
    }

    /// Searches again, for example after the phone woke up or the permission changed.
    func refresh() { if monitor != nil, connected { forget(); browse() } }

    private func forget() {
        browser?.cancel(); browser = nil
        resolving.values.forEach { $0.cancel() }; resolving = [:]
        found = [:]; ids = [:]
    }

    private func browse() {
        let b = NWBrowser(for: .bonjourWithTXTRecord(type: "_lockdownchat._tcp", domain: nil), using: .tcp)
        b.stateUpdateHandler = { [weak self, weak b] s in
            guard let self, self.browser === b else { return }
            switch s {
            case .ready: if self.denied { self.denied = false; self.changed(false) }
            case .waiting(let e), .failed(let e):
                // -65570 is the system's "policy denied"
                if case .dns(let code) = e, code == -65570, !self.denied { self.denied = true; self.changed(false) } else if case .failed = s, !self.denied { fault("lan.browse", e) }
            default: break
            }
        }
        b.browseResultsChangedHandler = { [weak self, weak b] all, _ in
            guard let self, self.browser === b else { return }
            let here = Set(all.map(\.endpoint))
            var lost = false
            for (e, id) in self.ids where !here.contains(e) { self.ids[e] = nil; self.found[id] = nil; lost = true }
            all.filter { self.ids[$0.endpoint] == nil }.forEach(self.resolve)
            if lost { self.changed(false) }
        }
        browser = b
        b.start(queue: queue)
    }

    /// Bonjour gives a name, and the WebSocket address needs a number, so a short connection finds it.
    private func resolve(_ r: NWBrowser.Result) {
        guard resolving[r.endpoint] == nil, case .bonjour(let txt) = r.metadata, case .service(let name, _, _, _) = r.endpoint,
              let id = txt["id"], let fp = txt["fp"], id.count == 64, fp.count == 64 else { return }
        let p = NWParameters.tcp
        (p.defaultProtocolStack.internetProtocol as? NWProtocolIP.Options)?.version = .v4
        p.prohibitedInterfaceTypes = [.cellular]
        let c = NWConnection(to: r.endpoint, using: p)
        resolving[r.endpoint] = c
        let done = { [weak self] in c.stateUpdateHandler = nil; c.cancel(); self?.resolving[r.endpoint] = nil }
        c.stateUpdateHandler = { [weak self] s in
            switch s {
            case .ready:
                if case .hostPort(let host, let port)? = c.currentPath?.remoteEndpoint {
                    let h = String("\(host)".split(separator: "%")[0])
                    self?.ids[r.endpoint] = id
                    self?.found[id] = ServerInfo(host: h, port: Int(port.rawValue), id: id, fp: fp, name: String(name.prefix(60)))
                }
                done(); self?.changed(false)
            case .failed, .cancelled: done()
            default: break
            }
        }
        c.start(queue: queue)
        queue.asyncAfter(deadline: .now() + 10) { [weak self] in if self?.resolving[r.endpoint] === c { done() } }
    }
}
