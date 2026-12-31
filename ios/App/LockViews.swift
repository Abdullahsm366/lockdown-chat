import LocalAuthentication
import LockdownCore
import SwiftUI

/// Face ID, Touch ID or Optic ID. The app never sees a picture.
/// The Keychain keeps a random value that only a face or finger known at that time can read. One added later makes it unreadable for good.
enum Face {
    private static let item: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "chat.lockdown.lock", kSecAttrAccount: "face"]

    /// Its name, or nil if it cannot be used now.
    static var name: String? {
        let c = LAContext()
        guard c.canEvaluatePolicy(.deviceOwnerAuthenticationWithBiometrics, error: nil) else { return nil }
        switch c.biometryType {
        case .faceID: return "Face ID"
        case .touchID: return "Touch ID"
        case .opticID: return "Optic ID"
        default: return nil
        }
    }
    /// Whether the value is still there, without asking anybody.
    static var known: Bool {
        let c = LAContext(); c.interactionNotAllowed = true
        let r = SecItemCopyMatching(item.merging([kSecUseAuthenticationContext: c, kSecReturnAttributes: true]) { $1 } as CFDictionary, nil)
        return r == errSecSuccess || r == errSecInteractionNotAllowed
    }
    /// Makes a new value for the faces or fingers of now. Returns what the lock keeps of it.
    static func make() -> Data? {
        erase()
        guard name != nil, let rule = SecAccessControlCreateWithFlags(nil, kSecAttrAccessibleWhenPasscodeSetThisDeviceOnly, .biometryCurrentSet, nil) else { return nil }
        let value = Crypto.random(32)
        return SecItemAdd(item.merging([kSecValueData: value, kSecAttrAccessControl: rule]) { $1 } as CFDictionary, nil) == errSecSuccess ? Crypto.sha256(value) : nil
    }
    static func erase() { SecItemDelete(item as CFDictionary) }
    /// The system asks for the face or finger, and only then gives the value.
    static func ask() async -> Data? {
        let reason = tr("lock_reason")
        return await Task.detached {
            let c = LAContext(); c.localizedReason = reason; c.localizedFallbackTitle = ""
            var out: CFTypeRef?
            guard SecItemCopyMatching(item.merging([kSecUseAuthenticationContext: c, kSecReturnData: true]) { $1 } as CFDictionary, &out) == errSecSuccess else { return nil }
            return (out as? Data).map { Crypto.sha256($0) }
        }.value
    }
}

/// A window above everything, also above sheets and questions of the app.
@MainActor final class Curtain {
    private var window: UIWindow?
    func set(_ on: Bool, locked: Bool, _ m: AppModel) {
        guard on else {
            guard let w = window else { return }
            window = nil
            let scene = w.windowScene
            w.isHidden = true
            hush(scene, false)
            scene?.windows.first { $0 !== w }?.makeKey()
            return
        }
        if window == nil {
            guard let scene = UIApplication.shared.connectedScenes.compactMap({ $0 as? UIWindowScene }).first else { return }
            let w = UIWindow(windowScene: scene)
            w.windowLevel = .alert + 1
            w.accessibilityViewIsModal = true
            w.rootViewController = UIHostingController(rootView: LockRoot().environment(m))
            w.isHidden = false
            window = w
        }
        hush(window?.windowScene, true)
        if locked, let w = window, !w.isKeyWindow { w.makeKey() }
    }
    /// VoiceOver and other helpers must not read what lies under the curtain either.
    private func hush(_ scene: UIWindowScene?, _ on: Bool) {
        for w in scene?.windows ?? [] where w !== window && w.windowLevel == .normal { w.accessibilityElementsHidden = on }
    }
}

struct LockRoot: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        ZStack {
            Tint.sky.ignoresSafeArea()
            if m.lock.locked {
                NavigationStack { LockPage() }.tint(Color(.accent))
                if !m.folded, let v = m.state.call { CallScreen(v: v, locked: true) }
            } else { Image("Mark").resizable().scaledToFit().frame(width: 120).accessibilityHidden(true) }
        }
    }
}

private struct LockPage: View {
    @Environment(AppModel.self) private var m
    var body: some View {
        ScrollView {
            VStack(spacing: 16) {
                if let v = m.state.call { CallBar(v: v).clipShape(.rect(cornerRadius: 12)) }
                Image("Mark").resizable().scaledToFit().frame(width: 96).padding(.top, 24).accessibilityHidden(true)
                Text(tr("lock_is")).font(.title22).accessibilityAddTraits(.isHeader).accessibilityIdentifier("lockPage")
                Prove(asks: true) {}
                NavigationLink { LockHelp() } label: { Text(tr("lock_help")) }.buttonStyle(RedButton()).padding(.top, 32).accessibilityIdentifier("lockHelp")
                Text(tr("lock_help_b")).font(.second).foregroundStyle(Tint.radarMuted).multilineTextAlignment(.center)
            }.frame(maxWidth: 440).padding(24).frame(maxWidth: .infinity)
        }.scrollBounceBehavior(.basedOnSize).foregroundStyle(.white).background { Tint.sky.ignoresSafeArea() }.toolbar(.hidden, for: .navigationBar)
    }
}

/// The number, or the face or fingerprint.
private struct Prove: View {
    @Environment(AppModel.self) private var m
    /// Shows the question of the system by itself, once for each time the app locks.
    var asks = false
    let done: () -> Void
    @State private var number = ""
    @State private var wrong = false

