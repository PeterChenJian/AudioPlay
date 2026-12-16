// ports/ios/LocalSpectrum.swift v1.9.8 | author: Peter | copyright (c) 2026 Peter
// created: 2026-12-15T19:20:51+08:00
// updated: 2026-12-16T08:35:46+08:00
// desc: 分析内置与导入音频的频谱，移除过时的章节缓存说明。

import AVFoundation

/// Read short, independent PCM windows without interfering with the playback cursor.
final class LocalSpectrum {
    private let file: AVAudioFile
    private let buffer: AVAudioPCMBuffer
    private let window: [Float] = (0..<1024).map { 0.5 - 0.5 * cos(Float($0) * 2 * .pi / 1023) }

    /// Prepare a read-only PCM window for local playback.
    /// - Parameter url: Imported file or built-in demo.
    /// - Returns: Nil for unavailable decoders. Does not throw.
    init?(url: URL) {
        guard let input = try? AVAudioFile(forReading: url),
              let samples = AVAudioPCMBuffer(pcmFormat: input.processingFormat, frameCapacity: 1024) else { return nil }
        file = input
        buffer = samples
    }

    /// Analyze 18 logarithmic bands using Goertzel filters with a Hann window.
    /// - Parameter seconds: Position in the playing item.
    /// - Returns: Normalized energy levels, or nil if no PCM data is available. Does not throw.
    func bands(at seconds: Double) -> [Float]? {
        let start = AVAudioFramePosition(seconds * file.processingFormat.sampleRate)
        guard start >= 0, start < file.length else { return nil }
        file.framePosition = start
        do { try file.read(into: buffer, frameCount: 1024) } catch { return nil }
        guard let samples = buffer.floatChannelData?[0] else { return nil }
        return (0..<18).map { band in
            let bin = pow(Float(440), Float(band) / 17)
            let coefficient = 2 * cos(2 * Float.pi * bin / 1024)
            var one: Float = 0
            var two: Float = 0
            for i in 0..<Int(buffer.frameLength) {
                let v = samples[i] * window[i] + coefficient * one - two
                two = one
                one = v
            }
            let energy = max(0, one * one + two * two - coefficient * one * two)
            return min(1, log10(1 + energy * 100) / 6)
        }
    }
}
