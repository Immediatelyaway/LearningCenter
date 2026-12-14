import AppKit
import WebKit

struct WorkspaceOrigin {
    let url: URL

    static var hosted: String? { Bundle.main.object(forInfoDictionaryKey:"LinguaOrigin") as? String }
    let online: Bool
    init() {
        // Only a build-time HTTPS origin or loopback may receive native bridge access.
        if let address = Self.hosted, UserDefaults.standard.string(forKey:"SelectedHost") == address,
           let trusted = URL(string:address), trusted.scheme == "https", trusted.host != nil {
            online = true
            url = trusted
            return
        }
        online = false
        let fallback = URL(string: "http://127.0.0.1:8088")!
        let address = UserDefaults.standard.string(forKey: "WorkspaceURL") ?? ""
        guard let origin = URLComponents(string: address),
              ["http", "https"].contains(origin.scheme ?? ""),
              ["127.0.0.1", "localhost", "::1", "[::1]"].contains(origin.host ?? ""),
              origin.user == nil, origin.password == nil,
              origin.path == "" || origin.path == "/",
              origin.query == nil, origin.fragment == nil,
              let configured = origin.url else {
            url = fallback
            return
        }
        url = configured
    }

    func contains(_ candidate: URL) -> Bool {
        var address = candidate
        if candidate.scheme == "blob",
           let underlying = URL(string: String(candidate.absoluteString.dropFirst("blob:".count))) {
            address = underlying
        }
        return address.scheme == url.scheme && address.host == url.host &&
            (address.port ?? (address.scheme == "https" ? 443 : 80)) ==
            (url.port ?? (url.scheme == "https" ? 443 : 80)) &&
            address.user == nil && address.password == nil
    }
}

