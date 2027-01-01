import LockdownCore
import SwiftUI

struct RootView: View {
    @Environment(AppModel.self) private var m

    var body: some View {
        @Bindable var m = m
        if !m.state.loaded {
            ZStack {
                Tint.sky.ignoresSafeArea()
                if m.state.failed { Text(tr("locked")).font(.text).foregroundStyle(.white).multilineTextAlignment(.center).padding(32) }
            }
        } else if m.state.isRemoved { RemovedView() } else if m.state.myName == nil || !m.state.asked || m.welcoming { Welcome() } else {
            // Above the pages and not over them: an inset does not reach the pages of the tabs
            VStack(spacing: 0) {
                if m.state.off { OffBar().zIndex(1) } else if m.state.noWay { NoWayBar().zIndex(1) }
                if m.folded, let v = m.state.call { CallBar(v: v).zIndex(1) }
                DeviceBars().zIndex(1)
                ProblemBar().zIndex(1)
                if m.state.recording != nil && m.path.last != .recorded { RecordBar().zIndex(1) }
                NavigationStack(path: $m.path) {
                    TabView(selection: $m.tab) {
                        SwiftUI.Tab(tr("tab_radar"), systemImage: "dot.radiowaves.left.and.right", value: Tab.radar) { RadarView() }
                        SwiftUI.Tab(tr("tab_chats"), systemImage: "bubble.left.and.bubble.right", value: Tab.chats) { ChatsView() }
                            .badge(m.state.chats.reduce(m.state.roomUnread + m.state.requests.count) { $0 + $1.unread })
                        SwiftUI.Tab(tr("tab_help"), systemImage: "lifepreserver", value: Tab.help) { HelpView() }.badge(m.state.urgentHelp.count)
                        SwiftUI.Tab(tr("tab_room"), systemImage: "house", value: Tab.hood) { HoodView() }
                        SwiftUI.Tab(tr("tab_settings"), systemImage: "gearshape", value: Tab.settings) { SettingsView() }
                    }
                    .toolbar(.hidden, for: .navigationBar)
                    .navigationDestination(for: Page.self) { page in
                        switch page {
                        case .join: JoinView()
                        case .tech: TechView()
                        case .language: LanguageView()
                        case .lock: LockSettingsView()
                        case .devices: DevicesView()
                        case .link(let merge): LinkPage(merge: merge)
                        case .recovery: RecoveryView()
                        case .reports: ProblemsView()
                        case .report: ReportView()
                        case .licenses: LicensesView()
                        case .legal(let w): LegalView(which: w)
                        case .chat(Engine.roomChat): ConversationView(chat: Engine.roomChat)
                        case .chat(let id): ConversationView(chat: id)
                        case .safety(let id): SafetyView(id: id)
                        case .message(let k): MessageView(key: k)
                        case .file(let k): FileView(key: k)
                        case .requests: RequestsView()
                        case .calls: CallsView()
                        case .hidden: HiddenView()
                        case .helpPick: HelpPickView()
                        case .helpForm(let k): HelpFormView(kind: k)
                        case .help(let id): HelpPage(id: id)
                        case .helpSounds: HelpSoundsView()
                        case .recorded: SubPage(title: tr("recorded")) { if let r = m.state.recording { RecordText(server: m.state.serverName, days: r.days) } }
                        }
                    }
                }
            }
            .tint(Color(.accent)).foregroundStyle(Color(.ink))
            .alert(tr("cannot_hide", m.state.unhidden.flatMap { $0.isEmpty ? nil : $0 } ?? tr("server_word")), isPresented: Binding(get: { m.state.unhidden != nil }, set: { _ in })) {
                Button(tr("hide_stay"), role: .cancel) { m.node.answerUnhidden(false) }
                Button(tr("hide_off_go")) { m.node.answerUnhidden(true) }
            } message: { Text(tr("cannot_hide_b")) }
            .alert(tr("lan_new"), isPresented: Binding(get: { m.state.tellWifi && m.state.lockAsk == nil && !m.covered }, set: { _ in })) {
                Button(tr("lan_new_off")) { m.node.toldWifi(false) }
                Button(tr("lan_new_keep"), role: .cancel) { m.node.toldWifi(true) }
            } message: { Text(tr("lan_new_b")) }
            .alert(tr("lock_asked"), isPresented: Binding(get: { m.state.lockAsk != nil && !m.covered }, set: { _ in })) {
                Button(tr("lock_asked_see")) { m.node.tellLockAsk(nil); m.path = []; m.tab = .help }
                Button(tr("lock_asked_ok"), role: .cancel) { m.node.tellLockAsk(nil) }
            } message: { Text(([tr("lock_asked_b")] + (m.state.lockAsk?.contains("s") == true ? [tr("lock_asked_hidden")] : []) + (m.state.lockAsk?.contains("o") == true ? [tr("lock_asked_off")] : [])).joined(separator: " ")) }
            .alert(tr("off_ask"), isPresented: $m.stopping) {
                Button(tr("cancel"), role: .cancel) {}
                Button(tr("off_stop"), role: .destructive) { m.node.setOff(true) }
            } message: { Text(tr("off_ask_b")) }
            .sheet(isPresented: Binding(get: { m.state.record != nil }, set: { _ in })) { if let r = m.state.record { RecordView(ask: r) } }
            .overlay { if !m.folded, !m.covered, let v = m.state.call ?? m.state.ended { CallScreen(v: v).transition(.opacity) } }
        }
    }
}

