import AVFoundation
import LockdownCore
import SwiftUI

struct HoodView: View {
    @Environment(AppModel.self) private var m
    @State private var address = ""
    @FocusState private var typing: Bool

    /// The keyboard would cover the tabs after joining.
    private func join() {
        guard let s = ServerInfo.fromAddress(address) else { return }
        typing = false
        UIApplication.shared.sendAction(#selector(UIResponder.resignFirstResponder), to: nil, from: nil, for: nil)
        m.node.connect(s); address = ""
    }

    private func phaseText(_ s: NodeState) -> String {
        switch s.phase {
        case .none: tr(s.serversOff ? "way_off" : "ph_none")
        case .noWifi: tr("ph_nowifi")
        case .searching: tr("ph_search")
        case .connecting: tr("ph_conn")
        case .online: tr("ph_online", s.serverName)
        case .stopped: tr("ph_stopped")
        case .off: tr("off_title")
        }
    }

    var body: some View {
        let s = m.state, closed = s.off || s.serversOff
        ScrollView {
            VStack(alignment: .leading, spacing: 12) {
                TabTitle(text: tr("tab_room")).padding(.horizontal, -20)
                VStack(alignment: .leading, spacing: 8) {
                    Text(phaseText(s)).font(.title22).accessibilityIdentifier("phase")
                    Text(s.phase == .online ? tr("online_count", String(s.online.count)) : tr(s.off ? "off_b" : s.serversOff ? "way_server_off" : "offline_hint")).font(.text).foregroundStyle(Tint.radarMuted)
                }.foregroundStyle(.white).padding(18).frame(maxWidth: .infinity, alignment: .leading).background(Tint.sky, in: .rect(cornerRadius: 20))
                if s.phase == .online && s.areaKnown > 0 {
                    Text(tr("area_count", String(s.area.count + 1), String(max(s.areaKnown, s.area.count + 1)))).font(.heading)
                    Text(verbatim: ([s.serverName] + s.area.map { $0.name.isEmpty ? String($0.id.prefix(8)) : $0.name }).map { "\u{2068}\($0)\u{2069}" }.joined(separator: " · ")).font(.second).foregroundStyle(Color(.inkSoft))
                }
                if let p = s.problem, !closed { Notice(title: tr(p), text: "").clipShape(.rect(cornerRadius: 12)) }
                if s.localDenied { Notice(title: tr("need_lan"), text: tr("need_lan_b"), button: tr("open_settings"), action: openSettings).clipShape(.rect(cornerRadius: 12)) }
                if s.serversOff && !s.off { Button(tr("off_on")) { m.node.setServers(true) }.buttonStyle(PrimaryButton()) }
                if !closed { Button(tr("scan_server")) { m.path.append(.join) }.buttonStyle(PrimaryButton()) }
                Button(tr("room_title")) { m.path.append(.chat(Engine.roomChat)) }.buttonStyle(QuietButton())

                let near = s.found.filter { $0.id != s.serverId || s.phase != .online }
                if !near.isEmpty { Text(tr("on_network")).font(.heading).padding(.top, 12) }
                ForEach(near, id: \.id) { f in
                    row(f, tr("d_srv"), "connect") { var x = s.servers.first { $0.id == f.id } ?? ServerInfo(host: f.host, port: f.port, id: f.id, name: f.name); x.host = f.host; x.port = f.port; m.node.connect(x) }
                }
                if !s.servers.isEmpty { Text(tr("saved_servers")).font(.heading).padding(.top, 12) }
                ForEach(s.servers, id: \.id) { v in row(v, "\u{2066}\(v.host)\u{2069}", "delete") { if let id = v.id { m.node.forget(id) } } }

                if !closed {
                Text(tr("or_address")).font(.heading).padding(.top, 12)
                TextField("192.168.1.10", text: $address).modifier(Field()).keyboardType(.numbersAndPunctuation).textInputAutocapitalization(.never).autocorrectionDisabled().focused($typing).submitLabel(.go).onSubmit(join).accessibilityIdentifier("address")
                Text(tr("address_hint")).font(.small).foregroundStyle(Color(.inkSoft))
                if !address.isEmpty {
                    Button(tr("connect"), action: join).buttonStyle(PrimaryButton()).disabled(ServerInfo.fromAddress(address) == nil).accessibilityIdentifier("connect")
                }
                }
            }.padding(.horizontal, 20).padding(.bottom, 24)
        }.background(Color(.bg)).scrollDismissesKeyboard(.interactively)
    }

    private func row(_ v: ServerInfo, _ sub: String, _ button: String, _ go: @escaping () -> Void) -> some View {
        Line(title: v.name.isEmpty ? tr("server_word") : v.name, sub: sub) { KindBadge(kind: .server, name: nil) } trail: { Button(tr(button), action: go).font(.strong).frame(minHeight: 44) }.padding(.horizontal, -20)
    }
}

/// The camera, looking for a code. `found` returns true for one that it takes.
struct CodeCamera: View {
    var other = "scan_wrong"
    let found: (String) -> Bool
    @State private var allowed = AVCaptureDevice.authorizationStatus(for: .video) == .authorized
    @State private var refused = false
    @State private var wrong = false
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            if allowed && !refused {
                Scanner { t in if found(t) { return true }; wrong = true; return false } failed: { refused = true }
                    .aspectRatio(1, contentMode: .fit).clipShape(.rect(cornerRadius: 20))
                if wrong { Text(tr(other)).font(.strong).foregroundStyle(Color(.danger)) }
            } else {
                Text(tr("scan_nocam")).font(.text)
                if refused { Button(tr("open_settings"), action: openSettings).buttonStyle(QuietButton()) }
            }
        }.task { if !allowed { allowed = await AVCaptureDevice.requestAccess(for: .video); refused = !allowed } }
    }
}

