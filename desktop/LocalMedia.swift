import CryptoKit
import AppKit
import AVFoundation
import Network
import UniformTypeIdentifiers
import WebKit

@MainActor
final class LocalMedia: NSObject, WKScriptMessageHandlerWithReply {
    private struct Entry: Codable {
        let bookmark: Data
    }

    private let origin: WorkspaceOrigin
    private let server: LocalPlayback
    private let covers = NSCache<NSString, NSString>()
    private var coverTask: Task<Void, Never>?
    private var waveformTask: Task<[Float], Error>?
    private var excerpts: [String: URL] = [:]
    private var pendingPastes: [String: (page: URL, files: [URL])] = [:]
    private var folderIntent: (account: String, path: String, expires: Date)?
    weak var window: NSWindow?

    init(origin: WorkspaceOrigin) throws {
        self.origin = origin
        self.server = try LocalPlayback(origin: origin.url)
        covers.totalCostLimit = 8 * 1024 * 1024
    }

    func userContentController(_ controller: WKUserContentController, didReceive message: WKScriptMessage,
                               replyHandler: @escaping (Any?, String?) -> Void) {
        guard message.frameInfo.isMainFrame, let page = message.frameInfo.request.url, origin.contains(page),
              let request = message.body as? [String: Any], let action = request["action"] as? String,
              let account = request["account"] as? String, account.wholeMatch(of: /[0-9]{1,20}/) != nil else {
            replyHandler(nil, "无效的本地资源请求。")
            return
        }
        if message.name == "linguaFolderIntent", action == "grant", let path = request["directory"] as? String {
            folderIntent = (account, path, Date().addingTimeInterval(600))
            replyHandler(NSNull(), nil)
            return
        }
        if message.name == "linguaRelinkFolder" || message.name == "linguaDirectFolder" {
            guard action == "relinkFolder", let files = request["files"] as? [[String: Any]],
                  !files.isEmpty else {
                replyHandler(nil, "没有收到可匹配的视频清单，请重新提交目录匹配。")
                return
            }
            let currentPage = message.webView?.url ?? page
            guard origin.contains(currentPage) else { replyHandler(nil, "请从映语工作台选择目录。"); return }
            let panel = NSOpenPanel()
            panel.title = "重新链接 " + String(files.count) + " 个本地视频"
            panel.prompt = "匹配并链接"
            panel.canChooseDirectories = true
            panel.canChooseFiles = false
            if let hint = request["directory"] as? String, hint.hasPrefix("/") {
                panel.directoryURL = URL(fileURLWithPath: hint, isDirectory: true)
            }
            let match: (URL) -> Void = { folder in
                guard (message.webView?.url ?? page) == currentPage else { replyHandler(nil, "当前页面已切换。"); return }
                Task {
                    let matches = await Task.detached(priority: .userInitiated) {
                        Self.matchFolder(files, directory: folder)
                    }.value
                    guard (message.webView?.url ?? page) == currentPage else { replyHandler(nil, "当前页面已切换。"); return }
                    var linked = 0
                    var skipped: [Int] = []
                    for (index, match) in matches.enumerated() {
                        if let (key, url) = match, self.save(url, account: account, key: key) {
                            linked += 1
                        } else if skipped.count < 10 {
                            skipped.append(index)
                        }
                    }
                    replyHandler(["linked": linked, "skipped": skipped], nil)
                }
            }
            if message.name == "linguaDirectFolder" {
                guard let path = request["directory"] as? String, let intent = folderIntent,
                      intent.account == account, intent.path == path, intent.expires > Date() else {
                    replyHandler(NSNull(), nil)
                    return
                }
                folderIntent = nil
                let folder = URL(fileURLWithPath: path, isDirectory: true)
                guard (try? folder.resourceValues(forKeys: [.isDirectoryKey]).isDirectory) == true,
                      FileManager.default.isReadableFile(atPath: path) else {
                    replyHandler(nil, "指定目录无法读取，请检查磁盘是否已连接，或选择其他目录。")
                    return
                }
                match(folder)
                return
            }
            let complete: (NSApplication.ModalResponse) -> Void = { result in
                guard result == .OK, let folder = panel.url else { replyHandler(NSNull(), nil); return }
                match(folder)
            }
            if let host = message.webView?.window ?? window, host.attachedSheet == nil {
                panel.beginSheetModal(for: host, completionHandler: complete)
            } else {
                panel.begin(completionHandler: complete)
            }
            return
        }
        if message.name == "linguaLocalAudio", action == "releaseAudio" {
            if let address = request["url"] as? String { releaseExcerpt(address) }
            replyHandler(NSNull(), nil)
            return
        }
        if message.name == "linguaLocalFiles" {
            guard let webView = message.webView, let current = webView.url, let target = fileTarget(current) else {
                replyHandler(nil, "请在资料库或智能体中添加文件。")
                return
            }
            if action == "paste", let token = request["token"] as? String,
               let paste = pendingPastes.removeValue(forKey: token), paste.page == current {
                prepare(paste.files, account: account, target: target, reply: replyHandler)
            } else if action == "pick" {
                choose(multiple: true, documents: target == .agent, library: target == .library) { files in
                    guard webView.url == current else { replyHandler(nil, "当前页面已切换，请重新选择。"); return }
                    self.prepare(files, account: account, target: target, reply: replyHandler)
                }
            } else {
                replyHandler(nil, "请重新粘贴文件。")
            }
            return
        }
        if message.name == "linguaLocalMedia", action == "pick" {
            choose(multiple: true) { files in
                self.prepare(files, account: account, target: .legacy, reply: replyHandler)
            }
            return
        }
        guard let key = request["key"] as? String, UUID(uuidString: key) != nil,
              let expectedSize = request["sizeBytes"] as? Int64 else {
            replyHandler(nil, "缺少资源信息。")
            return
        }
        let existing = resolve(account: account, key: key, size: expectedSize)
        if message.name == "linguaLocalCover", action == "firstFrame" {
            guard let existing else { replyHandler(NSNull(), nil); return }
            // Only one decoder at a time, even when a folder contains many long videos.
            let previous = coverTask
            coverTask = Task {
                await previous?.value
                let modified = try? existing.resourceValues(forKeys: [.contentModificationDateKey]).contentModificationDate
                let cacheKey = "\(account)/\(key)/\(modified?.timeIntervalSince1970 ?? 0)" as NSString
                if let cached = covers.object(forKey: cacheKey) {
                    replyHandler(cached, nil)
                } else if let cover = try? await Self.firstFrame(existing) {
                    covers.setObject(cover as NSString, forKey: cacheKey, cost: cover.utf8.count)
                    replyHandler(cover, nil)
                } else {
                    replyHandler(NSNull(), nil)
                }
            }
            return
        }
        guard let filename = request["filename"] as? String else {
            replyHandler(nil, "缺少资源信息。")
            return
        }
        if message.name == "linguaLocalWaveform", action == "waveform" {
            guard let existing else { replyHandler(nil, "请先重新定位源文件。"); return }
            waveformTask?.cancel()
            let work = Task.detached(priority: .utility) { try LocalWaveform.peaks(from: existing) }
            waveformTask = work
            Task {
                do { replyHandler(try await work.value, nil) }
                catch { replyHandler(nil, "无法读取音频波形。") }
            }
        } else if message.name == "linguaLocalAudio", action == "extractAudio" {
            guard let existing else { replyHandler(nil, "请先重新定位源文件。"); return }
            guard let start = request["startMs"] as? Int64, let end = request["endMs"] as? Int64 else {
                replyHandler(nil, "需要指定识别时段。")
                return
            }
            Task { [self] in
                let destination = FileManager.default.temporaryDirectory
                    .appendingPathComponent("lingua-voice-" + UUID().uuidString + ".m4a")
                do {
                    // AVFoundation cannot read Matroska. Reuse playback's cached MP4 and its audio timeline.
                    let source: URL
                    if existing.pathExtension.lowercased() == "mkv" {
                        source = try await Task.detached(priority: .utility) {
                            try Self.compatibleMovie(existing, identity: account+"/"+key)
                        }.value
                    } else {
                        source = existing
                    }
                    try await LocalAudioExcerpt.write(from: source, to: destination, startMs: start, endMs: end)
                    guard let address = self.server.url(for: destination)?.absoluteString else {
                        throw LocalAudioExcerpt.Failure.encoding
                    }
                    self.excerpts[address] = destination
                    Task { [weak self] in
                        try? await Task.sleep(for: .seconds(180))
                        self?.releaseExcerpt(address)
                    }
                    replyHandler(address, nil)
                } catch {
                    try? FileManager.default.removeItem(at: destination)
                    replyHandler(nil, error.localizedDescription)
                }
            }
        } else if action == "playback" || action == "find" && existing != nil {
            if let existing { playback(existing, account: account, key: key, reply: replyHandler) }
            else { replyHandler(NSNull(), nil) }
        } else if action == "relink" {
            choose(multiple: false) { files in
                self.relink(files.first, account: account, key: key, size: expectedSize, filename: filename, reply: replyHandler)
            }
        } else if action == "find", existing == nil {
            Task {
                let candidate = await Task.detached { Self.find(filename: filename, size: expectedSize) }.value
                guard let candidate else { replyHandler(NSNull(), nil); return }
                self.choose(multiple: false, candidate: candidate) { files in
                    self.relink(files.first, account: account, key: key, size: expectedSize, filename: filename, reply: replyHandler)
                }
            }
        } else {
            replyHandler(nil, "未知的本地资源操作。")
        }
    }

