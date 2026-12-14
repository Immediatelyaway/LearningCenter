import SwiftUI
import AuthenticationServices

// This client only talks to the account service on explicit request. It has no file or resource API.
@MainActor
final class AppleAccount: ObservableObject {
    struct Notice: Decodable { let version: String?; let message: String? }
    struct Profile: Decodable { let id: String; let nickname: String }
    private struct Envelope<T:Decodable>: Decodable { let data: T }
    private struct CSRF: Decodable { let headerName: String; let token: String }
    private struct Challenge: Decodable { let nonce: String }
    private struct Failure: Decodable { let message: String }
    @Published private(set) var profile: Profile?
    @Published var notice: Notice?
    @Published var nonce = ""
    @Published var error = ""
    @Published var busy = false
    private var session = URLSession(configuration:.ephemeral)
    let service: URL? = {
        guard let address = Bundle.main.object(forInfoDictionaryKey:"LinguaOrigin") as? String,
              let url = URL(string:address), url.scheme=="https", url.host != nil else { return nil }
        return url
    }()
    var subject: String {
        guard let profile, let service else { return "" }
        return service.absoluteString + "/" + profile.id
    }

    private func call<T:Decodable>(_ path:String, _ body:[String:String]? = nil) async throws -> T {
        guard let service else { throw LibraryIssue("此构建未连接账号服务，你可以离线使用资料库。") }
        var request = URLRequest(url:service.appendingPathComponent("api/v1/"+path), cachePolicy:.reloadIgnoringLocalCacheData, timeoutInterval:15)
        if let body {
            let csrf: CSRF = try await call("auth/csrf")
            request.setValue(csrf.token,forHTTPHeaderField:csrf.headerName)
            request.httpMethod = "POST"
            request.setValue("application/json",forHTTPHeaderField:"Content-Type")
            request.httpBody = try JSONEncoder().encode(body)
        }
        let (data, response) = try await session.data(for:request)
        guard (response as? HTTPURLResponse)?.statusCode == 200 else {
            throw LibraryIssue((try? JSONDecoder().decode(Failure.self,from:data).message) ?? "账号服务暂不可用。")
        }
        return try JSONDecoder().decode(Envelope<T>.self,from:data).data
    }
    func execute(_ action:@escaping () async throws -> Void) {
        guard !busy else { return }
        busy=true; error=""
        Task {
            defer { busy=false }
            do { try await action() } catch { self.error=error.localizedDescription }
        }
    }
    func prepare() {
        execute {
            let challenge: Challenge = try await self.call("auth/apple/nonce",[:])
            self.nonce=challenge.nonce
        }
    }
    func signIn(_ result:Result<ASAuthorization,Error>) {
        let challenge=nonce
        nonce=""
        execute {
            guard let credential=try result.get().credential as? ASAuthorizationAppleIDCredential,
                  let token=credential.identityToken.flatMap({String(data:$0,encoding:.utf8)}) else {
                throw LibraryIssue("Apple 未返回登录凭证，请重试。")
            }
            self.profile=try await self.call("auth/apple/login",["token":token,"nonce":challenge])
        }
    }
    func passwordLogin(_ name:String,_ password:String) {
        execute { self.profile=try await self.call("auth/login",["identifier":name,"password":password]) }
    }
    func checkNotice() { execute { self.notice=try await self.call("releases/latest") } }
    func logout() {
        session.invalidateAndCancel()
        session=URLSession(configuration:.ephemeral)
        profile=nil; nonce=""; error=""
    }
}

struct AccountPanel: View {
    @ObservedObject var account: AppleAccount
    @Environment(\.dismiss) var dismiss
    @State private var name=""
    @State private var password=""
    var body: some View {
        NavigationStack {
            Form {
                Section("当前身份") {
                    Label(account.profile?.nickname ?? "本机访客",systemImage:"person.crop.circle")
                    Text("访客和账号的资料分开保存。退出后文件仍保留，重新登录即可访问。").font(.callout).foregroundStyle(.secondary)
                    if account.profile != nil {
                        Button("退出登录"){ account.logout(); dismiss() }
                    } else if account.service != nil {
                        #if LINGUA_APPLE_SIGN_IN
                        if account.nonce.isEmpty {
                            Button("准备 Apple 登录"){ account.prepare() }
                        } else {
                            SignInWithAppleButton(.signIn,onRequest:{ $0.nonce=account.nonce },onCompletion:account.signIn)
                                .frame(height:46)
                        }
                        #else
                        Text("此版本尚未启用 Apple 登录签名。").foregroundStyle(.secondary)
                        #endif
                        TextField("映语用户名或邮箱",text:$name).textContentType(.username).autocorrectionDisabled()
                        SecureField("密码",text:$password).textContentType(.password)
                        Button("登录映语账号"){ account.passwordLogin(name,password); password="" }
                            .disabled(name.isEmpty || password.isEmpty)
                    }
                }
                if let service=account.service {
                    Section("版本公告") {
                        Button("查看最新公告"){ account.checkNotice() }
                        if let n=account.notice {
                            Text(n.version.map { "映语 "+$0 } ?? "暂无公告").bold()
                            if let message=n.message { Text(message) }
                        }
                        Link("在浏览器打开旧站导出资料",destination:service)
                    }
                }
                if account.busy { ProgressView() }
                if !account.error.isEmpty { Text(account.error).foregroundStyle(.red) }
            }.disabled(account.busy).formStyle(.grouped).navigationTitle("账号与公告")
                .toolbar { Button("完成"){ dismiss() }.disabled(account.busy) }
                .interactiveDismissDisabled(account.busy)
                .onChange(of:account.subject) { _,_ in dismiss() }
        }
        #if os(macOS)
        .frame(width:460,height:530)
        #endif
    }
}
