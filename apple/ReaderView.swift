import SwiftUI
import AVKit
#if !LOCAL_RELEASE
import PDFKit
import QuickLook

struct ReaderView: View {
    let resource: Resource
    @Environment(\.dismiss) private var dismiss
    @State private var original: Data?
    @State private var text = ""
    @State private var error = ""
    @State private var confirm = false
    @State private var pad=false
    @State private var excerpt=""
    @State private var preview: URL?
    private var changed: Bool { original.map { Data(text.utf8) != $0 } ?? false }

    var body: some View {
        NavigationStack {
            Group {
                if resource.media { MediaStudy(resource:resource,excerpt:$excerpt) }
                else if resource.ext == "pdf" { PDFReader(url:resource.url) }
                else if resource.text && resource.bytes < 8_000_000 {
                    if original != nil {
                        TextEditor(text:$text).font(.system(size:16)).lineSpacing(6).padding()
                    } else { ProgressView() }
                } else {
                    ContentUnavailableView {
                        Label(resource.name,systemImage:resource.icon)
                    } description: { Text(resource.summary) } actions: {
                        Button("系统预览"){ preview=resource.url }.buttonStyle(.borderedProminent)
                        ShareLink(item:resource.url)
                    }.quickLookPreview($preview)
                }
            }
            .navigationTitle(resource.name)
            #if os(iOS)
            .navigationBarTitleDisplayMode(.inline)
            #endif
            .toolbar {
                ToolbarItem(placement:.cancellationAction) {
                    Button("关闭"){ if changed { confirm=true } else { dismiss() } }
                }
                ToolbarItem { Button("学习助手",systemImage:"note.text"){ pad=true } }
                ToolbarItem(placement:.confirmationAction) {
                    if original != nil {
                        Button("保存"){ save() }.disabled(!changed)
                    } else { ShareLink(item:resource.url) }
                }
            }
            .task {
                guard resource.text, resource.bytes<8_000_000 else { return }
                do {
                    let bytes=try Data(contentsOf:resource.url)
                    guard let string=String(data:bytes,encoding:.utf8) else { throw LibraryIssue("请先将文本转换为 UTF-8 编码。") }
                    original=bytes; text=string
                } catch { self.error=error.localizedDescription }
            }
            .confirmationDialog("放弃未保存的修改？",isPresented:$confirm) {
                Button("放弃修改",role:.destructive){ dismiss() }
            }
            .alert("无法读写文稿",isPresented:Binding(get:{!error.isEmpty},set:{_ in error=""})) {
                Button("好"){ if original == nil { dismiss() } }
            } message: { Text(error) }
        }
        .sheet(isPresented:$pad){ StudyPad(item:resource,context:resource.text ? String(text.prefix(1400)) : excerpt) }
        .interactiveDismissDisabled(changed)
        #if os(macOS)
        .frame(minWidth:580,idealWidth:860,minHeight:390,idealHeight:620)
        #endif
    }
    func save(){
        do {
            try LibraryStorage.save(text,to:resource.url,original:original)
            original=Data(text.utf8)
        } catch { self.error=error.localizedDescription }
    }
}

#if os(macOS)
private typealias PlatformView = NSViewRepresentable
#else
private typealias PlatformView = UIViewRepresentable
#endif
private struct PDFReader: PlatformView {
    let url: URL
    private func build() -> PDFView {
        let view=PDFView()
        view.document=PDFDocument(url:url)
        view.autoScales=true
        return view
    }
    #if os(macOS)
    func makeNSView(context:Context) -> PDFView { build() }
    func updateNSView(_ view:PDFView,context:Context) {}
    #else
    func makeUIView(context:Context) -> PDFView { build() }
    func updateUIView(_ view:PDFView,context:Context) {}
    #endif
}

#endif

struct Cue: Identifiable {
    var id: Int
    let start: Double
    let end: Double
    let text: String
    static func timestamp(_ seconds: Double) -> String {
        let n=Int(max(0,seconds)*1000)
        return String(format:"%02d:%02d:%02d,%03d",n/3600000,n/60000%60,n/1000%60,n%1000)
    }
    static func parse(_ text:String) -> [Cue] {
        func time(_ value:Substring) -> Double? {
            let parts=value.replacingOccurrences(of:",",with:".").split(separator:":")
            guard [2,3].contains(parts.count) else { return nil }
            var result=0.0
            for part in parts {
                guard let n=Double(part),n.isFinite,n>=0,n<100000 else { return nil }
                result=result*60+n
            }
            return result
        }
        var cues=[Cue]()
        for block in text.replacingOccurrences(of:"\r",with:"").components(separatedBy:"\n\n") {
            let lines=block.split(separator:"\n")
            guard let idx=lines.firstIndex(where:{$0.contains("-->")}) else { continue }
            let parts=lines[idx].split(separator:"-->")
            guard parts.count==2,let a=parts[0].split(separator:" ").first,let b=parts[1].split(separator:" ").first,
                  let start=time(a),let end=time(b),end>start else { continue }
            cues.append(Cue(id:cues.count,start:start,end:end,text:lines.dropFirst(idx+1).joined(separator:"\n")))
        }
        return cues
    }
    var srt: String { "\(id+1)\n\(Self.timestamp(start)) --> \(Self.timestamp(end))\n\(text)\n\n" }
}

