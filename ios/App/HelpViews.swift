import CoreLocation
import LockdownCore
import SwiftUI

extension Help.Kind {
    var name: String { tr("help_\(rawValue)") }
    var icon: String {
        switch self { case .rescue: "lifepreserver"; case .medical: "stethoscope"; case .water: "drop"; case .food: "fork.knife"; case .help: "hand.raised"; case .general: "megaphone" }
    }
    var back: Color { self == .rescue ? Tint.rescue : self == .medical ? Tint.medicalBg : Color(.surfaceRaised) }
    var front: Color { self == .rescue ? .white : self == .medical ? Tint.medicalText : Color(.ink) }
    /// A few words to press instead of writing.
    var quick: [String] { tr("help_\(rawValue)_quick").components(separatedBy: "|") }
}

private extension Help {
    /// A new row for each state. A row that moved to another group while a page covered the list kept its old words.
    var version: String { "\(id) \(v) \(state.rawValue)" }
}

/// "Rescue, 3 people". It also goes to apps that do not know requests.
func heading(_ h: Help) -> String {
    if h.isFinal { return tr("help_ended_line", h.kind.name) }
    guard let n = h.people else { return h.kind.name }
    return "\(h.kind.name), \(people(n))"
}
private func people(_ n: Int) -> String { n == 1 ? tr("person_one") : tr("person_many", String(n)) }

private struct KindIcon: View {
    let kind: Help.Kind, size: CGFloat
    var body: some View { Image(systemName: kind.icon).font(.system(size: size * 0.46)).foregroundStyle(kind.front).frame(width: size, height: size).background(kind.back, in: .rect(cornerRadius: size * 0.29)).accessibilityHidden(true) }
}

extension NodeState {
    var urgentHelp: [Help] { helps.filter { h in !devices.contains { $0.id == h.owner } }.filter { $0.owner != myId && $0.kind.isUrgent && !blocked.contains($0.owner) && [.open, .helped, .unconfirmed].contains($0.phase(nowMs())) } }
    var myOpenHelp: [Help] { helps.filter { $0.owner == myId && !$0.isFinal } }

    /// What is true about a request, and nothing more. It never says that help arrived.
    func words(_ h: Help) -> (title: String, sub: String) {
        let mine = h.owner == myId, phase = h.phase(nowMs())
        if phase == .ended { return (tr("help_ended"), tr("help_ended_b")) }
        if mine && !h.sent { return problem == "e_blocked" ? (tr("help_refused"), tr("help_refused_b")) : (tr("help_unsent"), tr("help_unsent_b")) }
        switch phase {
        case .helped: return (tr("help_coming"), tr(mine ? "help_coming_mine" : "help_coming_b"))
        case .unconfirmed: return mine ? (tr("help_arrived"), tr("help_coming_mine")) : (tr("help_unconfirmed"), tr("help_dont_wait"))
        case .noNews: return mine ? (tr("help_still"), tr("help_no_promise")) : (tr("help_no_news", clock(h.created)), tr("help_no_news_b"))
        default:
            if mine { return (h.computers == 0 ? tr("help_sent") : h.computers == 1 ? tr("help_copied_one") : tr("help_copied", String(h.computers)), tr("help_no_promise")) }
            return (tr(h.kind == .general ? "help_no_answer" : "help_nobody"), tr("help_dont_wait"))
        }
    }
}

/// Everything people ask for. The most urgent first.
struct HelpView: View {
    @Environment(AppModel.self) private var m
    @State private var filter: Help.Kind?

