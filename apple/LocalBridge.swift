import SwiftUI
import WebKit
import UniformTypeIdentifiers
import AVFoundation

@MainActor
final class LocalBridge: NSObject, ObservableObject, WKScriptMessageHandlerWithReply, WKNavigationDelegate {
    private weak var web: WKWebView?
    private var catalog=Catalog()
    private var grant:FolderGrant?
    private let cloudKey="drive."+LibraryStorage.profile("")
    private let entry=Bundle.main.url(forResource:"index",withExtension:"html",subdirectory:"LocalUI")
        ?? Bundle.main.url(forResource:"index",withExtension:"html",subdirectory:"dist-apple")
    private let previews=MediaPreviews()
    private let voice=AVSpeechSynthesizer()
    private var selecting: CheckedContinuation<[URL], Error>?
    @Published var picking=false
    @Published var folderPicker=false
    @Published var playing:PlayingFile?
    @Published var loadError=""
    @Published var language="en-US"
    private var busy=false

    override init() {
        super.init()
        if let data=UserDefaults.standard.data(forKey:cloudKey) { grant=try? FolderGrant.restore(data) }
    }

    #if DESKTOP_SHELL
    var showPlayer: ((PlayingFile, String) -> Void)?
    #endif
    func browser() -> WKWebView {
        let config=WKWebViewConfiguration()
        config.userContentController.addScriptMessageHandler(self,contentWorld:.page,name:"lingua")
        config.preferences.javaScriptCanOpenWindowsAutomatically=false
        let view=WKWebView(frame:.zero,configuration:config)
        view.navigationDelegate=self
        #if os(iOS)
        view.scrollView.contentInsetAdjustmentBehavior = .never
        view.scrollView.bounces = false
        #endif
        web=view
        open()
        return view
    }
    func open() {
        guard let entry else { loadError="未找到随应用安装的界面，请重新安装。"; return }
        loadError=""
        web?.loadFileURL(entry,allowingReadAccessTo:entry.deletingLastPathComponent())
    }
    func webViewWebContentProcessDidTerminate(_ webView:WKWebView) { open() }
    func webView(_ webView:WKWebView,decidePolicyFor action:WKNavigationAction,decisionHandler:@escaping (WKNavigationActionPolicy)->Void) {
        decisionHandler(action.targetFrame?.isMainFrame == true && action.request.url == entry ? .allow : .cancel)
    }
    func webView(_ webView:WKWebView,didFailProvisionalNavigation navigation:WKNavigation!,withError error:Error) {
        loadError=error.localizedDescription
    }
    func refresh() { web?.evaluateJavaScript("window.dispatchEvent(new Event('catalog-change'))") }
    func picked(_ result:Result<[URL],Error>) {
        selecting?.resume(with:result)
        selecting=nil
    }
    func choose(folder:Bool) async throws -> [URL] {
        #if DESKTOP_SHELL
        guard let window=web?.window else { throw LibraryIssue("请重新打开离线资料库。") }
        let panel=NSOpenPanel()
        panel.canChooseDirectories=folder
        panel.canChooseFiles = !folder
        panel.allowsMultipleSelection = !folder
        if !folder { panel.allowedContentTypes = [.audio,.movie]+Catalog.formats.compactMap { UTType(filenameExtension:$0) } }
        return await panel.beginSheetModal(for:window) == .OK ? panel.urls : []
        #else
        folderPicker=folder
        return try await withCheckedThrowingContinuation { selecting=$0; picking=true }
        #endif
    }
    func userContentController(_ controller:WKUserContentController,didReceive message:WKScriptMessage,
                               replyHandler:@escaping (Any?,String?)->Void) {
        guard message.webView === web,message.frameInfo.isMainFrame, let entry,web?.url==entry,
              let body=message.body as? [String:Any], let method=body["method"] as? String else {
            replyHandler(nil,"不受信任的界面");return
        }
        Task {
            do { replyHandler(try await handle(method,body),nil) }
            catch let error as CocoaError where error.code == .userCancelled { replyHandler(nil,nil) }
            catch { replyHandler(nil,error.localizedDescription) }
        }
    }

