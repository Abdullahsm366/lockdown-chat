import AVFoundation
import XCTest
@testable import LockdownCore

final class FilmTests: XCTestCase {
    /// A video that says where, when and with what it was filmed says none of it after it is made ready.
    func testVideoLosesItsOrigin() async throws {
        let dir = FileManager.default.temporaryDirectory.appending(path: UUID().uuidString)
        try FileManager.default.createDirectory(at: dir, withIntermediateDirectories: true)
        let from = dir.appending(path: "a.mov"), to = dir.appending(path: "b.mp4")
        let w = try AVAssetWriter(outputURL: from, fileType: .mov)
        let notes: [(AVMetadataIdentifier, String)] = [
            (.quickTimeMetadataLocationISO6709, "+24.7136+046.6753+612.000/"), (.quickTimeMetadataCreationDate, "2021-02-03T04:05:06+0300"),
            (.quickTimeMetadataMake, "MakerName"), (.quickTimeMetadataModel, "ModelName"), (.quickTimeMetadataSoftware, "SoftName")]
        w.metadata = notes.map { id, v in
            let i = AVMutableMetadataItem()
            i.identifier = id; i.value = v as NSString; i.dataType = kCMMetadataBaseDataType_UTF8 as String
            return i
        }
        let input = AVAssetWriterInput(mediaType: .video, outputSettings: [AVVideoCodecKey: AVVideoCodecType.h264, AVVideoWidthKey: 640, AVVideoHeightKey: 480])
        let feed = AVAssetWriterInputPixelBufferAdaptor(assetWriterInput: input, sourcePixelBufferAttributes: nil)
        input.transform = CGAffineTransform(rotationAngle: .pi / 2)
        w.add(input)
        XCTAssertTrue(w.startWriting()); w.startSession(atSourceTime: .zero)
        for i in 0..<30 {
            var b: CVPixelBuffer?
            CVPixelBufferCreate(nil, 640, 480, kCVPixelFormatType_32BGRA, [kCVPixelBufferIOSurfacePropertiesKey: [:]] as CFDictionary, &b)
            for _ in 0..<100 where !input.isReadyForMoreMediaData { try await Task.sleep(for: .milliseconds(20)) }
            XCTAssertTrue(feed.append(try XCTUnwrap(b), withPresentationTime: CMTime(value: Int64(i), timescale: 30)))
        }
        input.markAsFinished()
        await w.finishWriting()
        let before = try await notesIn(from)
        for (_, v) in notes { XCTAssertTrue(before.contains(v), "the original has \(v): \(before)") }

        let ok = await Film.shrink(from, to: to, preset: AVAssetExportPreset640x480) { _ in }
        XCTAssertTrue(ok)
        let after = try await notesIn(to), raw = String(decoding: try Data(contentsOf: to), as: UTF8.self)
        print("notes after: [\(after)]")
        for t in ["24.7136", "2021", "MakerName", "ModelName", "SoftName"] { XCTAssertFalse(after.contains(t), t); XCTAssertFalse(raw.contains(t), "\(t) in the file") }
        let long = try await AVURLAsset(url: to).load(.duration).seconds
        XCTAssertEqual(long, 1, accuracy: 0.2)
        // It still stands the right way up
        let t = try await AVURLAsset(url: to).loadTracks(withMediaType: .video), (size, turn) = try await t[0].load(.naturalSize, .preferredTransform)
        let seen = CGRect(origin: .zero, size: size).applying(turn)
        XCTAssertGreaterThan(seen.height, seen.width)
    }

    private func notesIn(_ u: URL) async throws -> String {
        let a = AVURLAsset(url: u)
        var all = try await a.load(.metadata)
        for t in try await a.load(.tracks) { all += try await t.load(.metadata) }
        var out: [String] = []
        for i in all { out.append("\(i.identifier?.rawValue ?? "?")=\(try await i.load(.stringValue) ?? "")") }
        return out.joined(separator: "; ")
    }
}