    var body: some View {
        let s = m.state, now = nowMs(), all = s.helps.filter { filter == nil || $0.kind == filter }
        let mine = all.filter { $0.owner == s.myId && !$0.isFinal }, others = all.filter { $0.owner != s.myId }
        let quiet = others.filter { $0.phase(now) == .noNews }, current = others.filter { !$0.isFinal && $0.phase(now) != .noNews }
        let ended = all.filter { $0.isFinal && $0.changed > now - 86_400_000 }
        ScrollView {
            LazyVStack(alignment: .leading, spacing: 0) {
                HStack {
                    TabTitle(text: tr("tab_help"))
                    Button { m.path.append(.helpSounds) } label: { Image(systemName: "bell").foregroundStyle(Color(.accent)).frame(width: 44, height: 44) }.accessibilityLabel(tr("help_sounds")).accessibilityIdentifier("helpSounds").padding(.trailing, 12)
                }
                Button(tr("help_ask")) { m.path.append(.helpPick) }.buttonStyle(RedButton()).accessibilityIdentifier("askHelp").padding(.horizontal, 20).padding(.vertical, 12)
                ScrollView(.horizontal) {
                    HStack(spacing: 8) { Chip(text: tr("f_all"), on: filter == nil) { filter = nil }; ForEach(Help.Kind.allCases, id: \.self) { k in Chip(text: k.name, on: filter == k) { filter = k } } }.padding(.horizontal, 20)
                }.scrollIndicators(.hidden).padding(.bottom, 8)
                group("help_mine", mine); group("help_first", current); group("help_quiet", quiet); group("help_ended", ended)
                if mine.isEmpty && others.filter({ !$0.isFinal }).isEmpty && ended.isEmpty { Text(tr("help_none")).font(.text).foregroundStyle(Color(.inkSoft)).multilineTextAlignment(.center).frame(maxWidth: .infinity).padding(32) }
            }.padding(.bottom, 20)
        }.background(Color(.bg))
    }

    @ViewBuilder private func group(_ title: String, _ list: [Help]) -> some View {
        if !list.isEmpty {
            Text(tr(title)).font(.label).foregroundStyle(Color(.inkSoft)).accessibilityAddTraits(.isHeader).padding(.horizontal, 20).padding(.top, 12)
            ForEach(list, id: \.version) { h in Button { m.path.append(.help(h.id)) } label: { row(h) }.buttonStyle(.plain).accessibilityIdentifier("help.\(h.kind.rawValue)") }
        }
    }
    private func row(_ h: Help) -> some View {
        let s = m.state, blocked = s.blocked.contains(h.owner), w = s.words(h), phase = h.phase(nowMs())
        // Of someone I blocked only the kind and the place, until it is opened
        let line = blocked ? h.place : [h.details, h.place].filter { !$0.isEmpty }.joined(separator: ". ")
        return HStack(alignment: .top, spacing: 12) {
            KindIcon(kind: h.kind, size: 48)
            VStack(alignment: .leading, spacing: 2) {
                HStack(alignment: .firstTextBaseline) { Text(heading(h)).font(.strong); Spacer(); Text(clock(h.created)).font(.small).foregroundStyle(Color(.inkSoft)) }
                if !h.isFinal { Text(verbatim: line.isEmpty ? tr("help_no_details") : "\u{2068}\(line)\u{2069}").font(.second).lineLimit(2) }
                Text(blocked ? tr("help_blocked") : h.offered != nil && !h.isFinal ? tr("help_you_offered") : w.title).font(.label).foregroundStyle(phase == .helped ? Color(.accent) : h.kind.isUrgent && !h.isFinal ? Tint.medicalText : Color(.inkSoft))
                if h.isNew && !h.isFinal { Text(tr("help_new")).font(.small).foregroundStyle(Color(.inkSoft)) }
            }.frame(maxWidth: .infinity, alignment: .leading)
        }.padding(.horizontal, 20).padding(.vertical, 12).contentShape(.rect).accessibilityElement(children: .combine)
    }
}

struct RedButton: ButtonStyle {
    @Environment(\.isEnabled) private var on
    func makeBody(configuration c: Configuration) -> some View {
        c.label.font(.heading).multilineTextAlignment(.center).padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 60)
            .foregroundStyle(on ? .white : Color(.inkSoft)).background(on ? Tint.rescue : Color(.surfaceRaised), in: .rect(cornerRadius: 12)).opacity(c.isPressed ? 0.8 : 1)
    }
}

