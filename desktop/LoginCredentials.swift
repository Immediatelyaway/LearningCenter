import Security
import WebKit

@MainActor
final class LoginCredentials: NSObject, WKScriptMessageHandlerWithReply {
    private let origin: WorkspaceOrigin

    init(origin: WorkspaceOrigin) { self.origin = origin }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage,
                               replyHandler: @escaping (Any?, String?) -> Void) {
        guard message.frameInfo.isMainFrame, let url = message.frameInfo.request.url,
              url.scheme == origin.url.scheme, origin.contains(url), url.path == "/login",
              let input = message.body as? [String: String] else {
            replyHandler(nil, "凭据操作仅在登录页可用。")
            return
        }
        let guest = input["action"] == "guest"
        let query: [String: Any] = [
            kSecClass as String: kSecClassGenericPassword,
            kSecAttrService as String: guest ? "io.lingua.desktop.guest" : "io.lingua.desktop.login",
            kSecAttrAccount as String: origin.url.absoluteString,
        ]
        let status: OSStatus
        switch input["action"] {
        case "load", "guest":
            var item: CFTypeRef?
            var request = query
            request[kSecReturnData as String] = true
            let result = SecItemCopyMatching(request as CFDictionary, &item)
            if result == errSecItemNotFound {
                if !guest { replyHandler(NSNull(), nil); return }
                let credentials = [
                    "identifier":"desktop_" + UUID().uuidString.lowercased().replacingOccurrences(of: "-", with: ""),
                    "password":UUID().uuidString + UUID().uuidString,
                ]
                guard let data = try? JSONEncoder().encode(credentials) else {
                    replyHandler(nil, "无法初始化本机工作区。")
                    return
                }
                request = query
                request[kSecValueData as String] = data
                let added = SecItemAdd(request as CFDictionary, nil)
                if added == errSecSuccess { replyHandler(credentials, nil) }
                else { replyHandler(nil, "无法保存本机工作区凭据。") }
                return
            }
            if result == errSecSuccess, let data = item as? Data,
               let credentials = try? JSONDecoder().decode([String: String].self, from: data) {
                replyHandler(credentials, nil)
                return
            }
            replyHandler(nil, "无法读取 macOS 钥匙串。")
            return
        case "save":
            guard let identifier = input["identifier"], let password = input["password"],
                  let data = try? JSONEncoder().encode(["identifier":identifier, "password":password]) else {
                replyHandler(nil, "凭据不完整。")
                return
            }
            let values = [kSecValueData as String: data]
            let updated = SecItemUpdate(query as CFDictionary, values as CFDictionary)
            status = updated == errSecItemNotFound
                ? SecItemAdd(query.merging(values) { current, _ in current } as CFDictionary, nil) : updated
        case "remove":
            status = SecItemDelete(query as CFDictionary)
        default:
            replyHandler(nil, "未知的凭据操作。")
            return
        }
        if status == errSecSuccess || status == errSecItemNotFound { replyHandler(NSNull(), nil) }
        else { replyHandler(nil, "无法更新 macOS 钥匙串。") }
    }
}
