import LockdownCore
import PhotosUI
import SwiftUI

extension NodeState {
    /// How this person can be reached now, promising nothing we do not know.
    func reach(_ id: String) -> String {
        let near = nearby.contains(id), on = online.contains(id)
        return tr(near && on ? (bluetoothPeople.contains(id) ? "reach_both" : "reach_both_lan") : near ? (bluetoothPeople.contains(id) ? "reach_ble" : "reach_lan") : on ? "reach_server" : phase == .online ? "reach_wait_server" : "reach_wait_phone")
    }
    func noRoute(_ chat: String) -> Bool { phase != .online && (chat == Engine.roomChat ? nearby.isEmpty : !nearby.contains(chat)) }
}

struct ChatsView: View {
    @Environment(AppModel.self) private var m
    @State private var query = ""

    var body: some View {
        let s = m.state, talked = Set(s.chats.map(\.id))
        let match = { (n: String) in query.isEmpty || n.localizedCaseInsensitiveContains(query) }
        let people = s.names.filter { $0.key != s.myId && $0.key != s.account && !talked.contains($0.key) && !s.blocked.contains($0.key) && !s.refused.contains($0.key) }
        let rest = people.filter { match($0.value) }.sorted {
            let a = s.online.contains($0.key) || s.nearby.contains($0.key), b = s.online.contains($1.key) || s.nearby.contains($1.key)
            return a != b ? a : $0.value.localizedStandardCompare($1.value) == .orderedAscending
        }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                TabTitle(text: tr("tab_chats"))
                Button { m.path.append(.chat(Engine.roomChat)) } label: { room(s) }.buttonStyle(.plain).accessibilityIdentifier("room")
                if !s.requests.isEmpty {
                    Button { m.path.append(.requests) } label: { Line(title: tr("requests"), sub: tr("requests_b")) { Image(systemName: "envelope.badge").foregroundStyle(Color(.accent)).frame(width: 48, height: 48) } trail: { Count(n: s.requests.count) } }.buttonStyle(.plain).accessibilityIdentifier("requests")
                }
                Button { m.path.append(.calls) } label: { Line(title: tr("calls"), sub: tr("calls_b")) { Image(systemName: "phone").foregroundStyle(Color(.accent)).frame(width: 48, height: 48) } trail: {} }.buttonStyle(.plain).accessibilityIdentifier("calls")
                if people.count + s.chats.count > 6 {
                    TextField(tr("search_people"), text: $query).modifier(Field()).autocorrectionDisabled().padding(.horizontal, 20).padding(.bottom, 8)
                }
                ForEach(s.chats.filter { match($0.name ?? "") }) { c in
                    Button { m.path.append(.chat(c.id)) } label: {
                        Line(title: c.name ?? tr("unknown_person"), sub: c.last.mine ? tr("you_prefix", shownText(c.last)) : shownText(c.last)) { Initial(name: c.name, size: 48) } trail: {
                            VStack(alignment: .trailing, spacing: 4) {
                                Text(clock(c.last.time)).font(.small).foregroundStyle(Color(.inkSoft))
                                if c.unread > 0 { Count(n: c.unread) }
                            }
                        }
                    }.buttonStyle(.plain)
                }
                if !rest.isEmpty { Text(tr("neighbours")).font(.heading).padding(.horizontal, 20).padding(.top, 16) }
                ForEach(rest, id: \.key) { id, name in
                    Button { m.path.append(.chat(id)) } label: { Line(title: name, sub: s.reach(id)) { Initial(name: name, size: 48) } trail: {} }.buttonStyle(.plain)
                }
                if s.chats.isEmpty && people.isEmpty { Text(tr("nobody")).font(.text).foregroundStyle(Color(.inkSoft)).padding(20) }
            }.padding(.bottom, 20)
        }.background(Color(.bg))
    }

    private func room(_ s: NodeState) -> some View {
        VStack(alignment: .leading, spacing: 6) {
            HStack { Text(tr("room_title")).font(.title22); Spacer(); if s.roomUnread > 0 { Count(n: s.roomUnread) } }
            if let l = s.roomLast { Text(verbatim: l.mine ? tr("you_prefix", shownText(l)) : "\(s.names[l.sender] ?? tr("no_card")): \(shownText(l))").font(.text).lineLimit(1) }
            Text(tr("room_public")).font(.small).foregroundStyle(Tint.radarMuted)
        }
        .foregroundStyle(.white).padding(18).frame(maxWidth: .infinity, alignment: .leading).background(Tint.sky, in: .rect(cornerRadius: 20)).padding(.horizontal, 16).padding(.vertical, 10)
    }
}