private struct Chip: View {
    let text: String, on: Bool
    let go: () -> Void
    var body: some View {
        Button(action: go) { Text(text).font(.label).foregroundStyle(on ? Color(.onLamp) : Color(.ink)).padding(.horizontal, 16).frame(minHeight: 44).background(on ? Color(.lamp) : Color(.surfaceRaised), in: .capsule) }
            .buttonStyle(.plain).accessibilityAddTraits(on ? .isSelected : [])
    }
}

struct HelpPickView: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        ScrollView {
            LazyVGrid(columns: [GridItem(.flexible(), spacing: 12), GridItem(.flexible())], spacing: 12) {
                ForEach(Help.Kind.allCases, id: \.self) { k in
                    Button { m.path.append(.helpForm(k)) } label: {
                        VStack(alignment: .leading, spacing: 4) {
                            Image(systemName: k.icon).font(.system(size: 34)).accessibilityHidden(true)
                            Spacer(minLength: 16)
                            Text(k.name).font(.title22)
                            Text(tr("help_\(k.rawValue)_b")).font(.small).multilineTextAlignment(.leading)
                        }.foregroundStyle(k.front).padding(18).frame(maxWidth: .infinity, minHeight: 156, alignment: .leading).background(k.back, in: .rect(cornerRadius: 20))
                    }.buttonStyle(.plain).accessibilityIdentifier("pick.\(k.rawValue)")
                }
            }.padding(20)
            Text(tr("help_everyone")).font(.second).foregroundStyle(Color(.inkSoft)).multilineTextAlignment(.center).padding(.horizontal, 20)
        }.background(Color(.bg)).foregroundStyle(Color(.ink)).navigationTitle(tr("help_what")).navigationBarTitleDisplayMode(.inline)
    }
}

/// Asks for the place once, when the button is pressed, and forgets it.
@MainActor @Observable
final class Whereabouts: NSObject, @preconcurrency CLLocationManagerDelegate {
    private(set) var spot: String?
    private(set) var metres = 0
    private(set) var busy = false
    /// Key of the text that explains what went wrong.
    private(set) var problem: String?
    @ObservationIgnored private let manager = CLLocationManager()

    func toggle() {
        problem = nil
        if spot != nil || busy { spot = nil; busy = false; manager.stopUpdatingLocation(); return }
        busy = true
        manager.delegate = self
        manager.desiredAccuracy = kCLLocationAccuracyBest
        if manager.authorizationStatus == .notDetermined { manager.requestWhenInUseAuthorization() } else { go() }
    }
    private func go() {
        guard busy else { return }
        switch manager.authorizationStatus {
        case .notDetermined: break
        case .authorizedWhenInUse, .authorizedAlways: manager.requestLocation()
        default: busy = false; problem = "place_denied"
        }
    }
    func locationManagerDidChangeAuthorization(_ x: CLLocationManager) { go() }
    func locationManager(_ x: CLLocationManager, didUpdateLocations l: [CLLocation]) {
        guard busy, let p = l.last, p.horizontalAccuracy >= 0 else { return }
        busy = false
        metres = Int(p.horizontalAccuracy.rounded(.up))
        spot = Help.spot(latitude: p.coordinate.latitude, longitude: p.coordinate.longitude, metres: p.horizontalAccuracy)
    }
    func locationManager(_ x: CLLocationManager, didFailWithError e: Error) { if busy { busy = false; problem = "place_failed" } }
}

struct HelpFormView: View {
    @Environment(AppModel.self) private var m
    let kind: Help.Kind
    /// Where to go after publishing from the lock page. Otherwise the request opens.
    var after: (() -> Void)?
    @State private var details = ""
    @State private var place = ""
    @State private var count = 1
    @State private var whereabouts = Whereabouts()
    @State private var fits = true
    @State private var sending = false
    @State private var failed = false
    /// The time to publish with, while the person is asked about it. Nil inside means that nothing is known.
    @State private var doubt: Doubt?
    private struct Doubt: Identifiable { let id = 0, time: Date? }
    private var hasPeople: Bool { kind != .general }