@MainActor
final class DesktopApp: NSObject, NSApplicationDelegate, WKNavigationDelegate, WKUIDelegate, WKDownloadDelegate,
                        NSToolbarDelegate, NSMenuItemValidation {
    private static let backItem = NSToolbarItem.Identifier("back")
    private static let forwardItem = NSToolbarItem.Identifier("forward")
    private static let reloadItem = NSToolbarItem.Identifier("reload")
    private var origin = WorkspaceOrigin()
    private var offline: OfflineLibrary?
    private var lastRestart = Date.distantPast
    private var showingError = false
    private var window: NSWindow!
    private var webView: WKWebView!
    private var localMedia: LocalMedia?
    private var retryURL: URL?
    private var historyObservations: [NSKeyValueObservation] = []
    private var replacementFiles: [ObjectIdentifier: (staging: URL, destination: URL)] = [:]

    func applicationDidFinishLaunching(_ notification: Notification) {
        window = NSWindow(contentRect: NSRect(x: 0, y: 0, width: 1216, height: 800),
                          styleMask: [.titled, .closable, .miniaturizable, .resizable],
                          backing: .buffered, defer: false)
        window.minSize = NSSize(width: 580, height: 430)
        window.isReleasedWhenClosed = false
        window.center()
        window.setFrameAutosaveName("LinguaWorkspace")
        openWorkspace()
    }

    private func openWorkspace() {
        let profile = UUID(uuidString: "D3373F74-FC07-4045-923D-93538D85030B")!
        let configuration = WKWebViewConfiguration()
        configuration.websiteDataStore = WKWebsiteDataStore(forIdentifier: profile)
        configuration.preferences.javaScriptCanOpenWindowsAutomatically = false
        configuration.userContentController.addScriptMessageHandler(LoginCredentials(origin: origin), contentWorld: .page, name: "linguaLogin")
        if !origin.online {
            configuration.userContentController.addScriptMessageHandler(LoginCredentials(origin: origin), contentWorld: .page, name: "linguaDesktopGuest")
        }

        localMedia = try? LocalMedia(origin: origin)
        if let localMedia {
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaLocalMedia")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaLocalFiles")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaLocalAudio")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaLocalWaveform")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaLocalCover")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaRelinkFolder")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .page, name: "linguaDirectFolder")
            configuration.userContentController.addScriptMessageHandler(localMedia, contentWorld: .defaultClient, name: "linguaFolderIntent")
            // Capture only a directory typed/pasted and submitted by the user in this web view.
            let capture = WKUserScript(source: #"""
                (() => {
                  const edits = new WeakMap();
                  addEventListener('input', e => {
                    if (e.isTrusted && e.target.matches?.('form[data-agent-account] textarea'))
                      edits.set(e.target, e.target.value);
                  }, true);
                  const submit = e => {
                    if (!e.isTrusted) return;
                    if (e.type === 'keydown' && (e.key !== 'Enter' || e.isComposing || e.shiftKey || e.altKey || !e.target.matches?.('textarea'))) return;
                    if (e.type === 'click' && !e.target.closest?.('button[type="submit"]')) return;
                    const form = e.target.closest?.('form[data-agent-account]');
                    const field = form?.querySelector('textarea');
                    if (!field || edits.get(field) !== field.value) return;
                    const quoted = [...field.value.matchAll(/[‘'"“「【`]([^’'"”」】`\r\n]+)[’'"”」】`]/gu)].map(m => m[1]).filter(p => p.startsWith('/') && !/^\/(library|study)\//.test(p));
                    const path = quoted.length === 1 ? quoted[0] : quoted.length ? '' : field.value.match(/(?:^|[\s到为在：:])(\/(?!library\/|study\/)[^\r\n，。；]+?)[。]?\s*$/u)?.[1]?.trim();
                    if (path) window.webkit.messageHandlers.linguaFolderIntent.postMessage({action:'grant',account:form.dataset.agentAccount,directory:path});
                  };
                  addEventListener('click', submit, true);
                  addEventListener('keydown', submit, true);
                })()
                """#, injectionTime: .atDocumentStart, forMainFrameOnly: true, in: .defaultClient)
            configuration.userContentController.addUserScript(capture)
        }

        webView = WKWebView(frame: .zero, configuration: configuration)
        webView.navigationDelegate = self
        webView.uiDelegate = self
        window.title = origin.online ? "映语 · 云端工作区" : "映语 · 本机工作区"
        window.contentView = webView
        let toolbar = NSToolbar(identifier: "WorkspaceNavigation")
        toolbar.delegate = self
        toolbar.displayMode = .iconOnly
        window.toolbar = toolbar
        window.toolbarStyle = .unifiedCompact
        historyObservations = [\WKWebView.canGoBack, \WKWebView.canGoForward].map { keyPath in
            webView.observe(keyPath, options: [.initial, .new]) { [weak self] _, _ in
                Task { @MainActor in self?.updateHistoryControls() }
            }
        }
        webView.allowsBackForwardNavigationGestures = true
        localMedia?.window = window
        NSApp.mainMenu = makeMenu()
        window.makeKeyAndOrderFront(nil)
        NSApp.activate(ignoringOtherApps: true)
        navigate("library", fallback: "/library")
        checkVersion(manual:false)
    }

    @objc private func openOffline() {
        if offline == nil { offline = OfflineLibrary() }
        offline?.open()
    }

    @objc private func switchService() {
        guard let remote = WorkspaceOrigin.hosted else { return }
        let alert = NSAlert()
        alert.messageText = origin.online ? "切换到本机工作区？" : "连接云端工作区？"
        alert.informativeText = (origin.online ? "请确保已启动本机映语服务。" : "将连接 "+remote+"。登录、学习记录和模型配置由该服务处理。")
            + " 工作区之间不会自动迁移数据。请先保存正在编辑的内容。"
        alert.addButton(withTitle:"切换工作区")
        alert.addButton(withTitle:"取消")
        guard alert.runModal() == .alertFirstButtonReturn else { return }
        UserDefaults.standard.set(origin.online ? "" : remote, forKey:"SelectedHost")
        historyObservations.removeAll()
        webView.navigationDelegate = nil
        webView.uiDelegate = nil
        webView.stopLoading()
        localMedia?.discardExcerpts()
        localMedia?.window = nil
        retryURL = nil
        origin = WorkspaceOrigin()
        openWorkspace()
    }

    @objc private func settings() {
        navigate("model-settings", fallback: "/settings/ai")
    }

    func applicationWillTerminate(_ notification: Notification) { localMedia?.discardExcerpts() }

    func applicationShouldHandleReopen(_ sender: NSApplication, hasVisibleWindows: Bool) -> Bool {
        window.makeKeyAndOrderFront(nil)
        return true
    }

    @objc private func showLibrary() { navigate("library", fallback: "/library") }
    @objc private func upload() { navigate("upload", fallback: "/library?action=link-local") }
    @objc private func showAgent() {
        let path = webView.url?.path ?? ""
        navigate("agent", fallback: path == "/agent" || path.hasPrefix("/agent/") ? path : "/agent")
    }
    @objc private func newChat() { navigate("new-chat", fallback: "/agent") }
    @objc private func pasteWorkspace(_ sender: NSMenuItem) {
        if window.isKeyWindow, window.attachedSheet == nil,
           localMedia?.pasteFiles(from: .general, into: webView) == true { return }
        NSApp.sendAction(#selector(NSText.paste(_:)), to: nil, from: sender)
    }
    @objc private func goBack() { if webView.canGoBack { webView.goBack() } }
    @objc private func goForward() { if webView.canGoForward { webView.goForward() } }
    @objc private func reload() {
        if let retryURL { webView.load(URLRequest(url: retryURL)) }
        else { webView.reload() }
    }

    func toolbarDefaultItemIdentifiers(_ toolbar: NSToolbar) -> [NSToolbarItem.Identifier] {
        [Self.backItem, Self.forwardItem, Self.reloadItem]
    }

    func toolbarAllowedItemIdentifiers(_ toolbar: NSToolbar) -> [NSToolbarItem.Identifier] {
        toolbarDefaultItemIdentifiers(toolbar)
    }

    func toolbar(_ toolbar: NSToolbar, itemForItemIdentifier identifier: NSToolbarItem.Identifier,
                 willBeInsertedIntoToolbar flag: Bool) -> NSToolbarItem? {
        let title: String, icon: String, action: Selector
        switch identifier {
        case Self.backItem: (title, icon, action) = ("后退", "chevron.left", #selector(goBack))
        case Self.forwardItem: (title, icon, action) = ("前进", "chevron.right", #selector(goForward))
        case Self.reloadItem: (title, icon, action) = ("刷新", "arrow.clockwise", #selector(reload))
        default: return nil
        }
        let item = NSToolbarItem(itemIdentifier: identifier)
        item.label = title
        item.toolTip = title
        item.image = NSImage(systemSymbolName: icon, accessibilityDescription: title)
        item.target = self
        item.action = action
        item.autovalidates = false
        item.isEnabled = canNavigate(action)
        return item
    }

    private func canNavigate(_ action: Selector?) -> Bool {
        switch action {
        case #selector(goBack): return webView.canGoBack
        case #selector(goForward): return webView.canGoForward
        default: return true
        }
    }

    private func updateHistoryControls() {
        window.toolbar?.items.forEach { $0.isEnabled = canNavigate($0.action) }
    }

    func validateMenuItem(_ menuItem: NSMenuItem) -> Bool {
        canNavigate(menuItem.action)
    }

    private func navigate(_ command: String, fallback path: String) {
        guard let destination = URL(string: path, relativeTo: origin.url)?.absoluteURL else { return }
        window.makeKeyAndOrderFront(nil)
        guard let current = webView.url, origin.contains(current), current.scheme != "blob", retryURL == nil else {
            webView.load(URLRequest(url: destination))
            return
        }
        // Only sends menu commands to the site's router. The page cannot call native APIs.
        webView.callAsyncJavaScript(
            "return !window.dispatchEvent(new CustomEvent('lingua-desktop-command', {detail: command, cancelable: true}))",
            arguments: ["command": command], in: nil, in: .page
        ) { [weak self] result in
            if case .success(let handled) = result, handled as? Bool == true { return }
            self?.webView.load(URLRequest(url: destination))
        }
    }

    @objc private func checkForUpdates() { checkVersion(manual:true) }

    private func checkVersion(manual: Bool) {
        let current = Bundle.main.object(forInfoDictionaryKey:"CFBundleShortVersionString") as? String ?? "0.0.0"
        let service = origin.url
        let url = service.appendingPathComponent("downloads/version.txt")
        Task {
            let alert = NSAlert()
            do {
                let (data,response) = try await URLSession.shared.data(for:URLRequest(url:url,cachePolicy:.reloadIgnoringLocalCacheData,timeoutInterval:10))
                guard (response as? HTTPURLResponse)?.statusCode == 200, response.url == url,
                      let version = String(data:data,encoding:.utf8)?.trimmingCharacters(in:.whitespacesAndNewlines),
                      version.wholeMatch(of:/[0-9]+[.][0-9]+[.][0-9]+/) != nil else { throw URLError(.badServerResponse) }
                if version.compare(current,options:.numeric) == .orderedDescending {
                    alert.messageText = "映语 " + version + " 已发布"
                    alert.informativeText = "当前版本 " + current + "。下载后请退出映语并替换应用。"
                    alert.addButton(withTitle:"前往下载")
                    alert.addButton(withTitle:"稍后")
                    alert.beginSheetModal(for:window) { result in
                        if result == .alertFirstButtonReturn {
                            NSWorkspace.shared.open(service.appendingPathComponent("downloads",isDirectory:true))
                        }
                    }
                    return
                }
                alert.messageText = "映语 " + current + " 已是最新桌面版"
            } catch {
                alert.messageText = "无法检查更新，请确认映语服务可用后重试。"
            }
            if manual { alert.beginSheetModal(for:window,completionHandler:nil) }
        }
    }

    private func makeMenu() -> NSMenu {
        let bar = NSMenu()
        let app = NSMenu(title: "映语")
        app.addItem(withTitle: "关于映语", action: #selector(NSApplication.orderFrontStandardAboutPanel(_:)), keyEquivalent: "")
        app.addItem(withTitle:"检查更新…",action:#selector(checkForUpdates),keyEquivalent:"").target = self
        app.addItem(withTitle:"模型设置…",action:#selector(settings),keyEquivalent:",").target = self
        app.addItem(withTitle:"离线资料库",action:#selector(openOffline),keyEquivalent:"3").target = self
        if WorkspaceOrigin.hosted != nil {
            app.addItem(withTitle:origin.online ? "切换到本机工作区…" : "切换到云端工作区…",action:#selector(switchService),keyEquivalent:"").target = self
        }
        app.addItem(.separator())
        app.addItem(withTitle: "退出映语", action: #selector(NSApplication.terminate(_:)), keyEquivalent: "q")

        let edit = NSMenu(title: "编辑")
        for (title, action, key) in [
            ("撤销", "undo:", "z"), ("剪切", "cut:", "x"), ("复制", "copy:", "c"),
        ] {
            edit.addItem(withTitle: title, action: Selector(action), keyEquivalent: key)
        }
        edit.addItem(withTitle: "粘贴", action: #selector(pasteWorkspace(_:)), keyEquivalent: "v").target = self
        edit.addItem(withTitle: "全选", action: #selector(NSResponder.selectAll(_:)), keyEquivalent: "a")

        let workspace = NSMenu(title: "工作区")
        for (title, action, key) in [
            ("打开资料库", #selector(showLibrary), "1"),
            ("打开智能体", #selector(showAgent), "2"),
            ("新聊天", #selector(newChat), "N"),
            ("添加资源", #selector(upload), "o"),
            ("后退", #selector(goBack), "["),
            ("前进", #selector(goForward), "]"),
            ("刷新", #selector(reload), "r")
        ] {
            workspace.addItem(withTitle: title, action: action, keyEquivalent: key).target = self
        }
        for menu in [app, edit, workspace] {
            let item = NSMenuItem()
            item.submenu = menu
            bar.addItem(item)
        }
        return bar
    }

    func webView(_ webView: WKWebView, decidePolicyFor action: WKNavigationAction,
                 decisionHandler: @escaping (WKNavigationActionPolicy) -> Void) {
        guard let url = action.request.url else {
            decisionHandler(.cancel)
            return
        }
        if origin.contains(url) && (url.scheme != "blob" || action.targetFrame?.isMainFrame != true) {
            decisionHandler(action.shouldPerformDownload ? .download : .allow)
        } else if origin.contains(url) && action.shouldPerformDownload {
            decisionHandler(.download)
        } else {
            if action.navigationType == .linkActivated, origin.contains(action.sourceFrame.request.url ?? origin.url),
               ["https", "http"].contains(url.scheme ?? ""), url.user == nil, url.password == nil {
                NSWorkspace.shared.open(url)
            }
            decisionHandler(.cancel)
        }
    }

    func webView(_ webView: WKWebView, decidePolicyFor response: WKNavigationResponse,
                 decisionHandler: @escaping (WKNavigationResponsePolicy) -> Void) {
        guard let url = response.response.url, origin.contains(url) else {
            decisionHandler(.cancel)
            return
        }
        let disposition = (response.response as? HTTPURLResponse)?.value(forHTTPHeaderField: "Content-Disposition")
        let attachment = disposition?.split(separator: ";").first?.trimmingCharacters(in: .whitespaces).lowercased() == "attachment"
        decisionHandler(response.canShowMIMEType && !attachment ? .allow : .download)
    }

    func webView(_ webView: WKWebView, createWebViewWith configuration: WKWebViewConfiguration,
                 for action: WKNavigationAction, windowFeatures: WKWindowFeatures) -> WKWebView? {
        if action.targetFrame == nil, let url = action.request.url, origin.contains(url), url.scheme != "blob" {
            webView.load(action.request)
        }
        return nil
    }

    func webView(_ webView: WKWebView, runOpenPanelWith parameters: WKOpenPanelParameters,
                 initiatedByFrame frame: WKFrameInfo, completionHandler: @escaping ([URL]?) -> Void) {
        guard frame.isMainFrame, let url = frame.request.url, origin.contains(url) else {
            completionHandler(nil)
            return
        }
        let panel = NSOpenPanel()
        panel.title = "选择本地文件"
        panel.prompt = "选择"
        panel.allowsMultipleSelection = parameters.allowsMultipleSelection
        panel.canChooseFiles = !parameters.allowsDirectories
        panel.canChooseDirectories = parameters.allowsDirectories
        panel.beginSheetModal(for: window) { result in
            completionHandler(result == .OK ? panel.urls : nil)
        }
    }

    func webView(_ webView: WKWebView, navigationAction: WKNavigationAction, didBecome download: WKDownload) {
        download.delegate = self
    }

    func webView(_ webView: WKWebView, navigationResponse: WKNavigationResponse, didBecome download: WKDownload) {
        download.delegate = self
    }

    func download(_ download: WKDownload, decideDestinationUsing response: URLResponse,
                  suggestedFilename: String, completionHandler: @escaping (URL?) -> Void) {
        guard let url = response.url, origin.contains(url) else {
            completionHandler(nil)
            return
        }
        let panel = NSSavePanel()
        panel.nameFieldStringValue = (suggestedFilename as NSString).lastPathComponent
        panel.canCreateDirectories = true
        panel.beginSheetModal(for: window) { [weak self] result in
            guard result == .OK, let destination = panel.url else {
                completionHandler(nil)
                return
            }
            if FileManager.default.fileExists(atPath: destination.path) {
                let staging = destination.deletingLastPathComponent()
                    .appendingPathComponent(".lingua-download-" + UUID().uuidString)
                self?.replacementFiles[ObjectIdentifier(download)] = (staging, destination)
                completionHandler(staging)
            } else {
                completionHandler(destination)
            }
        }
    }

    func downloadDidFinish(_ download: WKDownload) {
        guard let files = replacementFiles.removeValue(forKey: ObjectIdentifier(download)) else { return }
        do {
            _ = try FileManager.default.replaceItemAt(files.destination, withItemAt: files.staging)
        } catch {
            try? FileManager.default.removeItem(at: files.staging)
            showDownloadError(error)
        }
    }

    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        if let files = replacementFiles.removeValue(forKey: ObjectIdentifier(download)) {
            try? FileManager.default.removeItem(at: files.staging)
        }
        if (error as NSError).code != NSURLErrorCancelled { showDownloadError(error) }
    }

    private func showDownloadError(_ error: Error) {
        let alert = NSAlert()
        alert.messageText = "文件未保存"
        alert.informativeText = error.localizedDescription
        alert.beginSheetModal(for: window)
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) { retryURL = nil }

    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) {
        guard webView === self.webView else { return }
        if Date().timeIntervalSince(lastRestart) < 30 {
            showFailure("网页进程已多次退出")
        } else {
            lastRestart = Date()
            reload()
        }
    }

    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) {
        webViewFailed(error)
    }

    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) {
        webViewFailed(error)
    }

    private func webViewFailed(_ error: Error) {
        let failure = error as NSError
        guard failure.domain == NSURLErrorDomain, failure.code != NSURLErrorCancelled else { return }
        let failedURL = failure.userInfo[NSURLErrorFailingURLErrorKey] as? URL
        retryURL = failedURL.flatMap { origin.contains($0) ? $0 : nil } ?? origin.url
        showFailure(origin.online ? "无法连接云端工作区" : "本机服务尚未连接")
    }

    private func showFailure(_ message: String) {
        guard !showingError else { return }
        showingError = true
        let alert = NSAlert()
        alert.messageText = message
        alert.informativeText = origin.online ? "请检查网络。当前地址为 " + origin.url.absoluteString
            : "完整工作区需要先启动映语服务（" + origin.url.absoluteString + "）。也可以直接打开离线资料库。"
        alert.addButton(withTitle:"重新连接")
        alert.addButton(withTitle:"离线资料库")
        if WorkspaceOrigin.hosted != nil { alert.addButton(withTitle:origin.online ? "切换到本机…" : "切换到云端…") }
        alert.addButton(withTitle:"稍后重试")
        alert.beginSheetModal(for: window) { [weak self] result in
            self?.showingError = false
            if result == .alertFirstButtonReturn { self?.reload() }
            if result == .alertSecondButtonReturn { self?.openOffline() }
            if result == .alertThirdButtonReturn && WorkspaceOrigin.hosted != nil { self?.switchService() }
        }
    }
}

MainActor.assumeIsolated {
    let application = NSApplication.shared
    let delegate = DesktopApp()
    application.setActivationPolicy(.regular)
    application.delegate = delegate
    withExtendedLifetime(delegate) { application.run() }
}
