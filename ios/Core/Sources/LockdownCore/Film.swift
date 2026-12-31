import AVFoundation

/// Makes a video ready to send.
public enum Film {
    /// Writes a smaller copy. What the camera noted about the place, the date and the phone is left out.
    public static func shrink(_ from: URL, to: URL, preset: String, progress: @escaping (Double) -> Void) async -> Bool {
        // Only picture and sound go into a new film, because the exporter's own filter keeps the date
        guard let film = try? await bare(AVURLAsset(url: from)), let e = AVAssetExportSession(asset: film, presetName: preset) else { return false }
        e.metadata = []; e.metadataItemFilter = .forSharing(); e.shouldOptimizeForNetworkUse = true
        let watch = Task { for await s in e.states(updateInterval: 0.5) { if case .exporting(let at) = s { progress(at.fractionCompleted) } } }
        defer { watch.cancel() }
        do { try await e.export(to: to, as: .mp4); return true } catch { fault("film.shrink", error); try? FileManager.default.removeItem(at: to); return false }
    }

    private static func bare(_ a: AVURLAsset) async throws -> AVComposition {
        let film = AVMutableComposition(), all = CMTimeRange(start: .zero, duration: try await a.load(.duration))
        for t in try await a.load(.tracks) where t.mediaType == .video || t.mediaType == .audio {
            // One of each: a phone can add a second sound track or a depth picture
            guard film.tracks(withMediaType: t.mediaType).isEmpty, let new = film.addMutableTrack(withMediaType: t.mediaType, preferredTrackID: kCMPersistentTrackID_Invalid) else { continue }
            let (span, turn) = try await t.load(.timeRange, .preferredTransform)
            let part = CMTimeRangeGetIntersection(span, otherRange: all)
            try new.insertTimeRange(part, of: t, at: part.start)
            if t.mediaType == .video { new.preferredTransform = turn }
        }
        guard !film.tracks.isEmpty else { throw CocoaError(.fileReadCorruptFile) }
        return film
    }
}
