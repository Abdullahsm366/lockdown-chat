import LockdownCore
import SwiftUI

private let r1 = 72.0, r2 = 122.0, r3 = 168.0
private let fieldW = 340.0, fieldH = 346.0

/// Distance of a blip from the centre. Signal strength, not distance.
private func radius(_ rssi: Int) -> Double {
    if rssi >= -65 { return 46 + Double(min(max(-rssi - 35, 0), 30)) / 30 * (r1 - 50) }
    if rssi >= -79 { return r1 + 8 + Double(-rssi - 66) / 13 * (r2 - r1 - 16) }
    return r2 + 6 + Double(min(max(-rssi - 80, 0), 20)) / 20 * (r3 - r2 - 22)
}

/// A stable angle per device taken from its id, shifted to avoid overlap. It is not a direction.
private func layout(_ list: [Blip]) -> [String: CGPoint] {
    var out: [String: CGPoint] = [:]
    // The strength words on the rings are reserved
    var taken = [r1, r2, r3].map { CGPoint(x: $0 * 0.5, y: $0 * 0.866 - 10) }
    for b in list {
        guard let rssi = b.rssi else { continue }
        let r = radius(rssi)
        let start = b.id.unicodeScalars.reduce(UInt32(17)) { $0 &* 31 &+ $1.value } % 360
        var best = CGPoint.zero, free = -1.0
        for i in 0..<24 {
            let a = Double(start + UInt32(i) * 15) * .pi / 180, p = CGPoint(x: r * cos(a), y: r * sin(a))
            let f = taken.map { min(1, max(abs(p.x - $0.x) / 84, abs(p.y - $0.y) / 66)) }.min() ?? 1
            if f > free { free = f; best = p }
        }
        out[b.id] = best; taken.append(best)
    }
    return out
}

struct RadarView: View {
    @Environment(AppModel.self) private var m
    @State private var filter = 0
    @State private var picked: Blip?
    @State private var shown = false

    private var s: NodeState { m.state }
    private func list(_ f: Int) -> [Blip] { f == 0 ? s.blips : s.blips.filter { ($0.kind == .server) == (f == 1) } }