    nonisolated static func matchFolder(_ files: [[String: Any]], directory: URL) -> [(String, URL)?] {
        let root = directory.resolvingSymlinksInPath().standardizedFileURL
        let matches = files.map { file -> (String, URL)? in
            guard let key = file["key"] as? String, UUID(uuidString: key) != nil,
                  let name = file["filename"] as? String, !name.isEmpty, (name as NSString).lastPathComponent == name,
                  let bytes = file["sizeBytes"] as? Int64 else { return nil }
            let url = root.appendingPathComponent(name).resolvingSymlinksInPath().standardizedFileURL
            guard url.deletingLastPathComponent().path == root.path, size(url) == bytes else { return nil }
            return (key, url)
        }
        let counts = Dictionary(grouping: matches.compactMap { $0?.1 }, by: { $0 }).mapValues { $0.count }
        return matches.map { match in
            guard let match, counts[match.1] == 1 else { return nil }
            return match
        }
    }

    nonisolated private static func firstFrame(_ url: URL) async throws -> String? {
        let asset = AVURLAsset(url: url)
        guard let track = try await asset.loadTracks(withMediaType: .video).first else { return nil }
        let start = try await track.load(.timeRange).start
        let generator = AVAssetImageGenerator(asset: asset)
        generator.appliesPreferredTrackTransform = true
        generator.maximumSize = CGSize(width: 640, height: 640)
        generator.requestedTimeToleranceBefore = .zero
        generator.requestedTimeToleranceAfter = .zero
        let frame = try await generator.image(at: start).image
        let image = NSBitmapImageRep(cgImage: frame)
        return image.representation(using: .jpeg, properties: [.compressionFactor: 0.82])?.base64EncodedString()
    }

