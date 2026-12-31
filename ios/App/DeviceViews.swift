import CoreImage.CIFilterBuiltins
import LocalAuthentication
import LockdownCore
import SwiftUI

/// Asks for the app's own lock, or without one for the lock of the phone, before something that opens the whole account.
struct Sure<Content: View>: View {
    @Environment(AppModel.self) private var m
    @State private var ok = false
    @State private var refused = false
    @ViewBuilder let content: Content
    var body: some View {
        if ok { content } else if m.lock.isOn {
            VStack(alignment: .leading, spacing: 12) { Text(tr("sure_lock")).font(.text); Prove { ok = true } }
        } else {
            VStack(alignment: .leading, spacing: 12) {
                Text(tr("sure_phone")).font(.text)
                if refused { Button(tr("again")) { Task { await ask() } }.buttonStyle(PrimaryButton()).accessibilityIdentifier("sureAgain") }
            }.task { await ask() }
        }
    }
    private func ask() async {
        let c = LAContext()
        // A phone without a passcode has nothing to ask for
        guard c.canEvaluatePolicy(.deviceOwnerAuthentication, error: nil) else { ok = true; return }
        ok = (try? await c.evaluatePolicy(.deviceOwnerAuthentication, localizedReason: tr("sure_reason"))) == true
        refused = !ok
    }
}

/// A warning inside a page.
struct Warning: View {
    let text: String
    var body: some View { Text(text).font(.strong).foregroundStyle(Tint.warnText).padding(14).frame(maxWidth: .infinity, alignment: .leading).background(Tint.warnBg, in: .rect(cornerRadius: 12)) }
}

private func day(_ ms: Int64) -> String { Date(timeIntervalSince1970: Double(ms) / 1000).formatted(date: .abbreviated, time: .shortened) }
private func called(_ name: String?, _ id: String) -> String { name.flatMap { $0.isEmpty ? nil : $0 } ?? tr("dev_noname", String(id.prefix(6))) }

/// The devices of the account.
struct DevicesView: View {
    @Environment(AppModel.self) private var m
    @State private var removing: Devices.Row?
    var body: some View {
        let s = m.state
        SubPage(title: tr("devices")) {
            Text(tr("dev_b")).font(.text)
            if s.untold { Warning(text: tr("dev_untold")) }
            ForEach(s.devices) { d in
                HStack(spacing: 12) {
                    Image(systemName: d.isThis ? "iphone" : "laptopcomputer.and.iphone").foregroundStyle(Color(.accent)).frame(width: 32).accessibilityHidden(true)
                    VStack(alignment: .leading, spacing: 2) {
                        Text(called(d.name ?? (d.isThis ? "iPhone" : nil), d.id)).font(.strong)
                        Text([d.isThis ? tr("dev_this") : nil, d.isFirst ? tr("dev_first") : nil, d.since.map { tr("dev_since", day($0)) }].compactMap { $0 }.joined(separator: " · ")).font(.second).foregroundStyle(Color(.inkSoft))
                    }.frame(maxWidth: .infinity, alignment: .leading)
                    if !s.isLinked, !d.isThis { Button(tr("delete")) { removing = d }.font(.strong).foregroundStyle(Color(.danger)).frame(minHeight: 44) }
                }.padding(14).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
            }
            if s.isLinked { Text(tr("dev_linked")).font(.text) } else {
                Button(tr("dev_add")) { m.path.append(.link(merge: false)) }.buttonStyle(PrimaryButton()).accessibilityIdentifier("devAdd")
                if s.merges.isEmpty { Button(tr("merge")) { m.path.append(.link(merge: true)) }.buttonStyle(QuietButton()).accessibilityIdentifier("merge") }
                Button(tr("recovery")) { m.path.append(.recovery) }.buttonStyle(QuietButton()).accessibilityIdentifier("recovery")
                Text(tr("dev_primary")).font(.second).foregroundStyle(Color(.inkSoft))
            }
            Text(tr("dev_seen")).font(.second).foregroundStyle(Color(.inkSoft))
        }
        .alert(tr("dev_remove", removing.map { called($0.name, $0.id) } ?? ""), isPresented: Binding(get: { removing != nil }, set: { if !$0 { removing = nil } }), presenting: removing) { d in
            Button(tr("cancel"), role: .cancel) {}
            Button(tr("delete"), role: .destructive) { m.node.removeDevice(d.id) }
        } message: { _ in Text(tr("dev_remove_b")) }
    }
}