    var body: some View {
        ScrollView {
            VStack(spacing: 0) {
                VStack(spacing: 0) {
                    HStack {
                        Text(tr("around")).font(.title22).foregroundStyle(.white).accessibilityAddTraits(.isHeader)
                        Spacer()
                        let on = s.visible && !s.stealth && (s.wifiOn || s.bluetoothOn && s.bluetooth == .on)
                        if !s.off { Button { m.stopping = true } label: {
                            Label(tr("off_stop"), systemImage: "power").font(.strong).foregroundStyle(.white).padding(.horizontal, 14).frame(minHeight: 44).background(.white.opacity(0.14), in: .capsule)
                        }.buttonStyle(.plain).accessibilityLabel(tr("off_ask_short")).accessibilityIdentifier("stopAll") }
                        if !s.off { Button { m.tab = .settings } label: {
                            HStack(spacing: 8) { Circle().fill(on ? Color(hex: 0x74D6A4) : Tint.radarMuted).frame(width: 10, height: 10); Text(tr(on ? "seen" : "hidden")).font(.strong) }
                                .foregroundStyle(.white).padding(.horizontal, 14).frame(minHeight: 44).background(.white.opacity(0.14), in: .capsule)
                        }.buttonStyle(.plain) }
                    }.frame(minHeight: 44).padding(.horizontal, 20)
                    Field2D(list: Array(list(filter).filter { $0.rssi != nil }.prefix(12)), off: s.off) { picked = $0 }
                    Text(tr("radar_note")).font(.small).foregroundStyle(Tint.radarMuted).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20).padding(.bottom, 12)
                }.background { Tint.sky.padding(.top, -1000) }

                notices
                HStack(spacing: 8) {
                    chip(0, "f_all"); chip(1, "f_servers"); chip(2, "bluetooth")
                    Spacer(minLength: 0)
                }.padding(.horizontal, 20).padding(.top, 12)
                if s.phase == .online {
                    Button { m.tab = .hood } label: {
                        HStack(spacing: 12) { Image(systemName: "house").foregroundStyle(Color(.accent)); Text(tr("members_line", String(s.online.count), s.serverName)).font(.second).multilineTextAlignment(.leading); Spacer(minLength: 0) }
                            .padding(14).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12)).padding(.horizontal, 20).padding(.vertical, 8)
                    }.buttonStyle(.plain)
                } else if s.servers.isEmpty && !s.off && !s.serversOff {
                    Button(tr("scan_server")) { m.path.append(.join) }.buttonStyle(PrimaryButton()).padding(.horizontal, 20).padding(.vertical, 8)
                }
                ForEach(list(filter)) { b in
                    Button { picked = b } label: {
                        Line(title: b.name ?? tr("no_name"), sub: b.detail) { KindBadge(kind: b.kind, name: b.name) } trail: {
                            if let r = b.rssi { VStack(alignment: .trailing, spacing: 3) { Bars(rssi: r); Text(strength(r)).font(.small).foregroundStyle(Color(.inkSoft)) } }
                        }
                    }.buttonStyle(.plain)
                }
                if s.blips.isEmpty && s.bluetooth == .on && !s.off {
                    VStack(alignment: .leading, spacing: 12) {
                        Text(tr("empty_t")).font(.title22); Text(tr("empty_b")).foregroundStyle(Color(.inkSoft)); Text(tr("empty_1")); Text(tr("empty_2"))
                        Button(tr("write_msg")) { m.tab = .chats }.buttonStyle(PrimaryButton())
                    }.font(.text).padding(24)
                }
                Button { m.path.append(.tech) } label: {
                    HStack { Text(tr("your_tech")).font(.strong); Spacer(); Image(systemName: "chevron.forward").foregroundStyle(Color(.inkSoft)) }.padding(.horizontal, 20).frame(minHeight: 56).contentShape(.rect)
                }.buttonStyle(.plain)
                Text(tr("wifi_limit")).font(.small).foregroundStyle(Color(.inkSoft)).frame(maxWidth: .infinity, alignment: .leading).padding(.horizontal, 20).padding(.bottom, 20)
            }
        }
        .background(Color(.bg))
        .background(alignment: .top) { Color(.skyTop).frame(height: 120).ignoresSafeArea() }
        .onAppear { shown = true; m.node.setRadar(true) }
        .onDisappear { shown = false; m.node.setRadar(false) }
        .sheet(item: $picked) { b in BlipSheet(blip: s.blips.first { $0.id == b.id } ?? b) { picked = nil } }
    }

    @ViewBuilder private var notices: some View {
        if let h = s.urgentHelp.first { Notice(title: heading(h), text: s.urgentHelp.count > 1 ? tr("help_and_more", String(s.urgentHelp.count - 1)) : h.place, button: tr("show")) { m.tab = .help; m.path = s.urgentHelp.count > 1 ? [] : [.help(h.id)] } }
        if let c = s.invite {
            Notice(title: tr("invite", c.name), text: tr("invite_b"), button: tr("join")) { m.node.answerInvite(c.id, true) }
            Button(tr("not_now")) { m.node.answerInvite(c.id, false) }.font(.strong).frame(minHeight: 44)
        }
        if s.localDenied { Notice(title: tr("need_lan"), text: tr("need_lan_b"), button: tr("open_settings"), action: openSettings) }
        switch s.off ? .on : s.bluetooth {
        case .denied: Notice(title: tr("need_ble"), text: tr("need_ble_b"), button: tr("open_settings"), action: openSettings)
        case .off: Notice(title: tr("ble_off"), text: tr("ble_off_b"))
        default: EmptyView()
        }
        if let last = s.servers.first, s.phase != .online, s.phase != .connecting, !s.off, !s.serversOff {
            Notice(title: tr("lost", last.name), text: tr(s.problem ?? "lost_b"), button: tr("retry")) { m.node.connect(last) }
        }
    }

    private func chip(_ i: Int, _ t: String) -> some View {
        Button { filter = i } label: {
            Text(verbatim: "\(tr(t)) \(list(i).count)").font(.strong).lineLimit(1).minimumScaleFactor(0.8).foregroundStyle(filter == i ? Color(.bg) : Color(.ink))
                .padding(.horizontal, 16).frame(minHeight: 44).background(filter == i ? Color(.ink) : Color(.surfaceRaised), in: .capsule)
        }.buttonStyle(.plain).accessibilityAddTraits(filter == i ? .isSelected : [])
    }
}

private struct Field2D: View {
    let list: [Blip], off: Bool
    let pick: (Blip) -> Void
    @Environment(\.accessibilityReduceMotion) private var still
    @State private var saving = ProcessInfo.processInfo.isLowPowerModeEnabled