    func discardExcerpts() {
        for address in Array(excerpts.keys) { releaseExcerpt(address) }
    }

    private func releaseExcerpt(_ address: String) {
        guard let file = excerpts.removeValue(forKey: address) else { return }
        server.revoke(file)
        try? FileManager.default.removeItem(at: file)
    }

    private func preference(_ account: String, _ key: String) -> String { "mediaLink." + account + "." + key }

    private func save(_ url: URL, account: String, key: String) -> Bool {
        guard let bookmark = try? url.bookmarkData(),
              let data = try? JSONEncoder().encode(Entry(bookmark: bookmark)) else { return false }
        UserDefaults.standard.set(data, forKey: preference(account, key))
        return true
    }

    private func resolve(account: String, key: String, size: Int64) -> URL? {
        guard let data = UserDefaults.standard.data(forKey: preference(account, key)),
              let entry = try? JSONDecoder().decode(Entry.self, from: data) else { return nil }
        var stale = false
        guard let url = try? URL(resolvingBookmarkData: entry.bookmark, options: [.withoutUI, .withoutMounting],
                                 bookmarkDataIsStale: &stale), Self.size(url) == size else { return nil }
        if stale { _ = save(url, account: account, key: key) }
        return url
    }

    private func choose(multiple: Bool, candidate: URL? = nil, documents: Bool = false, library: Bool = false, completion: @escaping ([URL]) -> Void) {
        guard let window, window.attachedSheet == nil else { completion([]); return }
        let panel = NSOpenPanel()
        panel.title = library ? "添加资源" : documents ? "添加聊天附件" : multiple ? "链接本地媒体" : "重新定位源文件"
        panel.prompt = (library || documents) ? "添加" : "链接"
        if library {
            panel.message = "音视频链接到本机，文档转换为可编辑文稿。文档每份最多 32 MB，合计最多 64 MB。"
        } else if documents {
            panel.message = "音视频将链接到本机源文件。字幕和文档将在发送消息时作为附件提交。"
        }
        let formats = library ? Self.extensions + Self.readingExtensions : documents ? Self.extensions + Self.documentExtensions : Self.extensions
        panel.allowedContentTypes = formats.compactMap { UTType(filenameExtension: $0) }
        panel.allowsMultipleSelection = multiple
        panel.canChooseDirectories = false
        panel.directoryURL = candidate?.deletingLastPathComponent()
        if let candidate {
            panel.message = "找到可能的源文件「" + candidate.lastPathComponent + "」。请选择该文件以恢复链接。"
        }
        panel.beginSheetModal(for: window) { result in completion(result == .OK ? panel.urls : []) }
    }

