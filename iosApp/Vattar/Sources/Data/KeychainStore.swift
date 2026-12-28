import Foundation
import Security

/// Lightweight device-only Keychain helper for storing sensitive local settings
/// (such as the optional Shelly Cloud Authorization Key) with zero iCloud sync.
enum KeychainStore {
    private static let service = "app.bevon.vattar.secrets"
    private static let shellyCloudKeyAccount = "shelly_cloud_auth_key"

    static func saveShellyCloudAuthKey(_ value: String) {
        let clean = value.trimmingCharacters(in: .whitespacesAndNewlines)
        if clean.isEmpty {
            deleteShellyCloudAuthKey()
            return
        }
        guard let data = clean.data(using: .utf8) else { return }

        let baseQuery: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: shellyCloudKeyAccount
        ]

        SecItemDelete(baseQuery as CFDictionary)

        var addQuery = baseQuery
        addQuery[kSecValueData as String] = data
        addQuery[kSecAttrAccessible as String] = kSecAttrAccessibleAfterFirstUnlockThisDeviceOnly
        SecItemAdd(addQuery as CFDictionary, nil)
    }

    static func loadShellyCloudAuthKey() -> String {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: shellyCloudKeyAccount,
            kSecReturnData as String: true,
            kSecMatchLimit as String: kSecMatchLimitOne
        ]
        var result: AnyObject?
        let status = SecItemCopyMatching(query as CFDictionary, &result)
        guard status == errSecSuccess,
              let data = result as? Data,
              let str = String(data: data, encoding: .utf8) else {
            return ""
        }
        return str
    }

    static func deleteShellyCloudAuthKey() {
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: service,
            kSecAttrAccount as String: shellyCloudKeyAccount
        ]
        SecItemDelete(query as CFDictionary)
    }
}