struct JoinView: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        SubPage(title: tr("scan_server")) { ScanServer { m.node.connect($0); m.path = []; m.tab = .hood } }
    }
}

/// Scans the code on the home computer.
struct ScanServer: View {
    let join: (ServerInfo) -> Void
    @State private var wifi: ServerInfo?
    @State private var copied = false

    var body: some View {
        if let w = wifi { network(w) } else {
            Text(tr("scan_where")).font(.text)
            CodeCamera { text in
                guard let s = ServerInfo.fromQR(text) else { return false }
                if s.ssid != nil { wifi = s } else { join(s) }
                return true
            }
        }
    }

    /// The app cannot join a Wi-Fi by itself, so it shows what the person needs.
    @ViewBuilder private func network(_ w: ServerInfo) -> some View {
        Text(tr("wifi_first", w.ssid ?? "")).font(.title22)
        Text(tr("wifi_first_b")).font(.text).foregroundStyle(Color(.inkSoft))
        if let p = w.pass {
            Text(verbatim: p).font(.system(.title3, design: .monospaced)).textSelection(.enabled).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12)).environment(\.layoutDirection, .leftToRight)
            Button(tr(copied ? "copied" : "copy_pass")) {
                // Gone from the clipboard after two minutes, and not shared with other devices
                UIPasteboard.general.setItems([["public.utf8-plain-text": p]], options: [.localOnly: true, .expirationDate: Date().addingTimeInterval(120)])
                copied = true
            }.buttonStyle(QuietButton())
        }
        Button(tr("wifi_ready")) { join(w) }.buttonStyle(PrimaryButton())
    }
}

private struct Scanner: UIViewRepresentable {
    /// True ends the scan.
    let found: (String) -> Bool
    let failed: () -> Void

    final class Preview: UIView {
        override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self }
        var preview: AVCaptureVideoPreviewLayer { layer as! AVCaptureVideoPreviewLayer }
    }
    final class Coordinator: NSObject, AVCaptureMetadataOutputObjectsDelegate {
        let session = AVCaptureSession(), queue = DispatchQueue(label: "camera")
        var found: (String) -> Bool = { _ in false }
        private var last = "", done = false
        func metadataOutput(_ o: AVCaptureMetadataOutput, didOutput all: [AVMetadataObject], from c: AVCaptureConnection) {
            guard !done, let t = (all.first as? AVMetadataMachineReadableCodeObject)?.stringValue, t != last else { return }
            last = t
            if found(t) { done = true; UINotificationFeedbackGenerator().notificationOccurred(.success) }
        }
    }
    func makeCoordinator() -> Coordinator { Coordinator() }

    func makeUIView(context: Context) -> Preview {
        let v = Preview(), c = context.coordinator, out = AVCaptureMetadataOutput()
        v.backgroundColor = .black
        guard let cam = AVCaptureDevice.default(for: .video), let input = try? AVCaptureDeviceInput(device: cam), c.session.canAddInput(input) else {
            fault("scan.camera")
            DispatchQueue.main.async(execute: failed); return v
        }
        c.session.addInput(input); c.session.addOutput(out)
        out.setMetadataObjectsDelegate(c, queue: .main)
        out.metadataObjectTypes = [.qr]
        v.preview.session = c.session; v.preview.videoGravity = .resizeAspectFill
        c.queue.async { c.session.startRunning() }
        return v
    }
    func updateUIView(_ v: Preview, context: Context) { context.coordinator.found = found }
    static func dismantleUIView(_ v: Preview, coordinator c: Coordinator) { c.queue.async { c.session.stopRunning() } }
}