    private func relink(_ url: URL?, account: String, key: String, size: Int64, filename: String,
                        reply: @escaping (Any?, String?) -> Void) {
        guard let url else { reply(NSNull(), nil); return }
        guard Self.size(url) == size,
              url.pathExtension.caseInsensitiveCompare((filename as NSString).pathExtension) == .orderedSame else {
            reply(nil, "请选择与原文件大小和格式一致的媒体，以保留原有字幕时间轴。")
            return
        }
        guard save(url, account: account, key: key) else { reply(nil, "无法保存本地链接。"); return }
        playback(url, account: account, key: key, reply: reply)
    }

    private static let conversionQueue = DispatchQueue(label: "io.lingua.movie-cache", qos: .utility)
    private func playback(_ url: URL, account: String, key: String, reply: @escaping (Any?, String?) -> Void) {
        guard url.pathExtension.lowercased()=="mkv" else {
            reply(server.url(for: url)?.absoluteString ?? NSNull(), nil)
            return
        }
        Self.conversionQueue.async {
            do {
                let file = try Self.compatibleMovie(url, identity: account+"/"+key)
                DispatchQueue.main.async { reply(self.server.url(for: file)?.absoluteString ?? NSNull(), nil) }
            } catch {
                DispatchQueue.main.async { reply(nil, error.localizedDescription) }
            }
        }
    }

    nonisolated private static func compatibleMovie(_ source: URL, identity: String) throws -> URL {
        let fm = FileManager.default
        let attributes = try source.resourceValues(forKeys: [.fileSizeKey,.contentModificationDateKey])
        let signature = [identity,source.path,String(attributes.fileSize ?? 0),String(attributes.contentModificationDate?.timeIntervalSince1970 ?? 0)].joined(separator:"\n")
        let name = SHA256.hash(data: Data(signature.utf8)).map { String(format:"%02x",$0) }.joined()
        let folder = try fm.url(for:.cachesDirectory,in:.userDomainMask,appropriateFor:nil,create:true).appendingPathComponent("io.lingua/compatible-movies")
        try fm.createDirectory(at:folder,withIntermediateDirectories:true)
        let target = folder.appendingPathComponent(name+".mp4")
        if fm.fileExists(atPath:target.path) { return target }
        guard let binary = ["/opt/homebrew/bin/ffmpeg","/usr/local/bin/ffmpeg"].first(where:fm.isExecutableFile(atPath:)) else {
            throw NSError(domain:"Lingua",code:1,userInfo:[NSLocalizedDescriptionKey:"本地播放 MKV 需要 FFmpeg。请安装 FFmpeg，或在资料库选择上传副本。"])
        }
        let temp = folder.appendingPathComponent(UUID().uuidString+".mp4")
        defer { try? fm.removeItem(at:temp) }
        let probe = URL(fileURLWithPath:binary).deletingLastPathComponent().appendingPathComponent("ffprobe")
        let inspect = Process(), pipe = Pipe()
        inspect.executableURL=probe
        inspect.arguments=["-v","error","-protocol_whitelist","file","-f","matroska","-select_streams","v:0","-show_entries","stream=codec_name,pix_fmt","-of","csv=p=0",source.path]
        inspect.standardOutput=pipe
        var copyVideo=false
        if (try? inspect.run()) != nil {
            let format=String(decoding:pipe.fileHandleForReading.readDataToEndOfFile(),as:UTF8.self)
            inspect.waitUntilExit()
            copyVideo=format.trimmingCharacters(in:.whitespacesAndNewlines)=="h264,yuv420p"
        }
        let process=Process()
        process.executableURL=URL(fileURLWithPath:binary)
        process.arguments=["-nostdin","-v","error","-protocol_whitelist","file","-f","matroska","-i",source.path,"-map","0:v:0","-map","0:a:0?"] +
            (copyVideo ? ["-c:v","copy"] : ["-c:v","libx264","-preset","veryfast","-vf","pad=ceil(iw/2)*2:ceil(ih/2)*2","-pix_fmt","yuv420p"]) +
            ["-c:a","aac","-ac","2","-movflags","+faststart",temp.path]
        try process.run()
        process.waitUntilExit()
        guard process.terminationStatus==0 else { throw NSError(domain:"Lingua",code:2,userInfo:[NSLocalizedDescriptionKey:"MKV 兼容转换失败，请检查源文件和本机剩余空间。"]) }
        try fm.moveItem(at:temp,to:target)
        return target
    }