    var body: some View {
        let s = m.state
        VStack(spacing: 0) {
            ScrollView {
                VStack(alignment: .leading, spacing: 14) {
                    if after != nil { Text(tr("lock_owner")).font(.strong) }
                    if kind.isUrgent { Text(tr("help_call_first")).font(.second).foregroundStyle(Tint.medicalText).padding(14).frame(maxWidth: .infinity, alignment: .leading).background(Tint.medicalBg, in: .rect(cornerRadius: 12)) }
                    Text(tr("help_details")).font(.strong)
                    ScrollView(.horizontal) { HStack(spacing: 8) { ForEach(kind.quick, id: \.self) { q in Chip(text: q, on: details == q) { details = details == q ? "" : q } } } }.scrollIndicators(.hidden)
                    TextField(tr("help_details_hint"), text: $details, axis: .vertical).lineLimit(2...4).padding(.vertical, 8).modifier(Field()).accessibilityLabel(tr("help_details")).accessibilityIdentifier("helpDetails")
                    Text(tr("help_where")).font(.strong)
                    TextField(tr("help_where_hint"), text: $place).modifier(Field()).accessibilityLabel(tr("help_where")).accessibilityIdentifier("helpPlace")
                    Button { whereabouts.toggle() } label: {
                        HStack(spacing: 10) {
                            if whereabouts.busy { ProgressView() } else { Image(systemName: whereabouts.spot == nil ? "location" : "location.fill") }
                            Text(whereabouts.busy ? tr("place_busy") : whereabouts.spot == nil ? tr("place_add") : tr("place_added", String(whereabouts.metres))).font(.label)
                            Spacer(minLength: 0)
                        }.foregroundStyle(Color(.ink)).padding(.horizontal, 14).frame(minHeight: 48).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
                    }.buttonStyle(.plain)
                    if let p = whereabouts.problem { Notice(title: tr(p), text: "", button: p == "place_denied" ? tr("open_settings") : nil, action: openSettings).clipShape(.rect(cornerRadius: 12)) }
                    if hasPeople {
                        Stepper(value: $count, in: 1...999) { HStack { Text(tr("help_count")).font(.strong); Spacer(); Text(verbatim: "\(count)").font(.heading) } }.frame(minHeight: 52)
                    }
                    if !fits { Text(tr("help_too_long")).font(.strong).foregroundStyle(Color(.danger)) }
                    if failed { Text(tr("help_three")).font(.strong).foregroundStyle(Color(.danger)) }
                }.padding(20)
            }.scrollDismissesKeyboard(.interactively).autocorrectionDisabled(after != nil)
            VStack(spacing: 10) {
                Divider()
                Text(tr(kind == .medical ? "help_public_medical" : "help_public")).font(.small).foregroundStyle(Color(.inkSoft)).padding(.horizontal, 20)
                if s.stealth { Text(tr("help_hidden")).font(.small).foregroundStyle(Color(.inkSoft)).padding(.horizontal, 20) }
                Button(tr(s.off ? "off_publish" : s.stealth ? "help_unhide" : "help_publish")) { Task { await check() } }.buttonStyle(RedButton()).disabled(!fits || sending).accessibilityIdentifier("publishHelp").padding(.horizontal, 20).padding(.bottom, 12)
            }
        }
        .background(Color(.bg)).foregroundStyle(Color(.ink)).navigationTitle(kind.name).navigationBarTitleDisplayMode(.inline)
        .task(id: "\(details)|\(place)|\(count)|\(whereabouts.spot ?? "")") { fits = await m.node.fits(kind, place, details, hasPeople ? count : nil, whereabouts.spot != nil) }
        .sheet(item: $doubt) { d in ClockSheet(known: d.time) { at in Task { await publish(at) } } }
    }

    private func check() async {
        switch await m.node.helpClock() {
        case .fine: await publish(nil)
        case .other(let t): doubt = Doubt(time: Date(timeIntervalSince1970: Double(t) / 1000))
        case .unknown: doubt = Doubt(time: nil)
        }
    }
    private func publish(_ at: Int64?) async {
        guard !sending else { return }
        sending = true
        defer { sending = false }
        // Nobody leaves hidden mode for a request that cannot go out
        guard await m.node.mayAsk() else { failed = true; return }
        let hidden = m.state.stealth, off = m.state.off
        if hidden { m.node.setStealth(false) }
        if off { m.node.setOff(false) }
        if let id = await m.node.ask(kind, place: place, details: details, people: hasPeople ? count : nil, spot: whereabouts.spot, at: at) {
            if let after { m.node.tellLockAsk("1" + (hidden ? "s" : "") + (off ? "o" : "")); after() } else { m.tab = .help; m.path = [.help(id)] }
        } else {
            failed = true
            if hidden { m.node.setStealth(true) }
            if off { m.node.setOff(true) }
        }
    }
}

