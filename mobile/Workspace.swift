import UIKit
import WebKit

@main
final class App: UIResponder, UIApplicationDelegate {}

final class WorkspaceScene: UIResponder, UIWindowSceneDelegate {
    var window: UIWindow?
    private let workspace = WorkspaceController()

    func scene(_ scene: UIScene, willConnectTo session: UISceneSession, options: UIScene.ConnectionOptions) {
        guard let scene = scene as? UIWindowScene else { return }
        let window = UIWindow(windowScene: scene)
        window.rootViewController = workspace
        window.makeKeyAndVisible()
        self.window = window
        if options.shortcutItem == nil { workspace.resume() }
    }

    func windowScene(_ windowScene: UIWindowScene, performActionFor shortcutItem: UIApplicationShortcutItem,
                     completionHandler: @escaping (Bool) -> Void) {
        workspace.editAddress()
        completionHandler(true)
    }

    func sceneDidBecomeActive(_ scene: UIScene) { workspace.checkVersion() }
}

final class WorkspaceController: UIViewController, WKNavigationDelegate, WKUIDelegate, UITextFieldDelegate, WKDownloadDelegate {
    private static let key = "workspaceOrigin"
    private let input = UITextField()
    private let message = UILabel()
    private let connect = UIButton(type:.system)
    private let cancel = UIButton(type:.system)
    private let panel = UIScrollView()
    private let spinner = UIActivityIndicatorView(style:.large)
    private var web: WKWebView?
    private var origin: URL?
    private var downloads: [ObjectIdentifier:URL] = [:]