/// Above every page while nothing is sent or received.
private struct OffBar: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "power").accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) { Text(tr("off_title")).font(.strong); Text(tr("off_b")).font(.second) }.frame(maxWidth: .infinity, alignment: .leading)
            Button { m.node.setOff(false) } label: {
                Text(tr("off_on")).font(.strong).foregroundStyle(Tint.warnBg).padding(.horizontal, 14).frame(minHeight: 44).background(Tint.warnText, in: .rect(cornerRadius: 12))
            }.buttonStyle(.plain).accessibilityIdentifier("turnOn")
        }.foregroundStyle(Tint.warnText).padding(.horizontal, 16).padding(.vertical, 10).background { Tint.warnBg.ignoresSafeArea(edges: .top) }
    }
}

private struct NoWayBar: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        Button { if m.path.last != .tech { m.path.append(.tech) } } label: {
            Text(tr("way_none")).font(.label).multilineTextAlignment(.leading).foregroundStyle(Tint.warnText).padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 44, alignment: .leading).background { Tint.warnBg.ignoresSafeArea(edges: .top) }
        }.buttonStyle(.plain).accessibilityIdentifier("noWay")
    }
}

/// First run: welcome, name, then why the system will ask for permissions.
private struct Welcome: View {
    @Environment(AppModel.self) private var m
    @State private var step = 0
    @State private var name = ""
    private var valid: Bool { Card.validName(name.trimmingCharacters(in: .whitespacesAndNewlines)) }