private struct Count: View {
    let n: Int
    var body: some View { Text(verbatim: n > 99 ? "99+" : "\(n)").font(.small).foregroundStyle(Color(.onLamp)).padding(.horizontal, 8).frame(minWidth: 26, minHeight: 26).background(Color(.lamp), in: .capsule) }
}

/// A private conversation, or the neighbourhood room.
struct ConversationView: View {
    @Environment(AppModel.self) private var m
    let chat: String
    @State private var list: [Message] = []
    @State private var draft = ""
    @State private var unheard = Set<String>()
    @State private var attached: Attachment?
    @State private var library = false
    @State private var browsing = false
    @State private var camera: CameraUse?
    @State private var item: PhotosPickerItem?
    /// Waits until the camera has closed, because two sheets cannot trade places.
    @State private var shot: Attachment?
    private enum CameraUse: String, Identifiable { case photo, film; var id: String { rawValue } }
    private var isRoom: Bool { chat == Engine.roomChat }

    var body: some View {
        let s = m.state, name = s.names[chat], blocked = s.blocked.contains(chat)
        VStack(spacing: 0) {
            if isRoom { Text(tr("room_warn")).font(.second).foregroundStyle(Tint.warnText).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20).padding(.vertical, 10).background(Tint.warnBg) }
            else if s.noRoute(chat) { Notice(title: tr("no_route"), text: tr("no_route_b")) }
            ScrollView {
                LazyVStack(spacing: isRoom ? 18 : 10) {
                    if isRoom { if list.isEmpty { Text(tr("room_empty")).font(.text).foregroundStyle(Color(.inkSoft)).frame(maxWidth: .infinity, alignment: .leading) } }
                    else { Label(tr("encrypted"), systemImage: "lock").font(.small).foregroundStyle(Color(.inkSoft)) }
                    ForEach(list) { x in if x.kind == .joined { Text(shownText(x)).font(.small).foregroundStyle(Color(.inkSoft)).multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(.vertical, 8) } else if isRoom { RoomRow(x: x, name: x.mine ? s.myName : s.names[x.sender], fresh: unheard.contains(x.key)) } else { Bubble(x: x, fresh: unheard.contains(x.key)) { m.path.append(.message(x.key)) } } }
                }.padding(16)
            }.defaultScrollAnchor(.bottom).scrollDismissesKeyboard(.interactively)
            if !isRoom, s.talk.from != nil { Label(tr("ptt_from", s.names[s.talk.from ?? ""] ?? tr("unknown_person")), systemImage: "waveform").font(.strong).foregroundStyle(Color(.bluetooth)).padding(12) }
            if let p = m.needs { Notice(title: tr(p), text: "", button: p.hasPrefix("need_") ? tr("open_settings") : nil, action: openSettings).onTapGesture { m.needs = nil } }
            if let p = m.voice.problem { Notice(title: tr(p), text: "", button: p == "need_mic" ? tr("open_settings") : nil, action: openSettings).onTapGesture { m.voice.problem = nil } }
            if isRoom && s.stealth { Notice(title: tr("stealth_room"), text: "", button: tr("stealth_leave")) { m.node.setStealth(false) } }
            composer(enabled: isRoom ? !s.stealth : (name != nil && !blocked), hint: tr(isRoom ? "write_room" : blocked ? "blocked_hint" : "write"), note: isRoom ? (s.noRoute(chat) ? tr("no_route_b") : nil) : name != nil && !blocked && !list.contains { !$0.mine || $0.status == .delivered } ? tr("first_note") : nil)
        }
        .background(Color(.bg)).foregroundStyle(Color(.ink))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .principal) {
                VStack(spacing: 0) {
                    Text(isRoom ? tr("room_title") : name ?? tr("unknown_person")).font(.heading).lineLimit(1)
                    if !isRoom { Text(s.reach(chat)).font(.small).foregroundStyle(Color(.inkSoft)).lineLimit(1) }
                }
            }
            if !isRoom, name != nil, !blocked {
                ToolbarItem(placement: .topBarTrailing) {
                    Menu {
                        Button(tr("voice_call"), systemImage: "phone") { m.call(chat, video: false) }
                        if CallCamera.exists { Button(tr("video_call"), systemImage: "video") { m.call(chat, video: true) } }
                    } label: { Image(systemName: "phone") }.disabled(s.call != nil).accessibilityLabel(tr("call")).accessibilityIdentifier("call")
                }
            }
            if !isRoom { ToolbarItem(placement: .topBarTrailing) { Button { m.path.append(.safety(chat)) } label: { Image(systemName: "lock.shield") }.accessibilityLabel(tr("safety")) } }
        }
        .task(id: s.revision) {
            let chat = chat
            (list, unheard) = await m.node.read({ ($0.messages(chat), $0.unheard(chat)) }, fallback: (list, unheard))
            m.node.opened(chat)
        }
        .onDisappear { m.node.opened(nil); m.voice.finish(send: false) }
        .photosPicker(isPresented: $library, selection: $item, matching: .any(of: [.images, .videos]))
        .onChange(of: item) { if let item { attached = .library(item) }; item = nil }
        .fileImporter(isPresented: $browsing, allowedContentTypes: [.item]) { if case .success(let u) = $0 { attached = .file(u) } }
        .fullScreenCover(item: $camera, onDismiss: { attached = shot; shot = nil }) { use in Camera(video: use == .film) { shot = $0; camera = nil }.ignoresSafeArea() }
        .sheet(item: $attached) { AttachView(what: $0, chat: chat) }
    }

    private func composer(enabled: Bool, hint: String, note: String?) -> some View {
        let on = enabled && !draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty
        return VStack(alignment: .leading, spacing: 6) {
            Divider()
            if let note { Text(note).font(.small).foregroundStyle(Color(.inkSoft)).padding(.horizontal, 16) }
            HStack(alignment: .bottom, spacing: 8) {
                if m.voice.recording == chat { RecordingBar() } else {
                    attachMenu.disabled(!enabled)
                    TextField(hint, text: $draft, axis: .vertical).lineLimit(1...5).padding(.vertical, 8).modifier(Field()).disabled(!enabled).accessibilityIdentifier("composer")
                }
                if !isRoom && enabled && draft.isEmpty { TalkButton(chat: chat) } else { Button { m.node.send(chat, draft); draft = "" } label: {
                    Image(systemName: "paperplane.fill").foregroundStyle(on ? Color(.onLamp) : Color(.outline)).frame(width: 52, height: 52).background(on ? Color(.lamp) : Color(.surfaceRaised), in: .rect(cornerRadius: 12))
                }.disabled(!on).accessibilityLabel(tr("send")).accessibilityIdentifier("send") }
            }.padding(.horizontal, 12).padding(.bottom, 10)
        }.background(Color(.bg))
    }

    private var attachMenu: some View {
        Menu {
            if Camera.exists {
                Button(tr("take_photo"), systemImage: "camera") { camera = .photo }
                Button(tr("record_video"), systemImage: "video") { camera = .film }
            }
            Button(tr("from_gallery"), systemImage: "photo.on.rectangle") { library = true }
            Button(tr("a_file"), systemImage: "doc") { browsing = true }
        } label: { Image(systemName: "paperclip").foregroundStyle(Color(.accent)).frame(width: 44, height: 52).contentShape(.rect) }
            .accessibilityLabel(tr("more")).accessibilityIdentifier("attach")
    }
}