/// The date of this phone cannot be right. Either a server's time is shown, or the person is asked.
private struct ClockSheet: View {
    @Environment(\.dismiss) private var dismiss
    let known: Date?
    let go: (Int64) -> Void
    @State private var time = Date()
    var body: some View {
        Sheet(title: tr(known == nil ? "clock_ask" : "clock_other")) {
            Text(tr(known == nil ? "clock_ask_b" : "clock_other_b")).font(.text)
            if let known { Text(known.formatted(date: .complete, time: .shortened)).font(.heading) } else { DatePicker(tr("clock_date"), selection: $time).datePickerStyle(.graphical) }
            Button(tr("clock_publish")) { go(Int64((known ?? time).timeIntervalSince1970 * 1000)); dismiss() }.buttonStyle(RedButton())
            Button(tr("cancel")) { dismiss() }.buttonStyle(QuietButton())
        }
    }
}

/// One request: what is known about it, and what I can do.
struct HelpPage: View {
    @Environment(AppModel.self) private var m
    let id: String
    @State private var h: Help?
    @State private var offers: [Offer] = []
    @State private var helpers: [String] = []
    @State private var offering = false
    @State private var copied = false

    var body: some View {
        let s = m.state, mine = h?.owner == s.myId
        VStack(spacing: 0) {
            ScrollView {
                if let h { VStack(alignment: .leading, spacing: 14) { facts(h, mine) }.frame(maxWidth: .infinity, alignment: .leading).padding(20) }
            }
            if let h, mine ? !h.isFinal : true { VStack(spacing: 8) { Divider(); actions(h, mine) }.padding(.bottom, 12) }
        }
        .background(Color(.bg)).foregroundStyle(Color(.ink)).navigationTitle(tr(mine ? "help_yours" : "help_one")).navigationBarTitleDisplayMode(.inline)
        .task(id: s.revision) {
            let id = id, now = nowMs()
            (h, offers, helpers) = await m.node.read({ ($0.help(id), $0.offers(id, now), $0.helpers(id)) }, fallback: (h, offers, helpers))
        }
        .sheet(isPresented: $offering) { OfferSheet(id: id) }
        .sheet(isPresented: Binding(get: { mine && h?.isFinal == true && !helpers.isEmpty }, set: { _ in })) { KeepSheet(id: id, people: helpers) }
    }

