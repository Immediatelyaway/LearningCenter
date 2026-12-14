import AppKit
import AVKit
import WebKit

// Keep the 0.6 catalog and its file grants isolated from the service WebView.
@MainActor
final class OfflineLibrary: NSObject, NSWindowDelegate {
    let host = LocalBridge()
    private let window = NSWindow(contentRect: NSRect(x:0,y:0,width:1100,height:750),
        styleMask:[.titled,.closable,.resizable,.miniaturizable],backing:.buffered,defer:false)
    private var player: OfflinePlayer?

    override init() {
        super.init()
        window.isReleasedWhenClosed = false
        window.title = "映语 · 离线资料库"
        window.contentView = host.browser()
        window.center()
        window.delegate = self
        host.showPlayer = { [weak self] file, language in
            guard let self, self.window.attachedSheet == nil else { return }
            let playback = OfflinePlayer(file, language)
            self.player = playback
            self.window.beginSheet(playback.panel) { [weak self] _ in
                self?.player?.stop()
                self?.player = nil
                self?.host.refresh()
            }
        }
    }

    func open() {
        window.makeKeyAndOrderFront(nil)
        if !host.loadError.isEmpty { host.open() }

    }

    func windowDidBecomeKey(_ notification: Notification) {
        if player == nil { host.refresh() }
    }
}

@MainActor
private final class OfflinePlayer: NSObject {
    let panel = NSPanel(contentRect:NSRect(x:0,y:0,width:830,height:580),styleMask:[.titled,.resizable],backing:.buffered,defer:false)
    private let file: PlayingFile
    private var movie: URL?
    private let view = AVPlayerView()
    private let status = NSTextField(wrappingLabelWithString:"正在准备播放…")
    private let caption = NSTextField(wrappingLabelWithString:"")
    private let languages = NSPopUpButton()
    private let speech = NSButton()
    private let chapters = NSPopUpButton()
    private var playback: Task<Void,Never>?
    private var recognition: Task<Void,Never>?
    private var cues = [Cue]()
    private var watched = 0
    private var key: String { "position."+LibraryStorage.profile(file.resource.url.path) }

