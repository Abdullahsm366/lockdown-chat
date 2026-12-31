import LockdownCore
import MetricKit
import SwiftUI

extension Node {
    /// `iPhone12,1` names a model, never one phone. The name that its owner gave it is not asked for.
    static let model: String = {
        var u = utsname()
        uname(&u)
        return withUnsafeBytes(of: &u.machine) { String(decoding: $0.prefix { $0 != 0 }, as: UTF8.self) }
    }()
    static let made: Report.Made = {
        let i = Bundle.main.infoDictionary, v = ProcessInfo.processInfo.operatingSystemVersion
        return .init(ver: i?["CFBundleShortVersionString"] as? String ?? "", build: i?["CFBundleVersion"] as? String ?? "", os: "iOS \(v.majorVersion).\(v.minorVersion)" + (v.patchVersion > 0 ? ".\(v.patchVersion)" : ""))
    }()
    static let phone: Report.Phone = {
        #if arch(arm64)
        .init(made, model: model, arch: "arm64")
        #else
        .init(made, model: model, arch: "x64")
        #endif
    }()
}

/// What the system noticed about crashes and hangs of this app. It tells at the next start, if it tells at all:
/// Apple promises nothing for apps from outside its store, so the journal has a sign of its own too.
final class Crashes: NSObject, MXMetricManagerSubscriber {
    static let shared = Crashes()
    func start() { MXMetricManager.shared.add(self) }

    func didReceive(_ payloads: [MXDiagnosticPayload]) {
        var all: [Entry] = []
        for p in payloads {
            let day = min(Fault.day(p.timeStampEnd), Fault.day())
            // Only these fields. The others can hold texts, addresses in memory, the region of the phone or who signed the app.
            for c in p.crashDiagnostics ?? [] {
                all.append(.init(.crash(exception: c.exceptionType?.intValue, code: c.exceptionCode?.intValue, signal: c.signal?.intValue, tree: c.callStackTree.jsonRepresentation(), day: day), made(c)))
            }
            for h in p.hangDiagnostics ?? [] {
                all.append(.init(.hang(seconds: h.hangDuration.converted(to: .seconds).value, tree: h.callStackTree.jsonRepresentation(), day: day), made(h)))
            }
        }
        if !all.isEmpty { Journal.shared?.noticed(all) }
    }
    /// The version that crashed, which can be older than this one. Of the system's text only the number counts.
    private func made(_ d: MXDiagnostic) -> Report.Made {
        let os = d.metaData.osVersion.firstMatch(of: #/[0-9]{1,3}(\.[0-9]{1,3}){1,2}/#).map { "iOS \($0.0)" }
        return .init(ver: d.applicationVersion, build: d.metaData.applicationBuildVersion, os: os ?? "iOS")
    }
}

/// What the screens show about reports.
struct ReportState: Equatable {
    var mode = ReportMode.ask, site = true, autoName: String?
    /// The home computer that takes reports now. Without one, `old` says that it needs an update.
    var server: ReportServer?, old = false
    var waiting: [WaitingReport] = [], sent: [SentReport] = [], draft: String?
    /// The app closed by itself, and nobody answered yet.
    var asks = false
}

/// One quiet line above the pages. A call or a request for help is more important.
struct ProblemBar: View {
    @Environment(AppModel.self) private var m
    private var busy: Bool {
        let s = m.state
        return s.call != nil || s.ended != nil || !s.myOpenHelp.isEmpty || m.covered || m.path.contains { switch $0 { case .helpPick, .helpForm, .help, .report: true; default: false } }
    }
    var body: some View {
        let r = m.state.reports
        if !busy {
            if r.asks && r.mode == .ask { line("rep_closed", "rep_see", "problemSee") { Journal.shared?.told() }.onAppear { Journal.shared?.shown() } }
            else if r.draft != nil, let s = r.server { line("rep_draft_now", "rep_see", "draftSee", s.name) { m.node.dropDraft() } }
        }
    }
    private func line(_ text: String, _ button: String, _ id: String, _ name: String? = nil, _ close: @escaping () -> Void) -> some View {
        HStack(spacing: 8) {
            Text(name.map { tr(text, $0) } ?? tr(text)).font(.label).frame(maxWidth: .infinity, alignment: .leading)
            Button(tr(button)) { m.path.append(.report) }.font(.strong).frame(minHeight: 44).accessibilityIdentifier(id)
            Button(action: close) { Image(systemName: "xmark").frame(width: 44, height: 44) }.accessibilityLabel(tr("close")).accessibilityIdentifier("problemClose")
        }.buttonStyle(.plain).foregroundStyle(Color(.ink)).padding(.leading, 16).padding(.trailing, 4).background { Color(.surfaceRaised).ignoresSafeArea(edges: .top) }
    }
}

/// What a report holds, and where it goes. The same words wherever the person decides.
private struct ReportWords: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        let r = m.state.reports
        Text(tr("rep_what")).font(.text)
        Switcher(title: tr("rep_site"), sub: tr(r.server?.site == false ? "rep_site_not" : "rep_site_b"), on: Binding(get: { r.site }, set: { m.node.setReportSite($0) })).accessibilityIdentifier("reportSite")
    }
}