/// What a message holds: words, a recording or a file.
private struct Content: View {
    let x: Message, fresh: Bool
    var body: some View {
        if x.kind == .voice { VoiceRow(x: x, fresh: fresh && !x.mine) } else if let n = x.file { FileCard(x: x, n: n) } else if x.kind == .help { HelpLine(id: x.text) } else { Text(shownText(x)).font(.text).textSelection(.enabled) }
    }
}

private struct RoomRow: View {
    let x: Message, name: String?, fresh: Bool
    var body: some View {
        HStack(alignment: .top, spacing: 12) {
            Initial(name: name, size: 40)
            VStack(alignment: .leading, spacing: 2) {
                HStack(spacing: 8) { Text(name ?? tr("no_card")).font(.strong); Text(clock(x.time)).font(.small).foregroundStyle(Color(.inkSoft)) }
                Content(x: x, fresh: fresh)
                if x.mine && x.status == .saved && x.kind != .help { Text(tr("st_saved")).font(.small).foregroundStyle(Color(.inkSoft)) }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.accessibilityElement(children: x.kind == .voice || x.kind == .file || x.kind == .help ? .contain : .combine)
    }
}

private struct Bubble: View {
    let x: Message, fresh: Bool
    let details: () -> Void
    var body: some View {
        let saved = x.mine && x.status == .saved
        let shape = UnevenRoundedRectangle(topLeadingRadius: x.mine ? 20 : 4, bottomLeadingRadius: 20, bottomTrailingRadius: 20, topTrailingRadius: x.mine ? 4 : 20)
        VStack(alignment: x.mine ? .trailing : .leading, spacing: 0) {
            Content(x: x, fresh: fresh).padding(.horizontal, 15).padding(.vertical, 10)
                .background(saved ? Color(.bg) : x.mine ? Color(.bubbleMine) : Color(.surfaceRaised), in: shape)
                .overlay { if saved { shape.stroke(Color(.outline), style: StrokeStyle(lineWidth: 1.5, dash: [6, 5])) } }
                .frame(maxWidth: 286, alignment: x.mine ? .trailing : .leading)
            if x.mine {
                Button(action: details) {
                    HStack(spacing: 5) { Image(systemName: statusIcon(x)); Text(verbatim: "\(statusText(x)) · \(clock(x.time))") }
                        .font(.small).foregroundStyle(statusColor(x)).multilineTextAlignment(.trailing).padding(6).frame(minHeight: 32).contentShape(.rect)
                }.buttonStyle(.plain)
            } else {
                Text(verbatim: x.via == ServerClient.via ? clock(x.time) : "\(clock(x.time)) · \(tr(x.via == Node.wifi ? "via_lan" : x.via == "device" ? "via_device" : "via_ble"))").font(.small).foregroundStyle(Color(.inkSoft)).padding(.horizontal, 6).padding(.vertical, 4)
            }
        }.frame(maxWidth: .infinity, alignment: x.mine ? .trailing : .leading)
    }
}

private func statusText(_ x: Message) -> String {
    let server = x.via == ServerClient.via
    return switch x.status {
    case .saved: tr("st_saved")
    case .expired: tr("st_expired")
    case .onWay: tr(server ? "st_server" : "st_way")
    default: tr(server ? "st_delivered" : x.via == Node.wifi ? "st_delivered_lan" : "st_delivered_ble")
    }
}
private func statusIcon(_ x: Message) -> String {
    switch x.status { case .saved: "clock"; case .expired: "exclamationmark.triangle"; case .onWay: x.via == ServerClient.via ? "house" : "iphone"; default: "checkmark" }
}
private func statusColor(_ x: Message) -> Color {
    switch x.status { case .saved: Color(.warning); case .expired: Color(.danger); case .onWay: Color(.accent); default: Color(.inkSoft) }
}

/// Where is your message?
struct MessageView: View {
    @Environment(AppModel.self) private var m
    let key: String
    @State private var x: Message?
    var body: some View {
        SubPage(title: tr("where_title")) {
            if let x {
                Text(shownText(x)).font(.text).lineLimit(4).padding(15).frame(maxWidth: .infinity, alignment: .leading).background(Color(.bubbleMine), in: .rect(cornerRadius: 20)).padding(.bottom, 8)
                step(true, tr("w_phone"), clock(x.time))
                if x.status == .onWay || (x.status == .delivered && x.via == ServerClient.via) { step(true, tr(x.via == ServerClient.via ? "w_server" : "w_near"), "") }
                step(x.status == .delivered, x.status == .delivered ? statusText(x) : tr("w_not_yet"), "")
                if x.status == .expired {
                    Text(tr("w_expired")).font(.text)
                    Button(tr("resend")) { m.node.resend(key); m.path.removeLast() }.buttonStyle(PrimaryButton())
                } else if x.status != .delivered {
                    Text(tr("w_keep", String(m.state.keepDays))).font(.second).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
                }
                if x.kind == .file { Text(tr("w_file")).font(.small).foregroundStyle(Color(.inkSoft)) }
                Text(tr("w_read")).font(.small).foregroundStyle(Color(.inkSoft))
            }
        }.task(id: m.state.revision) { let key = key; x = await m.node.read({ $0.message(key) }, fallback: nil) }
    }
    private func step(_ done: Bool, _ title: String, _ sub: String) -> some View {
        HStack(spacing: 16) {
            Image(systemName: "checkmark").opacity(done ? 1 : 0).foregroundStyle(Color(.onLamp)).frame(width: 34, height: 34)
                .background(done ? Color(.lamp) : Color(.bg), in: .circle).overlay(Circle().stroke(done ? Color(.lamp) : Color(.outline), lineWidth: 2)).accessibilityHidden(true)
            VStack(alignment: .leading) { Text(title).font(.strong); if !sub.isEmpty { Text(sub).font(.second).foregroundStyle(Color(.inkSoft)) } }
        }.padding(.vertical, 6)
    }
}

struct SafetyView: View {
    @Environment(AppModel.self) private var m
    let id: String
    @State private var sure = false
    var body: some View {
        let blocked = m.state.blocked.contains(id)
        SubPage(title: tr("safety")) {
            Text(m.state.names[id] ?? tr("unknown_person")).font(.heading)
            Text(tr("safety_body")).font(.text).foregroundStyle(Color(.inkSoft))
            if let a = Bytes.unhex(m.state.account), let b = Bytes.unhex(id) {
                let g = Crypto.safetyNumber(a, b).split(separator: " ").map(String.init)
                Grid(horizontalSpacing: 18, verticalSpacing: 10) {
                    GridRow { ForEach(0..<3) { Text(verbatim: g[$0]) } }
                    GridRow { ForEach(3..<6) { Text(verbatim: g[$0]) } }
                }.font(.title22).minimumScaleFactor(0.6).frame(maxWidth: .infinity).padding(20).background(Color(.surfaceRaised), in: .rect(cornerRadius: 20)).environment(\.layoutDirection, .leftToRight)
            }
            if !blocked { Switcher(title: tr("ptt_auto"), sub: tr(m.state.autoPlay.contains(id) && m.state.voiceMuted ? "ptt_auto_muted" : m.state.autoPlay.contains(id) ? "ptt_auto_on" : "ptt_auto_off"), on: Binding(get: { m.state.autoPlay.contains(id) && !m.state.voiceMuted }, set: { m.node.setAutoPlay(id, $0) })).padding(.top, 16) }
            Button(tr(blocked ? "unblock" : "block")) { m.node.setBlocked(id, !blocked) }.buttonStyle(QuietButton()).padding(.top, 16)
            Button(tr(sure ? "delete_sure" : "delete_chat")) { if sure { m.node.deleteChat(id); m.path = [] } else { sure = true } }.buttonStyle(QuietButton(color: Color(.danger)))
        }
    }
}
