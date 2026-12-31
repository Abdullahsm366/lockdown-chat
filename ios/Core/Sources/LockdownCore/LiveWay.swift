import Foundation

/// Which way the live traffic of a call or push-to-talk goes: straight to the other phone, or over the server.
/// Signals and reports go every way that is open. Repeats are harmless, and reports show which way works.
public final class LiveWay {
    private let lan: PhoneLan, server: () -> ServerClient?, online: (String) -> Bool, now: () -> Double
    /// Until when the server is used for this person although there is a direct link.
    private var away: [String: Double] = [:]

    public init(_ lan: PhoneLan, server: @escaping () -> ServerClient?, online: @escaping (String) -> Bool, now: @escaping () -> Double = { ProcessInfo.processInfo.systemUptime }) {
        self.lan = lan; self.server = server; self.online = online; self.now = now
    }

    public func isDirect(_ to: String) -> Bool { lan.canLive(to) && !overServer(to) }

    private func overServer(_ to: String) -> Bool {
        guard server() != nil else { return false }
        guard lan.canLive(to) else { return true }
        return Self.prefersServer(silence: lan.silence(to), online: online(to), until: &away[to], now())
    }
    /// After three seconds without a word from the other side, for at least ten.
    static func prefersServer(silence: Double, online: Bool, until: inout Double?, _ now: Double) -> Bool {
        guard online else { return false }
        if silence > 3 { until = now + 10 }
        return until.map { $0 > now } ?? false
    }

    public func send(_ to: String, _ priority: Int, _ data: Data) -> Bool {
        if priority == 0 || data.first == Live.report {
            let near = lan.live(to, priority, data), far = server()?.live(to, priority, data) ?? false
            return near || far
        }
        return overServer(to) ? server()?.live(to, priority, data) ?? false : lan.live(to, priority, data)
    }
    public func videoBacklog(_ to: String) -> Int64 { overServer(to) ? server()?.videoBacklog ?? 0 : lan.videoBacklog(to) }
}