    var body: some View {
        TimelineView(.periodic(from: .now, by: 1)) { _ in
            let left = Int(max(0, m.lock.waitUntil - AppLock.clock()).rounded(.up))
            VStack(spacing: 12) {
                NumberField(text: $number, label: "lock_number", id: "lockNumber", go: enter)
                if left > 0 { Text(tr("lock_wait", left < 60 ? "0:\(String(format: "%02d", left))" : "\(left / 60):\(String(format: "%02d", left % 60))")).font(.label).multilineTextAlignment(.center).accessibilityIdentifier("lockWait") }
                else if wrong { Text(tr("lock_wrong")).font(.label).accessibilityIdentifier("lockWrong") }
                Button(tr("lock_open"), action: enter).buttonStyle(PrimaryButton()).disabled(left > 0 || m.checking || AppLock.digits(number) == nil).accessibilityIdentifier("lockOpen")
                if m.lock.usesFace, let n = Face.name {
                    if Face.known { Button(tr("lock_use", n)) { Task { await face() } }.buttonStyle(QuietButton(color: asks ? .white : Color(.accent))).accessibilityIdentifier("lockFace") }
                    else { Text(tr("lock_new_face", n)).font(.second).multilineTextAlignment(.center) }
                }
            }
        }
        .task(id: m.front) { if asks, m.front, m.state.call == nil, m.firstAsk() { await face() } }
    }

    private func enter() {
        let n = number
        Task { if await m.enter(n) { number = ""; wrong = false; done() } else if !m.checking { number = ""; wrong = true } }
    }
    private func face() async { if await m.enterFace() { number = ""; done() } }
}

private struct NumberField: View {
    @Binding var text: String
    let label: String, id: String
    var go: () -> Void = {}
    var body: some View {
        SecureField("", text: $text, prompt: Text(tr(label)).foregroundStyle(Color(.inkSoft))).keyboardType(.numberPad).textContentType(.oneTimeCode).multilineTextAlignment(.center).modifier(Field())
            .foregroundStyle(Color(.ink)).onSubmit(go).accessibilityLabel(tr(label)).accessibilityIdentifier(id)
            .onChange(of: text) { if text.count > 64 { text = String(text.prefix(64)) } }
    }
}

/// A person who holds this phone may be hurt, or stand beside somebody who is.
private struct LockHelp: View {
    @Environment(\.dismiss) private var dismiss
    @State private var kind: Help.Kind?
    @State private var sent = false
    var body: some View {
        SubPage(title: tr("lock_help")) {
            if sent {
                Text(tr("lock_sent")).font(.text).accessibilityIdentifier("lockSent")
                Button(tr("back")) { dismiss() }.buttonStyle(PrimaryButton())
            } else {
                Text(tr("lock_owner")).font(.text)
                ForEach([Help.Kind.rescue, .medical], id: \.self) { k in Button(k.name) { kind = k }.buttonStyle(RedButton()).accessibilityIdentifier("lock.\(k.rawValue)") }
            }
        }.navigationDestination(item: $kind) { k in HelpFormView(kind: k) { sent = true; kind = nil } }
    }
}

/// Settings of the lock. With a lock, they open with the number or the face, also in an open app.
struct LockSettingsView: View {
    @Environment(AppModel.self) private var m
    @State private var proved = false
    @State private var changing = false
    @State private var number = ""
    @State private var again = ""
    var body: some View {
        SubPage(title: tr("lock")) {
            if !m.lock.isOn {
                Text(tr("lock_what")).font(.text)
                Text(tr("lock_hides")).font(.text)
                Text(tr("lock_forget")).font(.strong).foregroundStyle(Tint.warnText).padding(14).frame(maxWidth: .infinity, alignment: .leading).background(Tint.warnBg, in: .rect(cornerRadius: 12))
                choose("lock_on")
            } else if !proved {
                Text(tr("lock_prove")).font(.text)
                Prove { proved = true }
            } else {
                Text(tr("lock_after")).font(.strong)
                Picker(tr("lock_after"), selection: Binding(get: { m.lock.delay }, set: { m.setDelay($0) })) { ForEach(AppLock.delays, id: \.self) { Text($0 == 0 ? tr("lock_now") : tr("lock_min", String($0))).tag($0) } }.pickerStyle(.segmented).accessibilityIdentifier("lockAfter")
                Text(tr("lock_after_b")).font(.second).foregroundStyle(Color(.inkSoft))
                if let n = Face.name { Switcher(title: tr("lock_face", n), sub: tr("lock_face_b"), on: Binding(get: { m.lock.usesFace }, set: { on in Task { await m.setFace(on) } })) }
                if changing { choose("lock_save") } else { Button(tr("lock_change")) { changing = true }.buttonStyle(QuietButton()) }
                Button(tr("lock_off")) { m.lockOff(); proved = false }.buttonStyle(QuietButton(color: Color(.danger))).accessibilityIdentifier("lockOff")
                Text(tr("lock_forget")).font(.second).foregroundStyle(Color(.inkSoft))
            }
        }.onChange(of: m.lock.locked) { if m.lock.locked { proved = false; changing = false; number = ""; again = "" } }
    }

    @ViewBuilder private func choose(_ button: String) -> some View {
        let typed = AppLock.digits(number), easy = typed.map(AppLock.isEasy) == true, n = easy ? nil : typed
        NumberField(text: $number, label: "lock_new", id: "lockNew")
        if easy { Text(tr("lock_easy")).font(.label).foregroundStyle(Color(.danger)) }
        NumberField(text: $again, label: "lock_again", id: "lockAgain")
        if n != nil, again.count >= number.count, AppLock.digits(again) != n { Text(tr("lock_differ")).font(.label).foregroundStyle(Color(.danger)) }
        Button(tr(button)) { Task { if let n { await m.lockOn(n); number = ""; again = ""; changing = false; proved = m.lock.isOn } } }
            .buttonStyle(PrimaryButton()).disabled(n == nil || AppLock.digits(again) != n || m.checking).accessibilityIdentifier("lockSave")
    }
}
