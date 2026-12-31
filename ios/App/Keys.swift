import Foundation
import LockdownCore
import Security

/// The identity lives in the Keychain, on this phone only: it is in no backup and does not move to another phone.
enum Keys {
    private static let base: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "chat.lockdown.identity", kSecAttrAccount: "me"]

    static func load() throws -> Identity? {
        var q = base, out: CFTypeRef?
        q[kSecReturnData] = true
        let r = SecItemCopyMatching(q as CFDictionary, &out)
        if r == errSecItemNotFound { return nil }
        // A locked phone or a damaged item must never look like "no identity", or a new one would replace it
        guard r == errSecSuccess, let d = out as? Data else { throw CoreError.keychain(r) }
        return try Identity(exported: d)
    }

    /// Replaces the whole item, so an erased encryption key is gone from it.
    static func save(_ me: Identity) throws {
        let set: [CFString: Any] = [kSecValueData: me.export(), kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]
        var r = SecItemUpdate(base as CFDictionary, set as CFDictionary)
        if r == errSecItemNotFound { r = SecItemAdd(base.merging(set) { $1 } as CFDictionary, nil) }
        guard r == errSecSuccess else { throw CoreError.keychain(r) }
    }

    static func erase() { SecItemDelete(base as CFDictionary) }

    // MARK: The database

    private static let data: [CFString: Any] = [kSecClass: kSecClassGenericPassword, kSecAttrService: "chat.lockdown.database", kSecAttrAccount: "key"]

    /// The key of the database. It can be read while the phone is locked, once it was unlocked after starting, because Bluetooth goes on then.
    /// - Parameter fresh: there is no encrypted database yet. Otherwise a missing key is an error, never a reason for a new one.
    static func database(fresh: Bool) throws -> Data {
        var q = data, out: CFTypeRef?
        q[kSecReturnData] = true
        let r = SecItemCopyMatching(q as CFDictionary, &out)
        if r == errSecSuccess, let d = out as? Data, d.count == 32 { return d }
        guard r == errSecItemNotFound, fresh else { throw CoreError.keychain(r) }
        let new = Crypto.random(32), add = SecItemAdd(data.merging([kSecValueData: new, kSecAttrAccessible: kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly]) { $1 } as CFDictionary, nil)
        guard add == errSecSuccess else { throw CoreError.keychain(add) }
        return new
    }
    static func eraseDatabase() { SecItemDelete(data as CFDictionary) }
}