#if !DESKTOP_SHELL
struct MediaStudy: View {
    let resource: Resource
    @Binding var excerpt: String
    var mediaID=""
    var language="en-US"
    @State private var watched=0
    private func recordActivity() {
        guard !mediaID.isEmpty, watched>0 else { return }
        let formatter=DateFormatter()
        formatter.locale=Locale(identifier:"en_US_POSIX")
        formatter.dateFormat="yyyy-MM-dd"
        let date=formatter.string(from:Date())
        var history=UserDefaults.standard.dictionary(forKey:"offline.activity") as? [String:[String:Int]] ?? [:]
        history[date,default:[:]][mediaID,default:0]+=watched
        UserDefaults.standard.set(history,forKey:"offline.activity")
        watched=0
    }
    @State private var player: AVPlayer?
    @State private var source: URL?
    @State private var problem=""
    @State private var position=0.0
    @State private var cues=[Cue]()
    @State private var recognizing: Task<Void,Never>?
    @State private var progress=""
    private var key: String { "position."+LibraryStorage.profile(resource.url.path) }
    var body: some View {
        VStack {
            if let player {
                VideoPlayer(player:player).frame(minHeight:120)
                if let cue=cues.last(where:{$0.start<=position && $0.end>position}) {
                    Text(cue.text).font(.headline).multilineTextAlignment(.center).textSelection(.enabled)
                }
                HStack {
                    Text(cues.isEmpty ? "暂无字幕" : "\(cues.count) 条字幕").foregroundStyle(.secondary)
                    Spacer()
                    if let recognizing {
                        Text(progress)
                        Button("停止"){ recognizing.cancel() }
                    } else {
                        Menu("本机识别字幕") {
                            Button(language=="zh-CN" ? "普通话" : "英语"){ transcribe(language) }
                            Button(language=="zh-CN" ? "英语" : "普通话"){ transcribe(language=="zh-CN" ? "en-US" : "zh-CN") }
                        }.fixedSize()
                    }
                }.padding(.horizontal)
                if !cues.isEmpty {
                    List(cues) { cue in
                        Button { player.seek(to:CMTime(seconds:cue.start,preferredTimescale:1000)); player.play() } label: {
                            HStack(alignment:.top) {
                                Text(String(Cue.timestamp(cue.start).prefix(8))).font(.caption.monospacedDigit()).foregroundStyle(.secondary)
                                Text(cue.text).frame(maxWidth:.infinity,alignment:.leading)
                            }.contentShape(Rectangle())
                        }.buttonStyle(.plain)
                    }.frame(maxHeight:195)
                } else { Text("同名 SRT 或 VTT 文件放在视频所在目录即可加载。").font(.caption).foregroundStyle(.secondary) }
            } else if problem.isEmpty { ProgressView("正在准备播放…") }
            if !problem.isEmpty { Text(problem).foregroundStyle(.red).padding() }
        }.padding(.bottom)
        .task { await load() }
        .onDisappear { player?.pause(); recognizing?.cancel(); savePosition() }
    }
    func savePosition(){
        recordActivity()
        if player != nil && position.isFinite && position>=0 { UserDefaults.standard.set(position,forKey:key) }
    }
    func load() async {
        do {
            var file=resource.url
            #if os(macOS)
            if resource.ext=="mkv" {
                file=try await Task.detached(priority:.utility){ try MovieCache.compatibleMovie(resource.url,identity:"native") }.value
            }
            #endif
            let asset=AVURLAsset(url:file)
            guard try await asset.load(.isPlayable) else { throw LibraryIssue("当前设备不支持该编码，请使用 H.264 / AAC 的 MP4 文件。") }
            for ext in ["srt","vtt"] {
                let url=resource.url.deletingPathExtension().appendingPathExtension(ext)
                if (try? url.resourceValues(forKeys:[.isRegularFileKey,.isSymbolicLinkKey,.fileSizeKey])).map({
                    $0.isRegularFile==true && $0.isSymbolicLink != true && ($0.fileSize ?? 0)<8_000_000
                }) == true, let text=try? String(contentsOf:url,encoding:.utf8) {
                    cues=Cue.parse(text); break
                }
            }
            source=file
            let av=AVPlayer(playerItem:AVPlayerItem(asset:asset))
            let duration=(try? await asset.load(.duration).seconds) ?? 0
            if duration.isFinite && duration>0 { UserDefaults.standard.set(duration,forKey:"duration."+mediaID) }
            let resume=UserDefaults.standard.double(forKey:key)
            if resume>0 && resume<duration-0.4 { position=resume; await av.seek(to:CMTime(seconds:resume,preferredTimescale:1000)) }
            player=av
            av.play()
            var ticks=0
            while !Task.isCancelled {
                try await Task.sleep(for:.milliseconds(250))
                let time=av.currentTime().seconds
                if time.isFinite {
                    if av.rate>0 && time>position && time-position<1 { watched+=250 }
                    position=time
                    let line=cues.last(where:{$0.start<=time && $0.end>time})?.text ?? ""
                    if !line.isEmpty && excerpt != line { excerpt=line }
                }
                ticks+=1
                if ticks%20==0 { savePosition() }
                if av.currentItem?.status == .failed { throw LibraryIssue("无法解码该媒体。") }
            }
        } catch is CancellationError {} catch { problem=error.localizedDescription }
    }
    func transcribe(_ language:String) {
        guard let source else { return }
        if FileManager.default.fileExists(atPath:resource.url.deletingPathExtension().appendingPathExtension("srt").path) {
            problem="已有同名 SRT 字幕。请先将它移走或备份后删除，再重新识别。"
            return
        }
        problem=""; progress="准备中"
        recognizing=Task {
            defer { recognizing=nil }
            do {
                let result=try await DeviceSpeech.run(source,language:language) { progress=$0 }
                try Task.checkCancellation()
                let url=resource.url.deletingPathExtension().appendingPathExtension("srt")
                try LibraryStorage.save(result.map(\.srt).joined(),to:url)
                cues=result
            } catch is CancellationError {} catch { problem=error.localizedDescription }
        }
    }
}

#endif