    init(_ item: PlayingFile, _ language: String) {
        file = item
        super.init()
        panel.title = item.resource.name
        panel.minSize = NSSize(width:610,height:400)
        languages.addItems(withTitles:["英语","普通话"])
        languages.selectItem(at:language == "zh-CN" ? 1 : 0)
        speech.title = "本机识别字幕"
        speech.target = self
        speech.action = #selector(transcribe)
        speech.isEnabled = false
        speech.bezelStyle = .rounded
        let close = NSButton(title:"完成",target:self,action:#selector(finish))
        close.keyEquivalent = "\u{1b}"
        let tools = NSStackView(views:[status,languages,speech,close])
        status.setContentHuggingPriority(.defaultLow,for:.horizontal)
        chapters.target = self
        chapters.action = #selector(jump)
        chapters.isHidden = true
        chapters.cell?.lineBreakMode = .byTruncatingTail
        chapters.setContentCompressionResistancePriority(.defaultLow,for:.horizontal)
        caption.alignment = .center
        caption.maximumNumberOfLines = 3
        caption.isSelectable = true
        let stack = NSStackView(views:[view,caption,chapters,tools])
        stack.orientation = .vertical
        stack.alignment = .width
        stack.edgeInsets = NSEdgeInsets(top:8,left:12,bottom:12,right:12)
        panel.contentView = stack
        playback = Task { await load() }
    }

    @objc private func finish() { panel.sheetParent?.endSheet(panel) }
    func stop() {
        recognition?.cancel()
        playback?.cancel()
        view.player?.pause()
        persist()
    }
    private func persist() {
        if let time = view.player?.currentTime().seconds, time.isFinite, time >= 0 {
            UserDefaults.standard.set(time,forKey:key)
        }
        guard watched > 0 else { return }
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier:"en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd"
        var activity = UserDefaults.standard.dictionary(forKey:"offline.activity") as? [String:[String:Int]] ?? [:]
        activity[formatter.string(from:Date()),default:[:]][file.id,default:0] += watched
        UserDefaults.standard.set(activity,forKey:"offline.activity")
        watched = 0
    }
    private func subtitles(_ lines: [Cue]) {
        cues = lines
        chapters.removeAllItems()
        chapters.addItems(withTitles:lines.map { String(Cue.timestamp($0.start).prefix(8))+"  "+String($0.text.prefix(100)) })
        chapters.isHidden = lines.isEmpty
        status.stringValue = lines.isEmpty ? "未找到同名 SRT 或 VTT" : "\(lines.count) 条字幕"
    }
    @objc private func jump() {
        let i = chapters.indexOfSelectedItem
        guard cues.indices.contains(i) else { return }
        view.player?.seek(to:CMTime(seconds:cues[i].start,preferredTimescale:1000))
        view.player?.play()
    }
    private func load() async {
        do {
            let original = file.resource.url
            var url = original
            if file.resource.ext == "mkv" {
                url = try await Task.detached(priority:.utility) {
                    try MovieCache.compatibleMovie(original,identity:"native")
                }.value
            }
            let asset = AVURLAsset(url:url)
            guard try await asset.load(.isPlayable) else { throw LibraryIssue("不支持该媒体编码。") }
            let duration = (try? await asset.load(.duration).seconds) ?? 0
            try Task.checkCancellation()
            if duration.isFinite && duration > 0 { UserDefaults.standard.set(duration,forKey:"duration."+file.id) }
            subtitles([])
            for ext in ["srt","vtt"] {
                let sidecar = original.deletingPathExtension().appendingPathExtension(ext)
                guard let meta = try? sidecar.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey,.fileSizeKey]),
                      meta.isRegularFile == true, meta.isSymbolicLink != true, (meta.fileSize ?? Int.max) < 8_000_000,
                      let text = try? String(contentsOf:sidecar,encoding:.utf8) else { continue }
                subtitles(Cue.parse(text))
                break
            }
            movie = url
            speech.isEnabled = true
            let av = AVPlayer(playerItem:AVPlayerItem(asset:asset))
            let resume = UserDefaults.standard.double(forKey:key)
            if resume > 0 && resume < duration-0.4 { await av.seek(to:CMTime(seconds:resume,preferredTimescale:1000)) }
            try Task.checkCancellation()
            view.player = av
            av.play()
            var previous = 0.0
            while !Task.isCancelled {
                try await Task.sleep(for:.milliseconds(250))
                let time = av.currentTime().seconds
                guard time.isFinite else { continue }
                if av.rate > 0 && time > previous && time-previous < 1 { watched += 250 }
                previous = time
                if watched >= 5000 { persist() }
                let index = cues.lastIndex { $0.start <= time && $0.end > time }
                caption.stringValue = index.map { cues[$0].text } ?? ""
                if let index, chapters.indexOfSelectedItem != index { chapters.selectItem(at:index) }
                if av.currentItem?.status == .failed { throw LibraryIssue("无法解码该媒体。") }
            }
        } catch is CancellationError {} catch { status.stringValue = error.localizedDescription }
    }
    @objc private func transcribe() {
        if let recognition { recognition.cancel(); return }
        guard let movie else { return }
        let target = file.resource.url.deletingPathExtension().appendingPathExtension("srt")
        guard !FileManager.default.fileExists(atPath:target.path) else { status.stringValue = "已存在同名 SRT，请先备份并移走。"; return }
        let language = languages.indexOfSelectedItem == 0 ? "en-US" : "zh-CN"
        speech.title = "停止识别"
        recognition = Task {
            defer { recognition = nil; speech.title = "本机识别字幕" }
            do {
                let lines = try await DeviceSpeech.run(movie,language:language) { status.stringValue = $0 }
                try Task.checkCancellation()
                try LibraryStorage.save(lines.map(\.srt).joined(),to:target)
                subtitles(lines)
            } catch is CancellationError { status.stringValue = "已停止" }
            catch { status.stringValue = error.localizedDescription }
        }
    }
}
