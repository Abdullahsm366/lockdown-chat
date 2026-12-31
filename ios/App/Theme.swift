import SwiftUI

/// Colours come from the brand's asset catalog, except these few of the radar and notices.
enum Tint {
    static let radarWifi = Color(hex: 0x5FE0CF), radarBluetooth = Color(hex: 0xBDB8FF), radarServer = Color(hex: 0x7CCBFF)
    static let radarMuted = Color(hex: 0xDDEFFB), radarInk = Color(hex: 0x04192B)
    static let bluetoothTint = Color(light: 0xE5E2FB, dark: 0x2C2B66), serverTint = Color(light: 0xE3F0FA, dark: 0x123B5C)
    static let warnBg = Color(light: 0xFFEBC2, dark: 0x43350F), warnText = Color(light: 0x6B4500, dark: 0xFFD35F)
    /// Red means rescue here. Elsewhere it stays the colour of errors.
    static let rescue = Color(hex: 0xC2183F), medicalBg = Color(light: 0xFCE4E9, dark: 0x451A2A), medicalText = Color(light: 0xB21238, dark: 0xFF9DAE)
    static var sky: LinearGradient { LinearGradient(colors: [Color(.skyTop), Color(.skyBottom)], startPoint: .top, endPoint: .bottom) }
}

extension Color {
    init(hex: UInt32) { self.init(red: Double(hex >> 16 & 255) / 255, green: Double(hex >> 8 & 255) / 255, blue: Double(hex & 255) / 255) }
    init(light: UInt32, dark: UInt32) { self.init(uiColor: UIColor { UIColor(Color(hex: $0.userInterfaceStyle == .dark ? dark : light)) }) }
}

/// Alexandria for titles, Vazirmatn for text. Both grow with the text size chosen on the phone.
/// Letters they do not have come from the system font.
extension Font {
    static let display = Font.custom("Alexandria-Bold", size: 32, relativeTo: .largeTitle)
    static let tabTitle = Font.custom("Alexandria-SemiBold", size: 25, relativeTo: .title)
    static let title22 = Font.custom("Alexandria-SemiBold", size: 22, relativeTo: .title2)
    static let heading = Font.custom("Alexandria-SemiBold", size: 17, relativeTo: .headline)
    static let text = Font.custom("Vazirmatn-Regular", size: 16, relativeTo: .body)
    static let strong = Font.custom("Vazirmatn-Bold", size: 16, relativeTo: .body)
    static let second = Font.custom("Vazirmatn-Regular", size: 15, relativeTo: .subheadline)
    static let label = Font.custom("Vazirmatn-Medium", size: 14, relativeTo: .footnote)
    static let small = Font.custom("Vazirmatn-Medium", size: 13, relativeTo: .caption)
}

struct PrimaryButton: ButtonStyle {
    @Environment(\.isEnabled) private var on
    var onSky = false
    func makeBody(configuration c: Configuration) -> some View {
        c.label.font(.heading).multilineTextAlignment(.center).padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 52)
            .foregroundStyle(onSky ? Tint.radarInk : on ? Color(.onLamp) : Color(.inkSoft))
            .background(onSky ? .white : on ? Color(.lamp) : Color(.surfaceRaised), in: .rect(cornerRadius: 12))
            .opacity(c.isPressed ? 0.8 : 1)
    }
}

struct QuietButton: ButtonStyle {
    var color = Color(.accent)
    func makeBody(configuration c: Configuration) -> some View {
        c.label.font(.heading).multilineTextAlignment(.center).padding(.horizontal, 16).frame(maxWidth: .infinity, minHeight: 52)
            .foregroundStyle(color)
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(.outline), lineWidth: 1.5))
            .contentShape(.rect).opacity(c.isPressed ? 0.6 : 1)
    }
}

struct Field: ViewModifier {
    func body(content: Content) -> some View {
        content.font(.text).padding(.horizontal, 14).frame(minHeight: 52)
            .background(Color(.surface), in: .rect(cornerRadius: 12))
            .overlay(RoundedRectangle(cornerRadius: 12).stroke(Color(.outline), lineWidth: 1))
    }
}

struct Notice: View {
    let title: String, text: String
    var button: String?
    var action: () -> Void = {}
    var body: some View {
        HStack(spacing: 12) {
            Image(systemName: "exclamationmark.triangle").accessibilityHidden(true)
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.strong)
                if !text.isEmpty { Text(text).font(.second) }
            }.frame(maxWidth: .infinity, alignment: .leading)
            if let button {
                Button(action: action) {
                    Text(button).font(.strong).foregroundStyle(Tint.warnBg).padding(.horizontal, 14).frame(minHeight: 44).background(Tint.warnText, in: .rect(cornerRadius: 12))
                }.buttonStyle(.plain)
            }
        }
        .foregroundStyle(Tint.warnText).padding(.horizontal, 16).padding(.vertical, 12).background(Tint.warnBg)
    }
}

struct Initial: View {
    let name: String?, size: CGFloat
    var body: some View {
        Text(name?.first.map(String.init) ?? "?").font(.strong).foregroundStyle(Color(.accent))
            .frame(width: size, height: size).background(Color(.surfaceRaised), in: .circle).accessibilityHidden(true)
    }
}