    private func handle(_ method:String,_ body:[String:Any]) async throws -> Any? {
        let id=body["id"] as? String ?? ""
        switch method {
        case "read","save":
            let url=try Catalog.storage("workspace.json")
            let data=FileManager.default.fileExists(atPath:url.path) ? try Data(contentsOf:url) : Data()
            if method=="read" { return String(decoding:data,as:UTF8.self) }
            guard let json=body["json"] as? String, json.utf8.count<32_000_000,
                  let incoming=try JSONSerialization.jsonObject(with:Data(json.utf8)) as? [String:Any],
                  let revision=incoming["revision"] as? Int else { throw LibraryIssue("无法保存本地数据。") }
            let current = data.isEmpty ? 0 : (try JSONSerialization.jsonObject(with:data) as? [String:Any])?["revision"] as? Int
            guard current == revision-1 else { throw LibraryIssue("其他窗口已修改资料，请重新打开。") }
            try Data(json.utf8).write(to:url,options:.atomic)
            return true
        case "preview":
            guard let resource=catalog.files[id], !resource.pending, resource.ext != "mkv" else { return nil }
            let handle=try catalog.ready(id)
            return await previews.image(handle)
        case "speak":
            guard let word=body["word"] as? String,word.count<=200 else { throw LibraryIssue("无法朗读此词条。") }
            let utterance=AVSpeechUtterance(string:word)
            utterance.voice=AVSpeechSynthesisVoice(language:body["locale"] as? String == "UK" ? "en-GB":"en-US")
            voice.stopSpeaking(at:.immediate)
            voice.speak(utterance)
            return true
        default: break
        }
        guard !busy,playing == nil else { throw LibraryIssue("请先完成当前操作。") }
        busy=true
        defer { busy=false }
        let current=catalog
        var failures=[String]()
        switch method {
        case "list": break
        case "connect":
            guard let url=try await choose(folder:true).first else { return nil }
            let folder=try FolderGrant(url)
            _=try LibraryStorage.root(.cloud,user:"",grant:folder)
            UserDefaults.standard.set(try folder.bookmark(),forKey:cloudKey)
            grant=folder
        case "disconnect":
            grant=nil
            UserDefaults.standard.removeObject(forKey:cloudKey)
        case "folder":
            let dir=try current.directory(id)
            let name=(body["name"] as? String ?? "").trimmingCharacters(in:.whitespacesAndNewlines)
            try FileManager.default.createDirectory(at:LibraryStorage.child(dir,name),withIntermediateDirectories:false)
        case "import","link","copy":
            let ids=body["ids"] as? [String] ?? []
            let handles=try method == "copy" ? ids.map(current.ready) : []
            let sources = method=="copy" ? handles.map(\.resource.url) : try await choose(folder:false)
            guard !sources.isEmpty else { return nil }
            let destination=try current.directory(id)
            failures=try await Task.detached(priority:.userInitiated) {
                var links=current.links
                var failed=[String]()
                for url in sources {
                    do {
                        guard Catalog.formats.contains(url.pathExtension.lowercased()) else { throw LibraryIssue("仅支持音视频") }
                        if method=="link" {
                            guard destination.path.hasPrefix(try current.directory("device").path+"/") || id=="device" else {
                                throw LibraryIssue("链接只能保存在本机")
                            }
                            let link=try Catalog.bookmark(url,folder:id)
                            links.removeAll { $0.id==link.id }
                            links.append(link)
                        } else { try LibraryStorage.copy(url,into:destination) }
                    } catch { failed.append(url.lastPathComponent+" · "+error.localizedDescription) }
                }
                if method=="link" { try Catalog.saveLinks(links) }
                return failed
            }.value
            withExtendedLifetime(handles) {}
        case "unlink":
            let ids=Set(body["ids"] as? [String] ?? [])
            try Catalog.saveLinks(current.links.filter { !ids.contains($0.id) })
        case "play":
            language=body["language"] as? String == "zh-CN" ? "zh-CN" : "en-US"
            #if DESKTOP_SHELL
            showPlayer?(try current.ready(id),language)
            #else
            playing=try current.ready(id)
            #endif
            return true
        default: throw LibraryIssue("不支持的本地操作。")
        }
        let drive=grant
        catalog=try await Task.detached(priority:.userInitiated) { try Catalog.scan(drive) }.value
        return ["rows":catalog.rows,"cloud":catalog.directories["cloud"] != nil,
                "warnings":failures+catalog.warnings,"activity":UserDefaults.standard.dictionary(forKey:"offline.activity") ?? [:]]
    }
}

#if !DESKTOP_SHELL
#if os(macOS)
struct LocalBrowser:NSViewRepresentable {
    let host:LocalBridge
    func makeNSView(context:Context)->WKWebView { host.browser() }
    func updateNSView(_ view:WKWebView,context:Context) {}
}
#else
struct LocalBrowser:UIViewRepresentable {
    let host:LocalBridge
    func makeUIView(context:Context)->WKWebView { host.browser() }
    func updateUIView(_ view:WKWebView,context:Context) {}
}
#endif

struct HybridWorkspace:View {
    @StateObject private var host=LocalBridge()
    @State private var excerpt=""
    @Environment(\.scenePhase) private var phase
    var body:some View {
        LocalBrowser(host:host)
            .overlay {
                if !host.loadError.isEmpty {
                    VStack { Text(host.loadError); Button("重新加载"){ host.open() } }
                }
            }
            .onChange(of:phase) { _,new in if new == .active && host.playing==nil && !host.picking { host.refresh() } }
            .fileImporter(isPresented:$host.picking,allowedContentTypes:host.folderPicker ? [.folder] : [.audio,.movie]+Catalog.formats.compactMap { UTType(filenameExtension:$0) },allowsMultipleSelection:!host.folderPicker,onCompletion:host.picked,onCancellation:{host.picked(.success([]))})
            .sheet(item:$host.playing,onDismiss:{host.refresh()}) { item in
                VStack(spacing:12) {
                    HStack {
                        Text(item.resource.name).bold().lineLimit(1)
                        Spacer()
                        Button("完成"){ host.playing=nil }.keyboardShortcut(.cancelAction)
                    }.padding([.top,.horizontal])
                    MediaStudy(resource:item.resource,excerpt:$excerpt,mediaID:item.id,language:host.language)
                }
                #if os(macOS)
                .frame(minWidth:580,idealWidth:920,minHeight:405,idealHeight:660)
                #endif
            }
    }
}

#endif
