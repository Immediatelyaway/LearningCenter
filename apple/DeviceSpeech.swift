import AVFoundation
import Speech

@MainActor
enum DeviceSpeech {
    static func run(_ source:URL,language:String,progress:(String)->Void) async throws -> [Cue] {
        guard let recognizer=SFSpeechRecognizer(locale:Locale(identifier:language)), recognizer.supportsOnDeviceRecognition else {
            throw LibraryIssue("此设备未提供该语言的离线语音识别。请在系统中检查听写语言，或导入同名 SRT 字幕。")
        }
        let granted = await withCheckedContinuation { reply in
            SFSpeechRecognizer.requestAuthorization { reply.resume(returning:$0 == .authorized) }
        }
        guard granted else { throw LibraryIssue("请在系统隐私设置中允许映语使用语音识别。") }
        let asset=AVURLAsset(url:source)
        let duration=try await asset.load(.duration).seconds
        guard duration.isFinite, duration>0, try await !asset.loadTracks(withMediaType:.audio).isEmpty else {
            throw LibraryIssue("没有可读取的音轨。")
        }
        var cues=[Cue]()
        for start in stride(from:0.0,to:duration,by:45.0) {
            try Task.checkCancellation()
            let end=min(start+45,duration)
            progress("识别 \(Int(100*start/duration))%")
            let file=FileManager.default.temporaryDirectory.appendingPathComponent(UUID().uuidString+".m4a")
            defer { try? FileManager.default.removeItem(at:file) }
            guard let export=AVAssetExportSession(asset:asset,presetName:AVAssetExportPresetAppleM4A) else {
                throw LibraryIssue("无法提取音轨。")
            }
            export.outputURL=file
            export.outputFileType = .m4a
            export.timeRange=CMTimeRange(start:CMTime(seconds:start,preferredTimescale:1000),end:CMTime(seconds:end,preferredTimescale:1000))
            await export.export()
            guard export.status == .completed else { throw export.error ?? LibraryIssue("音频导出失败。") }
            try Task.checkCancellation()
            let request=SFSpeechURLRecognitionRequest(url:file)
            request.requiresOnDeviceRecognition=true
            request.shouldReportPartialResults=false
            request.addsPunctuation=true
            let (stream, continuation)=AsyncThrowingStream<SFTranscription,Error>.makeStream()
            let task=recognizer.recognitionTask(with:request) { result,error in
                if let final=result, final.isFinal { continuation.yield(final.bestTranscription); continuation.finish() }
                else if let error { continuation.finish(throwing:error) }
            }
            defer { task.cancel() }
            do {
                for try await transcript in stream {
                    var words=[String]()
                    var from=0.0, until=0.0
                    func flush() {
                        guard !words.isEmpty else { return }
                        cues.append(Cue(id:cues.count,start:start+from,end:min(end,start+until),text:words.joined(separator:language=="zh-CN" ? "" : " ")))
                        words=[]
                    }
                    for segment in transcript.segments {
                        if segment.timestamp-until>0.7 || segment.timestamp-from>4 { flush() }
                        if words.isEmpty { from=segment.timestamp }
                        until=segment.timestamp+segment.duration
                        words.append(segment.substring)
                    }
                    flush()
                }
            } catch let error as NSError where error.domain=="kAFAssistantErrorDomain" && error.code==1110 {
                continue // no speech in this window
            }
        }
        try Task.checkCancellation()
        guard !cues.isEmpty else { throw LibraryIssue("没有识别到对白。") }
        return cues
    }
}
