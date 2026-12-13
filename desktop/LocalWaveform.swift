import Accelerate
import AVFoundation

enum LocalWaveform {
    // Decode in bounded blocks, keeping only the maximum absolute sample of each time bin.
    static func peaks(from source: URL) throws -> [Float] {
        let file = try AVAudioFile(forReading: source, commonFormat: .pcmFormatFloat32, interleaved: false)
        let format = file.processingFormat
        let limit = 32_000
        guard file.length > 0, format.sampleRate > 0, format.channelCount > 0,
              let buffer = AVAudioPCMBuffer(pcmFormat: format, frameCapacity: 32768) else {
            throw LocalAudioExcerpt.Failure.missingAudio
        }
        let stride = max(1, Int(format.sampleRate / 40), Int(ceil(Double(file.length) / Double(limit))))
        var peaks: [Float] = []
        peaks.reserveCapacity(limit)
        var pending = 0
        var peak: Float = 0
        var framesRead: Int64 = 0
        while framesRead < file.length {
            try Task.checkCancellation()
            let remaining = file.length - framesRead
            try file.read(into: buffer, frameCount: AVAudioFrameCount(min(remaining, Int64(buffer.frameCapacity))))
            let length = Int(buffer.frameLength)
            if length == 0 { break }
            framesRead += Int64(length)
            guard let samples = buffer.floatChannelData else { throw LocalAudioExcerpt.Failure.encoding }
            var start = 0
            while start < length {
                let take = min(stride - pending, length - start)
                for channel in 0..<Int(format.channelCount) {
                    var magnitude: Float = 0
                    vDSP_maxmgv(samples[channel].advanced(by: start), 1, &magnitude, vDSP_Length(take))
                    if magnitude.isFinite { peak = max(peak, magnitude) }
                }
                start += take
                pending += take
                if pending == stride {
                    peaks.append(min(1, peak))
                    if peaks.count == limit { return peaks }
                    pending = 0
                    peak = 0
                }
            }
        }
        if pending > 0 { peaks.append(min(1, peak)) }
        guard !peaks.isEmpty else { throw LocalAudioExcerpt.Failure.missingAudio }
        return peaks
    }
}