    nonisolated private static let extensions = ["mp4","mov","mkv","webm","m4v","mp3","m4a","wav","ogg","flac","aac","opus"]

    nonisolated private static func size(_ url: URL) -> Int64? {
        guard extensions.contains(url.pathExtension.lowercased()),
              !url.pathComponents.contains(where: { $0 == ".Trash" || $0 == ".Trashes" }),
              let values = try? url.resourceValues(forKeys: [.isRegularFileKey,.fileSizeKey]),
              values.isRegularFile == true, let size = values.fileSize, size > 0 else { return nil }
        return Int64(size)
    }

    nonisolated private static func find(filename: String, size: Int64) -> URL? {
        // Spotlight searches its local index. Only the selected candidate is linked.
        guard !(filename as NSString).pathExtension.isEmpty, !filename.hasPrefix("-") else { return nil }
        let process = Process()
        let output = Pipe()
        process.executableURL = URL(fileURLWithPath: "/usr/bin/mdfind")
        process.arguments = ["-0", "-name", filename]
        process.standardOutput = output
        process.standardError = FileHandle.nullDevice
        guard (try? process.run()) != nil else { return nil }
        DispatchQueue.global().asyncAfter(deadline: .now() + 4) {
            if process.isRunning { process.terminate() }
        }
        let data = output.fileHandleForReading.readDataToEndOfFile()
        process.waitUntilExit()
        return data.split(separator: 0).lazy.map { URL(fileURLWithPath: String(decoding: $0, as: UTF8.self)) }
            .first { $0.lastPathComponent == filename && Self.size($0) == size }
    }
}

// File paths and bookmarks stay native. A page can only consume a selection once,
// after a user paste on that route, or after completing an open panel.
extension LocalMedia {
    private enum FileTarget { case agent, library, legacy }

    private func fileTarget(_ url: URL) -> FileTarget? {
        guard url.scheme != "blob", origin.contains(url) else { return nil }
        if url.path == "/agent" || url.path.hasPrefix("/agent/") { return .agent }
        if url.path == "/library" || url.path.hasPrefix("/library/") { return .library }
        return nil
    }

    // Called by the native Edit menu only. No script message reads the clipboard.
    func pasteFiles(from pasteboard: NSPasteboard, into webView: WKWebView) -> Bool {
        guard let page = webView.url, fileTarget(page) != nil,
              pasteboard.types?.contains(.fileURL) == true else { return false }
        let files = pasteboard.pasteboardItems?.compactMap { item -> URL? in
            guard let string = item.string(forType: .fileURL), let url = URL(string: string), url.isFileURL else { return nil }
            return url
        } ?? []
        guard !files.isEmpty else { return false }

        let token = UUID().uuidString
        pendingPastes[token] = (page, files)
        webView.callAsyncJavaScript("""
            if (location.href !== new URL(page).href) return false;
            return !window.dispatchEvent(new CustomEvent('lingua-desktop-files', {
                detail: { token }, cancelable: true
            }));
            """, arguments: ["token": token, "page": page.absoluteString], in: nil, in: .page
        ) { [weak self] result in
            if case .success(let handled) = result, handled as? Bool == true { return }
            self?.pendingPastes.removeValue(forKey: token)
        }
        Task { [weak self] in
            try? await Task.sleep(for: .seconds(15))
            self?.pendingPastes.removeValue(forKey: token)
        }
        return true
    }

    private struct MediaSelection {
        let index: Int
        let url: URL
        let size: Int64
        let bookmark: Data
        var durationMs: Int?
    }

    private struct DocumentSelection {
        let index: Int
        let name: String
        let type: String
        let base64: String
    }

    private struct Selection {
        var media: [MediaSelection] = []
        var documents: [DocumentSelection] = []
    }

