import AVFoundation
import LockdownCore
import SwiftUI

private let field = Tint.radarInk, raised = Color(hex: 0x123B5C), soft = Tint.radarMuted, red = Color(hex: 0xC62F3B), scrim = Color(hex: 0x041A2B).opacity(0.7)

/// The whole life of a call: ringing, talking, and what to do when nobody answered.
struct CallScreen: View {
    @Environment(AppModel.self) private var m
    let v: CallView
    /// On the lock page: no name and no messages.
    var locked = false
    var body: some View {
        let who = locked ? tr("lock_call") : m.state.names[v.peer] ?? tr("unknown_person")
        Group {
            switch v.phase {
            case .active: ActiveCall(v: v, who: who, locked: locked)
            case .incoming:
                Waiting(who: who, line: tr(v.video ? "call_in_video" : "call_in")) {
                    Big(icon: "phone.down.fill", label: tr("decline"), color: red) { m.node.hangUp() }
                    if v.video { Big(icon: "phone.fill", label: tr("voice_only"), color: raised) { m.accept(video: false) } }
                    Big(icon: v.video ? "video.fill" : "phone.fill", label: tr("accept"), color: Tint.radarServer, ink: field) { m.accept(video: v.video) }
                }
            case .ended:
                Waiting(who: who, line: tr(v.end == .busy ? "busy" : v.end == .offline ? "offline_call" : "no_answer")) {
                    Big(icon: "bubble.left.fill", label: tr("write_msg"), color: raised) { m.node.closeEnded(); m.openChat(v.peer) }
                    Big(icon: v.video ? "video.fill" : "phone.fill", label: tr("call_again"), color: Tint.radarServer, ink: field) { m.call(v.peer, video: v.video) }
                }
            default:
                Waiting(who: who, line: tr(v.phase == .ringing ? "ringing" : "calling")) { Big(icon: "phone.down.fill", label: tr("end_call"), color: red) { m.node.hangUp() } }
            }
        }
        .foregroundStyle(.white).environment(\.colorScheme, .dark)
        .overlay(alignment: .top) { if let n = m.needs { Notice(title: tr(n), text: "", button: n.hasPrefix("need_") ? tr("open_settings") : nil, action: openSettings).onTapGesture { m.needs = nil } } }
    }
}

private struct Portrait: View {
    let name: String
    var body: some View {
        ZStack {
            Circle().fill(.white.opacity(0.08)).frame(width: 196, height: 196)
            Circle().fill(.white.opacity(0.13)).frame(width: 160, height: 160)
            Text(name.first.map(String.init) ?? "?").font(.display).foregroundStyle(field).frame(width: 132, height: 132).background(.white, in: .circle)
        }.accessibilityHidden(true)
    }
}

private struct Waiting<Buttons: View>: View {
    @Environment(AppModel.self) private var m
    let who: String, line: String
    @ViewBuilder let buttons: Buttons
    var body: some View {
        VStack(spacing: 10) {
            HStack {
                Button { if m.state.call == nil { m.node.closeEnded() } else { m.folded = true } } label: { Image(systemName: "chevron.down").frame(width: 48, height: 48) }.accessibilityLabel(tr("back"))
                Spacer()
            }.padding(.horizontal, 8)
            Spacer()
            Portrait(name: who).padding(.bottom, 8)
            Text(who).font(.display).multilineTextAlignment(.center).lineLimit(2)
            Text(line).font(.text).foregroundStyle(soft).multilineTextAlignment(.center).accessibilityIdentifier("callLine")
            Spacer()
            HStack(alignment: .top) { buttons }.padding(.horizontal, 12).padding(.bottom, 40)
        }.padding(.horizontal, 8).frame(maxWidth: .infinity, maxHeight: .infinity).background { Tint.sky.ignoresSafeArea() }
    }
}

private struct Big: View {
    let icon: String, label: String, color: Color
    var ink = Color.white
    let action: () -> Void
    var body: some View {
        Button(action: action) {
            VStack(spacing: 8) {
                Image(systemName: icon).font(.system(size: 26)).foregroundStyle(ink).frame(width: 72, height: 72).background(color, in: .circle)
                Text(label).font(.label).multilineTextAlignment(.center)
            }.frame(maxWidth: .infinity)
        }.buttonStyle(.plain).accessibilityLabel(label)
    }
}

private struct ActiveCall: View {
    @Environment(AppModel.self) private var m
    let v: CallView, who: String, locked: Bool
    @State private var writing = false
    @State private var draft = ""