    var body: some View {
        switch step {
        case 0:
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    ZStack(alignment: .bottom) {
                        Stars { p, s in abs(p.x - s.width / 2) < 84 && p.y > 24 }
                        Image("Mark").resizable().scaledToFit().frame(width: 160).accessibilityHidden(true)
                    }.frame(height: 220).frame(maxWidth: .infinity)
                    Text(verbatim: "Lockdown Chat").font(.title22).frame(maxWidth: .infinity)
                    Spacer(minLength: 40)
                    Text(tr("welcome_title")).font(.display).accessibilityAddTraits(.isHeader)
                    Text(tr("welcome_body")).font(.text).foregroundStyle(Tint.radarMuted)
                    Text(tr("security_log")).font(.second).foregroundStyle(Tint.radarMuted)
                    Button(tr("start")) { m.welcoming = true; step = m.state.myName == nil ? 1 : 2 }.buttonStyle(PrimaryButton(onSky: true)).padding(.top, 12)
                    if m.state.myName == nil {
                        Button(tr("link_new")) { m.welcoming = true; step = 3 }.buttonStyle(QuietButton(color: .white)).accessibilityIdentifier("haveAccount")
                        Button(tr("rec_have")) { m.welcoming = true; step = 4 }.buttonStyle(QuietButton(color: .white)).accessibilityIdentifier("haveCode")
                    }
                    ByLine().foregroundStyle(Tint.radarMuted)
                }.foregroundStyle(.white).padding(24)
            }.background { Tint.sky.ignoresSafeArea() }
        case 3: JoinAccount(back: { m.welcoming = false; step = 0 }, done: { step = 2 })
        case 4: RestoreView(back: { m.welcoming = false; step = 0 }, done: { step = 1 })
        case 1:
            Sheet(title: tr("name_title")) {
                Text(tr("name_label")).font(.strong)
                TextField("", text: $name).modifier(Field()).textContentType(.nickname).submitLabel(.next).accessibilityIdentifier("name").accessibilityLabel(tr("name_label"))
                    .onChange(of: name) { if name.count > 60 { name = String(name.prefix(60)) } }
                Text(tr("name_hint")).font(.second).foregroundStyle(Color(.inkSoft))
                Text(tr("name_only_here")).font(.second).foregroundStyle(Color(.inkSoft))
                Switcher(title: tr("visible"), sub: tr(m.state.visible ? "visible_on" : "visible_off"), on: Binding(get: { m.state.visible }, set: { m.node.setVisible($0) }))
                Button(tr("next")) { m.node.setName(name); step = 2 }.buttonStyle(PrimaryButton()).disabled(!valid).padding(.top, 16)
            }
        default:
            Sheet(title: tr("perm_title")) {
                reason("network", "perm_lan", "perm_lan_b"); reason("dot.radiowaves.left.and.right", "perm_ble", "perm_ble_b"); reason("bell", "perm_note", "perm_note_b")
                Text(tr("perm_later")).font(.second).foregroundStyle(Color(.inkSoft))
                Button(tr("continue")) {
                    m.node.start()
                    m.welcoming = false
                    Task { _ = try? await UNUserNotificationCenter.current().requestAuthorization(options: [.alert, .sound, .badge]) }
                }.buttonStyle(PrimaryButton()).padding(.top, 16)
            }
        }
    }

    private func reason(_ icon: String, _ t: String, _ b: String) -> some View {
        HStack(alignment: .top, spacing: 16) {
            Image(systemName: icon).foregroundStyle(Color(.accent)).frame(width: 28).accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 4) { Text(tr(t)).font(.strong); Text(tr(b)).font(.second).foregroundStyle(Color(.inkSoft)) }
        }.padding(.vertical, 6)
    }
}

/// A page of the welcome, without navigation.
struct Sheet<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 14) {
                Text(title).font(.title22).accessibilityAddTraits(.isHeader).padding(.bottom, 8)
                content
            }.frame(maxWidth: .infinity, alignment: .leading).padding(24)
        }.background(Color(.bg)).foregroundStyle(Color(.ink))
    }
}

/// A page above the tabs.
struct SubPage<Content: View>: View {
    let title: String
    @ViewBuilder let content: Content
    var body: some View {
        ScrollView {
            VStack(alignment: .leading, spacing: 12) { content }.frame(maxWidth: .infinity, alignment: .leading).padding(24)
        }.background(Color(.bg)).foregroundStyle(Color(.ink)).navigationTitle(title).navigationBarTitleDisplayMode(.inline)
    }
}

struct TabTitle: View {
    let text: String
    var body: some View { Text(text).font(.tabTitle).accessibilityAddTraits(.isHeader).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20).padding(.top, 12) }
}

struct ByLine: View { var body: some View { Text(tr("by_line", "Abdullah sm")).font(.small).frame(maxWidth: .infinity).padding(.top, 8) } }