/// Above every page: a new device, or two accounts that are about to become one.
struct DeviceBars: View {
    @Environment(AppModel.self) private var m
    @State private var stopping: MergeRow?
    var body: some View {
        VStack(spacing: 0) {
            ForEach(m.state.newDevices) { d in
                Notice(title: tr("dev_added", called(d.name, d.id)), text: tr("dev_added_b"), button: tr(d.canClose ? "dev_me" : "dev_see")) {
                    if d.canClose { m.node.closeDeviceNotice() } else if m.path.last != .devices { m.path.append(.devices) }
                }
            }
            ForEach(m.state.merges) { r in
                Notice(title: r.twice ? tr("merge_two") : tr(r.goes ? "merge_goes" : "merge_comes", r.name ?? tr("unknown_person"), day(r.at)), text: "", button: m.state.isLinked ? nil : tr("merge_stop")) { stopping = r }
            }
        }
        .alert(tr("merge_stop_ask"), isPresented: Binding(get: { stopping != nil }, set: { if !$0 { stopping = nil } }), presenting: stopping) { r in
            Button(tr("cancel"), role: .cancel) {}
            Button(tr("merge_stop"), role: .destructive) { m.node.stopMerge(r.from) }
        } message: { _ in Text(tr("merge_stop_b")) }
    }
}

/// This phone was removed from the account.
struct RemovedView: View {
    @Environment(AppModel.self) private var m
    @State private var asking = false
    var body: some View {
        Sheet(title: tr("e_removed")) {
            Text(tr("removed_b")).font(.text)
            Button(tr("erase")) { asking = true }.buttonStyle(PrimaryButton()).accessibilityIdentifier("erase")
        }.alert(tr("erase_ask"), isPresented: $asking) {
            Button(tr("cancel"), role: .cancel) {}
            Button(tr("erase_yes"), role: .destructive) { m.node.erase() }
        } message: { Text(tr("erase_b")) }
    }
}

struct RecoveryView: View {
    @Environment(AppModel.self) private var m
    @State private var code: String?
    var body: some View {
        SubPage(title: tr("recovery")) {
            Text(tr("rec_what")).font(.text)
            Warning(text: tr("rec_secret"))
            Sure {
                if let code {
                    Text(verbatim: code.split(separator: "-").enumerated().map { ($0.offset == 0 ? "" : $0.offset % 2 == 0 ? "\n" : "  ") + $0.element }.joined())
                        .font(.system(.title3, design: .monospaced)).privacySensitive().padding(16).frame(maxWidth: .infinity).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12)).environment(\.layoutDirection, .leftToRight).accessibilityIdentifier("recoveryCode")
                    Text(tr("rec_write")).font(.second).foregroundStyle(Color(.inkSoft))
                } else { Text(tr("rec_linked")).font(.text).task { code = await m.node.recoveryCode() } }
            }
            Text(tr("rec_not")).font(.second).foregroundStyle(Color(.inkSoft))
        }
        // The page closes when the app is left. While the phone asks for its passcode the app is not in front either, and shows no code yet.
        .onChange(of: m.front) { if !m.front, code != nil { m.path.removeAll { $0 == .recovery } } }
    }
}

/// First start, with the code of an account that existed before.
struct RestoreView: View {
    @Environment(AppModel.self) private var m
    let back: () -> Void, done: () -> Void
    @State private var text = ""
    @State private var wrong = false
    @State private var busy = false
    var body: some View {
        Sheet(title: tr("rec_enter")) {
            Text(tr("rec_enter_b")).font(.text)
            TextField("", text: $text, axis: .vertical).lineLimit(3...6).modifier(Field()).font(.system(.body, design: .monospaced)).textInputAutocapitalization(.characters).autocorrectionDisabled().accessibilityLabel(tr("recovery")).accessibilityIdentifier("recoveryField")
                .onChange(of: text) { wrong = false; if text.count > 200 { text = String(text.prefix(200)) } }
            if wrong { Text(tr("rec_wrong")).font(.strong).foregroundStyle(Color(.danger)).accessibilityIdentifier("recoveryWrong") }
            Text(tr("rec_after")).font(.second).foregroundStyle(Color(.inkSoft))
            Button(tr("next")) {
                busy = true
                Task { if await m.node.restore(text) { text = ""; done() } else { wrong = true }; busy = false }
            }.buttonStyle(PrimaryButton()).disabled(busy || text.isEmpty).accessibilityIdentifier("recoveryGo")
            Button(tr("back"), action: back).buttonStyle(QuietButton())
        }
    }
}

/// Linking from inside the app, on the device that has an account already.
struct LinkPage: View {
    @Environment(AppModel.self) private var m
    let merge: Bool
    var body: some View {
        SubPage(title: tr(merge ? "merge" : "dev_add")) { Sure { LinkSteps(merge: merge, server: nil) { if !m.path.isEmpty { m.path.removeLast() } } } }
            .onDisappear { m.node.endLink() }
    }
}

