import Foundation

// WebKit consumes a local VOD playlist. Build its index by seeking in Matroska's
// cues, then remux only the requested GOPs. No full-size playback copy is needed.
final class MatroskaStream {
    let source: URL
    private let binary: URL
    private let boundaries: [Int] // milliseconds
    static let sessionDirectory = FileManager.default.temporaryDirectory.appendingPathComponent("lingua-hls-" + UUID().uuidString)
    private let directory: URL
    private var recent: [Int] = []
    static let worker = DispatchQueue(label: "io.lingua.mkv.segments", qos: .userInitiated)

    private init(source: URL, binary: URL, boundaries: [Int]) throws {
        self.source = source
        self.binary = binary
        self.boundaries = boundaries
        directory = Self.sessionDirectory.appendingPathComponent(UUID().uuidString)
        try FileManager.default.createDirectory(at: directory, withIntermediateDirectories: true,
                                                attributes: [.posixPermissions: 0o700])
    }

    deinit { try? FileManager.default.removeItem(at: directory) }

    private static func run(_ binary: URL, _ args: [String], output: URL? = nil) -> Bool {
        let proc = Process()
        proc.executableURL = binary
        proc.arguments = args
        proc.standardError = FileHandle.nullDevice
        proc.standardInput = FileHandle.nullDevice
        let handle = output.flatMap { try? FileHandle(forWritingTo: $0) }
        defer { try? handle?.close() }
        proc.standardOutput = handle ?? FileHandle.nullDevice
        do { try proc.run() } catch { return false }
        let limit = ProcessInfo.processInfo.systemUptime + 20
        while proc.isRunning {
            if ProcessInfo.processInfo.systemUptime > limit { proc.terminate(); return false }
            Thread.sleep(forTimeInterval: 0.02)
        }
        return proc.terminationStatus == 0
    }

    static func open(_ url: URL) -> MatroskaStream? {
        guard let bin = Bundle.main.resourceURL?.appendingPathComponent("Service/" + EmbeddedService.runtime) else { return nil }
        let probe = bin.appendingPathComponent("ffprobe")
        let info = FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString)
        guard FileManager.default.createFile(atPath: info.path, contents: nil, attributes: [.posixPermissions: 0o600]) else { return nil }
        defer { try? FileManager.default.removeItem(at: info) }
        let input = ["-v","error","-protocol_whitelist","file","-f","matroska"]
        guard run(probe, input + ["-show_entries","stream=codec_type,codec_name,pix_fmt,start_time:format=duration","-of","json",url.path],output:info),
              let data = try? Data(contentsOf:info),
              let metadata = try? JSONSerialization.jsonObject(with:data) as? [String:Any],
              let streams = metadata["streams"] as? [[String:Any]],
              let video = streams.first(where: { $0["codec_type"] as? String == "video" }),
              video["codec_name"] as? String == "h264",
              ["yuv420p","yuvj420p"].contains(video["pix_fmt"] as? String ?? ""),
              let format = metadata["format"] as? [String:Any],
              let seconds = Double(format["duration"] as? String ?? ""), seconds.isFinite, seconds > 0, seconds < 86400 else { return nil }
        if let audio = streams.first(where: { $0["codec_type"] as? String == "audio" }),
           audio["codec_name"] as? String != "aac" { return nil }

        let intervals = stride(from:0,to:Int(ceil(seconds)),by:8).map { "\($0)%+#1" }.joined(separator:",")
        guard let reset = try? FileHandle(forWritingTo:info) else { return nil }
        try? reset.truncate(atOffset:0)
        try? reset.close()
        guard run(probe,input + ["-select_streams","v:0","-show_entries","packet=pts_time,flags",
                                  "-of","csv=p=0","-read_intervals",intervals,url.path],output:info),
              let samples = try? String(contentsOf:info,encoding:.utf8) else { return nil }
        var times = [0]
        let duration = Int((seconds*1000).rounded())
        for row in samples.split(separator:"\n") {
            let fields = row.split(separator:",")
            guard fields.count >= 2, fields[1].hasPrefix("K"), let t = Double(fields[0]), t.isFinite,
                  t >= -1, t <= seconds else { return nil }
            let ms = Int((t*1000).rounded())
            if ms >= times.last! + 2000 && ms < duration-1000 { times.append(ms) }
        }
        times.append(duration)
        guard duration > 0, zip(times,times.dropFirst()).allSatisfy({ $1-$0 <= 30000 }) else { return nil }
        return try? MatroskaStream(source:url,binary:bin.appendingPathComponent("ffmpeg"),boundaries:times)
    }

    var playlist: Data {
        let lengths = zip(boundaries,boundaries.dropFirst()).map { $1-$0 }
        let target = (lengths.max()!+999)/1000
        var text = "#EXTM3U\n#EXT-X-VERSION:3\n#EXT-X-TARGETDURATION:\(target)\n#EXT-X-PLAYLIST-TYPE:VOD\n#EXT-X-MEDIA-SEQUENCE:0\n"
        for (index, length) in lengths.enumerated() {
            text += "#EXTINF:\(Double(length)/1000),\n\(index).ts\n"
        }
        return Data((text + "#EXT-X-ENDLIST\n").utf8)
    }

    // Only called on worker. Keep three segments for range requests and short seeks.
    func segment(_ index: Int) -> URL? {
        guard index >= 0, index < boundaries.count-1 else { return nil }
        let file = directory.appendingPathComponent("\(index).ts")
        if recent.contains(index) { return file }
        let start = boundaries[index], end = boundaries[index+1]
        // Seek just inside the GOP to account for Matroska timestamp rounding.
        // MPEG-TS uses a 90 kHz clock. Trim decoder preroll and trailing reordered frames.
        var args = ["-nostdin","-y","-v","error","-protocol_whitelist","file","-copyts","-f","matroska"]
        if start > 0 { args += ["-seek_timestamp","1","-ss",String(Double(start+125)/1000)] }
        args += ["-i",source.path,"-map","0:v:0","-map","0:a:0?","-to",String(Double(end)/1000),
                 "-c","copy","-bsf:v","h264_mp4toannexb,noise=drop='lt(pts,\(start*90-20))+gte(pts,\(end*90-20))'",
                 "-bsf:a","noise=drop='lt(pts,\(start*90-20))'","-muxdelay","0","-avoid_negative_ts","disabled",
                 "-mpegts_copyts","1","-f","mpegts",file.path]
        guard Self.run(binary,args), let size = try? file.resourceValues(forKeys:[.fileSizeKey]).fileSize, size > 0 else {
            try? FileManager.default.removeItem(at:file)
            return nil
        }
        recent.append(index)
        if recent.count > 3 {
            try? FileManager.default.removeItem(at: directory.appendingPathComponent("\(recent.removeFirst()).ts"))
        }
        return file
    }
}
