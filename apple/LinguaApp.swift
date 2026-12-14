import SwiftUI

@main
struct LinguaApp: App {
    var body: some Scene {
        WindowGroup {
            HybridWorkspace()
                #if os(macOS)
                .frame(minWidth:620,minHeight:440)
                #endif
        }
        #if os(macOS)
        .defaultSize(width:1080,height:740)
        .commands {
            CommandGroup(after:.appInfo) {
                Button("检查更新…") { checkVersion() }
            }
        }
        #endif
    }

    #if os(macOS)
    @MainActor private func checkVersion() {
        guard let address=Bundle.main.object(forInfoDictionaryKey:"LinguaOrigin") as? String,
              let origin=URL(string:address), origin.scheme=="https" else {
            let alert=NSAlert()
            alert.messageText="此构建未配置更新服务"
            alert.runModal()
            return
        }
        let current=Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? "0.0.0"
        let url=origin.appendingPathComponent("downloads/version.txt")
        Task {
            let alert=NSAlert()
            do {
                let (data,response)=try await URLSession.shared.data(for:URLRequest(url:url,cachePolicy:.reloadIgnoringLocalCacheData,timeoutInterval:10))
                guard (response as? HTTPURLResponse)?.statusCode==200, response.url==url,
                      let version=String(data:data,encoding:.utf8)?.trimmingCharacters(in:.whitespacesAndNewlines),
                      version.wholeMatch(of:/[0-9]+[.][0-9]+[.][0-9]+/) != nil else { throw URLError(.badServerResponse) }
                if version.compare(current,options:.numeric) == .orderedDescending {
                    alert.messageText="映语 "+version+" 已发布"
                    alert.addButton(withTitle:"前往下载")
                    alert.addButton(withTitle:"稍后")
                    if alert.runModal() == .alertFirstButtonReturn { NSWorkspace.shared.open(origin.appendingPathComponent("downloads/")) }
                    return
                }
                alert.messageText="映语 "+current+" 已是最新桌面版"
            } catch { alert.messageText="无法检查更新，请稍后重试。" }
            alert.runModal()
        }
    }
    #endif
}