    var body: some View {
        let text = !locked && (writing || v.level == .chat)
        VStack(spacing: 0) {
            ZStack(alignment: .topLeading) {
                if v.level == .video {
                    Remote().accessibilityHidden(true)
                    if !text { Mine().frame(width: 96, height: 128).clipShape(.rect(cornerRadius: 12)).overlay(RoundedRectangle(cornerRadius: 12).stroke(.white, lineWidth: 2)).padding(.top, 72).padding(.trailing, 16).frame(maxWidth: .infinity, alignment: .trailing).accessibilityHidden(true) }
                }
                if text { Words(id: v.peer).background(v.level == .video ? scrim : field) }
                else if v.level != .video { Portrait(name: locked ? "" : who).frame(maxWidth: .infinity, maxHeight: .infinity).background(Tint.sky) }
                head
            }.frame(maxWidth: .infinity, maxHeight: .infinity)
            VStack(alignment: .leading, spacing: 12) {
                levels
                if m.state.callDirect { Text(tr("call_direct")).font(.small).foregroundStyle(soft).accessibilityIdentifier("callDirect") }
                else if !locked, let r = v.route, !r.isEmpty { RouteLine(links: r, who: who, down: v.level < wanted) }
                Text(tr(note)).font(.small).foregroundStyle(soft).accessibilityIdentifier("callNote")
                if text { write }
                controls
            }.padding(16).background { field.ignoresSafeArea() }
        }.background { field.ignoresSafeArea() }
    }

    private var head: some View {
        HStack(spacing: 6) {
            Button { m.folded = true } label: { Image(systemName: "chevron.down").frame(width: 48, height: 48).background(scrim, in: .circle) }.buttonStyle(.plain).accessibilityLabel(tr("back"))
            VStack(alignment: .leading, spacing: 0) {
                Text(who).font(.heading).lineLimit(1)
                TimelineView(.periodic(from: m.state.callSince, by: 1)) { t in
                    let ms = Int(max(0, t.date.timeIntervalSince(m.state.callSince)) * 1000)
                    Text(verbatim: v.level == .chat ? tr("voice_paused") : minutes(ms)).font(.small).monospacedDigit().foregroundStyle(soft)
                }
            }.padding(.horizontal, 14).padding(.vertical, 6).background(scrim, in: .rect(cornerRadius: 12))
        }.padding(12)
    }

    /// What the person asked for: a video call unless they lowered it.
    private var wanted: Level { min(v.cap, v.video ? .video : .voice) }
    private var note: String {
        if v.cap == .chat { return v.possible > .chat ? "you_paused" : "too_weak" }
        if v.level == .chat { return "too_weak" }
        if v.level < wanted { return "video_weak" }
        return v.level < v.possible && v.video ? "can_video" : "level_auto"
    }

    private var levels: some View {
        let all: [(Level, String)] = (v.video ? [(.video, "l_video")] : []) + [(.voice, "l_voice"), (.chat, "l_chat")]
        return HStack(spacing: 4) {
            ForEach(all, id: \.0) { l, t in
                let on = v.level == l, can = l <= v.possible
                Button { m.node.callLevel(l) } label: {
                    Text(tr(t)).font(.label).foregroundStyle(on ? field : can ? .white : soft.opacity(0.5)).frame(maxWidth: .infinity, minHeight: 48).background(on ? Tint.radarServer : .clear, in: .rect(cornerRadius: 12)).contentShape(.rect)
                }.buttonStyle(.plain).disabled(!can).accessibilityAddTraits(on ? .isSelected : [])
            }
        }.padding(4).background(raised, in: .rect(cornerRadius: 16))
    }

    private var write: some View {
        HStack(spacing: 8) {
            TextField("", text: $draft, prompt: Text(tr("write")).foregroundStyle(soft), axis: .vertical).lineLimit(1...3).font(.text).padding(.horizontal, 16).padding(.vertical, 10).frame(minHeight: 52).background(raised, in: .rect(cornerRadius: 26))
            Button { m.node.send(v.peer, draft); draft = "" } label: { Image(systemName: "paperplane.fill").foregroundStyle(field).frame(width: 52, height: 52).background(Tint.radarServer, in: .circle) }
                .buttonStyle(.plain).disabled(draft.trimmingCharacters(in: .whitespacesAndNewlines).isEmpty).accessibilityLabel(tr("send"))
        }
    }

