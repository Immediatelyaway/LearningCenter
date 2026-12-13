import AVFoundation

enum LocalAudioExcerpt {
    enum Failure: LocalizedError {
        case invalidRange, missingAudio, encoding, tooLarge

        var errorDescription: String? {
            switch self {
            case .invalidRange: return "请选择媒体时长内的有效时段，单次最多 60 分钟。"
            case .missingAudio: return "所选范围内没有可读取的音轨。"
            case .encoding: return "无法从该文件提取音轨。"
            case .tooLarge: return "音频片段超过提交上限，请缩短识别范围。"
            }
        }
    }

    static func write(from source: URL, to destination: URL, startMs: Int64, endMs: Int64) async throws {
        guard startMs >= 0, endMs > startMs, endMs - startMs <= 3_600_000 else { throw Failure.invalidRange }
        let asset = AVURLAsset(url: source)
        guard let track = try await asset.loadTracks(withMediaType: .audio).first else { throw Failure.missingAudio }
        let start = CMTime(value: startMs, timescale: 1000)
        let end = CMTimeMinimum(CMTime(value: endMs, timescale: 1000), try await asset.load(.duration))
        guard CMTimeCompare(end, start) > 0 else { throw Failure.invalidRange }

        let reader = try AVAssetReader(asset: asset)
        reader.timeRange = CMTimeRange(start: start, end: end)
        let format: [String: Any] = [AVSampleRateKey: 16000, AVNumberOfChannelsKey: 1]
        let output = AVAssetReaderTrackOutput(track: track, outputSettings: [AVFormatIDKey: kAudioFormatLinearPCM])
        output.alwaysCopiesSampleData = false
        guard reader.canAdd(output) else { throw Failure.encoding }
        reader.add(output)

        let writer = try AVAssetWriter(outputURL: destination, fileType: .m4a)
        let input = AVAssetWriterInput(mediaType: .audio, outputSettings: format.merging([
            AVFormatIDKey: kAudioFormatMPEG4AAC, AVEncoderBitRateKey: 32000,
        ]) { first, _ in first })
        guard writer.canAdd(input) else { throw Failure.encoding }
        writer.add(input)
        guard reader.startReading() else { throw reader.error ?? Failure.encoding }
        guard writer.startWriting() else { throw writer.error ?? Failure.encoding }
        writer.startSession(atSourceTime: start)
        var hasAudio = false
        defer {
            if reader.status == .reading { reader.cancelReading() }
            if writer.status == .writing { writer.cancelWriting() }
            if writer.status != .completed { try? FileManager.default.removeItem(at: destination) }
        }
        while reader.status == .reading {
            try Task.checkCancellation()
            guard writer.status == .writing else { throw writer.error ?? Failure.encoding }
            guard input.isReadyForMoreMediaData else {
                try await Task.sleep(for: .milliseconds(10))
                continue
            }
            guard let sample = output.copyNextSampleBuffer() else { break }
            guard input.append(sample) else { throw writer.error ?? Failure.encoding }
            hasAudio = true
        }
        guard reader.status == .completed else { throw reader.error ?? Failure.encoding }
        guard hasAudio else { throw Failure.missingAudio }
        input.markAsFinished()
        writer.endSession(atSourceTime: end)
        await writer.finishWriting()
        guard writer.status == .completed else { throw writer.error ?? Failure.encoding }
        let size = try destination.resourceValues(forKeys: [.fileSizeKey]).fileSize ?? 0
        guard size <= 15 * 1024 * 1024 else {
            try? FileManager.default.removeItem(at: destination)
            throw Failure.tooLarge
        }
    }
}