    @ViewBuilder private func facts(_ h: Help, _ mine: Bool) -> some View {
        let s = m.state, w = s.words(h), blocked = s.blocked.contains(h.owner), calm = h.isFinal || h.phase(nowMs()) == .helped || !h.kind.isUrgent
        VStack(alignment: .leading, spacing: 8) {
            Label(heading(h), systemImage: h.kind.icon).font(.title22)
            if !h.details.isEmpty { Text(verbatim: h.details).font(.text) }
            if !h.place.isEmpty { Label { Text(verbatim: h.place) } icon: { Image(systemName: "mappin.and.ellipse") }.font(.text) }
        }.foregroundStyle(h.kind.front).padding(18).frame(maxWidth: .infinity, alignment: .leading).background(h.kind.back, in: .rect(cornerRadius: 20)).accessibilityElement(children: .combine)
        if let g = h.spot?.split(separator: ","), g.count == 3 {
            HStack {
                VStack(alignment: .leading) { Text(verbatim: "\u{2066}\(g[0]), \(g[1])\u{2069}").font(.second).textSelection(.enabled); Text(tr("place_accuracy", String(g[2]))).font(.small).foregroundStyle(Color(.inkSoft)) }
                Spacer()
                Button(tr(copied ? "copied_ok" : "copy")) { UIPasteboard.general.string = "\(g[0]), \(g[1])"; copied = true }.font(.strong).frame(minHeight: 44)
            }.padding(.horizontal, 14).padding(.vertical, 6).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
        }
        if !mine { Text(verbatim: "\(tr("help_by", s.names[h.owner] ?? tr("no_card"))) · \(clock(h.created))\(s.helps.first { $0.id == h.id }?.isNew == true ? " · \(tr("help_new"))" : "")\(blocked ? " · \(tr("blocked_hint"))" : "")").font(.second).foregroundStyle(Color(.inkSoft)) }
        VStack(alignment: .leading, spacing: 4) { Text(w.title).font(.strong); Text(w.sub).font(.second) }
            .foregroundStyle(calm ? Color(.ink) : Tint.medicalText).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(calm ? Color(.surfaceRaised) : Tint.medicalBg, in: .rect(cornerRadius: 12)).accessibilityElement(children: .combine).accessibilityIdentifier("helpState")
        if let t = s.helpTime, mine, !h.isFinal { Notice(title: tr("clock_used", Date(timeIntervalSince1970: Double(t) / 1000).formatted(date: .abbreviated, time: .shortened)), text: "").clipShape(.rect(cornerRadius: 12)) }
        if let e = h.offered { Text(e > 0 ? "\(tr(h.offerSent ? "offer_sent" : "offer_saved")) · \(tr("offer_in", String(e)))" : tr(h.offerSent ? "offer_sent" : "offer_saved")).font(.strong).accessibilityIdentifier("offerState") }
        if mine {
            Text(tr(offers.isEmpty ? "offers_none" : "offers")).font(.heading)
            ForEach(offers) { o in
                VStack(alignment: .leading, spacing: 10) {
                    Text(o.name ?? tr("unknown_person")).font(.heading)
                    Text(verbatim: [o.minutes.map { tr("offer_in", String($0)) } ?? tr("offer_can"), o.text.isEmpty ? nil : "\u{2068}\(o.text)\u{2069}"].compactMap { $0 }.joined(separator: ". ")).font(.second)
                    if o.isNew { Text(tr("help_new")).font(.small).foregroundStyle(Color(.inkSoft)) }
                    HStack(spacing: 8) {
                        Button(tr("message")) { m.path.append(.chat(o.sender)) }.buttonStyle(QuietButton()).accessibilityIdentifier("messageHelper")
                        if h.phase(nowMs()) != .helped && !h.isFinal { Button(tr("offer_coming")) { m.node.helped(id, o.minutes) }.buttonStyle(PrimaryButton()).accessibilityIdentifier("theyCome") }
                    }
                }.padding(14).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 16))
            }
        }
    }

    @ViewBuilder private func actions(_ h: Help, _ mine: Bool) -> some View {
        let s = m.state, phase = h.phase(nowMs())
        VStack(spacing: 8) {
            if mine {
                if phase == .helped || phase == .unconfirmed {
                    Text(tr("help_arrived")).font(.strong)
                    Button(tr("help_nobody_came")) { m.node.reopen(id) }.buttonStyle(QuietButton())
                } else if h.askAgainAt < nowMs() {
                    Text(tr("help_still")).font(.strong)
                    Button(tr("help_still_yes")) { m.node.reopen(id) }.buttonStyle(QuietButton())
                }
                Button(tr("help_finish")) { m.node.finish(id) }.buttonStyle(PrimaryButton()).accessibilityIdentifier("finishHelp")
            } else {
                if !h.isFinal {
                    if s.blocked.contains(h.owner) { Button(tr("unblock")) { m.node.setBlocked(h.owner, false) }.buttonStyle(QuietButton()) }
                    else if h.offered == nil { Button(tr("offer_help")) { offering = true }.buttonStyle(PrimaryButton()).disabled(s.names[h.owner] == nil).accessibilityIdentifier("offerHelp") }
                    else { HStack(spacing: 8) { Button(tr("offer_cannot")) { m.node.offer(id, nil, "", on: false) }.buttonStyle(QuietButton()); Button(tr("message")) { m.path.append(.chat(h.owner)) }.buttonStyle(PrimaryButton()) } }
                }
                Button(tr("help_hide")) { m.node.hideHelp(id); m.path.removeLast() }.font(.label).foregroundStyle(Color(.inkSoft)).frame(minHeight: 44)
            }
        }.padding(.horizontal, 20)
    }
}