    private var controls: some View {
        HStack {
            control(m.state.muted ? "mic.slash.fill" : "mic.fill", "mute", on: m.state.muted) { m.node.mute(!m.state.muted) }
            Spacer()
            control("speaker.wave.2.fill", "speaker", on: m.state.speaker) { m.node.speaker(!m.state.speaker) }
            Spacer()
            if v.level == .video { control("arrow.triangle.2.circlepath.camera.fill", "flip") { m.node.turnCamera() }; Spacer() }
            if !locked, v.level != .chat { control("bubble.left.fill", "write", on: writing) { writing.toggle() }; Spacer() }
            Button { m.node.hangUp() } label: { Image(systemName: "phone.down.fill").font(.system(size: 24)).frame(width: 64, height: 64).background(red, in: .circle) }.buttonStyle(.plain).accessibilityLabel(tr("end_call"))
        }
    }
    private func control(_ icon: String, _ label: String, on: Bool = false, _ action: @escaping () -> Void) -> some View {
        Button(action: action) { Image(systemName: icon).foregroundStyle(on ? field : .white).frame(width: 56, height: 56).background(on ? .white : raised, in: .circle) }
            .buttonStyle(.plain).accessibilityLabel(tr(label)).accessibilityAddTraits(on ? .isSelected : [])
    }
}

/// Every station between the two phones, with the response time of each link. The slowest is dashed when the call had to come down.
private struct RouteLine: View {
    let links: [PathLink], who: String, down: Bool
    var body: some View {
        let slowest = down ? links.map(\.ms).max() ?? -1 : -1
        ViewThatFits(in: .horizontal) {
            row(slowest)
            ScrollView(.horizontal) { row(slowest) }
        }.accessibilityElement(children: .combine)
    }
    private func row(_ slowest: Int) -> some View {
        HStack(alignment: .top, spacing: 6) {
            stop(tr("you"))
            ForEach(Array(links.enumerated()), id: \.offset) { i, l in
                let slow = l.ms >= 0 && l.ms == slowest
                VStack(spacing: 4) {
                    Bar().stroke(slow ? Color(hex: 0xFFC857) : Tint.radarServer, style: StrokeStyle(lineWidth: 4, dash: slow ? [7, 5] : [])).frame(height: 4)
                    Text(l.ms < 0 ? tr("not_measured") : tr("ms", String(l.ms))).font(.small).foregroundStyle(soft).lineLimit(1)
                }.frame(minWidth: 56).padding(.top, 8)
                stop(i == links.count - 1 ? who : l.name)
            }
        }
    }
    private func stop(_ t: String) -> some View { Text(t).font(.small).lineLimit(2).frame(maxWidth: 72) }
    private struct Bar: Shape { func path(in r: CGRect) -> Path { Path { $0.move(to: CGPoint(x: r.minX, y: r.midY)); $0.addLine(to: CGPoint(x: r.maxX, y: r.midY)) } } }
}

/// The conversation during the call. The same messages as in the chat.
private struct Words: View {
    @Environment(AppModel.self) private var m
    let id: String
    @State private var list: [Message] = []
    var body: some View {
        ScrollView {
            LazyVStack(spacing: 8) {
                ForEach(list) { x in
                    Text(shownText(x)).font(.text).foregroundStyle(x.mine ? field : .white).padding(.horizontal, 15).padding(.vertical, 10)
                        .background(x.mine ? Tint.radarServer : raised, in: .rect(cornerRadius: 20)).frame(maxWidth: 270, alignment: x.mine ? .trailing : .leading).frame(maxWidth: .infinity, alignment: x.mine ? .trailing : .leading)
                }
            }.padding(16).padding(.top, 64)
        }.defaultScrollAnchor(.bottom)
        .task(id: m.state.revision) {
            let id = id
            list = await m.node.read({ Array($0.messages(id).suffix(50)) }, fallback: list)
            m.node.opened(id)
        }.onDisappear { m.node.opened(nil) }
    }
}

/// Shown above the other pages while a call goes on behind them.
struct CallBar: View {
    @Environment(AppModel.self) private var m
    let v: CallView
    var body: some View {
        Button { m.folded = false } label: {
            Label(tr(v.phase == .incoming ? "call_in" : "back_to_call"), systemImage: "phone.fill").font(.strong).foregroundStyle(field).frame(maxWidth: .infinity, minHeight: 48).background { Tint.radarServer.ignoresSafeArea(edges: .top) }
        }.buttonStyle(.plain)
    }
}

private struct Remote: UIViewRepresentable {
    @Environment(AppModel.self) private var m
    func makeUIView(context: Context) -> RemotePicture { let v = RemotePicture(); m.node.attach(v); return v }
    func updateUIView(_ v: RemotePicture, context: Context) {}
}

/// My own picture, as the camera sees it.
private struct Mine: UIViewRepresentable {
    @Environment(AppModel.self) private var m
    final class Preview: UIView { override class var layerClass: AnyClass { AVCaptureVideoPreviewLayer.self } }
    func makeUIView(context: Context) -> Preview {
        let v = Preview(), l = v.layer as! AVCaptureVideoPreviewLayer
        v.backgroundColor = UIColor(raised)
        l.videoGravity = .resizeAspectFill; l.session = m.node.camera.session
        return v
    }
    func updateUIView(_ v: Preview, context: Context) {}
}