/// First start, on a phone that joins an account.
struct JoinAccount: View {
    @Environment(AppModel.self) private var m
    let back: () -> Void, done: () -> Void
    @State private var server: ServerInfo?
    @State private var scanning = false
    var body: some View {
        Sheet(title: tr("link_new")) {
            if let server {
                LinkSteps(merge: false, server: server) { if m.state.link?.step == .done { done() } else { self.server = nil }; m.node.endLink() }
            } else if scanning {
                ScanServer { server = $0; scanning = false }
                Button(tr("back")) { scanning = false }.buttonStyle(QuietButton())
            } else {
                Text(tr("link_where")).font(.text)
                ForEach(m.state.found, id: \.id) { f in
                    Button(f.name.isEmpty ? tr("server_word") : f.name) { server = f }.buttonStyle(PrimaryButton())
                }
                if m.state.found.isEmpty { Text(tr("link_none")).font(.second).foregroundStyle(Color(.inkSoft)) }
                if m.state.localDenied { Notice(title: tr("need_lan"), text: tr("need_lan_b"), button: tr("open_settings"), action: openSettings).clipShape(.rect(cornerRadius: 12)) }
                Button(tr("scan_server")) { scanning = true }.buttonStyle(QuietButton()).accessibilityIdentifier("linkScanServer")
                Button(tr("back"), action: back).buttonStyle(QuietButton()).accessibilityIdentifier("linkBack")
            }
        }.task { m.node.look() }
    }
}

/// The steps that two devices go through together.
struct LinkSteps: View {
    @Environment(AppModel.self) private var m
    let merge: Bool, server: ServerInfo?
    let close: () -> Void
    /// Whether this account goes into the other one.
    @State private var goes: Bool?
    @State private var typing = false
    @State private var scanning = false
    @State private var code = ""
    @State private var digits = ""

    private var isNew: Bool { server != nil || goes == true }
    private func begin(_ text: String?) { typing = false; scanning = false; digits = ""; m.node.link(merge: merge, isNew: isNew, server: server, code: text) }

    var body: some View {
        if let l = m.state.link, l.step != .failed { attempt(l) } else { start }
    }

    // MARK: Before

    @ViewBuilder private var start: some View {
        if let w = m.state.linkProblem ?? m.state.link?.why, !w.isEmpty { Text(problem(w)).font(.strong).foregroundStyle(Color(.danger)).accessibilityIdentifier("linkProblem") }
        if merge, goes == nil {
            Text(tr("merge_what")).font(.text)
            choice("merge_stays", tr("merge_stays_b", m.state.myName ?? ""), "mergeStays") { goes = false }
            choice("merge_other", tr("merge_other_b", m.state.myName ?? ""), "mergeGoes") { goes = true }
            Text(tr("merge_which")).font(.second).foregroundStyle(Color(.inkSoft))
        } else if scanning {
            Text(tr("link_scan_b")).font(.text)
            CodeCamera(other: "lk_bad_link_code") { t in guard LinkCode.from(t) != nil else { return false }; begin(t); return true }
            Button(tr("back")) { scanning = false }.buttonStyle(QuietButton())
        } else if typing {
            Text(tr("link_type_b")).font(.strong)
            TextField("", text: $code).modifier(Field()).textInputAutocapitalization(.characters).autocorrectionDisabled().submitLabel(.go).onSubmit { begin(code) }.accessibilityLabel(tr("link_type_b")).accessibilityIdentifier("linkCode").environment(\.layoutDirection, .leftToRight)
            Button(tr("next")) { begin(code) }.buttonStyle(PrimaryButton()).disabled(LinkCode.from(code) == nil).accessibilityIdentifier("linkGo")
            Button(tr("back")) { typing = false }.buttonStyle(QuietButton())
        } else {
            Text(tr(merge ? (goes == true ? "merge_there_stays" : "merge_there_goes") : isNew ? "link_there_has" : "link_there_new")).font(.text)
            choice("link_show", tr("link_show_b"), "linkShow") { begin(nil) }
            choice("link_scan", tr("link_scan_b"), "linkScan") { scanning = true }
            choice("link_type", tr("link_type_b"), "linkType") { code = ""; typing = true }
            if !merge { Text(tr("dev_seen")).font(.second).foregroundStyle(Color(.inkSoft)) }
            Button(tr("back")) { if merge { goes = nil; m.node.endLink() } else { close() } }.buttonStyle(QuietButton())
        }
    }
    private func choice(_ t: String, _ sub: String, _ id: String, _ go: @escaping () -> Void) -> some View {
        Button(action: go) {
            VStack(alignment: .leading, spacing: 4) { Text(tr(t)).font(.strong).foregroundStyle(Color(.ink)); Text(sub).font(.second).foregroundStyle(Color(.inkSoft)) }
                .multilineTextAlignment(.leading).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
        }.buttonStyle(.plain).accessibilityIdentifier(id)
    }

    // MARK: Together