/// Square for a server, diamond for Bluetooth, with a letter for people who use the app.
struct KindBadge: View {
    let kind: Blip.Kind, name: String?
    var body: some View {
        ZStack {
            if kind == .server {
                RoundedRectangle(cornerRadius: 10).fill(Tint.serverTint).frame(width: 40, height: 40)
                Image(systemName: "house").foregroundStyle(Color(.server))
            } else {
                RoundedRectangle(cornerRadius: 6).fill(Tint.bluetoothTint).frame(width: 31, height: 31).rotationEffect(.degrees(45))
                if kind == .person { Text(name?.prefix(1) ?? "").font(.strong).foregroundStyle(Color(.bluetooth)) }
                else { Image(systemName: "dot.radiowaves.left.and.right").font(.system(size: 13)).foregroundStyle(Color(.bluetooth)) }
            }
        }.frame(width: 44, height: 44).accessibilityHidden(true)
    }
}

/// Strength limits proposed by the design.
func level(_ rssi: Int) -> Int { rssi >= -65 ? 3 : rssi >= -79 ? 2 : 1 }
func strength(_ rssi: Int) -> String { tr("s\(level(rssi))") }

struct Bars: View {
    let rssi: Int
    var body: some View {
        HStack(alignment: .bottom, spacing: 2) {
            ForEach(0..<3) { i in RoundedRectangle(cornerRadius: 1).fill(Color(.accent).opacity(i < level(rssi) ? 1 : 0.25)).frame(width: 4, height: CGFloat(6 + 5 * i)) }
        }.environment(\.layoutDirection, .leftToRight).accessibilityHidden(true)
    }
}

struct Line<Lead: View, Trail: View>: View {
    let title: String, sub: String
    @ViewBuilder let lead: Lead
    @ViewBuilder let trail: Trail
    var body: some View {
        HStack(spacing: 12) {
            lead
            VStack(alignment: .leading, spacing: 2) {
                Text(title).font(.strong).foregroundStyle(Color(.ink)).lineLimit(1)
                Text(sub).font(.label).foregroundStyle(Color(.inkSoft)).lineLimit(2)
            }.frame(maxWidth: .infinity, alignment: .leading)
            trail
        }.padding(.horizontal, 20).padding(.vertical, 8).frame(minHeight: 68).contentShape(.rect)
    }
}

struct Switcher: View {
    let title: String, sub: String
    @Binding var on: Bool
    var body: some View {
        Toggle(isOn: $on) {
            VStack(alignment: .leading, spacing: 4) { Text(title).font(.strong); Text(sub).font(.second).foregroundStyle(Color(.inkSoft)) }
        }.tint(Color(.lamp)).padding(16).background(Color(.surfaceRaised), in: .rect(cornerRadius: 12))
    }
}

/// The brand's stars, left out where text or the logo sits.
struct Stars: View {
    var skip: (CGPoint, CGSize) -> Bool = { _, _ in false }
    private struct Star: Decodable { let x, y, r, alpha: Double, shape: String }
    private struct All: Decodable { let stars: [Star] }
    private static let all: [Star] = Bundle.main.url(forResource: "stars", withExtension: "json").flatMap { try? Data(contentsOf: $0) }.flatMap { try? JSONDecoder().decode(All.self, from: $0) }?.stars ?? []

    var body: some View {
        Canvas { g, size in
            for s in Self.all {
                let p = CGPoint(x: s.x * size.width, y: s.y * size.height)
                if skip(p, size) { continue }
                var path = Path()
                if s.shape == "spark" {
                    let k = s.r * 0.16
                    path.move(to: CGPoint(x: p.x, y: p.y - s.r))
                    path.addQuadCurve(to: CGPoint(x: p.x + s.r, y: p.y), control: CGPoint(x: p.x + k, y: p.y - k))
                    path.addQuadCurve(to: CGPoint(x: p.x, y: p.y + s.r), control: CGPoint(x: p.x + k, y: p.y + k))
                    path.addQuadCurve(to: CGPoint(x: p.x - s.r, y: p.y), control: CGPoint(x: p.x - k, y: p.y + k))
                    path.addQuadCurve(to: CGPoint(x: p.x, y: p.y - s.r), control: CGPoint(x: p.x - k, y: p.y - k))
                } else { path.addEllipse(in: CGRect(x: p.x - s.r, y: p.y - s.r, width: 2 * s.r, height: 2 * s.r)) }
                g.fill(path, with: .color(.white.opacity(s.alpha)))
            }
        }.allowsHitTesting(false).accessibilityHidden(true)
    }
}

func clock(_ ms: Int64) -> String {
    let d = Date(timeIntervalSince1970: Double(ms) / 1000)
    return Calendar.current.isDateInToday(d) ? d.formatted(date: .omitted, time: .shortened) : d.formatted(date: .numeric, time: .omitted)
}

@MainActor func openSettings() { if let u = URL(string: UIApplication.openSettingsURLString) { UIApplication.shared.open(u) } }
