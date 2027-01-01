import LockdownCore
import SwiftUI

@main
struct LockdownChatApp: App {
    @UIApplicationDelegateAdaptor(AppDelegate.self) private var delegate
    @Environment(\.scenePhase) private var phase
    @State private var model: AppModel

    init() {
        // First of all, because opening the database can already fail
        Journal.shared = Journal(URL.applicationSupportDirectory.appending(path: "Problems/journal.json"), Node.made)
        Crashes.shared.start()
        _model = State(initialValue: AppModel())
    }

    var body: some Scene {
        WindowGroup {
            RootView().opacity(model.covered ? 0 : 1).allowsHitTesting(!model.covered).accessibilityHidden(model.covered)
                .environment(model).environment(\.locale, appLocale)
                .onAppear { delegate.model = model }
                .onChange(of: phase, initial: true) { _, p in model.scene(p) }
        }
    }
}

final class AppDelegate: NSObject, UIApplicationDelegate, UNUserNotificationCenterDelegate {
    weak var model: AppModel?

    func application(_ a: UIApplication, didFinishLaunchingWithOptions o: [UIApplication.LaunchOptionsKey: Any]?) -> Bool {
        UNUserNotificationCenter.current().delegate = self
        return true
    }
    /// Only a request that may ring shows itself while the app is open. On the lock page everything does, without its contents.
    func userNotificationCenter(_ c: UNUserNotificationCenter, willPresent n: UNNotification) async -> UNNotificationPresentationOptions {
        let locked = await MainActor.run { model?.lock.locked == true }
        return locked || n.request.content.threadIdentifier.hasPrefix(Node.help) ? [.banner, .list, .sound] : []
    }
    func userNotificationCenter(_ c: UNUserNotificationCenter, didReceive r: UNNotificationResponse) async {
        let chat = r.notification.request.content.threadIdentifier
        await MainActor.run { model?.openChat(chat) }
    }
}

/// The language that the app shows, with one digit shape (0-9) on every screen, so numbers match safety numbers and network addresses.
let appLocale: Locale = {
    var c = Locale.Components(locale: .current)
    c.languageComponents = .init(identifier: Bundle.main.preferredLocalizations.first ?? "en")
    c.numberingSystem = .init("latn")
    return Locale(components: c)
}()

extension Date {
    func shown(_ date: FormatStyle.DateStyle, _ time: FormatStyle.TimeStyle) -> String { formatted(FormatStyle(date: date, time: time, locale: appLocale)) }
}

/// A count goes in as an Int. Its text is then in Localizable.stringsdict, with the plural forms of each language.
func tr(_ key: String, _ a: CVarArg...) -> String {
    let s = NSLocalizedString(key, comment: "")
    return a.isEmpty ? s : String(format: s, locale: appLocale, arguments: a)
}