private struct OfferSheet: View {
    @Environment(AppModel.self) private var m
    @Environment(\.dismiss) private var dismiss
    let id: String
    @State private var minutes: Int? = 10
    @State private var text = ""
    var body: some View {
        Sheet(title: tr("offer_when")) {
            HStack(spacing: 8) { ForEach([10, 30, 60], id: \.self) { n in Chip(text: tr("minutes_n", String(n)), on: minutes == n) { minutes = n } } }
            Chip(text: tr("not_sure"), on: minutes == nil) { minutes = nil }
            TextField(tr("offer_words"), text: $text).modifier(Field()).onChange(of: text) { if text.count > 200 { text = String(text.prefix(200)) } }
            Text(tr("offer_private") + " " + tr("offer_until")).font(.second).foregroundStyle(Color(.inkSoft))
            Button(tr(m.state.off ? "off_send" : "offer_send")) { if m.state.off { m.node.setOff(false) }; m.node.offer(id, minutes, text, on: true); dismiss() }.buttonStyle(PrimaryButton()).accessibilityIdentifier("sendOffer")
            Button(tr("cancel")) { dismiss() }.buttonStyle(QuietButton())
        }.presentationDetents([.medium, .large])
    }
}

/// People I talked to only because of this request.
private struct KeepSheet: View {
    @Environment(AppModel.self) private var m
    let id: String, people: [String]
    @State private var chosen = Set<String>()
    var body: some View {
        Sheet(title: tr("keep_title")) {
            ForEach(people, id: \.self) { p in Chip(text: m.state.names[p] ?? tr("unknown_person"), on: chosen.contains(p)) { if chosen.remove(p) == nil { chosen.insert(p) } } }
            Text(tr("keep_b")).font(.second).foregroundStyle(Color(.inkSoft))
            Button(tr("done")) { m.node.keep(id, chosen) }.buttonStyle(PrimaryButton()).accessibilityIdentifier("keepDone")
        }.interactiveDismissDisabled().presentationDetents([.medium, .large])
    }
}

/// Every request always arrives. Only the sound is a choice.
struct HelpSoundsView: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        SubPage(title: tr("help_sounds")) {
            Text(tr("help_sounds_b")).font(.text)
            ForEach(Help.Kind.allCases, id: \.self) { k in
                HStack { Label(k.name, systemImage: k.icon).font(.strong); Spacer()
                    Picker(k.name, selection: Binding(get: { m.state.helpSounds.contains(k) }, set: { m.node.setHelpSound(k, $0) })) { Text(tr("sound")).tag(true); Text(tr("silent")).tag(false) }.pickerStyle(.segmented).frame(width: 170)
                }.frame(minHeight: 60)
            }
            Text(tr("help_sounds_closed")).font(.strong).padding(16).frame(maxWidth: .infinity, alignment: .leading).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
            Text(tr("help_sounds_many")).font(.second).foregroundStyle(Color(.inkSoft))
        }
    }
}

/// The line in the room that opens a request.
struct HelpLine: View {
    @Environment(AppModel.self) private var m
    let id: String
    var body: some View {
        let h = m.state.helps.first { $0.id == id }
        Button { m.path.append(.help(id)) } label: {
            Label(h.map(heading) ?? tr("help_one"), systemImage: (h?.kind ?? .help).icon).font(.strong).foregroundStyle(h?.kind.front ?? Color(.ink)).padding(.horizontal, 14).frame(minHeight: 44).background(h?.kind.back ?? Color(.surfaceRaised), in: .rect(cornerRadius: 12))
        }.buttonStyle(.plain).disabled(h == nil)
    }
}

func nowMs() -> Int64 { Int64(Date().timeIntervalSince1970 * 1000) }