struct SettingsView: View {
    @Environment(AppModel.self) private var m
    @State private var name = ""
    @State private var hiding = false
    var body: some View {
        let s = m.state, clean = name.trimmingCharacters(in: .whitespacesAndNewlines)
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                TabTitle(text: tr("tab_settings")).padding(.horizontal, -20)
                Text(tr("name")).font(.strong)
                TextField("", text: $name).modifier(Field()).accessibilityLabel(tr("name"))
                if clean != s.myName { Button(tr("save_name")) { m.node.setName(clean) }.buttonStyle(PrimaryButton()).disabled(!Card.validName(clean)) }
                Switcher(title: tr("off_setting"), sub: tr(s.off ? "off_b" : "off_setting_on"), on: Binding(get: { !s.off }, set: { if $0 { m.node.setOff(false) } else { m.stopping = true } })).accessibilityIdentifier("sending")
                Switcher(title: tr("visible"), sub: tr(s.visible ? "visible_on" : "visible_off"), on: Binding(get: { s.visible }, set: { m.node.setVisible($0) }))
                Switcher(title: tr("stealth"), sub: tr(s.stealth ? "stealth_on" : "stealth_off"), on: Binding(get: { s.stealth }, set: { if $0 { hiding = true } else { m.node.setStealth(false) } })).accessibilityIdentifier("stealth")
                    .alert(tr("stealth_ask"), isPresented: $hiding) { Button(tr("cancel"), role: .cancel) {}; if !s.myOpenHelp.isEmpty { Button(tr("stealth_finish")) { s.myOpenHelp.forEach { m.node.finish($0.id) }; m.node.setStealth(true) } }; Button(tr("stealth_go")) { m.node.setStealth(true) } } message: { Text(s.myOpenHelp.isEmpty ? tr("stealth_b") : "\(tr("stealth_help")) \(tr("stealth_b"))") }
                VStack(alignment: .leading, spacing: 8) {
                    Text(tr("who_title")).font(.strong)
                    Picker(tr("who_title"), selection: Binding(get: { s.who }, set: { m.node.setWho($0) })) { ForEach(Engine.Who.allCases, id: \.self) { Text(tr("who_\($0.rawValue)")).tag($0) } }.pickerStyle(.segmented).accessibilityIdentifier("who")
                    Text(tr("who_\(s.who.rawValue)_b")).font(.second).foregroundStyle(Color(.inkSoft))
                }.padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
                Button(tr("devices")) { m.path.append(.devices) }.buttonStyle(QuietButton()).accessibilityIdentifier("devices")
                Button(tr("lock")) { m.path.append(.lock) }.buttonStyle(QuietButton()).accessibilityIdentifier("lock")
                Button(tr("hidden_people")) { m.path.append(.hidden) }.buttonStyle(QuietButton())
                Switcher(title: tr("relay"), sub: tr("relay_b"), on: Binding(get: { s.relay }, set: { m.node.setRelay($0) }))
                if !s.autoPlay.isEmpty { Switcher(title: tr("ptt_mute"), sub: tr("ptt_mute_b"), on: Binding(get: { s.voiceMuted }, set: { m.node.muteVoice($0) })) }
                if s.carrying > 0 { Text(tr("carrying", String(s.carrying))).font(.small).foregroundStyle(Color(.inkSoft)) }
                Text(tr("background_note")).font(.second).foregroundStyle(Color(.inkSoft)).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
                Button(tr("language", AppLanguage.name(AppLanguage.running))) { m.path.append(.language) }.buttonStyle(QuietButton()).accessibilityIdentifier("language")
                Button(tr("your_tech")) { m.path.append(.tech) }.buttonStyle(QuietButton()).accessibilityIdentifier("tech")
                Button(tr("privacy")) { m.path.append(.legal("privacy")) }.buttonStyle(QuietButton()).accessibilityIdentifier("privacy")
                Button(tr("terms")) { m.path.append(.legal("terms")) }.buttonStyle(QuietButton())
                Button(tr("licenses")) { m.path.append(.licenses) }.buttonStyle(QuietButton())
                Button(tr("reports")) { m.path.append(.reports) }.buttonStyle(QuietButton()).accessibilityIdentifier("reports")
                Button(tr("rep_button")) { m.path.append(.report) }.buttonStyle(QuietButton()).accessibilityIdentifier("report")
                ByLine().foregroundStyle(Color(.inkSoft))
            }.padding(.horizontal, 20).padding(.bottom, 24)
        }.background(Color(.bg)).scrollDismissesKeyboard(.interactively).onAppear { name = s.myName ?? "" }
    }
}