    var body: some View {
        let at = layout(list)
        ZStack {
            Stars { p, s in hypot(p.x - s.width / 2, p.y - s.height / 2) < r3 + 10 }
            ring(r1)
            ring(r2)
            ring(r3)
            if !still && !saving && !off { pulse }
            label(r1, "s3")
            label(r2, "s2")
            label(r3, "s1")
            Text(tr("you")).font(.small).foregroundStyle(Tint.radarInk).frame(width: 42, height: 42).background(.white, in: .circle)
            ForEach(list) { b in spot(b, at[b.id]) }
        }
        .dynamicTypeSize(...DynamicTypeSize.large)
        .frame(width: fieldW, height: fieldH)
        // Positions do not mirror with the language
        .environment(\.layoutDirection, .leftToRight)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(tr("radar_cd", String(list.count)))
        .onReceive(NotificationCenter.default.publisher(for: .NSProcessInfoPowerStateDidChange).receive(on: RunLoop.main)) { _ in
            saving = ProcessInfo.processInfo.isLowPowerModeEnabled
        }
    }

    private func ring(_ r: CGFloat) -> some View {
        Circle().stroke(Color.white.opacity(0.28), lineWidth: 1.5).frame(width: r * 2, height: r * 2)
    }

    private func label(_ r: CGFloat, _ key: String) -> some View {
        let x: CGFloat = r * 0.5, y: CGFloat = r * 0.866 - 10
        return Text(tr(key)).font(.small).foregroundStyle(Tint.radarMuted).offset(x: x, y: y)
    }

    private var pulse: some View {
        TimelineView(.animation(minimumInterval: 1.0 / 30.0)) { t in
            let phase: Double = t.date.timeIntervalSinceReferenceDate.truncatingRemainder(dividingBy: 3.2) / 3.2
            let v: Double = 0.1 + 0.9 * phase
            let side: Double = r3 * 2 * v
            Circle().stroke(Tint.radarServer.opacity((1 - v) * 0.8), lineWidth: 2).frame(width: side, height: side).frame(width: r3 * 2, height: r3 * 2)
        }
    }

    @ViewBuilder private func spot(_ b: Blip, _ p: CGPoint?) -> some View {
        if let p {
            let mx: CGFloat = fieldW / 2 - 44, my: CGFloat = fieldH / 2 - 26
            let x: CGFloat = min(max(p.x, -mx), mx), y: CGFloat = min(max(p.y, -my), my)
            Button { pick(b) } label: { Spot(b: b) }.buttonStyle(.plain).offset(x: x, y: y)
        }
    }
}

private struct Spot: View {
    let b: Blip
    var body: some View {
        VStack(spacing: b.kind == .person ? 7 : 2) {
            switch b.kind {
            case .server: Image(systemName: "house.fill").foregroundStyle(Tint.radarInk).frame(width: 40, height: 40).background(Tint.radarServer, in: .rect(cornerRadius: 10))
            case .person: ZStack {
                RoundedRectangle(cornerRadius: 6).fill(Tint.radarBluetooth).frame(width: 32, height: 32).rotationEffect(.degrees(45))
                Text(b.name?.prefix(1) ?? "").font(.strong).foregroundStyle(Tint.radarInk)
            }
            case .bluetooth: Rectangle().stroke(Tint.radarBluetooth, lineWidth: 2).frame(width: 13, height: 13).rotationEffect(.degrees(45)).padding(2)
            }
            Text(b.name ?? tr("no_name")).font(.small).foregroundStyle(b.kind == .bluetooth ? Tint.radarMuted : .white).lineLimit(1)
        }.frame(width: 88).frame(minHeight: 48).contentShape(.rect)
    }
}

private struct BlipSheet: View {
    @Environment(AppModel.self) private var m
    let blip: Blip
    let close: () -> Void
    var body: some View {
        VStack(alignment: .leading, spacing: 14) {
            HStack(spacing: 14) {
                KindBadge(kind: blip.kind, name: blip.name)
                VStack(alignment: .leading) { Text(blip.name ?? tr("no_name")).font(.title22); Text(blip.detail).font(.second).foregroundStyle(Color(.inkSoft)) }
            }
            if let r = blip.rssi { HStack(spacing: 10) { Bars(rssi: r); Text(verbatim: "\(strength(r)) · \u{2066}\(r) dBm\u{2069}").font(.text).foregroundStyle(Color(.inkSoft)) } }
            if let id = blip.person {
                Text(tr("can_chat")).font(.text)
                Button(tr("write_msg")) { close(); m.path.append(.chat(id)) }.buttonStyle(PrimaryButton())
                Button(tr("safety")) { close(); m.path.append(.safety(id)) }.buttonStyle(QuietButton())
            } else if blip.kind == .server {
                Button(tr("tab_room")) { close(); m.tab = .hood }.buttonStyle(PrimaryButton())
            } else { Text(tr("not_app")).font(.text).foregroundStyle(Color(.inkSoft)) }
            Spacer(minLength: 0)
        }.padding(24).foregroundStyle(Color(.ink)).presentationDetents([.medium]).presentationDragIndicator(.visible).presentationBackground(Color(.surface))
    }
}
