import AVFoundation

/// Makes a video ready to send.
public enum Film {
    /// Writes a smaller copy. What the camera noted about the place, the date and the phone is left out.
    public static func shrink(_ from: URL, to: URL, preset: String, progress: @escaping (Double) -> Void) async -> Bool {
        guard let e = AVAssetExportSession(asset: AVURLAsset(url: from), presetName: preset) else { return false }
        e.metadata = []; e.metadataItemFilter = .forSharing(); e.shouldOptimizeForNetworkUse = true
        let watch = Task { for await s in e.states(updateInterval: 0.5) { if case .exporting(let at) = s { progress(at.fractionCompleted) } } }
        defer { watch.cancel() }
        do { try await e.export(to: to, as: .mp4); return true } catch { try? FileManager.default.removeItem(at: to); return false }
    }
}