/// What this app uses on an iPhone today, and what the system or this version leaves out.
struct TechView: View {
    @Environment(AppModel.self) private var m
    private var s: NodeState { m.state }
    /// Exactly these ways, and the others off.
    private func use(server: Bool = false, bluetooth: Bool = false, wifi: Bool = false) { m.node.setServers(server); m.node.setNear(ble: bluetooth, wifi: wifi) }
    private func names(_ ids: Set<String>) -> String { ids.isEmpty ? tr("way_nobody") : tr("way_now", ids.compactMap { s.names[$0] }.sorted().formatted(.list(type: .and, width: .narrow).locale(appLocale))) }

    var body: some View {
        let near = s.visible && !s.stealth, server = !s.serversOff, bluetooth = near && s.bluetoothOn, wifi = near && s.wifiOn
        SubPage(title: tr("your_tech")) {
            Text(tr("way_b")).font(.text)
            way("wifi", server ? "wifi_note" : "way_off", s.phase == .online ? tr("way_now", s.serverName) : nil, on: server, set: { m.node.setServers($0) }, id: "way.server")
            only("server", !server || bluetooth || wifi) { use(server: true) }
            way("t_lan", s.stealth ? "way_hidden" : wifi ? "t_lan_note" : "way_off", wifi && !s.off ? names(s.wifiPeople) : nil, on: wifi, set: { m.node.setNear(wifi: $0) }, id: "way.wifi").disabled(s.stealth)
            if !s.stealth { only("wifi", !wifi || server || bluetooth) { use(wifi: true) } }
            way("t_ble", s.stealth ? "way_hidden" : bluetooth ? "t_ble_note" : "way_off", bluetooth && !s.off ? names(s.bluetoothPeople) : nil, on: bluetooth, set: { m.node.setNear(ble: $0) }, id: "way.bluetooth").disabled(s.stealth)
            if !s.stealth { only("bluetooth", !bluetooth || server || wifi) { use(bluetooth: true) } }
            Text(tr("way_less")).font(.second).foregroundStyle(Color(.inkSoft))
            if !s.stealth, !server || !bluetooth || !wifi { Button(tr("way_usual")) { use(server: true, bluetooth: true, wifi: true) }.buttonStyle(QuietButton()).accessibilityIdentifier("way.usual") }
            group("tg_used", ["t_cam", "t_media", "t_calls"])
            group("tg_none", ["t_scan", "t_direct"])
        }
    }
    @ViewBuilder private func only(_ id: String, _ show: Bool, _ go: @escaping () -> Void) -> some View {
        if show { Button(tr("way_only"), action: go).buttonStyle(QuietButton()).accessibilityIdentifier("only.\(id)") }
    }
    private func way(_ t: String, _ sub: String, _ now: String?, on: Bool, set: @escaping (Bool) -> Void, id: String) -> some View {
        Switcher(title: tr(t), sub: now.map { "\(tr(sub))\n\($0)" } ?? tr(sub), on: Binding(get: { on }, set: set)).accessibilityIdentifier(id)
    }
    @ViewBuilder private func group(_ t: String, _ items: [String]) -> some View {
        Text(tr(t)).font(.heading).padding(.top, 10)
        ForEach(items, id: \.self) { k in
            VStack(alignment: .leading, spacing: 2) { Text(tr(k)).font(.strong); Text(tr(k + "_note")).font(.second).foregroundStyle(Color(.inkSoft)) }
            Divider()
        }
    }
}