    private func prepare(_ files: [URL], account: String, target: FileTarget,
                         reply: @escaping (Any?, String?) -> Void) {
        Task {
            let selection = await Task.detached(priority: .userInitiated) {
                await Self.readSelection(files, target: target)
            }.value
            let media = selection.media.map { file -> [String: Any] in
                let key = UUID().uuidString.lowercased()
                UserDefaults.standard.set(file.bookmark, forKey: preference(account, key))
                var row: [String: Any] = ["key": key, "filename": file.url.lastPathComponent, "sizeBytes": file.size]
                if let duration = file.durationMs { row["durationMs"] = duration }
                if target != .legacy { row["index"] = file.index }
                return row
            }
            if target == .legacy {
                if !files.isEmpty && media.isEmpty { reply(nil, "无法链接所选媒体文件。") }
                else { reply(media, nil) }
                return
            }
            let documents = selection.documents.map { file -> [String: Any] in
                ["index": file.index, "name": file.name, "type": file.type, "base64": file.base64]
            }
            reply(["media": media, "documents": documents,
                   "skipped": files.count - media.count - documents.count], nil)
        }
    }

    nonisolated private static let readingExtensions = ["docx","pdf","md","markdown","txt"]
    nonisolated private static let documentExtensions = [
        "srt","vtt","ass","ssa","json","txt","md","markdown","jsonl","csv","tsv","log","yaml","yml",
        "xml","html","css","js","ts","jsx","tsx","mjs","cjs","py","sql","ini","toml",
        "pdf","doc","docx","ppt","pptx","xls","xlsx","rtf","png","jpg","jpeg","gif","webp","heic","tif","tiff","bmp"
    ]

    nonisolated private static func readSelection(_ files: [URL], target: FileTarget) async -> Selection {
        var result = Selection()
        let allowed = target == .library ? readingExtensions : documentExtensions
        let fileLimit = (target == .library ? 32 : 4) * 1024 * 1024
        var availableBytes = (target == .library ? 64 : 12) * 1024 * 1024
        var seen = Set<URL>()
        for (index, url) in files.enumerated() {
            if target == .agent && result.media.count + result.documents.count >= 200 { break }
            guard url.isFileURL, ["", "localhost"].contains(url.host ?? ""), !url.hasDirectoryPath,
                  !url.pathComponents.contains(where: { $0 == ".Trash" || $0 == ".Trashes" }),
                  seen.insert(url.standardizedFileURL).inserted else { continue }
            let ext = url.pathExtension.lowercased()
            if extensions.contains(ext) {
                guard let size = size(url), let bookmark = try? url.bookmarkData(),
                      let entry = try? JSONEncoder().encode(Entry(bookmark: bookmark)) else { continue }
                result.media.append(MediaSelection(index: index, url: url, size: size, bookmark: entry))
                continue
            }
            guard target != .legacy, allowed.contains(ext),
                  let values = try? url.resourceValues(forKeys: [.isRegularFileKey, .isSymbolicLinkKey, .fileSizeKey]),
                  values.isRegularFile == true, values.isSymbolicLink != true,
                  let count = values.fileSize, count > 0, count <= min(availableBytes, fileLimit),
                  let handle = try? FileHandle(forReadingFrom: url) else { continue }
            defer { try? handle.close() }
            guard let data = try? handle.read(upToCount: count + 1), data.count == count else { continue }
            let type = UTType(filenameExtension: ext)?.preferredMIMEType ?? "application/octet-stream"
            result.documents.append(DocumentSelection(index: index, name: url.lastPathComponent,
                                                       type: type, base64: data.base64EncodedString()))
            availableBytes -= count
        }

        // Probe at most four assets at a time. Keep the original Finder order
        // even when a later file finishes before an earlier one.
        let urls = result.media.map(\.url)
        await withTaskGroup(of: (Int, Int?).self) { group in
            for (index, url) in urls.enumerated() {
                if index >= 4, let (finished, duration) = await group.next() {
                    result.media[finished].durationMs = duration
                }
                group.addTask {
                    guard let seconds = try? await AVURLAsset(url: url).load(.duration).seconds,
                          seconds.isFinite, seconds > 0, seconds < 1e9 else { return (index, nil) }
                    return (index, max(1, Int(seconds * 1000)))
                }
            }
            for await (index, duration) in group { result.media[index].durationMs = duration }
        }
        return result
    }
}