    @ViewBuilder private func attempt(_ l: LinkState) -> some View {
        switch l.step {
        case .open:
            if l.shown {
                Text(tr(l.merge ? "link_code_merge" : l.isNew ? "link_code_new" : "link_code_has")).font(.text)
                big(l.code, "linkCodeShown")
                if let p = Self.picture(l.qr) { Image(decorative: p, scale: 1).interpolation(.none).resizable().scaledToFit().frame(maxWidth: 220).padding(16).background(.white, in: .rect(cornerRadius: 12)).frame(maxWidth: .infinity) }
                Text(tr("link_code_b")).font(.second).foregroundStyle(Color(.inkSoft))
            }
            waiting("link_wait_other"); cancel
        case .digits where l.isNew:
            Text(tr("link_digits_there")).font(.text)
            big(l.digits ?? "", "linkDigitsShown")
            if l.asks { Text(tr("link_digits_then")).font(.text); field(l) } else { waiting("link_wait_other") }
            cancel
        case .digits:
            Warning(text: tr("link_yours"))
            if l.merge { Text(tr("merge_joins")).font(.text) }
            if l.asks { Text(tr("link_digits_here")).font(.text); field(l) } else { waiting("link_wait_other") }
            cancel
        case .reply:
            Text(tr("link_reply")).font(.text)
            big(l.digits ?? "", "linkDigitsShown")
            Text(tr("link_reply_b")).font(.text)
            cancel
        case .confirm:
            if l.merge {
                Text(tr("merge_ask", l.name)).font(.heading)
                Text(tr("merge_ask_b", String(l.chats), String(m.state.chats.count))).font(.text)
                Warning(text: tr("merge_ask_until"))
                Text(tr("merge_ask_seen")).font(.text)
            } else {
                Text(tr("link_ask", l.name)).font(.heading)
                if !l.label.isEmpty { Text(tr("link_ask_main", l.label)).font(.text) }
                Text(tr("link_ask_b")).font(.text)
                Text(tr("link_old")).font(.second).foregroundStyle(Color(.inkSoft))
            }
            Button(tr(l.merge ? "merge_yes" : "link_yes")) { m.node.linkAgree() }.buttonStyle(PrimaryButton()).accessibilityIdentifier("linkYes")
            cancel
        case .saving: waiting("link_saving")
        default:
            Text(l.merge ? tr("merge_done") : l.isNew ? tr("link_done_new", l.name) : tr("link_done", l.label.isEmpty ? tr("dev_unnamed") : l.label)).font(.heading).accessibilityIdentifier("linkDone")
            if l.merge { Text(tr("merge_done_b")).font(.text) }
            Button(tr("continue"), action: close).buttonStyle(PrimaryButton())
        }
    }
    private var cancel: some View { Button(tr("cancel")) { m.node.endLink() }.buttonStyle(QuietButton()).accessibilityIdentifier("linkCancel") }
    private func waiting(_ t: String) -> some View { HStack(spacing: 10) { ProgressView(); Text(tr(t)).font(.second) }.padding(.vertical, 8) }
    private func big(_ t: String, _ id: String) -> some View {
        Text(verbatim: t).font(.system(.largeTitle, design: .monospaced).weight(.bold)).minimumScaleFactor(0.5).lineLimit(1).frame(maxWidth: .infinity).padding(20).background(Color(.surfaceRaised), in: .rect(cornerRadius: 20)).environment(\.layoutDirection, .leftToRight).accessibilityIdentifier(id)
    }
    @ViewBuilder private func field(_ l: LinkState) -> some View {
        TextField("", text: $digits).modifier(Field()).keyboardType(.numberPad).accessibilityLabel(tr("link_six")).accessibilityIdentifier("linkDigits").environment(\.layoutDirection, .leftToRight)
            .onChange(of: digits) { if digits.count > 12 { digits = String(digits.prefix(12)) } }
            .onChange(of: l.wrong) { digits = "" }
        if l.wrong > 0 { Text(tr("lk_wrong_digits")).font(.strong).foregroundStyle(Color(.danger)) }
        Button(tr("next")) { m.node.linkDigits(digits) }.buttonStyle(PrimaryButton()).disabled(digits.filter(\.isNumber).count != 6).accessibilityIdentifier("linkDigitsGo")
    }

    private func problem(_ w: String) -> String {
        let k = "lk_\(w)", t = tr(k)
        return t == k ? tr(["unreachable", "timeout", "away"].contains(w) ? "lk_away" : "lk_link_failed") : t
    }
    static func picture(_ t: String) -> CGImage? {
        let f = CIFilter.qrCodeGenerator()
        f.message = Data(t.utf8); f.correctionLevel = "M"
        guard let i = f.outputImage?.transformed(by: .init(scaleX: 8, y: 8)) else { return nil }
        return CIContext().createCGImage(i, from: i.extent)
    }
}