    override func viewDidLoad() {
        super.viewDidLoad()
        view.backgroundColor = .systemBackground
        let title = UILabel()
        title.text = "映语"
        title.font = .preferredFont(forTextStyle:.largeTitle)
        title.adjustsFontForContentSizeCategory = true
        let guide = UILabel()
        guide.text = "在 Mac 上打开「连接 iPhone 和 iPad」，然后在此输入窗口中的地址。"
        guide.font = .preferredFont(forTextStyle:.body)
        guide.numberOfLines = 0
        guide.textColor = .secondaryLabel
        input.placeholder = "http://192.168.1.2:8089"
        input.accessibilityLabel = "映语地址"
        input.keyboardType = .URL
        input.textContentType = .URL
        input.returnKeyType = .go
        input.delegate = self
        input.autocapitalizationType = .none
        input.autocorrectionType = .no
        input.clearButtonMode = .whileEditing
        input.borderStyle = .roundedRect
        input.text = UserDefaults.standard.string(forKey:Self.key)
        message.numberOfLines = 0
        message.font = .preferredFont(forTextStyle:.footnote)
        message.textColor = .secondaryLabel
        message.text = "请在可信 Wi-Fi 下使用局域网地址，或填写你的 HTTPS 服务地址。"
        connect.configuration = .filled()
        connect.configuration?.cornerStyle = .large
        connect.configuration?.baseBackgroundColor = .label
        connect.configuration?.baseForegroundColor = .systemBackground
        connect.setTitle("连接工作空间",for:.normal)
        connect.addTarget(self,action:#selector(openAddress),for:.touchUpInside)
        cancel.setTitle("返回原工作空间",for:.normal)
        cancel.isHidden = true
        cancel.addTarget(self,action:#selector(closePanel),for:.touchUpInside)
        let stack = UIStackView(arrangedSubviews:[title,guide,input,connect,cancel,message])
        stack.axis = .vertical
        stack.spacing = 16
        stack.translatesAutoresizingMaskIntoConstraints = false
        panel.addSubview(stack)
        panel.backgroundColor = .systemBackground
        for item in [panel,spinner] {
            item.translatesAutoresizingMaskIntoConstraints = false
            view.addSubview(item)
        }
        let width = stack.widthAnchor.constraint(equalTo:panel.frameLayoutGuide.widthAnchor,constant:-48)
        width.priority = .defaultHigh
        let center = stack.centerYAnchor.constraint(equalTo:panel.frameLayoutGuide.centerYAnchor)
        center.priority = .defaultLow
        NSLayoutConstraint.activate([
            panel.leadingAnchor.constraint(equalTo:view.safeAreaLayoutGuide.leadingAnchor),
            panel.trailingAnchor.constraint(equalTo:view.safeAreaLayoutGuide.trailingAnchor),
            panel.topAnchor.constraint(equalTo:view.safeAreaLayoutGuide.topAnchor),
            panel.bottomAnchor.constraint(equalTo:view.keyboardLayoutGuide.topAnchor),
            input.heightAnchor.constraint(greaterThanOrEqualToConstant:48),
            connect.heightAnchor.constraint(greaterThanOrEqualToConstant:48),
            stack.widthAnchor.constraint(lessThanOrEqualToConstant:420),width,center,
            stack.centerXAnchor.constraint(equalTo:panel.frameLayoutGuide.centerXAnchor),
            stack.topAnchor.constraint(greaterThanOrEqualTo:panel.contentLayoutGuide.topAnchor,constant:24),
            stack.bottomAnchor.constraint(equalTo:panel.contentLayoutGuide.bottomAnchor,constant:-24),
            spinner.centerXAnchor.constraint(equalTo:view.centerXAnchor),
            spinner.centerYAnchor.constraint(equalTo:view.centerYAnchor)
        ])
    }

    func resume() {
        loadViewIfNeeded()
        #if targetEnvironment(simulator)
        if let address = ProcessInfo.processInfo.environment["LINGUA_TEST_ADDRESS"] { input.text = address }
        #endif
        if !(input.text ?? "").isEmpty { openAddress() }
    }

    func checkVersion() {
        // Use the same release check as Safari, including its unsaved-work guards.
        web?.evaluateJavaScript("window.dispatchEvent(new Event('focus'))")
    }

    func editAddress() {
        panel.isHidden = false
        cancel.isHidden = web?.url == nil
        input.text = origin?.absoluteString ?? input.text
    }

    @objc private func closePanel() { view.endEditing(true); panel.isHidden = true }
    func textFieldShouldReturn(_ textField: UITextField) -> Bool { openAddress(); return true }

    private func localHost(_ host:String) -> Bool {
        if host.hasSuffix(".local") || host == "localhost" { return true }
        let parts = host.components(separatedBy:".").compactMap(UInt8.init)
        guard parts.count == 4, parts.map({String($0)}).joined(separator:".") == host else { return false }
        return parts[0] == 10 || parts[0] == 127 || (parts[0] == 192 && parts[1] == 168)
            || (parts[0] == 172 && (16...31).contains(parts[1]))
    }

    @objc private func openAddress() {
        let raw = (input.text ?? "").trimmingCharacters(in:.whitespacesAndNewlines)
        guard var url = URLComponents(string:raw.contains("://") ? raw : "http://" + raw),
              let host = url.host, !host.isEmpty, url.user == nil, url.password == nil,
              url.scheme == "https" || (url.scheme == "http" && localHost(host)),
              url.query == nil, ["","/","/library"].contains(url.path) else {
            message.text = "请填写映语服务的局域网地址及端口，或使用 HTTPS 地址。"
            return
        }
        url.fragment = nil
        url.path = "/"
        guard let address = url.url else { return }
        if let origin, origin != address, web?.url != nil {
            let alert = UIAlertController(title:"切换工作空间？",message:"当前页面会关闭，请先保存未完成的内容。",preferredStyle:.alert)
            alert.addAction(UIAlertAction(title:"取消",style:.cancel))
            alert.addAction(UIAlertAction(title:"切换",style:.default) { [weak self] _ in self?.load(address) })
            present(alert,animated:true)
        } else if web?.url != nil && origin == address { closePanel() }
        else { load(address) }
    }

    private func load(_ address:URL) {
        closePanel()
        origin = address
        web?.removeFromSuperview()
        let config = WKWebViewConfiguration()
        config.allowsInlineMediaPlayback = true
        config.allowsPictureInPictureMediaPlayback = true
        config.preferences.isElementFullscreenEnabled = true
        let browser = WKWebView(frame:.zero, configuration:config)
        web = browser
        browser.allowsBackForwardNavigationGestures = true
        browser.scrollView.contentInsetAdjustmentBehavior = .never
        browser.navigationDelegate = self
        browser.uiDelegate = self
        browser.translatesAutoresizingMaskIntoConstraints = false
        view.insertSubview(browser,at:0)
        let guide = view.safeAreaLayoutGuide
        NSLayoutConstraint.activate([
            browser.topAnchor.constraint(equalTo:guide.topAnchor),browser.bottomAnchor.constraint(equalTo:guide.bottomAnchor),
            browser.leadingAnchor.constraint(equalTo:guide.leadingAnchor),browser.trailingAnchor.constraint(equalTo:guide.trailingAnchor)
        ])
        spinner.startAnimating()
        browser.load(URLRequest(url:address,cachePolicy:.reloadIgnoringLocalCacheData,timeoutInterval:18))
    }

    func webView(_ webView: WKWebView, didFinish navigation: WKNavigation!) {
        guard webView == web else { return }
        spinner.stopAnimating()
        UserDefaults.standard.set(origin?.absoluteString,forKey:Self.key)
    }

    private func failed(_ browser:WKWebView, _ error:Error) {
        guard browser == web, (error as NSError).code != NSURLErrorCancelled else { return }
        spinner.stopAnimating()
        browser.removeFromSuperview()
        web = nil
        editAddress()
        message.text = "无法连接。请确认 Mac 服务已开启、两台设备在同一网络，并允许映语访问本地网络。"
    }
    func webView(_ webView: WKWebView, didFailProvisionalNavigation navigation: WKNavigation!, withError error: Error) { failed(webView,error) }
    func webView(_ webView: WKWebView, didFail navigation: WKNavigation!, withError error: Error) { failed(webView,error) }
    func webViewWebContentProcessDidTerminate(_ webView: WKWebView) { webView.reload() }

    private func onlinePlayer(_ url: URL) -> Bool {
        guard url.scheme == "https", url.user == nil, url.password == nil, url.port == nil else { return false }
        switch url.host {
        case "player.bilibili.com": return url.path == "/player.html"
        case "open.douyin.com": return url.path == "/player/video"
        case "www.youtube-nocookie.com": return url.path.hasPrefix("/embed/")
        case "player.vimeo.com": return url.path.hasPrefix("/video/")
        default: return false
        }
    }

    func webView(_ webView:WKWebView, decidePolicyFor action:WKNavigationAction,
                 decisionHandler:@escaping (WKNavigationActionPolicy)->Void) {
        guard let url = action.request.url else { decisionHandler(.cancel); return }
        let local = url.scheme == origin?.scheme && url.host == origin?.host && url.port == origin?.port
        if action.targetFrame?.isMainFrame == false, !action.shouldPerformDownload, onlinePlayer(url) {
            decisionHandler(.allow)
        } else if local || url.scheme == "blob" {
            if action.shouldPerformDownload { decisionHandler(.download); return }
            if action.targetFrame == nil { decisionHandler(.cancel); webView.load(action.request); return }
            decisionHandler(.allow)
        } else {
            decisionHandler(.cancel)
            if action.sourceFrame.isMainFrame, action.navigationType == .linkActivated && ["https","http"].contains(url.scheme) {
                UIApplication.shared.open(url)
            }
        }
    }
    func webView(_ webView:WKWebView, decidePolicyFor response:WKNavigationResponse, decisionHandler:@escaping (WKNavigationResponsePolicy)->Void) {
        if !response.isForMainFrame, let url = response.response.url, onlinePlayer(url) {
            decisionHandler(response.canShowMIMEType ? .allow : .cancel)
            return
        }
        decisionHandler(response.canShowMIMEType ? .allow : .download)
    }
    func webView(_ webView:WKWebView, navigationAction:WKNavigationAction, didBecome download:WKDownload) { download.delegate = self }
    func webView(_ webView:WKWebView, navigationResponse:WKNavigationResponse, didBecome download:WKDownload) { download.delegate = self }
    func download(_ download:WKDownload, decideDestinationUsing response:URLResponse, suggestedFilename:String,
                  completionHandler:@escaping (URL?)->Void) {
        let dir = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        do {
            try FileManager.default.createDirectory(at:dir,withIntermediateDirectories:false)
            let name = (suggestedFilename as NSString).lastPathComponent
            let target = dir.appendingPathComponent(["",".","..","/"].contains(name) ? "映语导出" : name)
            downloads[ObjectIdentifier(download)] = target
            completionHandler(target)
        } catch { completionHandler(nil) }
    }
    func downloadDidFinish(_ download:WKDownload) {
        guard let file = downloads.removeValue(forKey:ObjectIdentifier(download)) else { return }
        let share = UIActivityViewController(activityItems:[file], applicationActivities:nil)
        share.popoverPresentationController?.sourceView = view
        share.popoverPresentationController?.sourceRect = CGRect(x:view.bounds.midX,y:view.bounds.maxY,width:1,height:1)
        share.completionWithItemsHandler = { _,_,_,_ in try? FileManager.default.removeItem(at:file.deletingLastPathComponent()) }
        present(share,animated:true)
    }
    func download(_ download: WKDownload, didFailWithError error: Error, resumeData: Data?) {
        if let file = downloads.removeValue(forKey:ObjectIdentifier(download)) {
            try? FileManager.default.removeItem(at:file.deletingLastPathComponent())
        }
    }
}
