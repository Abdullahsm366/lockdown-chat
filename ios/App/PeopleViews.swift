import LockdownCore
import SwiftUI

/// People who wrote for the first time. Nothing of theirs is fetched, played or shown as a picture before the answer.
struct RequestsView: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        let all = m.state.requests
        SubPage(title: tr("requests")) {
            Text(tr("requests_note")).font(.second).foregroundStyle(Color(.inkSoft))
            if m.state.dropped > 0 { Notice(title: tr("requests_full", String(m.state.dropped)), text: "").clipShape(.rect(cornerRadius: 12)) }
            if all.isEmpty { Text(tr("requests_none")).font(.text) }
            ForEach(all) { r in
                VStack(alignment: .leading, spacing: 10) {
                    Text(r.name ?? tr("unknown_person")).font(.heading)
                    Text(verbatim: "\u{2066}\(r.id.prefix(8))\u{2069}").font(.system(.footnote, design: .monospaced)).foregroundStyle(Color(.inkSoft))
                    // Anyone can take the name of someone I know
                    if let n = r.name, m.state.chats.contains(where: { $0.id != r.id && $0.name?.compare(n, options: [.caseInsensitive, .diacriticInsensitive, .widthInsensitive]) == .orderedSame }) { Text(tr("same_name", n)).font(.strong).foregroundStyle(Color(.danger)) }
                    ForEach(r.messages) { x in Text(verbatim: words(x)).font(.text).lineLimit(8).frame(maxWidth: .infinity, alignment: .leading) }
                    if r.messages.count >= Store.requestEach { Text(tr("request_limit", String(Store.requestEach))).font(.small).foregroundStyle(Color(.inkSoft)) }
                    Button(tr("accept")) { m.node.accept(r.id); m.path = [.chat(r.id)] }.buttonStyle(PrimaryButton()).accessibilityIdentifier("acceptRequest")
                    HStack(spacing: 12) {
                        Button(tr("refuse")) { m.node.refuse(r.id) }.buttonStyle(QuietButton())
                        Button(tr("block")) { m.node.setBlocked(r.id, true) }.buttonStyle(QuietButton(color: Color(.danger)))
                    }
                }.padding(16).background(Color(.surfaceRaised), in: .rect(cornerRadius: 16))
            }
        }.onDisappear { m.node.forgetDropped() }
    }
    /// The kind and size of anything but text.
    private func words(_ x: Message) -> String { x.file.map { "\(shownText(x)) · \(sizeOf($0.size))" } ?? shownText(x) }
}

/// Everyone I refused or blocked.
struct HiddenView: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        let s = m.state, blocked = s.blocked.sorted { (s.names[$0] ?? "", $0) < (s.names[$1] ?? "", $1) }
        let refused = s.refused.subtracting(s.blocked).sorted { (s.names[$0] ?? "", $0) < (s.names[$1] ?? "", $1) }
        SubPage(title: tr("hidden_people")) {
            Text(tr("hidden_note")).font(.second).foregroundStyle(Color(.inkSoft))
            if blocked.isEmpty && refused.isEmpty { Text(tr("hidden_none")).font(.text) }
            ForEach(blocked, id: \.self) { id in row(id, "is_blocked", "unblock") { m.node.setBlocked(id, false) } }
            ForEach(refused, id: \.self) { id in row(id, "is_refused", "allow_again") { m.node.forgive(id) } }
        }
    }
    private func row(_ id: String, _ state: String, _ button: String, _ go: @escaping () -> Void) -> some View {
        Line(title: m.state.names[id] ?? tr("unknown_person"), sub: "\(tr(state)) · \u{2066}\(id.prefix(8))\u{2069}") { Initial(name: m.state.names[id], size: 44) } trail: { Button(tr(button), action: go).font(.strong).frame(minHeight: 44) }.padding(.horizontal, -20)
    }
}

/// Calls made, answered and missed. Kept on this phone only.
struct CallsView: View {
    @Environment(AppModel.self) private var m
    @State private var all: [CallRow] = []
    @State private var sure = false
    var body: some View {
        SubPage(title: tr("calls")) {
            Text(tr("calls_note")).font(.second).foregroundStyle(Color(.inkSoft))
            if all.isEmpty { Text(tr("calls_none")).font(.text) }
            ForEach(all) { c in
                HStack(spacing: 0) {
                    Button { m.path.append(.chat(c.peer)) } label: {
                        Line(title: m.state.names[c.peer] ?? tr("unknown_person"), sub: sub(c)) {
                            Image(systemName: c.outgoing ? "phone.arrow.up.right" : c.result == .missed ? "phone.down" : "phone.arrow.down.left").foregroundStyle(Color(c.result == .missed ? .danger : .accent)).frame(width: 44, height: 44).accessibilityHidden(true)
                        } trail: {}
                    }.buttonStyle(.plain)
                    Button { m.node.deleteCall(c.id) } label: { Image(systemName: "xmark").foregroundStyle(Color(.inkSoft)).frame(width: 44, height: 44) }.buttonStyle(.plain).accessibilityLabel(tr("delete"))
                }.padding(.horizontal, -20)
            }
            if !all.isEmpty { Button(tr(sure ? "delete_sure" : "calls_clear")) { if sure { m.node.deleteCall(nil); sure = false } else { sure = true } }.buttonStyle(QuietButton(color: Color(.danger))) }
        }.task(id: m.state.revision) { all = await m.node.read({ $0.callLog() }, fallback: all) }
    }
    private func sub(_ c: CallRow) -> String {
        let when = Date(timeIntervalSince1970: Double(c.time) / 1000).formatted(date: .abbreviated, time: .shortened)
        let what = tr("log_\(c.outgoing ? "out" : "in")_\(c.result.rawValue)")
        return [what, c.result == .answered ? minutes(c.seconds * 1000) : nil, when].compactMap { $0 }.joined(separator: " · ")
    }
}

/// What a server that keeps a record writes down, and who sees it.
struct RecordText: View {
    let server: String, days: Int
    var body: some View {
        Text(verbatim: "\u{2068}\(server)\u{2069}").font(.heading)
        Text(tr("record_who", String(days))).font(.text)
        ForEach(["record_calls", "record_phone", "record_not", "record_near"], id: \.self) { k in Text(tr(k)).font(.text) }
    }
}

/// Asked before joining such a server, and again when its record grows.
struct RecordView: View {
    @Environment(AppModel.self) private var m
    let ask: RecordAsk
    var body: some View {
        Sheet(title: tr("record_title")) {
            RecordText(server: ask.server, days: ask.rule.days)
            Button(tr("record_yes")) { m.node.answerRecord(true) }.buttonStyle(PrimaryButton()).padding(.top, 12)
            Button(tr("record_no")) { m.node.answerRecord(false) }.buttonStyle(QuietButton())
        }.interactiveDismissDisabled()
    }
}

/// Stays while connected to a server that records.
struct RecordBar: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        Button { m.path.append(.recorded) } label: {
            Label(tr("recorded"), systemImage: "record.circle").font(.label).foregroundStyle(Tint.warnText).frame(maxWidth: .infinity, minHeight: 44).background { Tint.warnBg.ignoresSafeArea(edges: .top) }
        }.buttonStyle(.plain).accessibilityIdentifier("recorded")
    }
}