struct ProblemsView: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        let r = m.state.reports
        SubPage(title: tr("reports")) {
            Button(tr("rep_button")) { m.path.append(.report) }.buttonStyle(PrimaryButton()).accessibilityIdentifier("reportNow")
            ReportWords()
            Text(tr("rep_choice")).font(.heading).padding(.top, 10)
            choice(.ask, "rep_ask", tr("rep_ask_b")) { m.node.reportsAsk() }
            choice(.auto, "rep_auto", r.autoName.map { tr("rep_auto_to", $0) } ?? r.server.map { tr("rep_auto_b", $0.name) } ?? tr(r.old ? "rep_old" : "rep_auto_none")) { if let s = r.server { m.node.reportsAuto(s) } }
                .disabled(r.mode != .auto && r.server == nil)
            choice(.off, "rep_off", tr("rep_off_b")) { m.node.reportsNever() }
            if let s = r.server, r.mode == .auto, r.autoName != s.name { Button(tr("rep_auto_here", s.name)) { m.node.reportsAuto(s) }.buttonStyle(QuietButton()) }
            if !r.waiting.isEmpty {
                Text(tr("rep_waiting")).font(.heading).padding(.top, 10)
                ForEach(Array(r.waiting.enumerated()), id: \.offset) { _, w in
                    VStack(alignment: .leading, spacing: 2) { Text(tr("rep_waits_for", w.server)).font(.text); if w.later { Text(tr("rep_later")).font(.second).foregroundStyle(Color(.inkSoft)) } }
                }
                Button(tr("rep_waiting_delete")) { m.node.clearReports() }.buttonStyle(QuietButton(color: Color(.danger))).accessibilityIdentifier("reportsClear")
            }
            if !r.sent.isEmpty {
                Text(tr("rep_sent")).font(.heading).padding(.top, 10)
                Text(tr("rep_sent_b")).font(.second).foregroundStyle(Color(.inkSoft))
                ForEach(r.sent.reversed()) { x in
                    VStack(alignment: .leading, spacing: 2) {
                        Text(verbatim: "\(x.day)  \u{2068}\(x.server)\u{2069}").font(.strong)
                        if x.refused { Text(tr("rep_not")).font(.second) }
                        Text(verbatim: x.id).font(.system(.footnote, design: .monospaced)).textSelection(.enabled).environment(\.layoutDirection, .leftToRight)
                    }
                }
            }
        }
    }
    private func choice(_ mode: ReportMode, _ title: String, _ sub: String, _ go: @escaping () -> Void) -> some View {
        let on = m.state.reports.mode == mode
        return Button(action: go) {
            HStack(spacing: 12) {
                Image(systemName: on ? "largecircle.fill.circle" : "circle").foregroundStyle(Color(.accent)).accessibilityHidden(true)
                VStack(alignment: .leading, spacing: 4) { Text(tr(title)).font(.strong); Text(sub).font(.second).foregroundStyle(Color(.inkSoft)) }.multilineTextAlignment(.leading).frame(maxWidth: .infinity, alignment: .leading)
            }.padding(16).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12)).contentShape(.rect)
        }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : []).accessibilityIdentifier("reports.\(mode.rawValue)")
    }
}

/// Shows exactly what will be sent, before it is sent.
struct ReportView: View {
    @Environment(AppModel.self) private var m
    @State private var entries = Journal.shared?.entries ?? []
    @State private var id = Report.newId()
    @State private var note = ""
    @State private var done: String?
    /// The server that the person was shown. If another one is connected meanwhile, the button names that one.
    private var server: ReportServer? { m.state.reports.server }

    var body: some View {
        let r = m.state.reports, report = Report(Node.phone, entries, note: note, id: id)
        SubPage(title: tr("rep_button")) {
            if let done { Text(done).font(.title22).accessibilityIdentifier("reportDone"); Text(tr("rep_sent_number", id)).font(.second).textSelection(.enabled) } else {
                Text(server.map { tr("rep_goes", $0.name) } ?? tr(r.old ? "rep_old" : "rep_none")).font(.strong).accessibilityIdentifier("reportServer")
                ReportWords()
                Text(tr("rep_note")).font(.strong).padding(.top, 6)
                TextField(tr("rep_note_hint"), text: $note, axis: .vertical).lineLimit(3...8).modifier(Field()).accessibilityIdentifier("reportNote")
                    .onChange(of: note) { _, n in let t = Report.noted(n); if t != n { note = t } }
                Text(tr("rep_note_hint")).font(.second).foregroundStyle(Color(.inkSoft))
                Text(tr("rep_exact")).font(.strong).padding(.top, 6)
                Text(verbatim: report?.text ?? "").font(.system(.footnote, design: .monospaced)).textSelection(.enabled).padding(14).frame(maxWidth: .infinity, alignment: .leading)
                    .background(Color(.surfaceRaised), in: .rect(cornerRadius: 12)).environment(\.layoutDirection, .leftToRight).accessibilityIdentifier("reportText")
                if let server, let report {
                    Button(tr("rep_send_to", server.name)) { m.node.send(report, report.taken(entries), to: server); done = tr("rep_on_way", server.name) }.buttonStyle(PrimaryButton()).accessibilityIdentifier("reportSend")
                } else { Button(tr("rep_draft")) { m.node.keepDraft(note); done = nil; m.path.removeLast() }.buttonStyle(PrimaryButton()).accessibilityIdentifier("reportDraft") }
                Button(tr("rep_delete")) { Journal.shared?.take(entries); m.node.dropDraft(); m.path.removeLast() }.buttonStyle(QuietButton(color: Color(.danger))).accessibilityIdentifier("reportDelete")
            }
        }
        .onAppear { if note.isEmpty { note = r.draft ?? "" }; Journal.shared?.told() }
        .onChange(of: r.sent) { _, all in if let x = all.first(where: { $0.id == id }) { done = tr(x.refused ? "rep_refused" : "rep_arrived", x.server) } }
    }
}