/// iOS reads the list of languages when an app starts. Its own page for that is missing while the phone knows one language, so the app sets the same value.
enum AppLanguage {
    private static let key = "AppleLanguages"
    static let all = Bundle.main.localizations.filter { $0 != "Base" }.sorted()
    static let running = Bundle.main.preferredLocalizations.first ?? "en"
    /// In its own words.
    static func name(_ code: String) -> String { let l = Locale(identifier: code); return l.localizedString(forIdentifier: code)?.capitalized(with: l) ?? code }
    /// Nil if the app goes by the phone.
    static var chosen: String? {
        get { (Bundle.main.bundleIdentifier.flatMap { UserDefaults.standard.persistentDomain(forName: $0) }?[key] as? [String]).flatMap { Bundle.preferredLocalizations(from: all, forPreferences: $0).first } }
        set { if let newValue { UserDefaults.standard.set([newValue], forKey: key) } else { UserDefaults.standard.removeObject(forKey: key) } }
    }
    /// What the app will show after the next start.
    static var next: String { Bundle.preferredLocalizations(from: all, forPreferences: UserDefaults.standard.stringArray(forKey: key)).first ?? "en" }
    static func text(_ k: String, _ code: String) -> String { Bundle.main.path(forResource: code, ofType: "lproj").flatMap(Bundle.init(path:))?.localizedString(forKey: k, value: nil, table: nil) ?? tr(k) }
}

struct LanguageView: View {
    @State private var chosen = AppLanguage.chosen
    var body: some View {
        SubPage(title: tr("language_title")) {
            choice(nil, tr("language_phone"))
            ForEach(AppLanguage.all, id: \.self) { choice($0, AppLanguage.name($0)) }
            // In the language that was chosen, for somebody who cannot read this one
            if AppLanguage.next != AppLanguage.running { Text(AppLanguage.text("language_b", AppLanguage.next)).font(.strong).frame(maxWidth: .infinity, alignment: .leading).accessibilityIdentifier("languageNext") }
        }
    }
    private func choice(_ code: String?, _ name: String) -> some View {
        let on = chosen == code
        return Button { AppLanguage.chosen = code; chosen = code } label: {
            HStack(spacing: 12) {
                Image(systemName: on ? "largecircle.fill.circle" : "circle").foregroundStyle(Color(.accent)).accessibilityHidden(true)
                Text(verbatim: name).font(.strong).frame(maxWidth: .infinity, alignment: .leading)
            }.padding(16).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12)).contentShape(.rect)
        }.buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : []).accessibilityIdentifier("language.\(code ?? "phone")")
    }
}

struct LicensesView: View {
    private static let text = ["OFL-Alexandria", "OFL-Vazirmatn", "BSD-SQLCipher", "GPL-3.0"].compactMap { Bundle.main.url(forResource: $0, withExtension: "txt").flatMap { try? String(contentsOf: $0, encoding: .utf8) } }
    var body: some View {
        SubPage(title: tr("licenses")) { ForEach(Self.text, id: \.self) { Text(verbatim: $0).font(.system(.footnote)); Divider() } }.environment(\.layoutDirection, .leftToRight)
    }
}

struct LegalView: View {
    let which: String
    private struct Block: Decodable { let type: String, text: String }
    private struct Section: Decodable { let heading: String, blocks: [Block] }
    private struct Doc: Decodable { let intro: [Block], sections: [Section] }
    private var doc: Doc? { Bundle.main.url(forResource: "legal", withExtension: "json").flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode([String: Doc].self, from: $0) }?[which] }
    var body: some View {
        SubPage(title: tr(which)) {
            if let doc {
                blocks(doc.intro)
                ForEach(doc.sections, id: \.heading) { s in Text(s.heading).font(.heading).padding(.top, 10); blocks(s.blocks) }
            }
        }
    }
    private func blocks(_ b: [Block]) -> some View {
        ForEach(Array(b.enumerated()), id: \.offset) { _, x in
            HStack(alignment: .top, spacing: 10) { if x.type == "li" { Text(verbatim: "•") }; Text(x.text) }.font(.second)
        }
    }
}
