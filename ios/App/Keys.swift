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
}
